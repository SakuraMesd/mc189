package ink.hoka.edit;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import mc189.loader.Kit;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;

/** Состояние редактора и связь с сервером (канал MC189|Ed, server/src/editor.rs). Окно и стройка в мире — поверх него. */
final class Editor implements Tool.Ctx {
    static final String CH = "MC189|Ed";
    static final int PART = 30_000;
    /** столько блоков рисуем у себя сразу; больше — предпросмотром, пока сервер не пришлёт */
    static final int NOW = 400;

    final Kit kit;
    final Game game;
    final List<Tool> tools = new ArrayList<>();
    Tool tool, last;
    Palette palette = Palette.of(1 << 4);
    Mask mask = new Mask();
    Sel sel = new Sel();
    String mode = "replace";
    Clip clip;
    Place place;
    final Sym sym = new Sym();

    /** ответ сервера */
    boolean can, schem, known;
    List<Object[]> undo = new ArrayList<>(), redo = new ArrayList<>();
    List<Object[]> files = new ArrayList<>();
    /** строка внизу окна и до какого мига её показывать */
    String said = "";
    boolean saidBad;
    long saidTill;
    private long seeds = System.nanoTime();
    private int ids, group;
    /** постройка с сервера, которую ждём: что с ней сделать */
    private ByteArrayOutputStream part = new ByteArrayOutputStream();

    /** Правка ушла, а мира ещё нет. */
    static final class Sent {
        final int id;
        final Cells cells;
        long till = System.currentTimeMillis() + 15_000;

        Sent(int id, Cells c) {
            this.id = id;
            cells = c;
        }
    }

    final Map<Integer, Sent> sent = new LinkedHashMap<>();
    private final World view = (x, y, z) -> {
        int r = -1;
        for (Sent s : this.sent.values()) {
            int v = s.cells.get(x, y, z);
            if (v >= 0) r = v;
        }
        return r >= 0 ? r : this.game().world().get(x, y, z);
    };

    Editor(Kit k, Game g) {
        kit = k;
        game = g;
        tools.addAll(Selects.all());
        tools.addAll(Brush.all());
        tools.addAll(Points.draw());
        tools.addAll(Makers.all());
        tools.addAll(Points.other());
        for (Tool t : tools) t.ctx = this;
        tool = last = tools.get(0);
    }

    private Game game() {
        return game;
    }

    // ---------- Ctx ----------

    @Override
    public World world() {
        return view;
    }

    @Override
    public Palette palette() {
        return palette;
    }

    @Override
    public Mask mask() {
        return mask;
    }

    @Override
    public Sel sel() {
        return sel;
    }

    @Override
    public void sel(Sel s, String m) {
        if (m == null) m = kit.shift() ? "add" : kit.ctrl() ? "subtract" : mode;
        sel = sel.with(m, s);
        say(sel.isEmpty() ? "Выделение пустое" : "Выделено блоков: " + num(sel.count), false);
    }

    @Override
    public void commit(Cells c, String name) {
        commit(c, name, 0);
    }

    /** Отправить правку. group ≠ 0 — часть одного движения: отменяется вместе. */
    boolean commit(Cells c, String name, int group) {
        try {
            c = Ops.clean(sym.apply(c), view);
            if (c.isEmpty()) {
                if (group == 0) say("Менять нечего", false);
                return false;
            }
            if (!can) {
                say("Нет прав строить (нужно право edit)", true);
                return false;
            }
            int id = ++ids;
            byte[] d = encode(c, name, group);
            int n = (d.length + PART - 1) / PART;
            for (int i = 0; i < n; i++) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                DataOutputStream o = new DataOutputStream(b);
                o.writeByte(1);
                o.writeInt(id);
                o.writeShort(i);
                o.writeShort(n);
                o.write(d, i * PART, Math.min(PART, d.length - i * PART));
                kit.send(CH, b.toByteArray());
            }
            sent.put(id, new Sent(id, c));
            if (c.size() <= NOW) {
                long[] l = new long[c.size() * 2];
                int[] k = {0};
                c.each((x, y, z, s) -> {
                    l[k[0]++] = Game.pack(x, y, z);
                    l[k[0]++] = s;
                });
                game.call("put", (Object) l);
            }
            return true;
        } catch (Ops.TooBig e) {
            say(e.getMessage(), true);
        } catch (IOException e) {
            say("Не отправилось: " + e.getMessage(), true);
        }
        return false;
    }

    int group() {
        return ++group;
    }

    /** Правка → байты (server/src/editor.rs parse). */
    static byte[] encode(Cells c, String name, int group) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(new DeflaterOutputStream(b));
        if (name.length() > 60) name = name.substring(0, 60);
        str(o, name);
        o.writeInt(group);
        List<Map.Entry<Long, char[]>> l = new ArrayList<>();
        for (Map.Entry<Long, char[]> e : c.cubes.entrySet()) if (full(e.getValue()) > 0) l.add(e);
        o.writeInt(l.size());
        for (Map.Entry<Long, char[]> e : l) {
            long k = e.getKey();
            char[] d = e.getValue();
            o.writeInt(Cells.kx(k));
            o.writeInt(Cells.ky(k));
            o.writeInt(Cells.kz(k));
            int n = full(d);
            if (n > 1800) {
                o.writeShort(0xFFFF);
                for (char q : d) o.writeShort(q);
            } else {
                o.writeShort(n);
                for (int i = 0; i < 4096; i++) if (d[i] != Cells.NONE) {
                    o.writeShort(i);
                    o.writeShort(d[i]);
                }
            }
        }
        o.close();
        return b.toByteArray();
    }

    private static int full(char[] d) {
        int n = 0;
        for (char q : d) if (q != Cells.NONE) n++;
        return n;
    }

    static void str(DataOutputStream o, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        int n = b.length;
        while (n > 127) {
            o.writeByte(n & 127 | 128);
            n >>>= 7;
        }
        o.writeByte(n);
        o.write(b);
    }

    @Override
    public void place(Place p) {
        place = p;
        said = ""; // дальше говорит подсказка окна или стройки
    }

    @Override
    public Clip clip() {
        return clip;
    }

    @Override
    public long seed() {
        return seeds += 7919;
    }

    /** глаз и куда показывает мышь; look — куда смотрит камера */
    double[] eye = {0, 0, 0, 0, 0, 1}, look = eye.clone();

    @Override
    public double[] eye() {
        return eye;
    }

    @Override
    public void say(String t, boolean bad) {
        said = t;
        saidBad = bad;
        saidTill = System.currentTimeMillis() + (bad ? 6000 : 4000);
        if (bad && kit.current() == null) kit.toast("no", "Редактор", t);
    }

    static String num(long n) {
        return String.format(java.util.Locale.ROOT, "%,d", n).replace(',', ' ');
    }

    // ---------- сервер ----------

    void send(int op, byte... more) {
        byte[] d = new byte[more.length + 1];
        d[0] = (byte) op;
        System.arraycopy(more, 0, d, 1, more.length);
        kit.send(CH, d);
    }

    void named(int op, String name) {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            DataOutputStream o = new DataOutputStream(b);
            o.writeByte(op);
            str(o, name);
            kit.send(CH, b.toByteArray());
        } catch (IOException e) { /* в память */ }
    }

    void teleport(double[] v) {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(33).put((byte) 8).putDouble(v[0]).putDouble(v[1]).putDouble(v[2]).putFloat((float) v[3]).putFloat((float) v[4]);
        kit.send(CH, b.array());
    }

    private static List<Object[]> pairs(JsonElement e) {
        List<Object[]> r = new ArrayList<>();
        for (JsonElement q : e.getAsJsonArray()) r.add(new Object[] {q.getAsJsonArray().get(0).getAsString(), q.getAsJsonArray().get(1).getAsLong()});
        return r;
    }

    void got(byte[] d) throws Exception {
        if (d.length == 0) return;
        String s = d[0] == 3 || d[0] == 5 ? "" : new String(d, 1, d.length - 1, StandardCharsets.UTF_8);
        switch (d[0]) {
            case 0 -> {
                JsonObject o = new JsonParser().parse(s).getAsJsonObject();
                known = true;
                can = o.get("can").getAsBoolean();
                schem = o.get("schem").getAsBoolean();
            }
            case 1 -> {
                java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(d, 1, d.length - 1);
                int id = b.getInt(), n = b.getInt();
                String why = new String(d, 9, d.length - 9, StandardCharsets.UTF_8);
                Sent q = sent.get(id);
                if (q != null) {
                    // блоки идут следом за ответом: подождать их, чтобы постройка не мигнула
                    if (!why.isEmpty() || q.cells.size() <= NOW) sent.remove(id);
                    else q.till = System.currentTimeMillis() + 2500;
                }
                if (!why.isEmpty()) say("Не получилось: " + why, true);
                else if (n > 1) say("Изменено блоков: " + num(n), false);
            }
            case 2 -> {
                JsonObject o = new JsonParser().parse(s).getAsJsonObject();
                undo = pairs(o.get("undo"));
                redo = pairs(o.get("redo"));
            }
            case 3 -> Info.turns(d, 1);
            case 4 -> files = pairs(new JsonParser().parse(s));
            case 5 -> {
                java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(d);
                b.get();
                int i = b.getShort() & 0xFFFF, n = b.getShort() & 0xFFFF, len = 0, sh = 0, q;
                do {
                    q = b.get();
                    len |= (q & 127) << sh;
                    sh += 7;
                } while (q < 0);
                String name = new String(d, b.position(), len, StandardCharsets.UTF_8);
                int at = b.position() + len;
                if (i == 0) part = new ByteArrayOutputStream();
                part.write(d, at, d.length - at);
                if (i + 1 == n) take(Clip.load(part.toByteArray(), name), name);
            }
            case 6 -> say(s.isEmpty() ? "" : s.substring(1), s.isEmpty() || s.charAt(0) == 0);
            default -> { }
        }
    }

    /** Каждый тик: забыть дошедшие и пропавшие правки. */
    void tick() {
        long now = System.currentTimeMillis();
        for (Iterator<Sent> i = sent.values().iterator(); i.hasNext(); ) {
            Sent s = i.next();
            if (now > s.till) {
                i.remove();
                continue;
            }
            if (s.cells.size() <= NOW) continue;
            // дошло до мира — проверить по нескольким блокам
            boolean all = true;
            int k = 0;
            for (Map.Entry<Long, char[]> e : s.cells.cubes.entrySet()) {
                char[] c = e.getValue();
                int j = 0;
                while (j < 4096 && c[j] == Cells.NONE) j++;
                if (j == 4096) continue;
                if (game.world().get((Cells.kx(e.getKey()) << 4) + (j & 15), (Cells.ky(e.getKey()) << 4) + (j >> 8), (Cells.kz(e.getKey()) << 4) + (j >> 4 & 15)) != c[j]) {
                    all = false;
                    break;
                }
                if (++k > 600) break;
            }
            if (all) i.remove();
        }
    }

    /** Что ещё не дошло — показать предпросмотром. */
    Cells waiting() {
        Sent s = null;
        for (Sent q : sent.values()) if (q.cells.size() > NOW) s = q;
        return s == null ? null : s.cells;
    }

    // ---------- буфер ----------

    void take(Clip c, String name) {
        clip = c;
        c.name = name;
        say("В буфере: " + (name.isEmpty() ? "" : "«" + name + "», ") + c.w + " × " + c.h + " × " + c.l + ". Ctrl+V — вставить", false);
    }

    boolean none() {
        if (!sel.isEmpty()) return false;
        say("Сначала выдели что-нибудь", true);
        return true;
    }

    void copy(boolean air) {
        if (none()) return;
        try {
            take(Clip.of(view, sel, air), "");
        } catch (IllegalArgumentException e) {
            say("Слишком большой кусок", true);
        }
    }

    void cut() {
        if (none()) return;
        copy(false);
        commit(Ops.erase(view, sel), "Вырезать");
    }

    void erase() {
        if (!none()) commit(Ops.erase(view, sel), "Удалить");
    }

    void paste(int[] at) {
        if (clip == null) say("Буфер пуст: выдели и нажми Ctrl+C", true);
        else place(new Place(clip, at[0], at[1], at[2], clip.name.isEmpty() ? "Вставить" : clip.name));
    }

    /** Взять выделенное и двигать: move — с места, иначе копия. */
    void lift(boolean move) {
        if (none()) return;
        int[] b = sel.box();
        Clip c;
        try {
            c = Clip.of(view, sel, false);
        } catch (IllegalArgumentException e) {
            say("Слишком большой кусок", true);
            return;
        }
        Place p = new Place(c, b[0] - c.ox, b[1], b[2] - c.oz, move ? "Перенести" : "Копия");
        if (move) p.from = sel;
        place(p);
    }

    /** Правка из рук: прошла ли. */
    boolean put(Cells c, String name) {
        return commit(c, name, 0);
    }

    /** Поставить кусок; keep — оставить его на весу. Ответ — поставлен ли. */
    boolean confirm(boolean keep) {
        Place p = place;
        if (p == null) return false;
        try {
            if (!commit(p.cells(view, mask, sel, seed()).copy(), p.name, 0)) return false;
        } catch (Ops.TooBig e) {
            say(e.getMessage(), true);
            return false;
        }
        if (p.from != null) {
            // выделение едет вместе с перенесённым
            Sel s = new Sel();
            p.posed().each(p.x, p.y, p.z, (x, y, z, b) -> s.add(x, y, z));
            sel = s;
        }
        if (keep && p.from == null) p.moved();
        else place = null;
        return true;
    }

    // ---------- свои файлы ----------

    File folder(String n) {
        File f = new File(kit.dir(), n);
        f.mkdirs();
        return f;
    }

    static String clean(String n) {
        return n.replaceAll("[^\\p{L}\\p{N} _-]", "").trim();
    }

    void saveLocal(String name, boolean schematic) {
        if (clip == null) {
            say("Буфер пуст: сначала скопируй", true);
            return;
        }
        name = clean(name);
        if (name.isEmpty()) name = "постройка";
        File f = new File(folder("buildings"), name + (schematic ? ".schematic" : ".mcs"));
        try {
            Files.write(f.toPath(), schematic ? clip.schematic() : clip.save());
            say("Сохранено: " + f.getName(), false);
        } catch (IOException e) {
            say("Не сохранилось: " + e.getMessage(), true);
        }
    }

    private Modern modern;
    /** последний открытый чужой файл — чтобы перечитать его с другими заменами */
    private File opened;

    private Modern modern() {
        if (modern == null) {
            modern = new Modern(game.call("states"));
            if (extra.has("swap")) for (java.util.Map.Entry<String, JsonElement> e : extra.getAsJsonObject("swap").entrySet()) modern.own.put(e.getKey(), e.getValue().getAsInt());
        }
        return modern;
    }

    File downloads() {
        return new File(System.getProperty("user.home"), "Downloads");
    }

    void loadLocal(File f) {
        try {
            if (f.length() > 64 << 20) throw new IOException("файл больше 64 МБ");
            Modern.Notes n = new Modern.Notes(modern());
            take(Clip.load(Files.readAllBytes(f.toPath()), f.getName(), n), f.getName().replaceAll("\\.\\w+$", ""));
            opened = clip.notes == null ? null : f;
            if (opened == null) return;
            int k = 0;
            for (Modern.Notes.One o : n.all.values()) k += o.n;
            say(num(n.blocks) + " блоков" + (k == 0 ? ", все нашлись" : ", заменено " + num(k)) + ". Ctrl+V — вставить", false);
        } catch (IOException | RuntimeException e) {
            say("Не открылась: " + e.getMessage(), true);
        } catch (OutOfMemoryError e) {
            say("Не открылась: слишком большая", true);
        }
    }

    /** Вместо блока name ставить b: −1 — ничего, null — как решила программа. Запоминается и для следующих построек. */
    void swap(String name, Integer b) {
        Modern m = modern();
        if (b == null) m.own.remove(name);
        else m.own.put(name, b);
        JsonObject o = new JsonObject();
        m.own.forEach(o::addProperty);
        extra.add("swap", o);
        save();
        if (opened != null && opened.isFile()) loadLocal(opened);
    }

    void saveServer(String name) {
        name = clean(name);
        if (clip == null || name.isEmpty()) {
            say(clip == null ? "Буфер пуст: сначала скопируй" : "Напиши имя постройки", true);
            return;
        }
        try {
            byte[] d = clip.save();
            int id = ++ids, n = (d.length + PART - 1) / PART;
            for (int i = 0; i < n; i++) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                DataOutputStream o = new DataOutputStream(b);
                o.writeByte(6);
                o.writeInt(id);
                o.writeShort(i);
                o.writeShort(n);
                str(o, name);
                o.write(d, i * PART, Math.min(PART, d.length - i * PART));
                kit.send(CH, b.toByteArray());
            }
        } catch (IOException e) {
            say("Не отправилось: " + e.getMessage(), true);
        }
    }

    // ---------- настройки ----------

    /** Всё, что помнить между запусками: настройки инструментов, палитры, маски, виды, стройка. */
    JsonObject extra = new JsonObject();

    void save() {
        JsonObject o = new JsonObject();
        JsonObject t = new JsonObject();
        for (Tool q : tools) {
            JsonObject v = new JsonObject();
            for (Opt p : q.opts) p.save(v);
            t.add(q.id, v);
        }
        o.add("tools", t);
        o.addProperty("tool", tool.id);
        o.add("palette", palette.save());
        o.add("mask", mask.save());
        o.addProperty("maskOn", mask.on);
        o.addProperty("mode", mode);
        o.add("extra", extra);
        try {
            Files.write(new File(kit.dir(), "settings.json").toPath(), o.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            kit.log("настройки не сохранились: " + e);
        }
    }

    void load() {
        File f = new File(kit.dir(), "settings.json");
        if (!f.isFile()) return;
        try {
            JsonObject o = new JsonParser().parse(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject t = o.getAsJsonObject("tools");
            for (Tool q : tools) {
                if (t.has(q.id)) for (Opt p : q.opts) p.load(t.getAsJsonObject(q.id));
                if (q.id.equals(o.get("tool").getAsString())) tool = q;
            }
            palette = Palette.load(o.get("palette"));
            mask = Mask.load(o.get("mask"));
            mask.on = o.get("maskOn").getAsBoolean();
            mode = o.get("mode").getAsString();
            extra = o.getAsJsonObject("extra");
        } catch (IOException | RuntimeException e) {
            kit.log("настройки не прочитались: " + e);
        }
    }

    JsonArray list(String key) {
        if (!extra.has(key)) extra.add(key, new JsonArray());
        return extra.getAsJsonArray(key);
    }

    /** gson 2.2.4 не умеет убирать по номеру. */
    static void cut(JsonArray l, int n) {
        Iterator<JsonElement> i = l.iterator();
        for (int k = 0; i.hasNext(); k++) {
            i.next();
            if (k == n) i.remove();
        }
    }

    double get(String key, double def) {
        return extra.has(key) ? extra.get(key).getAsDouble() : def;
    }

    boolean is(String key, boolean def) {
        return extra.has(key) ? extra.get(key).getAsBoolean() : def;
    }

    void set(String key, Object v) {
        if (v instanceof Boolean) extra.addProperty(key, (Boolean) v);
        else if (v instanceof Number) extra.addProperty(key, (Number) v);
        else extra.addProperty(key, (String) v);
    }

    /** Сменить инструмент; начатое прежним — бросить. */
    void use(Tool t) {
        if (t == tool) return;
        tool.up();
        tool.cancel();
        last = tool;
        tool = t;
    }

    Tool find(String id) {
        for (Tool t : tools) if (t.id.equals(id)) return t;
        return null;
    }

    // ---------- луч ----------

    /** Первый блок на луче не дальше far: свой шаг по клеткам. Начало внутри блока — пройти его насквозь. */
    static Tool.Hit ray(World w, double[] o, double[] d, double far, boolean liquid) {
        double l = Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]);
        double[] v = {d[0] / l, d[1] / l, d[2] / l}, t = new double[3], dt = new double[3];
        int[] c = new int[3], s = new int[3];
        for (int i = 0; i < 3; i++) {
            c[i] = (int) Math.floor(o[i]);
            s[i] = v[i] > 0 ? 1 : -1;
            dt[i] = v[i] == 0 ? 1e30 : Math.abs(1 / v[i]);
            t[i] = v[i] == 0 ? 1e30 : (v[i] > 0 ? c[i] + 1 - o[i] : o[i] - c[i]) * dt[i];
        }
        boolean in = stop(w.get(c[0], c[1], c[2]), liquid);
        double at = 0;
        while (at <= far) {
            int a = t[0] < t[1] ? t[0] < t[2] ? 0 : 2 : t[1] < t[2] ? 1 : 2;
            at = t[a];
            if (at > far) break;
            c[a] += s[a];
            t[a] += dt[a];
            boolean b = stop(w.get(c[0], c[1], c[2]), liquid);
            if (!b) in = false;
            else if (!in) {
                int side = a == 0 ? s[0] > 0 ? 4 : 5 : a == 1 ? s[1] > 0 ? 0 : 1 : s[2] > 0 ? 2 : 3;
                return new Tool.Hit(c[0], c[1], c[2], side, new double[] {o[0] + v[0] * at, o[1] + v[1] * at, o[2] + v[2] * at});
            }
        }
        return null;
    }

    private static boolean stop(int b, boolean liquid) {
        return !Info.air(b) && (liquid || !Info.liquid(b));
    }
}
