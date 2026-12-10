import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Текст табличек 26.3 (server/src/signs.rs). У этих блоков нет сущности-таблички 1.8.9, поэтому текст из пакета 0x33
 * (S33PacketUpdateSign) хранится здесь по позиции и рисуется поверх модели в конце renderEntities — как это делает
 * TileEntitySignRenderer игры (тот же масштаб и смещение строк). Пакет для ванильной таблички (у неё есть сущность)
 * игра обрабатывает как обычно. Редактор (0x36) игра открывает сама: для места без сущности заводит пустую.
 */
public final class Mc189Sign {
    public static final Map<Long, String[]> TEXT = new ConcurrentHashMap<Long, String[]>();
    /** блок → вид: 0 стоячая, 1 висячая, 2 на стене, 3 висячая на стене, −1 не табличка */
    static final Map<afh, Integer> TYPES = new IdentityHashMap<afh, Integer>();

    static {
        mc189.loader.SignHooks.render = new mc189.loader.SignHooks.Render() {
            public void render(float pt, double[] cam) { Mc189Sign.render(cam); }
        };
        mc189.loader.SignHooks.reset = new Runnable() {
            public void run() { TEXT.clear(); }
        };
    }

    /** Вшито в NetHandlerPlayClient.handleUpdateSign после проверки потока: true — текст наш, игре не отдаём. */
    public static boolean update(hw p) {
        ave mc = ave.A();
        bdb w = mc == null ? null : mc.f;
        if (w != null && w.s(p.a()) instanceof aln) return false; // ванильная табличка
        eu[] l = p.b();
        String[] s = new String[4];
        for (int i = 0; i < 4; i++) s[i] = l == null || i >= l.length || l[i] == null ? "" : l[i].c();
        TEXT.put(Long.valueOf(p.a().g()), s);
        return true;
    }

    static int type(afh b) {
        Integer t = TYPES.get(b);
        if (t == null) {
            String n = b.a();
            t = n.endsWith("_wall_hanging_sign") ? 3 : n.endsWith("_wall_sign") ? 2 : n.endsWith("_hanging_sign") ? 1
                    : n.endsWith("_sign") && b instanceof Mc189Rot16 ? 0 : -1;
            TYPES.put(b, t);
        }
        return t.intValue();
    }

    /** Поворот блока blockstate «y» → угол для glRotate (по часовой сверху = минус). */
    static float wallAngle(int facing) {
        switch (facing) {
            case 2: return -180f; // север: y 180
            case 4: return -90f;  // запад: y 90
            case 5: return -270f; // восток: y 270
            default: return 0f;   // юг
        }
    }

    static void render(double[] cam) {
        if (TEXT.isEmpty()) return;
        ave mc = ave.A();
        bdb w = mc == null ? null : mc.f;
        if (w == null) return;
        avn font = mc.k;
        for (Map.Entry<Long, String[]> e : TEXT.entrySet()) {
            cj pos = cj.a(e.getKey().longValue());
            double dx = pos.n() + 0.5 - cam[0], dy = pos.o() - cam[1], dz = pos.p() + 0.5 - cam[2];
            if (dx * dx + dy * dy + dz * dz > 48 * 48) continue;
            alz st = w.p(pos);
            afh b = st.c();
            int t = type(b);
            if (t < 0) continue;
            int meta = b.c(st);
            float ang, y, z, scale = 0.015625f * 0.6666667f;
            if (t == 0) { ang = -meta * 22.5f; y = 13.333f / 16f; z = 8.667f / 16f - 0.5f; }
            else if (t == 1) { ang = -((meta + 2) / 4 % 4) * 90f; y = 4.5f / 16f; z = 9f / 16f - 0.5f; scale *= 0.85f; }
            else if (t == 2) { ang = wallAngle(meta); y = 8.333f / 16f; z = 1.667f / 16f - 0.5f; }
            else { ang = wallAngle(meta); y = 4.5f / 16f; z = 9f / 16f - 0.5f; scale *= 0.85f; }
            String[] lines = e.getValue();
            bfl.E();
            bfl.b((float) dx, (float) dy, (float) dz);
            bfl.b(ang, 0f, 1f, 0f);
            bfl.b(0f, y, z + 0.008f);
            bfl.a(scale, -scale, scale);
            org.lwjgl.opengl.GL11.glNormal3f(0f, 0f, -scale);
            bfl.a(false);
            for (int i = 0; i < 4; i++) {
                String s = lines[i];
                if (s == null || s.isEmpty()) continue;
                font.a(s, -font.a(s) / 2, i * 10 - 20, 0);
            }
            bfl.a(true);
            bfl.c(1f, 1f, 1f, 1f);
            bfl.F();
        }
    }

    private Mc189Sign() {}
}
