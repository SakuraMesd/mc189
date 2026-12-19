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
    /** F10 и F6 (синоним, как в 1.8.9) — замер на столько секунд */
    static final int KEY_SECONDS=60;
    static final class Run {
        final long id=++serial;
        final LongAdder[] calls=new LongAdder[NAMES.length],nanos=new LongAdder[NAMES.length];
        final long duration;
        final JsonObject meta;
        final Path directory;
        long last,elapsed;
        // вызовы отрисовки, смены состояния, память и GC (Perf.report 1.8.9) — от начала записи
        final long draws0=Overlay.totalDraws,states0=Overlay.totalStates,frames0=Overlay.totalFrames,alloc0=Overlay.alloc();
        final long[] gc0=Overlay.gc();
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
            long counted=Overlay.totalFrames-frames0;
            var gpu=new JsonObject();
            gpu.addProperty("frames",counted);
            if(counted>0){
                gpu.addProperty("drawsPerFrame",(Overlay.totalDraws-draws0)/(double)counted);
                gpu.addProperty("stateChangesPerFrame",(Overlay.totalStates-states0)/(double)counted);
            }
            out.add("calls",gpu);
            long[] g=Overlay.gc();
            double secs=Math.max(1e-9,elapsed/1e9);
            out.addProperty("allocMBps",(Overlay.alloc()-alloc0)/secs/(1<<20));
            out.addProperty("gcCount",g[0]-gc0[0]);
            out.addProperty("gcMs",g[1]-gc0[1]);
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
        if(action!=1)return;
        if(key.key()==com.mojang.blaze3d.platform.InputConstants.KEY_F7){Overlay.toggle();return;} // F7 (скан-коды SDL) — экран показателей на ходу
        if((key.key()!=com.mojang.blaze3d.platform.InputConstants.KEY_F10 && key.key()!=com.mojang.blaze3d.platform.InputConstants.KEY_F6) || active!=null || !PerfFlags.enabled("benchFrame"))return; // F10, F6
        var mc=Minecraft.getInstance();
        if(mc.player!=null && mc.gui.screen()==null)pending=KEY_SECONDS;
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
                Overlay.lastReport="honoka-bench/"+path.getFileName();
                System.out.printf(Locale.ROOT,"[honoka] замер %.2f с, FPS %.2f, 1%% %.2f, 0.1%% %.2f, %s%n",
                    r.elapsed/1e9,report.get("fps").getAsDouble(),r.low(100),r.low(1000),path);
            }
        }catch(Exception | LinkageError error){
            pending=0;active=null;Overlay.lastReport="oshibka";
            System.err.println("[honoka] замер прерван "+error);
        }
    }
    /**
     * Прогон без человека (docs/PILOT.md; Bench 26.3 и AutoBench 1.8.9): -Dhonoka.pilot="settle=20,still=90,turn=60,fly=0,speed=10".
     * В мире: прогрев, стою (взгляд неподвижен), круг (ровный поворот за 30 с), полёт по прямой (fly &gt; 0, speed блоков/с,
     * направление — куда смотрел в начале). Итог — строки «[pilot] итог …» в журнале игры и загрузчика, снимок экрана, выход.
     * Взглядом и местом управляет изнутри: мышь и клавиатура не участвуют. Автонастройка на время прогона молчит.
     */
    static final class Pilot {
        static final String CONF=System.getProperty("honoka.pilot");
        static final boolean ON=CONF!=null;
        static final String[] NAMES={"прогрев","стою","круг","полёт"};
        static final Pilot run=ON?new Pilot():null;
        final long[] len={sec("settle",20),sec("still",90),sec("turn",60),sec("fly",0)};
        final double speed=sec("speed",10);
        int phase=-1,frames;
        long phaseAt,last,inputAt,doneAt;
        float yaw0;
        double x0,y0,z0;
        long[] ns=new long[1<<16];
        boolean early,finished,stopped;

        static long sec(String k,long def){
            if(CONF!=null)for(String s:CONF.split(","))if(s.trim().startsWith(k+"="))return Long.parseLong(s.trim().substring(k.length()+1));
            return def;
        }

        /** Каждый кадр (Overlay.frame). */
        static void frame(long now){
            if(run==null || run.stopped)return;
            try{run.tick(Minecraft.getInstance(),now/1_000_000,now);}
            catch(Exception | LinkageError e){
                run.stopped=true;
                say("[pilot] ОШИБКА: "+e);
                say("[pilot] конец");
            }
        }

        void tick(Minecraft mc,long ms,long nanos){
            if(!early && mc.options!=null){early=true;mc.options.pauseOnLostFocus=false;} // окно могло открыться под другим
            if(phase>=0 && !finished){
                if(last!=0){
                    if(frames==ns.length)ns=Arrays.copyOf(ns,frames*2);
                    ns[frames++]=nanos-last;
                }
                last=nanos;
            }
            if(finished){
                if(ms-doneAt>2500){stopped=true;say("[pilot] конец");mc.stop();} // снимок пишется в фоне
                return;
            }
            var player=mc.player;
            if(mc.level==null || player==null)return;
            if(ms-inputAt>5000){inputAt=ms;mc.getFramerateLimitTracker().onInputReceived();} // без ввода игра снижает кадры
            if(player.isDeadOrDying()){
                say("[pilot] игрок погиб — возрождаю (место другое, замер сравнивать нельзя)");
                player.respawn();
                return;
            }
            if(mc.gui.screen()!=null)mc.gui.setScreen(null);
            if(phase<0){
                yaw0=player.getYRot();x0=player.getX();y0=player.getY();z0=player.getZ();
                start(0,ms,nanos);
                say(String.format(Locale.ROOT,"[pilot] в мире: место %.1f %.1f %.1f, существ %d",x0,y0,z0,mc.level.getEntityCount()));
            }
            long t=ms-phaseAt;
            while(phase<len.length && t>=len[phase]*1000){
                if(len[phase]>0)say(result(NAMES[phase],Arrays.copyOf(ns,frames))+", существ "+mc.level.getEntityCount());
                if(phase+1==len.length){
                    finished=true;doneAt=ms;
                    net.minecraft.client.Screenshot.grab(mc,false);
                    return;
                }
                start(phase+1,ms,nanos);
                t=0;
            }
            float yaw=phase==2?yaw0+t*360f/30000f:yaw0;
            player.setYRot(yaw);player.setXRot(5);
            player.yRotO=yaw;player.xRotO=5;
            if(phase==3){ // полёт по прямой: место задаём сами, как при управлении
                if(player.getAbilities().mayfly)player.getAbilities().flying=true;
                double d=t/1000.0*speed,rad=Math.toRadians(yaw0);
                player.setDeltaMovement(0,0,0);
                player.setPos(x0-Math.sin(rad)*d,y0,z0+Math.cos(rad)*d);
            }
        }

        void start(int p,long ms,long nanos){phase=p;phaseAt=ms;frames=0;last=0;}

        static void say(String s){System.out.println(s);Log.line(s);}

        /** «[pilot] итог стою: fps 48.2, худший 1% 30.1, …» (Bench.result 26.3). */
        static String result(String name,long[] ns){
            if(ns.length==0)return "[pilot] итог "+name+": кадров нет";
            long sum=0;int slow=0;
            for(long n:ns){sum+=n;if(n>33_000_000L)slow++;}
            long[] s=ns.clone();
            Arrays.sort(s);
            int k=Math.max(1,s.length/100);
            long bad=0;
            for(int i=s.length-k;i<s.length;i++)bad+=s[i];
            return String.format(Locale.ROOT,"[pilot] итог %s: fps %.1f, худший 1%% %.1f, обычный кадр %.1f мс, самый долгий %.0f мс, дольше 33 мс: %d из %d",
                name,s.length*1e9/sum,k*1e9/bad,s[s.length/2]/1e6,s[s.length-1]/1e6,slow,s.length);
        }
    }
}
