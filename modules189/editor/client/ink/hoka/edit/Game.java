package ink.hoka.edit;

import mc189.loader.Kit;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.function.IntUnaryOperator;
import java.util.function.LongToIntFunction;

/** Мост к игре: класс HokaEdit грузится отдельным загрузчиком (ему нужны классы игры), поэтому зовём его методы по имени. */
class Game {
    private final Map<String, Method> calls = new HashMap<>();
    final World world;

    @SuppressWarnings("unchecked")
    Game(Kit kit) throws Exception {
        for (Method m : kit.game("HokaEdit").getMethods()) calls.put(m.getName(), m);
        LongToIntFunction w = call("world");
        world = (x, y, z) -> w.applyAsInt(pack(x, y, z));
        IntUnaryOperator f = call("flags"), c = call("color");
        IntFunction<String> n = call("names");
        Info.source(new Info.Source() {
            @Override
            public int flags(int b) {
                return f.applyAsInt(b);
            }

            @Override
            public int color(int b) {
                return c.applyAsInt(b);
            }

            @Override
            public String name(int b) {
                return n.apply(b);
            }
        });
    }

    /** В проверке без игры вместо мира — игрушечный (modules189/editor/test). */
    static Game make(Kit kit) throws Exception {
        try {
            return (Game) Class.forName("ink.hoka.edit.Fake").getDeclaredConstructor(Kit.class).newInstance(kit);
        } catch (ClassNotFoundException e) {
            return new Game(kit);
        }
    }

    static long pack(int x, int y, int z) {
        return (long) (x & 0xFFFFFF) << 40 | (long) (z & 0xFFFFFF) << 16 | y & 0xFFFF;
    }

    static LongToIntFunction unpack(World w) {
        return p -> Math.max(0, w.get((int) (p >> 40), (short) p, (int) (p << 24 >> 40)));
    }

    @SuppressWarnings("unchecked")
    <T> T call(String name, Object... a) {
        try {
            return (T) calls.get(name).invoke(null, a);
        } catch (ReflectiveOperationException e) {
            Throwable t = e.getCause() == null ? e : e.getCause();
            throw t instanceof RuntimeException ? (RuntimeException) t : new IllegalStateException(name, t);
        }
    }

    World world() {
        return world;
    }

    boolean ready() {
        return call("ready");
    }

    /** {x, y (мировая, ноги), z, поворот, наклон, рост глаз} */
    double[] player(float pt) {
        return call("player", pt);
    }

    int block(int item, int damage) {
        return call("block", item, damage);
    }

    int[] item(int b) {
        return call("item", b);
    }

    int mesh(int list, int[] cells, int n, World w, int x, int y, int z) {
        return call("mesh", list, cells, n, unpack(w), x, y, z);
    }
}
