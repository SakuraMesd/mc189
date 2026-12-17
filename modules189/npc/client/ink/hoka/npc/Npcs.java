package ink.hoka.npc;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import mc189.loader.ClientModule;
import mc189.loader.Kit;
import mc189.loader.NpcModels;
import mc189.loader.Rig;
import mc189.loader.Window;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Зона нажатия у НПС (docs/NPC-HITBOX.md): сервер присылает настройки всех НПС (MC189|NpcBox), по умолчанию зона — по размеру модели.
 * Редактор НПС остаётся в загрузчике, модуль открывает его вместе с панелью «Зона нажатия» ({@link Panel}).
 */
public final class Npcs implements ClientModule {
    static final String CH = "MC189|NpcBox", ED = "MC189|NpcEd";

    /** НПС в мире: где стоит и какая у него зона. */
    static final class Seen {
        String id = "";
        double x, y, z;
        /** размеры модели {x0, y0, z0, x1, y1, z1} от ног НПС; null — модели нет или ещё едет */
        double[] model;
        /** зона от ног НПС; null — обычная, по телу игрока */
        double[] box;
        long at;
    }

    Kit kit;
    /** номер НПС на сервере → {id, hit} */
    private final Map<Integer, JsonObject> got = new HashMap<>();
    /** модель/анимация → размер (Size) */
    private final Map<String, double[]> sizes = new HashMap<>();
    final Map<Integer, Seen> seen = new HashMap<>();
    private Method tick, clear, edGot;
    private Field edSel, edNpc;
    Window editor;
    Panel panel;

    @Override
    public void enable(Kit k) throws Exception {
        kit = k;
        Class<?> g = k.game("HokaNpc");
        tick = g.getMethod("tick", Function.class, Function.class);
        clear = g.getMethod("clear");
        Class<?> e = Class.forName("mc189.loader.NpcEditor");
        edGot = open(e.getDeclaredMethod("onPayload", byte[].class));
        Field in = e.getDeclaredField("INSTANCE");
        in.setAccessible(true);
        editor = (Window) in.get(null);
        edSel = e.getDeclaredField("sel");
        edSel.setAccessible(true);
        edNpc = e.getDeclaredField("npc");
        edNpc.setAccessible(true);
        panel = new Panel(this);
        k.listen(CH, d -> {
            got.clear();
            for (Map.Entry<String, JsonElement> q : json(d).getAsJsonObject("npcs").entrySet()) got.put(Integer.parseInt(q.getKey()), q.getValue().getAsJsonObject());
        });
        k.take(ED, d -> {
            JsonObject o = json(d);
            edGot.invoke(null, (Object) d);
            if (k.current() == editor) k.open(panel); // загрузчик открыл свой редактор — показать его с нашей панелью
        });
        k.every(this::tick);
        k.world((w, h, pt) -> outline(pt));
        k.send(CH, "?".getBytes(StandardCharsets.UTF_8)); // модуль мог прийти позже, чем сервер разослал настройки
    }

    private static Method open(Method m) {
        m.setAccessible(true);
        return m;
    }

    static JsonObject json(byte[] d) {
        return new JsonParser().parse(new String(d, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    /** Выбранный в редакторе НПС; null — никакой. */
    String selected() {
        try {
            return (String) edSel.get(editor);
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    JsonObject npc() {
        try {
            return (JsonObject) edNpc.get(editor);
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    Seen byId(String id) {
        for (Seen s : seen.values()) if (s.id.equals(id)) return s;
        return null;
    }

    private void tick() {
        long now = System.currentTimeMillis();
        try {
            tick.invoke(null, (Function<Object[], double[]>) this::zone, (Function<Integer, float[]>) this::pose);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e.getCause() == null ? e : e.getCause());
        }
        seen.values().removeIf(s -> now - s.at > 1000);
    }

    /** {поворот, наклон, смотрит ли на игрока}; null — чужой НПС или сервер поворот не прислал. */
    private float[] pose(Integer handle) {
        JsonObject o = got.get(handle);
        if (o == null || !o.has("yaw")) return null;
        return new float[] {o.get("yaw").getAsFloat(), (float) num(o, "pitch", 0), o.has("look") && o.get("look").getAsBoolean() ? 1 : 0};
    }

    private double[] zone(Object[] q) {
        int handle = (Integer) q[0], eid = (Integer) q[1];
        Seen s = seen.computeIfAbsent(handle, k -> new Seen());
        s.at = System.currentTimeMillis();
        s.x = (Double) q[2];
        s.y = (Double) q[3];
        s.z = (Double) q[4];
        JsonObject o = got.get(handle);
        s.id = o == null ? "" : o.get("id").getAsString();
        NpcModels.Bind b = NpcModels.bound(eid);
        Rig r = b == null ? null : NpcModels.rig(b.sha);
        s.model = r == null || r.failed() ? null : model(sizes.computeIfAbsent(b.sha + "/" + b.anim, k -> Size.of(r, b.anim)), b.scale, (Float) q[5]);
        JsonObject hit = o != null && o.has("hit") && o.get("hit").isJsonObject() ? o.getAsJsonObject("hit") : null;
        if (panel.editing(s.id)) hit = panel.hit; // правка видна сразу
        s.box = box(hit, s.model);
        if (s.box == null) return null;
        double[] a = s.box;
        return new double[] {s.x + a[0], s.y + a[1], s.z + a[2], s.x + a[3], s.y + a[4], s.z + a[5]};
    }

    /** Настройка → зона от ног: {mode: auto | own | off, w, h, d, x, y, z}; нет настройки — auto. */
    static double[] box(JsonObject hit, double[] model) {
        String mode = hit == null || !hit.has("mode") ? "auto" : hit.get("mode").getAsString();
        if (mode.equals("off")) return null;
        if (!mode.equals("own")) return model;
        double w = num(hit, "w", 1), h = num(hit, "h", 2), d = num(hit, "d", 1), x = num(hit, "x", 0), y = num(hit, "y", 0), z = num(hit, "z", 0);
        return new double[] {x - w / 2, y, z - d / 2, x + w / 2, y + h, z + d / 2};
    }

    static double num(JsonObject o, String k, double d) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsDouble() : d;
    }

    /** Рамка модели, повёрнутой вместе с НПС: так же её рисует загрузчик (поворот 180° − тело, 16 точек в блоке). */
    static double[] model(double[] size, double scale, double yaw) {
        double a = Math.toRadians(180 - yaw), c = Math.cos(a), s = Math.sin(a), k = scale / 16;
        double[] r = {1e9, size[1] * k, 1e9, -1e9, size[4] * k, -1e9};
        for (int i = 0; i < 4; i++) {
            double x = size[(i & 1) == 0 ? 0 : 3] * k, z = size[(i & 2) == 0 ? 2 : 5] * k, qx = x * c + z * s, qz = z * c - x * s;
            r[0] = Math.min(r[0], qx);
            r[2] = Math.min(r[2], qz);
            r[3] = Math.max(r[3], qx);
            r[5] = Math.max(r[5], qz);
        }
        for (int i = 0; i < 3; i++) {
            double m = 0.3 - (r[i + 3] - r[i]) / 2; // тонкую модель всё равно должно быть легко нажать
            if (m > 0) {
                r[i] -= m;
                r[i + 3] += m;
            }
            r[i] = Math.max(-24, Math.min(24, r[i]));
            r[i + 3] = Math.max(-24, Math.min(24, r[i + 3]));
        }
        return r;
    }

    // ---------- рамки в мире, пока открыт редактор ----------

    private void outline(float pt) throws Exception {
        if (kit.current() != panel) return;
        double[] cam = kit.camera(pt);
        String sel = selected();
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDepthMask(false);
        for (Seen s : seen.values()) {
            boolean on = s.id.equals(sel);
            double[] b = s.box == null ? new double[] {-0.3, 0, -0.3, 0.3, 1.8, 0.3} : s.box;
            GL11.glPushMatrix();
            GL11.glTranslated(s.x - cam[0], s.y - cam[1], s.z - cam[2]);
            if (on) {
                GL11.glColor4f(0.18f, 0.9f, 1, 0.16f);
                cube(b);
            }
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glLineWidth(on ? 3 : 1.5f);
            GL11.glColor4f(0.18f, 0.9f, 1, on ? 1 : 0.35f);
            edges(b);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glPopMatrix();
        }
        GL11.glLineWidth(1);
    }

    private static void p(double[] b, int i) {
        GL11.glVertex3d(b[(i & 1) == 0 ? 0 : 3], b[(i & 2) == 0 ? 1 : 4], b[(i & 4) == 0 ? 2 : 5]);
    }

    private static void cube(double[] b) {
        int[] q = {0, 1, 3, 2, 4, 5, 7, 6, 0, 2, 6, 4, 1, 3, 7, 5, 0, 1, 5, 4, 2, 3, 7, 6};
        GL11.glBegin(GL11.GL_QUADS);
        for (int i : q) p(b, i);
        GL11.glEnd();
    }

    private static void edges(double[] b) {
        GL11.glBegin(GL11.GL_LINES);
        for (int i = 0; i < 8; i++) for (int a = 1; a < 8; a <<= 1) if ((i & a) == 0) {
            p(b, i);
            p(b, i | a);
        }
        GL11.glEnd();
    }

    // ---------- жизнь модуля ----------

    @Override
    public String save() {
        if (kit.current() != panel) return "";
        panel.flush();
        return "open";
    }

    @Override
    public void restore(String state) {
        if (state.equals("open")) kit.open(panel);
    }

    @Override
    public void disable() {
        try {
            clear.invoke(null);
        } catch (ReflectiveOperationException e) {
            kit.log("зоны не убрались: " + e);
        }
    }
}
