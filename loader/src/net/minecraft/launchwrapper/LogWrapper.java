package net.minecraft.launchwrapper;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public class LogWrapper {
    private static final Logger LOG = LogManager.getLogger("LaunchWrapper");

    public static void retarget(Logger to) {}
    public static void log(String channel, Level level, String format, Object... data) { log(level, format, data); }
    public static void log(Level level, String format, Object... data) { LOG.log(level, safe(format, data)); }
    public static void log(Level level, Throwable ex, String format, Object... data) { LOG.log(level, safe(format, data), ex); }
    public static void severe(String format, Object... data) { log(Level.ERROR, format, data); }
    public static void warning(String format, Object... data) { log(Level.WARN, format, data); }
    public static void info(String format, Object... data) { log(Level.INFO, format, data); }
    public static void fine(String format, Object... data) { log(Level.DEBUG, format, data); }
    public static void finer(String format, Object... data) { log(Level.TRACE, format, data); }
    public static void finest(String format, Object... data) { log(Level.TRACE, format, data); }
    public static void makeLog(String channel) {}

    private static String safe(String format, Object... data) {
        try { return String.format(format, data); } catch (Exception e) { return format; }
    }
}
