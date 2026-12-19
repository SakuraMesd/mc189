package honoka.loader26;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Свой журнал загрузчика: <папка игры>/honoka-loader.log (лаунчер ставит её текущей; -Dhoka26.log — другой путь).
 *  Прошлый запуск — honoka-loader.prev.log. Пишет и в stderr (лаунчер кладёт его в logs/cadance26-game.log). */
final class Log {
    static final DateTimeFormatter TIME=DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    static final int MAX_LINES=50000;
    private static PrintStream out;
    private static boolean broken;
    private static int lines;
    /** сколько раз уже писали про канал — частые пакеты не забивают журнал */
    static final Map<String,AtomicInteger> seen=new ConcurrentHashMap<>();

    static Path file(){
        return Path.of(System.getProperty("hoka26.log","honoka-loader.log")).toAbsolutePath();
    }
    private static PrintStream open() throws IOException {
        Path f=file();
        if(f.getParent()!=null)Files.createDirectories(f.getParent());
        if(Files.isRegularFile(f)){
            String name=f.getFileName().toString().replaceFirst("[.]log$","");
            try{Files.move(f,f.resolveSibling(name+".prev.log"),StandardCopyOption.REPLACE_EXISTING);}
            catch(IOException ignored){/* старый журнал занят — перезапишем */}
        }
        return new PrintStream(new FileOutputStream(f.toFile(),false),true,StandardCharsets.UTF_8);
    }
    static synchronized void line(String s){
        if(broken)return;
        try{
            if(out==null)out=open();
            if(lines++>=MAX_LINES){
                if(lines==MAX_LINES+1)out.println(LocalDateTime.now().format(TIME)+" журнал обрезан: больше "+MAX_LINES+" строк");
                return;
            }
            out.println(LocalDateTime.now().format(TIME)+" ["+Thread.currentThread().getName()+"] "+s);
        }catch(IOException|RuntimeException e){
            broken=true;
            System.err.println("Honoka: журнал загрузчика недоступен: "+e);
        }
    }
    /** Ошибка: в журнал с полным стеком и коротко в stderr. */
    static void error(String where,Throwable t){
        System.err.println("Honoka: "+where+": "+t);
        var w=new StringWriter();
        t.printStackTrace(new PrintWriter(w));
        line("ОШИБКА "+where+": "+w.toString().stripTrailing());
    }
    /** Частое событие (пакет канала): первые 40 по ключу целиком, дальше каждое сотое. */
    static void often(String key,String s){
        int n=seen.computeIfAbsent(key,k->new AtomicInteger()).incrementAndGet();
        if(n<=40 || n%100==0)line(s+(n>40?" (всего "+n+")":""));
    }
}
