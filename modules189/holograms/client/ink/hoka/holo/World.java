package ink.hoka.holo;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import mc189.loader.Holo;
import mc189.loader.Kit;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Голограммы в мире. Канал MC189|Holo забран у загрузчика: холсты (в стиле есть board) рисуем сами, прежние голограммы отдаём загрузчику,
 * как были. На месте каждого холста у загрузчика лежит пустая панель: он сам убирает её при смене мира и сервера — по ней и мы узнаём,
 * что голограммы больше нет.
 */
final class World {
    static final class Item {
        final int id;
        String tag = "";
        double x, y, z;
        Board board;
        Media media = new Media();
        Render render = new Render(media);
        final long born = System.nanoTime();
        /** пустышка у загрузчика */
        Object stub;
        /** собранный рисунок неподвижной голограммы; 0 — нет */
        int list;
        int errors;

        Item(int id) {
            this.id = id;
        }

        double age() {
            return (System.nanoTime() - born) / 1e9;
        }

        void dropList() {
            if (list != 0) GL11.glDeleteLists(list, 1);
            list = 0;
        }
    }

    private final Kit kit;
    final Map<Integer, Item> items = new HashMap<>();
    /** какую голограмму правит редактор: её рисуем из памяти редактора, присланное сервером — старее */
    String editing;
    /** до этого мига место правимой голограммы — наше: с сервера ещё идут прежние */
    long held;

    World(Kit k) {
        kit = k;
        // модуль мог загрузиться, когда голограммы уже показаны
        for (Holo.Panel p : new ArrayList<>(Holo.panels.values())) if (p.json != null && p.json.contains("\"board\"")) show(p.id, p.x, p.y, p.z, p.json);
    }

    /** Модуль выгружают: отдать голограммы загрузчику (новая версия заберёт их у него). */
    void close() {
        for (Item i : items.values()) {
            i.dropList();
            JsonObject o = new JsonObject();
            o.addProperty("tag", i.tag);
            o.addProperty("opacity", 0);
            o.add("board", i.board.json());
            o.addProperty("online", Text.online);
            JsonObject a = new JsonObject();
            for (Map.Entry<String, String> e : i.media.sha.entrySet()) a.addProperty(e.getKey(), e.getValue());
            o.add("assets", a);
            if (Holo.panels.get(i.id) == i.stub) Holo.onPayload(packet(i.id, i.x, i.y, i.z, o.toString()));
        }
        items.clear();
    }

    private static byte[] packet(int id, double x, double y, double z, String json) {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            DataOutputStream o = new DataOutputStream(b);
            o.writeByte(1);
            o.writeInt(id);
            o.writeDouble(x);
            o.writeDouble(y);
            o.writeDouble(z);
            byte[] s = json.getBytes(StandardCharsets.UTF_8);
            int n = s.length;
            for (; (n & ~0x7F) != 0; n >>>= 7) o.writeByte(n & 0x7F | 0x80);
            o.writeByte(n);
            o.write(s);
            return b.toByteArray();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    void got(byte[] d) throws Exception {
        java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(d));
        int op = in.readByte(), id = in.readInt();
        if (op == 1) {
            double x = in.readDouble(), y = in.readDouble(), z = in.readDouble();
            int n = 0;
            for (int s = 0; ; s += 7) {
                int b = in.readUnsignedByte();
                n |= (b & 0x7F) << s;
                if (b < 128) break;
            }
            byte[] s = new byte[n];
            in.readFully(s);
            String json = new String(s, StandardCharsets.UTF_8);
            if (json.contains("\"board\"")) {
                show(id, x, y, z, json);
                return;
            }
        }
        Item i = items.remove(id);
        if (i != null) i.dropList();
        Holo.onPayload(d);
    }

    private void show(int id, double x, double y, double z, String json) {
        JsonObject o = new JsonParser().parse(json).getAsJsonObject();
        if (!o.has("board") || !o.get("board").isJsonObject()) return;
        // без мигания: правка чужой голограммы меняет прежнюю запись, часы анимаций идут дальше
        Item i = items.get(id);
        if (i == null) items.put(id, i = new Item(id));
        i.tag = o.has("tag") ? o.get("tag").getAsString() : "";
        if (!i.tag.equals(editing) || System.currentTimeMillis() > held) {
            i.x = x;
            i.y = y;
            i.z = z;
        }
        i.errors = 0;
        if (o.has("online") && o.get("online").getAsInt() > 0) Text.online = o.get("online").getAsInt();
        assets(i.media, o);
        if (!i.tag.equals(editing) || i.board == null) {
            i.board = Board.of(o.getAsJsonObject("board"));
            i.dropList();
        }
        Holo.onPayload(packet(id, x, y, z, "{\"opacity\":0}"));
        i.stub = Holo.panels.get(id);
    }

    static void assets(Media m, JsonObject o) {
        if (!o.has("assets") || !o.get("assets").isJsonObject()) return;
        m.sha.clear();
        for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("assets").entrySet()) if (e.getValue().isJsonPrimitive()) m.sha.put(e.getKey(), e.getValue().getAsString());
    }

    Item byTag(String tag) {
        for (Item i : items.values()) if (i.tag.equals(tag)) return i;
        return null;
    }

    // ---------- рисование ----------

    private static Method mView;
    private static Field fWy;

    /** Поворот камеры {yaw, pitch} — как считает загрузчик (вид F5, дробь тика). */
    static float[] view(float pt) throws Exception {
        if (mView == null) {
            mView = Holo.class.getDeclaredMethod("view", float.class);
            mView.setAccessible(true);
        }
        return (float[]) mView.invoke(null, pt);
    }

    /** Низ окна высоты клиента: координаты голограмм — мировые. */
    static int wy() throws Exception {
        if (fWy == null) {
            fWy = Class.forName("mc189.loader.Tall").getDeclaredField("wy");
            fWy.setAccessible(true);
        }
        return fWy.getInt(null);
    }

    void draw(float pt) throws Exception {
        if (items.isEmpty()) return;
        items.values().removeIf(i -> {
            if (Holo.panels.get(i.id) == i.stub) return false;
            i.dropList();
            return true;
        });
        float[] v = view(pt);
        if (v != null) draw(kit.camera(pt), v[0], v[1], wy());
    }

    void draw(double[] cam, float yaw, float pitch, int wy) {
        List<Item> l = new ArrayList<>(items.values());
        l.sort((a, b) -> Double.compare(dist(b, cam, wy), dist(a, cam, wy))); // дальние раньше: прозрачное поверх прозрачного
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glDisable(GL11.GL_TEXTURE_2D); // карта освещения: голограммы светятся сами
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        state();
        for (Item i : l) {
            if (i.errors > 20) continue;
            int depth = GL11.glGetInteger(GL11.GL_MODELVIEW_STACK_DEPTH);
            try {
                one(i, cam, yaw, pitch, wy);
            } catch (RuntimeException e) {
                if (i.errors++ == 0) kit.log("голограмма " + i.tag + ": " + e);
                while (GL11.glGetInteger(GL11.GL_MODELVIEW_STACK_DEPTH) > depth) GL11.glPopMatrix();
                for (int k = 0; k < 6; k++) GL11.glDisable(GL11.GL_CLIP_PLANE0 + k);
                GL11.glColorMask(true, true, true, true);
                state();
            }
        }
    }

    static void state() {
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.004f);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glDepthMask(false);
        GL11.glDepthFunc(GL11.GL_LEQUAL);
    }

    private static double dist(Item i, double[] c, int wy) {
        return Math.sqrt((i.x - c[0]) * (i.x - c[0]) + (i.y - wy - c[1]) * (i.y - wy - c[1]) + (i.z - c[2]) * (i.z - c[2]));
    }

    /** Куда смотрит лицо неподвижной голограммы. */
    static double[] normal(Board b) {
        double y = Math.toRadians(b.yaw), p = Math.toRadians(b.pitch);
        return new double[] {Math.cos(p) * Math.sin(y), Math.sin(p), -Math.cos(p) * Math.cos(y)};
    }

    private void one(Item i, double[] cam, float viewYaw, float viewPitch, int wy) {
        Board b = i.board;
        double d = dist(i, cam, wy), t = i.age(), a = b.alpha;
        if (d > b.range) return;
        a *= Math.min(1, (b.range - d) / (b.range * 0.2));
        if (a <= 0.004) return;
        double dx = i.x - cam[0], dy = i.y - wy - cam[1], dz = i.z - cam[2], spin = 0, k = 1 / b.ppb;
        double q = t * b.moveSpeed;
        switch (b.move) {
            case "bob" -> dy += Math.sin(q * Math.PI) * 0.12 * b.moveAmount;
            case "spin" -> spin = q * 90;
            case "sway" -> spin = Math.sin(q * Math.PI * 0.5) * 20 * b.moveAmount;
            case "pulse" -> k *= 1 + Math.sin(q * Math.PI) * 0.06 * b.moveAmount;
            default -> { }
        }
        GL11.glPushMatrix();
        GL11.glTranslated(dx, dy, dz);
        boolean behind = false;
        if (b.look.equals("fixed")) {
            GL11.glRotated(-b.yaw - spin, 0, 1, 0);
            GL11.glRotated(b.pitch, 1, 0, 0);
            Board s = b;
            double[] n = normal(b);
            if (spin != 0) {
                double y = Math.toRadians(b.yaw + spin), p = Math.toRadians(s.pitch);
                n = new double[] {Math.cos(p) * Math.sin(y), Math.sin(p), -Math.cos(p) * Math.cos(y)};
            }
            behind = -(dx * n[0] + dy * n[1] + dz * n[2]) < 0;
        } else {
            GL11.glRotated(-viewYaw + spin, 0, 1, 0);
            if (b.look.equals("full")) GL11.glRotated(viewPitch, 1, 0, 0);
            behind = Math.cos(Math.toRadians(spin)) < 0;
        }
        if (!behind || !b.back.equals("none")) {
            if (b.roll != 0) GL11.glRotated(-b.roll, 0, 0, 1);
            GL11.glScaled(behind && b.back.equals("read") ? k : -k, -k, k);
            GL11.glTranslated(-b.w / 2, b.anchor.equals("bottom") ? -b.h : -b.h / 2, 0);
            paint(i, t, a);
        }
        GL11.glPopMatrix();
    }

    private void paint(Item i, double t, double a) {
        Board b = i.board;
        boolean edit = i.tag.equals(editing);
        if (b.through) GL11.glDisable(GL11.GL_DEPTH_TEST);
        else GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL); // вплотную к стене — не рябит
        GL11.glPolygonOffset(-1, -2);
        i.render.t = t;
        i.render.alpha = a;
        // ничего не движется: рисунок собран один раз и повторяется
        if (i.list == 0 && !edit && a == 1 && t > 1.5 && b.still(0) && i.media.ready()) {
            i.render.board(b); // всё, что докачалось, — на видеокарту до сборки
            i.list = GL11.glGenLists(1);
            GL11.glNewList(i.list, GL11.GL_COMPILE);
            i.render.board(b);
            GL11.glEndList();
        }
        pass(i, b, a);
        if (!b.through) { // глубину — вторым невидимым проходом: облака и вода игры позже не просвечивают сквозь голограмму
            GL11.glColorMask(false, false, false, false);
            GL11.glDepthMask(true);
            GL11.glAlphaFunc(GL11.GL_GREATER, 0.3f);
            pass(i, b, a);
            GL11.glAlphaFunc(GL11.GL_GREATER, 0.004f);
            GL11.glDepthMask(false);
            GL11.glColorMask(true, true, true, true);
        }
        GL11.glPolygonOffset(0, 0);
        GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glShadeModel(GL11.GL_FLAT);
    }

    private static void pass(Item i, Board b, double a) {
        if (i.list != 0 && a == 1) GL11.glCallList(i.list);
        else i.render.board(b);
    }

    /** Голограмма, на которую смотрит игрок (до 48 блоков); null — нет. */
    Item aim(float pt) {
        try {
            float[] v = view(pt);
            double[] c = kit.camera(pt);
            double y = Math.toRadians(v[0]), p = Math.toRadians(v[1]);
            double[] d = {-Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p)};
            Item best = null;
            double far = 48;
            for (Item i : items.values()) {
                double h = i.board.h / i.board.ppb, x = i.x - c[0], z = i.z - c[2], q = i.y - wy() - c[1] + (i.board.anchor.equals("bottom") ? h / 2 : 0);
                double t = x * d[0] + q * d[1] + z * d[2];
                if (t < 0 || t > far) continue;
                double r = Math.max(0.5, Math.max(h, i.board.w / i.board.ppb) / 2);
                if (Math.pow(x - d[0] * t, 2) + Math.pow(q - d[1] * t, 2) + Math.pow(z - d[2] * t, 2) > r * r) continue;
                far = t;
                best = i;
            }
            return best;
        } catch (Exception e) {
            return null;
        }
    }
}
