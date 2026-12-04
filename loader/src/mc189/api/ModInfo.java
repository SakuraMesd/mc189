package mc189.api;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Содержимое mod.json. */
public class ModInfo {
    public String id;
    public String name;
    public String version;
    /** Класс, реализующий {@link Mod}. */
    public String entry;
    /** Свои трансформеры классов (net.minecraft.launchwrapper.IClassTransformer). */
    public List<String> transformers = new ArrayList<String>();
    /** Свои твикеры (net.minecraft.launchwrapper.ITweaker). */
    public List<String> tweakers = new ArrayList<String>();
    public transient File file;
}
