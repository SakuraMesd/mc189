package ink.hoka.edit;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Формула для кисти и маски: числа, x y z (от середины кисти), wx wy wz (в мире), r (расстояние до середины 0…1), b (номер блока на месте),
 * + − * / % ^, сравнения, && || !, условие ? да : нет, функции. Ответ: 0 — не трогать, 1 — блок палитры, больше 1 — номер блока.
 */
final class Formula {
    static final String HELP = "x y z r b wx wy wz · noise(размер) rnd() block(dx,dy,dz) solid(dx,dy,dz) sin cos abs sqrt min max floor · id(35,14)";

    static final class Ctx {
        double x, y, z, r;
        int wx, wy, wz;
        World w;
        long seed;
    }

    private interface Node {
        double get(Ctx c);
    }

    private final String s;
    private int i;
    private final Node root;

    Formula(String text) {
        s = text;
        root = cond();
        skip();
        if (i < s.length()) throw new IllegalArgumentException("лишнее: «" + s.substring(i) + "»");
    }

    double get(Ctx c) {
        return root.get(c);
    }

    private static final Map<String, Object> CACHE = new HashMap<>();

    /** Формула или null, если не разобралась (тогда why — почему). */
    static Formula of(String t) {
        Object o = CACHE.get(t);
        if (o == null) {
            if (CACHE.size() > 200) CACHE.clear();
            try {
                o = new Formula(t);
            } catch (RuntimeException e) {
                o = String.valueOf(e.getMessage());
            }
            CACHE.put(t, o);
        }
        return o instanceof Formula ? (Formula) o : null;
    }

    static String why(String t) {
        of(t);
        Object o = CACHE.get(t);
        return o instanceof String ? (String) o : "";
    }

    private void skip() {
        while (i < s.length() && s.charAt(i) <= ' ') i++;
    }

    private boolean eat(String t) {
        skip();
        if (!s.startsWith(t, i)) return false;
        i += t.length();
        return true;
    }

    private void need(String t) {
        if (!eat(t)) throw new IllegalArgumentException("нужно «" + t + "» на месте " + (i + 1));
    }

    private Node cond() {
        Node a = or();
        if (!eat("?")) return a;
        Node b = cond();
        need(":");
        Node c = cond();
        return q -> a.get(q) != 0 ? b.get(q) : c.get(q);
    }

    private Node or() {
        Node a = and();
        while (eat("||")) {
            Node l = a, r = and();
            a = q -> l.get(q) != 0 || r.get(q) != 0 ? 1 : 0;
        }
        return a;
    }

    private Node and() {
        Node a = cmp();
        while (eat("&&")) {
            Node l = a, r = cmp();
            a = q -> l.get(q) != 0 && r.get(q) != 0 ? 1 : 0;
        }
        return a;
    }

    private Node cmp() {
        Node l = sum();
        for (String op : new String[] {"<=", ">=", "==", "!=", "<", ">"}) if (eat(op)) {
            Node r = sum();
            return q -> {
                double a = l.get(q), b = r.get(q);
                boolean v = op.equals("<=") ? a <= b : op.equals(">=") ? a >= b : op.equals("==") ? Math.abs(a - b) < 1e-9 : op.equals("!=") ? Math.abs(a - b) >= 1e-9 : op.equals("<") ? a < b : a > b;
                return v ? 1 : 0;
            };
        }
        return l;
    }

    private Node sum() {
        Node a = mul();
        while (true) {
            Node l = a;
            if (eat("+")) {
                Node r = mul();
                a = q -> l.get(q) + r.get(q);
            } else if (eat("-")) {
                Node r = mul();
                a = q -> l.get(q) - r.get(q);
            } else return a;
        }
    }

    private Node mul() {
        Node a = unary();
        while (true) {
            Node l = a;
            if (eat("*")) {
                Node r = unary();
                a = q -> l.get(q) * r.get(q);
            } else if (eat("/")) {
                Node r = unary();
                a = q -> l.get(q) / r.get(q);
            } else if (eat("%")) {
                Node r = unary();
                a = q -> {
                    double m = r.get(q);
                    return m == 0 ? 0 : ((l.get(q) % m) + m) % m;
                };
            } else return a;
        }
    }

    private Node unary() {
        if (eat("-")) {
            Node a = unary();
            return q -> -a.get(q);
        }
        skip();
        if (s.startsWith("!", i) && !s.startsWith("!=", i)) {
            i++;
            Node a = unary();
            return q -> a.get(q) == 0 ? 1 : 0;
        }
        Node a = atom();
        if (!eat("^")) return a;
        Node b = unary();
        return q -> Math.pow(a.get(q), b.get(q));
    }

    private Node atom() {
        skip();
        if (i >= s.length()) throw new IllegalArgumentException("формула оборвалась");
        if (eat("(")) {
            Node a = cond();
            need(")");
            return a;
        }
        char c = s.charAt(i);
        int j = i;
        if (Character.isDigit(c) || c == '.') {
            while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
            double v = Double.parseDouble(s.substring(j, i));
            return q -> v;
        }
        while (i < s.length() && Character.isLetter(s.charAt(i))) i++;
        String n = s.substring(j, i).toLowerCase(Locale.ROOT);
        if (n.isEmpty()) throw new IllegalArgumentException("непонятно: «" + c + "»");
        if (!eat("(")) switch (n) {
            case "x": return q -> q.x;
            case "y": return q -> q.y;
            case "z": return q -> q.z;
            case "r": return q -> q.r;
            case "wx": return q -> q.wx;
            case "wy": return q -> q.wy;
            case "wz": return q -> q.wz;
            case "b": return q -> q.w.get(q.wx, q.wy, q.wz) >> 4;
            case "pi": return q -> Math.PI;
            default: throw new IllegalArgumentException("не знаю «" + n + "»");
        }
        List<Node> a = new ArrayList<>();
        if (!eat(")")) {
            do a.add(cond()); while (eat(","));
            need(")");
        }
        int k = a.size();
        Node p = k > 0 ? a.get(0) : q -> 0, o = k > 1 ? a.get(1) : q -> 0, e = k > 2 ? a.get(2) : q -> 0;
        switch (n) {
            case "sin": return q -> Math.sin(p.get(q));
            case "cos": return q -> Math.cos(p.get(q));
            case "abs": return q -> Math.abs(p.get(q));
            case "sqrt": return q -> Math.sqrt(Math.max(0, p.get(q)));
            case "floor": return q -> Math.floor(p.get(q));
            case "min": return q -> Math.min(p.get(q), o.get(q));
            case "max": return q -> Math.max(p.get(q), o.get(q));
            case "rnd": return q -> Noise.rnd(q.seed, q.wx, q.wy, q.wz);
            case "noise": return q -> Noise.at("smooth", q.seed, q.wx, q.wy, q.wz, k > 0 ? p.get(q) : 8, 2);
            case "block": return q -> q.w.get(q.wx + (int) p.get(q), q.wy + (int) o.get(q), q.wz + (int) e.get(q)) >> 4;
            case "solid": return q -> Info.solid(q.w.get(q.wx + (int) p.get(q), q.wy + (int) o.get(q), q.wz + (int) e.get(q))) ? 1 : 0;
            case "id": return q -> ((int) p.get(q) << 4 | (int) o.get(q) & 15) + 65536; // отличить от «1 — палитра»
            default: throw new IllegalArgumentException("не знаю «" + n + "()»");
        }
    }
}
