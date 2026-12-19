package honoka.loader26;

import java.nio.file.*;
import java.util.*;
import com.google.gson.*;

final class BenchCheck {
    static void run()throws Exception{
        // Resolve the instrumented methods without initializing the client or opening a window.
        for(var patch:Agent.patches){
            if(!patch.id().startsWith("bench"))continue;
            Class.forName(patch.owner().replace('/','.'),false,BenchCheck.class.getClassLoader()).getDeclaredMethods();
            if(Agent.installed.applied.contains(patch.id())!=PerfFlags.enabled(patch.id()))throw new AssertionError(patch.id());
        }
        var flags=PerfFlags.parse("{\"benchGui\":false,\"futurePatch\":true}");
        if(flags.get("benchGui") || !flags.get("futurePatch"))throw new AssertionError("switches");
        try{PerfFlags.parse("{\"bad\":1}");throw new AssertionError("invalid switch");}
        catch(IllegalArgumentException expected){}
        if(Bench.gpuGate(false) || !Bench.gpuGate(true))throw new AssertionError("idle query");
        Path dir=Files.createTempDirectory("bench-check");
        Path result=null;
        try{
            var r=new Bench.Run(0,11,dir,new JsonObject());
            r.meta.addProperty("timestampPeriod",1);
            Bench.active=r;
            if(!Bench.gpuGate(false))throw new AssertionError("query");
            Bench.gpu(99);Bench.gpu(3_000_000);
            for(int i=0;i<999;i++)if(r.advance((i+1)*10_000_000L))throw new AssertionError("early");
            if(!r.advance(11_000_000_000L))throw new AssertionError("duration");
            Thread worker=Thread.startVirtualThread(()->{Bench.begin(5);Bench.end(5);});
            worker.join();
            r.sample(0,5_000_000);
            Bench.active=null;
            result=r.write(r.report());
            var json=JsonParser.parseString(Files.readString(result)).getAsJsonObject();
            var t=json.getAsJsonObject("timings");
            if(json.get("frames").getAsInt()!=1000 || json.get("fps").getAsDouble()!=1000.0/11 ||
                Math.abs(json.get("fpsLow1").getAsDouble()-10.0/1.1)>1e-10 ||
                Math.abs(json.get("fpsLow01").getAsDouble()-1.0/1.01)>1e-10 ||
                json.get("legacyFpsLow1").getAsDouble()!=100 ||
                t.getAsJsonObject("mesh").get("samples").getAsInt()!=1 ||
                t.getAsJsonObject("world").get("msPerFrame").getAsDouble()!=.005 ||
                (PerfFlags.enabled("benchGpu") ? t.getAsJsonObject("gpu").get("msPerSample").getAsDouble()!=3
                                                  : t.getAsJsonObject("gpu").has("msPerSample")))
                throw new AssertionError(json);
        }finally{
            Bench.active=null;
            if(result!=null)Files.deleteIfExists(result);
            Files.deleteIfExists(dir);
        }
        System.out.println("Bench: FPS, lows, scopes, async GPU sample, worker mesh, switches, JSON OK");
        perf();
        quality();
        edge();
    }

    /** Правки W2-perf применены в игре (BootstrapCheck: классы грузит агент), счётчики, отчёт, A/B, pilot, панель. */
    static void perf()throws Exception{
        var t=PatchesBench.installed;
        if(t!=null){
            for(var p:PatchesBench.PATCHES)Class.forName(p.owner().replace('/','.'),false,BenchCheck.class.getClassLoader());
            for(var p:PatchesBench.PATCHES)if(t.applied.contains(p.id())==t.off.contains(p.id()))throw new AssertionError("perf patch "+p.id());
        }
        // вызовы отрисовки и смены состояния попадают в отчёт замера
        Overlay.totalDraws=Overlay.totalStates=Overlay.totalFrames=0;
        Path dir=Files.createTempDirectory("perf-check");
        Path result=null;
        try{
            var r=new Bench.Run(0,1,dir,new JsonObject());
            for(int f=0;f<10;f++){
                for(int i=0;i<300;i++)Overlay.draw();
                for(int i=0;i<120;i++)Overlay.state();
                Overlay.totalDraws+=Overlay.draws;Overlay.totalStates+=Overlay.states;Overlay.totalFrames++;
                Overlay.draws=Overlay.states=0;
                r.advance((f+1)*100_000_000L);
            }
            result=r.write(r.report());
            var json=JsonParser.parseString(Files.readString(result)).getAsJsonObject();
            var calls=json.getAsJsonObject("calls");
            if(calls.get("drawsPerFrame").getAsDouble()!=300 || calls.get("stateChangesPerFrame").getAsDouble()!=120 || !json.has("gcCount"))
                throw new AssertionError(json);
        }finally{
            if(result!=null)Files.deleteIfExists(result);
            Files.deleteIfExists(dir);
        }
        // секции: своё время, вложенность
        var th=Overlay.renderThread;Overlay.renderThread=Thread.currentThread();
        Overlay.start("render");Overlay.start("level");Thread.sleep(2);Overlay.swap("gui");Overlay.end();Overlay.end();
        Overlay.renderThread=th;
        if(Overlay.cur!=Overlay.ROOT || !Overlay.ROOT.kids.get("render").kids.containsKey("gui") || Overlay.ROOT.kids.get("render").kids.get("level").total<1_000_000)
            throw new AssertionError("sections");
        if(!Overlay.top(1).contains("level"))throw new AssertionError("top "+Overlay.top(1));
        // панель: строки раз в секунду и геометрия одним элементом
        Overlay.frames=0;Overlay.secStart=0;
        for(int i=0;i<60;i++)Overlay.secTimes[Overlay.frames++]=16_666_667L;
        Overlay.second(1_000_000_000L);
        if(!Overlay.lines.get(1)[1].startsWith("FPS 60"))throw new AssertionError(Overlay.lines.get(1)[1]);
        Overlay.build(Overlay.lines,2);
        if(Overlay.xy.length!=Overlay.col.length*2 || Overlay.col.length<400 || Overlay.xy[0]!=2)throw new AssertionError("overlay geometry");
        // автосравнение «с/без»: 3 с без, 3 с с правкой, 60 с — потом всегда с ней
        PerfFlags.ab=Set.of("edgeFog");
        boolean done=false;long ns=1;
        for(int f=0;!done && f<100000;f++){
            // без правки кадр 10 мс, с ней — 5 мс
            ns+=PerfFlags.abOff?10_000_000L:5_000_000L;
            done=Overlay.abStep(ns);
            if(!done && PerfFlags.on("edgeFog")==PerfFlags.abOff)throw new AssertionError("ab switch");
        }
        if(!done || PerfFlags.abOff || Overlay.abFps(0)!=100 || Overlay.abFps(1)!=200)throw new AssertionError("ab "+Overlay.abFps(0)+" "+Overlay.abFps(1));
        PerfFlags.ab=Set.of();
        // pilot: строка итога как у 26.3
        long[] fr=new long[100];Arrays.fill(fr,20_000_000L);fr[99]=50_000_000L;
        String line=Bench.Pilot.result("стою",fr);
        if(!line.startsWith("[pilot] итог стою: fps 49.3, худший 1% 20.0") || !line.endsWith("дольше 33 мс: 1 из 100"))throw new AssertionError(line);
        System.out.println("Perf: патчи "+(t==null?"(без агента)":t.applied)+", вызовы, секции, панель F7, A/B, pilot OK");
    }

    /** Автонастройка без игры: 25 fps — ниже, 120 — назад не выше выбора игрока, тронутое игроком — не трогать, память. */
    static void quality()throws Exception{
        int[] player={12,12,1,2,0,1};
        int[] o=player.clone();
        var opts=new Quality.Opts(){
            public int get(int i){return o[i];}
            public void put(int i,int v){o[i]=v;}
        };
        Path dir=Files.createTempDirectory("auto-check"),file=dir.resolve(".cadance-auto");
        try{
            var a=new Quality.Auto(opts,file,"1");
            if(!a.on || a.rule.level!=Quality.TOP)throw new AssertionError("start");
            long ms=0;
            for(int i=0;i<12;i++,ms+=10000)a.step(25,20,1e9,ms);
            if(a.rule.level!=0 || o[0]!=4 || o[1]!=5 || o[2]!=0 || o[3]!=0 || o[4]!=2 || o[5]!=0)throw new AssertionError("down "+Arrays.toString(o)+" "+a.rule.level);
            for(int i=0;i<60;i++,ms+=10000)a.step(120,100,1e9,ms);
            if(a.rule.level!=Quality.TOP || !Arrays.equals(o,player))throw new AssertionError("up "+Arrays.toString(o));
            for(int i=0;i<200;i++,ms+=10000)a.step(400,300,1e9,ms);
            if(!Arrays.equals(o,player))throw new AssertionError("above player");
            o[0]=7; // игрок сам поставил дальность
            for(int i=0;i<12;i++,ms+=10000)a.step(25,20,1e9,ms);
            if(o[0]!=7 || !a.own.contains("renderDistance") || o[2]!=0 || a.rule.level>1)throw new AssertionError("own "+Arrays.toString(o));
            // память: ступень и выбранное игроком переживают перезапуск
            var b=new Quality.Auto(opts,file,"1");
            if(b.rule.level!=a.rule.level || !b.own.equals(a.own) || b.base[1]!=12)throw new AssertionError("load "+Files.readString(file));
            // синхронизация 60 Гц: 59.8 кадров — хорошо, не снижать
            var r=new Quality.Rule(60,110,Quality.TOP);
            for(int i=0;i<50;i++)r.next(59.8,55,60,i*10000L);
            if(r.level!=Quality.TOP)throw new AssertionError("vsync");
            // fresh=1 от лаунчера — заново; auto=0 в файле или -Dhonoka.auto=0 — выключена
            Files.writeString(file,"fresh=1\n");
            var c=new Quality.Auto(opts,file,"1");
            if(c.rule.level!=Quality.TOP || !c.own.isEmpty())throw new AssertionError("fresh");
            Files.writeString(file,"auto=0\n");
            if(new Quality.Auto(opts,file,"1").on || new Quality.Auto(opts,null,"0").on)throw new AssertionError("off");
            var d=new Quality.Auto(opts,null,"45:90");
            if(d.rule.down!=45 || d.rule.up!=90)throw new AssertionError("thresholds");
        }finally{
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
        System.out.println("Quality: 25 fps → «Минимум», 120 → назад к выбору игрока, ручная дальность цела, .cadance-auto, fresh, auto=0 OK");
    }

    /** Туман края: ванильный [r − r/10, r] → [0.5 r, 0.97 r]; чужой (уже изменённый) не трогаем. */
    static void edge(){
        for(int chunks:new int[]{2,8,12,32}){
            float r=chunks*16f,vs=r-Math.clamp(r/10,4,64);
            float[] v=Edge.range(vs,r);
            if(v==null || v[0]!=r*0.5f || v[1]!=r*0.97f)throw new AssertionError("edge "+chunks);
            if(Edge.value(r*0.5f,v[0],v[1])!=0 || Edge.value(r,v[0],v[1])!=1 || Math.abs(Edge.value(r*0.735f,v[0],v[1])-0.5f)>1e-4)
                throw new AssertionError("edge value "+chunks);
        }
        if(Edge.range(10,512)!=null || Edge.range(Float.NaN,128)!=null || Edge.range(128,128)!=null)throw new AssertionError("edge owns");
        if(Edge.fogStart(256,80)!=48)throw new AssertionError("edge start");
        System.out.println("Edge: туман края 0.5–0.97 дальности, чужой туман не трогается OK");
    }
}
