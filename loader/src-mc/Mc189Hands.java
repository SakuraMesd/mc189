import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.IdentityHashMap;

/**
 * Положение предметов (mc189.loader.Hands) в самой игре: подменить повороты готовой модели (IBakedModel boq, поле типа
 * ItemCameraTransforms bgr) — сразу, без перезагрузки. Виды по порядку полей bgr: k третье лицо, l первое, m голова,
 * n слот, o земля, p рамка. 9 чисел вида: поворот (градусы), сдвиг (точки: 16 на блок), размер.
 */
public final class Mc189Hands {
    /** модель → её собственные повороты */
    static final IdentityHashMap<boq, bgr> ORIG = new IdentityHashMap<boq, bgr>();
    static Field fMm, fReg;

    /** Реестр моделей игры (null — ещё нет). */
    @SuppressWarnings("unchecked")
    static db<bov, boq> registry() throws Exception {
        if (fMm == null) {
            fMm = ave.class.getDeclaredField("aP");
            fMm.setAccessible(true);
            fReg = bou.class.getDeclaredField("a");
            fReg.setAccessible(true);
        }
        Object mm = ave.A() == null ? null : fMm.get(ave.A());
        return mm == null ? null : (db<bov, boq>) fReg.get(mm);
    }

    /** Модели загружены заново. */
    public static void clear() {
        ORIG.clear();
    }

    static Field field(Object m) {
        for (Class<?> c = m.getClass(); c != null; c = c.getSuperclass())
            for (Field f : c.getDeclaredFields())
                if (f.getType() == bgr.class && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    return f;
                }
        return null;
    }

    static zx stack() {
        return ave.A() == null || ave.A().h == null ? null : ave.A().h.bA();
    }

    /** Имя модели предмета в руке; null — рука пуста или модель не настроить. */
    public static String held() throws Exception {
        zx s = stack();
        db<bov, boq> reg = registry();
        if (s == null || reg == null) return null;
        boq m = ave.A().ag().a().a(s);
        if (m == null || field(m) == null) return null;
        for (Method k : reg.getClass().getMethods())
            if (k.getParameterTypes().length == 0 && java.util.Set.class.isAssignableFrom(k.getReturnType()))
                for (Object key : (java.util.Set<?>) k.invoke(reg)) if (reg.a((bov) key) == m) return key.toString();
        return null;
    }

    public static String title() {
        zx s = stack();
        return s == null ? "" : s.q();
    }

    public static int id() {
        zx s = stack();
        return s == null ? 0 : zw.b(s.b());
    }

    // Vector3f (lwjgl_util) при сборке нет — через отражение
    static Constructor<?> kVec, kTr;
    static final Field[] TR = new Field[3], XYZ = new Field[3];

    static void vectors() throws Exception {
        if (kTr != null) return;
        Class<?> vec = Class.forName("org.lwjgl.util.vector.Vector3f", true, Mc189Hands.class.getClassLoader());
        kVec = vec.getConstructor(float.class, float.class, float.class);
        for (int i = 0; i < 3; i++) {
            TR[i] = bgq.class.getField(new String[] {"b", "c", "d"}[i]); // поворот, сдвиг, размер
            XYZ[i] = vec.getField(new String[] {"x", "y", "z"}[i]);
        }
        kTr = bgq.class.getConstructor(vec, vec, vec);
    }

    static float[] nums(bgq t) throws Exception {
        vectors();
        float[] r = new float[9];
        for (int i = 0; i < 9; i++) r[i] = XYZ[i % 3].getFloat(TR[i / 3].get(t)) * (i / 3 == 1 ? 16 : 1);
        return r;
    }

    static bgq make(float[] v) throws Exception {
        vectors();
        Object[] a = new Object[3];
        for (int i = 0; i < 3; i++) {
            float k = i == 1 ? 1 / 16f : 1;
            a[i] = kVec.newInstance(v[i * 3] * k, v[i * 3 + 1] * k, v[i * 3 + 2] * k);
        }
        return (bgq) kTr.newInstance(a);
    }

    /** Положения модели: сейчас или свои (original); null — нет такой. */
    public static float[][] get(Object registry, String loc, boolean original) throws Exception {
        boq m = model(registry, loc);
        if (m == null) return null;
        bgr t = original && ORIG.containsKey(m) ? ORIG.get(m) : m.f();
        return new float[][] {nums(t.k), nums(t.l), nums(t.m), nums(t.n), nums(t.o), nums(t.p)};
    }

    @SuppressWarnings("unchecked")
    static boq model(Object registry, String loc) throws Exception {
        db<bov, boq> reg = registry != null ? (db<bov, boq>) registry : registry();
        return reg == null ? null : reg.a(new bov(loc));
    }

    /** Поставить положения (v[i] null — своё, v null — все свои). false — модели нет. */
    public static boolean set(Object registry, String loc, float[][] v) throws Exception {
        boq m = model(registry, loc);
        Field f = m == null ? null : field(m);
        if (f == null) return false;
        bgr o = ORIG.get(m);
        if (o == null) {
            if (v == null) return true;
            ORIG.put(m, o = m.f());
        }
        if (v == null) {
            f.set(m, o);
            return true;
        }
        bgq[] p = {o.k, o.l, o.m, o.n, o.o, o.p};
        for (int i = 0; i < 6; i++) if (v[i] != null) p[i] = make(v[i]);
        f.set(m, new bgr(p[0], p[1], p[2], p[3], p[4], p[5]));
        return true;
    }

    /** Вид камеры: 0 — из глаз, 1 — сзади, 2 — спереди. */
    public static int view() {
        return ave.A().t.aB;
    }

    public static void view(int v) {
        ave.A().t.aB = v;
    }
}
