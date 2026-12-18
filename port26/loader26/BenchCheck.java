package honoka.loader26;

import java.nio.file.*;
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
    }
}
