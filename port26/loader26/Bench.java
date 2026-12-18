package honoka.loader26;

import com.google.gson.*;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.atomic.LongAdder;

/** Independent wall-clock scopes, including worker threads for section meshes. */
public final class Bench {
    static final String[] NAMES={"world","chunks","entities","particles","gui","mesh","acquire","present","gpu"};
    static final int GPU=8;
    static final class Scope {
        final long[] starts=new long[GPU];
        final long[] sessions=new long[GPU];
    }
    static final ThreadLocal<Scope> local=ThreadLocal.withInitial(Scope::new);
    static volatile Run active;
    static volatile int pending=Integer.getInteger("honoka.bench",0);
    static long serial;
    static final class Run {
        final long id=++serial;
        final LongAdder[] calls=new LongAdder[NAMES.length],nanos=new LongAdder[NAMES.length];
        final long duration;
        final JsonObject meta;
        final Path directory;
        long last,elapsed;
        int frames,unfocused,menus;
        long[] intervals=new long[8192];
        boolean firstGpu=true;
        Run(long start,int seconds,Path dir,JsonObject info){
            last=start;duration=seconds*1_000_000_000L;directory=dir;meta=info;
            for(int i=0;i<NAMES.length;i++){calls[i]=new LongAdder();nanos[i]=new LongAdder();}
        }
        void sample(int i,long dt){
            if(dt<0)return;
            calls[i].increment();nanos[i].add(dt);
        }
        boolean advance(long now){
            if(now<=last)return false;
            if(frames==intervals.length)intervals=Arrays.copyOf(intervals,frames*2);
            intervals[frames++]=now-last;elapsed+=now-last;last=now;
            return elapsed>=duration || frames>=2_000_000;
        }
        double low(int divisor){
            int n=(frames+divisor-1)/divisor;
            long total=0;
            for(int i=frames-n;i<frames;i++)total+=intervals[i];
            return n*1e9/total;
        }
        JsonObject report(){
            Arrays.sort(intervals,0,frames);
            var out=new JsonObject();
            out.add("system",meta);
            out.addProperty("frames",frames);
            out.addProperty("unfocusedFrames",unfocused);
            out.addProperty("menuFrames",menus);
            out.addProperty("seconds",elapsed/1e9);
            out.addProperty("fps",frames*1e9/elapsed);
            out.addProperty("fpsLow1",low(100));
            out.addProperty("fpsLow01",low(1000));
            // Same indices as loader/src/mc189/loader/Perf.java for legacy comparisons.
            out.addProperty("legacyFpsLow1",1e9/intervals[(int)(frames*.99)]);
            out.addProperty("legacyFpsLow01",1e9/intervals[(int)(frames*.999)]);
            out.addProperty("meanFrameMs",elapsed/1e6/frames);
            out.addProperty("p99FrameMs",intervals[(int)Math.ceil(frames*.99)-1]/1e6);
            out.addProperty("maxFrameMs",intervals[frames-1]/1e6);
            var timings=new JsonObject();
            for(int i=0;i<NAMES.length;i++){
                long count=calls[i].sum();double ms=nanos[i].sum()/1e6;
                var stat=new JsonObject();
                stat.addProperty("samples",count);
                if(count>0){
                    stat.addProperty("totalMs",ms);
                    stat.addProperty("msPerSample",ms/count);
                    if(i!=GPU)stat.addProperty("msPerFrame",ms/frames);
                }
                timings.add(NAMES[i],stat);
            }
            out.add("timings",timings);
            return out;
        }
        Path write(JsonObject report)throws IOException{
            Files.createDirectories(directory);
            String date=LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"));
            return Files.writeString(directory.resolve(date+".json"),new GsonBuilder().setPrettyPrinting()
                .create().toJson(report)+"\n",StandardOpenOption.CREATE_NEW);
        }
    }
    public static void begin(int slot){
        Run r=active;if(r==null)return;
        Scope s=local.get();s.sessions[slot]=r.id;s.starts[slot]=System.nanoTime();
    }
    public static void end(int slot){
        Run r=active;if(r==null)return;
        long now=System.nanoTime();
        Scope s=local.get();
        if(s.sessions[slot]!=r.id)return;
        s.sessions[slot]=0;
        r.sample(slot,now-s.starts[slot]);
    }
    // Use the client's own asynchronous device timestamps. Never force GPU synchronization.
    public static boolean gpuGate(boolean vanilla){
        Run r=active;
        return vanilla || r!=null && r.meta.has("timestampPeriod") && r.meta.get("timestampPeriod").getAsDouble()>0;
    }
    public static void gpu(long nanos){
        Run r=active;
        if(r==null || !PerfFlags.enabled("benchGpu"))return;
        if(r.firstGpu){r.firstGpu=false;return;} // a result may predate this run
        if(nanos>0)r.sample(GPU,nanos);
    }
    public static void key(int action,KeyEvent key){
        if(action!=1 || key.key()!=299 || active!=null || !PerfFlags.enabled("benchFrame"))return;
        var mc=Minecraft.getInstance();
        if(mc.player!=null && mc.gui.screen()==null)pending=60;
    }
    static JsonObject hardware(Minecraft mc){
        var o=new JsonObject();
        o.addProperty("started",Instant.now().toString());
        o.addProperty("minecraft","26.4.1");
        o.addProperty("os",System.getProperty("os.name")+" "+System.getProperty("os.version"));
        o.addProperty("arch",System.getProperty("os.arch"));
        o.addProperty("java",System.getProperty("java.version"));
        o.addProperty("threads",Runtime.getRuntime().availableProcessors());
        o.addProperty("heapMaxBytes",Runtime.getRuntime().maxMemory());
        try{
            var hw=new oshi.ffm.SystemInfo().getHardware();
            o.addProperty("cpu",hw.getProcessor().getProcessorIdentifier().getName());
            o.addProperty("ramBytes",hw.getMemory().getTotal());
        }catch(RuntimeException | LinkageError unavailable){o.addProperty("cpu","unknown");}
        var info=RenderSystem.getDevice().getDeviceInfo();
        o.addProperty("timestampPeriod",info.timestampPeriod());
        o.addProperty("gpu",info.name());o.addProperty("driver",info.driverInfo());
        o.addProperty("backend",info.backendName());
        o.addProperty("width",mc.getWindow().getWidth());o.addProperty("height",mc.getWindow().getHeight());
        o.addProperty("renderDistance",mc.options.renderDistance().get());
        o.addProperty("effectiveDistance",mc.options.getEffectiveRenderDistance());
        o.addProperty("vsync",mc.options.enableVsync().get());
        o.addProperty("fpsLimit",mc.options.framerateLimit().get());
        o.add("flags",new Gson().toJsonTree(PerfFlags.flags));
        o.add("disabled",new Gson().toJsonTree(new TreeSet<>(PerfFlags.disabled)));
        return o;
    }
    public static void frame(){
        Run r=active;
        if(r==null && pending<=0)return;
        try{
            var mc=Minecraft.getInstance();
            if(mc.level==null || mc.player==null){
                if(r!=null){active=null;System.out.println("[honoka] замер отменён при выходе из мира");}
                return;
            }
            if(r==null){
                if(mc.gui.screen()!=null || mc.gui.overlay()!=null || !mc.isWindowActive())return;
                int seconds=Math.clamp(pending,1,3600);pending=0;
                var info=hardware(mc);
                var dir=mc.gameDirectory.toPath().resolve("honoka-bench");
                System.out.println("[honoka] замер начат на "+seconds+" с");
                active=new Run(System.nanoTime(),seconds,dir,info);
            }else{
                if(!mc.isWindowActive())r.unfocused++;
                if(mc.gui.screen()!=null || mc.gui.overlay()!=null)r.menus++;
                if(!r.advance(System.nanoTime()))return;
                active=null;
                var report=r.report();
                var path=r.write(report);
                System.out.printf(Locale.ROOT,"[honoka] замер %.2f с, FPS %.2f, 1%% %.2f, 0.1%% %.2f, %s%n",
                    r.elapsed/1e9,report.get("fps").getAsDouble(),r.low(100),r.low(1000),path);
            }
        }catch(Exception | LinkageError error){
            pending=0;active=null;
            System.err.println("[honoka] замер прерван "+error);
        }
    }
}
