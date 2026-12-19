package honoka.loader26;

import com.google.gson.JsonParser;
import java.nio.file.*;
import java.util.*;

public final class PerfFlags {
    static Map<String,Boolean> flags=Map.of();
    static Set<String> disabled=Set.of();
    static Map<String,Boolean> parse(String json){
        var result=new TreeMap<String,Boolean>();
        for(var e:JsonParser.parseString(json).getAsJsonObject().entrySet()){
            if(!e.getValue().isJsonPrimitive() || !e.getValue().getAsJsonPrimitive().isBoolean())
                throw new IllegalArgumentException("Expected a boolean");
            result.put(e.getKey(),e.getValue().getAsBoolean());
        }
        return Collections.unmodifiableMap(result);
    }
    static void load(){
        // Cadance26 starts the VM in gameDir, before Minecraft is loaded.
        Path file=Path.of("honoka-perf.json");
        try{
            if(Files.isRegularFile(file))flags=parse(Files.readString(file));
        }catch(Exception | LinkageError bad){
            System.err.println("[honoka] Ошибка honoka-perf.json, используются значения по умолчанию");
        }
    }
    public static boolean enabled(String id){return !disabled.contains(id) && flags.getOrDefault(id,true);}

    /** Сравнение «с/без» в первую минуту (Speed 1.8.9): -Dhonoka.ab=edgeFog,… — эти правки по 3 с выключаются. */
    static Set<String> ab=parseAb(System.getProperty("honoka.ab",""));
    /** идёт отрезок «без» */
    static volatile boolean abOff;
    static Set<String> parseAb(String s){
        var r=new TreeSet<String>();
        for(var id:s.split(","))if(!id.isBlank())r.add(id.trim());
        return Collections.unmodifiableSet(r);
    }
    /** Правка включена сейчас: настройкой и не в отрезке «без» автосравнения. Для правок этапа 7 — проверять в каждом кадре. */
    public static boolean on(String id){return enabled(id) && !(abOff && ab.contains(id));}
}
