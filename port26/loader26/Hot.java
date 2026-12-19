package honoka.loader26;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * Правки методов на ходу (Hot 1.8.9, docs/MODULES26.md «Правки методов»): модуль с сервера вставляет свой код в начало или конец
 * любого метода загрузчика или игры 26.4.1, пока игра идёт. Снялся модуль — метод прежний. Java разрешает менять только тела
 * методов — этого хватает: вставка лишь зовёт обработчик. Право на retransform даёт агент (PatchesMods.install, манифест
 * Can-Retransform-Classes); прочие правки загрузчика (Agent, Patches*) остаются — их преобразователи без retransform, Java
 * отдаёт сюда класс уже с ними.
 *
 * Вставленный код ходит через таблицу свойств Java «honoka.hot» — Function<Object[], Object> (как в 1.8.9: класс игры не обязан
 * видеть загрузчик). «honoka.hot.api» — то же для кода вне загрузчика.
 */
public final class Hot {
    private static final String GATE = "honoka.hot", API = "honoka.hot.api";

    private static final class Hook {
        int id;
        ClassLoader near;
        /** имена как в классе: mc189/loader/Ui */
        String cls, method, desc;
        boolean after;
        /** до: {self, args} → null — дальше сам метод, {x} — вернуть x; после: {self, результат} → результат */
        Function<Object[], Object> to;
        /** вставка сделана */
        boolean in;
    }

    private static final Map<Integer, Hook> hooks = new ConcurrentHashMap<Integer, Hook>();
    private static final List<Hook> order = new CopyOnWriteArrayList<Hook>();
    private static int next = 1;
    private static boolean registered;
    private static volatile String error;
    /** Instrumentation агента (PatchesMods.install); null — запуск без -javaagent. */
    static volatile Instrumentation inst;

    /** Лаунчер дал право (выпуск 42 и новее). */
    static boolean can() {
        return inst != null && inst.isRetransformClassesSupported();
    }

    /** При запуске агента (PatchesMods.install): с этого мига правками можно пользоваться. */
    static void publish() {
        System.getProperties().put(GATE, (Function<Object[], Object>) Hot::gate);
        System.getProperties().put(API, (Function<Object[], Object>) Hot::api);
    }

    /** Из вставленного кода: {номер, self, args} или {−номер, self, результат}. Правку сняли, а вставка ещё стоит — как без неё. */
    private static Object gate(Object[] a) {
        int id = (Integer) a[0];
        Hook h = hooks.get(Math.abs(id));
        return h == null ? id < 0 ? a[2] : null : h.to.apply(new Object[] {a[1], a[2]});
    }

    /** Для кода вне загрузчика: {"add", загрузчик, класс, метод, описание, после?, обработчик} → номер; {"off", номер…}; {"can"}. */
    @SuppressWarnings("unchecked")
    private static Object api(Object[] a) {
        if (a[0].equals("can")) return can();
        if (a[0].equals("add")) return add((ClassLoader) a[1], (String) a[2], (String) a[3], (String) a[4], (Boolean) a[5], (Function<Object[], Object>) a[6]);
        List<Integer> l = new ArrayList<Integer>();
        for (int i = 1; i < a.length; i++) l.add((Integer) a[i]);
        remove(l);
        return null;
    }

    /** near — загрузчик классов игры (или свой): одно имя бывает в обеих играх. Метода нет или Java отказала — исключение, всё как было. */
    static synchronized int add(ClassLoader near, String cls, String method, String desc, boolean after, Function<Object[], Object> to) {
        if (!can()) throw new IllegalStateException("правки на ходу недоступны: нужен свежий лаунчер");
        if (method.startsWith("<")) throw new IllegalArgumentException("конструкторы не правятся: " + cls + "." + method);
        Hook h = new Hook();
        h.id = next++;
        h.near = near;
        h.cls = cls.replace('.', '/');
        h.method = method;
        h.desc = desc;
        h.after = after;
        h.to = to;
        weaver();
        hooks.put(h.id, h);
        order.add(h);
        try {
            redo(h);
            Log.line("[правки] +" + h.id + (after ? " после " : " до ") + h.cls + "." + method + desc);
        } catch (RuntimeException e) {
            Log.line("[правки] " + h.cls + "." + method + desc + " — отказ: " + e.getMessage());
            hooks.remove(h.id);
            order.remove(h);
            try {
                redo(h);
            } catch (RuntimeException ignored) { // прежние правки этого класса уже стояли — вернулись они же
            }
            throw e;
        }
        return h.id;
    }

    /** Свой преобразователь — один раз (до первой правки; проверка ставит своего наблюдателя после него). */
    static synchronized void weaver() {
        if (registered || inst == null) return;
        inst.addTransformer(new Weaver(), true);
        registered = true;
    }

    /** Сколько правок стоит (проверка). */
    static int count() {
        return hooks.size();
    }

    static synchronized void remove(List<Integer> ids) {
        List<Hook> gone = new ArrayList<Hook>();
        for (Integer i : ids) {
            Hook h = hooks.remove(i);
            if (h == null) continue;
            order.remove(h);
            gone.add(h);
        }
        for (Hook h : gone) {
            try {
                redo(h);
                Log.line("[правки] −" + h.id + " " + h.cls + "." + h.method + " вернулся прежним");
            } catch (RuntimeException e) { // обработчик уже снят: вставка ничего не делает
                Log.line("[правки] " + h.cls + "." + h.method + " не вернулся: " + e);
            }
        }
    }

    private static boolean fits(Hook h, ClassLoader l) {
        for (ClassLoader x = h.near; x != null; x = x.getParent()) if (x == l) return true;
        return l == Hot.class.getClassLoader() || l == null;
    }

    /** Пересобрать класс правки, если он загружен (нет — вставка сделается при загрузке). */
    private static void redo(Hook h) {
        String name = h.cls.replace('/', '.');
        for (Class<?> c : inst.getAllLoadedClasses()) {
            if (!c.getName().equals(name) || !fits(h, c.getClassLoader())) continue;
            if (!inst.isModifiableClass(c)) throw new IllegalArgumentException(name + ": класс не правится");
            error = null;
            try {
                inst.retransformClasses(c);
            } catch (Throwable t) {
                throw new IllegalStateException(name + ": Java не приняла правку: " + t, t);
            }
            if (error != null) throw new IllegalArgumentException(error);
            if (hooks.containsKey(h.id) && !h.in) throw new IllegalArgumentException(name + ": нет метода " + h.method + h.desc);
        }
    }

    private static final class Weaver implements ClassFileTransformer {
        @Override
        public byte[] transform(ClassLoader l, String name, Class<?> was, ProtectionDomain d, byte[] b) {
            if (name == null || order.isEmpty()) return null;
            List<Hook> mine = null;
            for (Hook h : order) {
                if (!h.cls.equals(name) || !fits(h, l)) continue;
                if (mine == null) mine = new ArrayList<Hook>();
                mine.add(h);
            }
            if (mine == null) return null;
            try {
                return weave(b, mine);
            } catch (Throwable t) {
                error = name + ": " + t;
                Log.line("[правки] сломанная вставка снята: " + error);
                return null;
            }
        }
    }

    static byte[] weave(byte[] b, List<Hook> mine) {
        ClassNode c = new ClassNode();
        new ClassReader(b).accept(c, 0);
        for (Hook h : mine) {
            h.in = false;
            for (MethodNode m : c.methods) {
                if (!m.name.equals(h.method) || !m.desc.equals(h.desc)) continue;
                if ((m.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) throw new IllegalArgumentException(h.method + ": у метода нет тела");
                if (h.after) after(m, -h.id);
                else before(m, h.id, (c.version & 0xFFFF) >= Opcodes.V1_6);
                h.in = true;
            }
        }
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        c.accept(w);
        return w.toByteArray();
    }

    private static InsnList gateOf() {
        InsnList l = new InsnList();
        l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/System", "getProperties", "()Ljava/util/Properties;", false));
        l.add(new LdcInsnNode(GATE));
        l.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/Hashtable", "get", "(Ljava/lang/Object;)Ljava/lang/Object;", false));
        l.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/util/function/Function"));
        return l;
    }

    private static void num(InsnList l, int v) {
        l.add(v >= -128 && v <= 127 ? new IntInsnNode(Opcodes.BIPUSH, v) : v >= -32768 && v <= 32767 ? new IntInsnNode(Opcodes.SIPUSH, v) : (AbstractInsnNode) new LdcInsnNode(v));
    }

    private static final String[] BOX = {null, "Boolean", "Character", "Byte", "Short", "Integer", "Float", "Long", "Double"};
    private static final String[] UNBOX = {null, "booleanValue", "charValue", "byteValue", "shortValue", "intValue", "floatValue", "longValue", "doubleValue"};

    private static void box(InsnList l, Type t) {
        if (t.getSort() > Type.DOUBLE) return;
        String n = "java/lang/" + BOX[t.getSort()];
        l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, n, "valueOf", "(" + t.getDescriptor() + ")L" + n + ";", false));
    }

    private static void unbox(InsnList l, Type t) {
        if (t.getSort() > Type.DOUBLE) {
            if (!t.getInternalName().equals("java/lang/Object")) l.add(new TypeInsnNode(Opcodes.CHECKCAST, t.getInternalName()));
            return;
        }
        String n = "java/lang/" + BOX[t.getSort()];
        l.add(new TypeInsnNode(Opcodes.CHECKCAST, n));
        l.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, n, UNBOX[t.getSort()], "()" + t.getDescriptor(), false));
    }

    /** На стеке: {номер, self, что положит tail}. */
    private static void pack(InsnList l, MethodNode m, int id, InsnList third) {
        num(l, 3);
        l.add(new TypeInsnNode(Opcodes.ANEWARRAY, "java/lang/Object"));
        l.add(new InsnNode(Opcodes.DUP));
        num(l, 0);
        num(l, id);
        box(l, Type.INT_TYPE);
        l.add(new InsnNode(Opcodes.AASTORE));
        if ((m.access & Opcodes.ACC_STATIC) == 0) {
            l.add(new InsnNode(Opcodes.DUP));
            num(l, 1);
            l.add(new VarInsnNode(Opcodes.ALOAD, 0));
            l.add(new InsnNode(Opcodes.AASTORE));
        }
        l.add(new InsnNode(Opcodes.DUP));
        num(l, 2);
        l.add(third);
        l.add(new InsnNode(Opcodes.AASTORE));
    }

    private static void before(MethodNode m, int id, boolean frames) {
        Type[] args = Type.getArgumentTypes(m.desc);
        Type ret = Type.getReturnType(m.desc);
        int arr = m.maxLocals, res = arr + 1;
        InsnList l = new InsnList(), third = new InsnList();
        num(l, args.length);
        l.add(new TypeInsnNode(Opcodes.ANEWARRAY, "java/lang/Object"));
        int at = (m.access & Opcodes.ACC_STATIC) == 0 ? 1 : 0;
        for (int i = 0, v = at; i < args.length; v += args[i++].getSize()) {
            l.add(new InsnNode(Opcodes.DUP));
            num(l, i);
            l.add(new VarInsnNode(args[i].getOpcode(Opcodes.ILOAD), v));
            box(l, args[i]);
            l.add(new InsnNode(Opcodes.AASTORE));
        }
        l.add(new VarInsnNode(Opcodes.ASTORE, arr));
        l.add(gateOf());
        third.add(new VarInsnNode(Opcodes.ALOAD, arr));
        pack(l, m, id, third);
        l.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/function/Function", "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", true));
        l.add(new VarInsnNode(Opcodes.ASTORE, res));
        for (int i = 0, v = at; i < args.length; v += args[i++].getSize()) { // обработчик мог поменять аргументы
            l.add(new VarInsnNode(Opcodes.ALOAD, arr));
            num(l, i);
            l.add(new InsnNode(Opcodes.AALOAD));
            unbox(l, args[i]);
            l.add(new VarInsnNode(args[i].getOpcode(Opcodes.ISTORE), v));
        }
        LabelNode go = new LabelNode();
        l.add(new VarInsnNode(Opcodes.ALOAD, res));
        l.add(new JumpInsnNode(Opcodes.IFNULL, go));
        if (ret.getSort() != Type.VOID) {
            l.add(new VarInsnNode(Opcodes.ALOAD, res));
            l.add(new TypeInsnNode(Opcodes.CHECKCAST, "[Ljava/lang/Object;"));
            num(l, 0);
            l.add(new InsnNode(Opcodes.AALOAD));
            unbox(l, ret);
        }
        l.add(new InsnNode(ret.getOpcode(Opcodes.IRETURN)));
        l.add(go);
        if (frames) l.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
        l.add(new InsnNode(Opcodes.NOP)); // у метода может быть своя метка прямо в начале — два описания в одной точке нельзя
        m.instructions.insert(l);
        m.maxLocals += 2;
    }

    private static void after(MethodNode m, int id) {
        Type ret = Type.getReturnType(m.desc);
        int tmp = m.maxLocals;
        for (AbstractInsnNode in : m.instructions.toArray()) {
            if (in.getOpcode() < Opcodes.IRETURN || in.getOpcode() > Opcodes.RETURN) continue;
            InsnList l = new InsnList(), third = new InsnList();
            if (ret.getSort() == Type.VOID) third.add(new InsnNode(Opcodes.ACONST_NULL));
            else {
                box(l, ret);
                l.add(new VarInsnNode(Opcodes.ASTORE, tmp));
                third.add(new VarInsnNode(Opcodes.ALOAD, tmp));
            }
            l.add(gateOf());
            pack(l, m, id, third);
            l.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/function/Function", "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", true));
            if (ret.getSort() == Type.VOID) l.add(new InsnNode(Opcodes.POP));
            else unbox(l, ret);
            m.instructions.insertBefore(in, l);
        }
        m.maxLocals++;
    }

    private Hot() {}
}
