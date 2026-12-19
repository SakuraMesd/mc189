package honoka.loader26;

import java.util.Map;

/**
 * Маленькие выражения для HUD (перенос loader/…/Expr.java 1.8.9, docs/GPT-MENU.md): числа, {переменные}, + − * /, скобки, сравнения &lt; &gt; &lt;= &gt;= == !=,
 * and / or. Сравнение даёт 1 или 0. Разбирается один раз, считается каждый кадр. Ошибка разбора — исключение с текстом.
 */
final class Expr {
    private final String src;
    private int at;
    /** обратная польская запись: числа, имена переменных, операции */
    private final java.util.List<Object> code = new java.util.ArrayList<Object>();

    private Expr(String s) {
        src = s;
    }

    static Expr parse(String s) {
        if (s.length() > 200) throw new IllegalArgumentException("выражение длиннее 200 символов");
        Expr e = new Expr(s);
        e.or();
        e.skip();
        if (e.at != s.length()) throw new IllegalArgumentException("не понял выражение «" + s + "» у символа " + (e.at + 1));
        return e;
    }

    private void skip() {
        while (at < src.length() && src.charAt(at) == ' ') at++;
    }

    private boolean eat(String t) {
        skip();
        if (src.startsWith(t, at)) {
            at += t.length();
            return true;
        }
        return false;
    }

    private void or() {
        and();
        while (eat("or") || eat("||")) {
            and();
            code.add("|");
        }
    }

    private void and() {
        cmp();
        while (eat("and") || eat("&&")) {
            cmp();
            code.add("&");
        }
    }

    private void cmp() {
        sum();
        for (String op : new String[] {"<=", ">=", "==", "!=", "<", ">"})
            if (eat(op)) {
                sum();
                code.add(op);
                return;
            }
    }

    private void sum() {
        mul();
        for (; ; ) {
            if (eat("+")) {
                mul();
                code.add("+");
            } else if (eat("-")) {
                mul();
                code.add("-");
            } else return;
        }
    }

    private void mul() {
        unary();
        for (; ; ) {
            if (eat("*")) {
                unary();
                code.add("*");
            } else if (eat("/")) {
                unary();
                code.add("/");
            } else if (eat("%")) {
                unary();
                code.add("%");
            } else return;
        }
    }

    private void unary() {
        if (eat("-")) {
            unary();
            code.add("neg");
            return;
        }
        skip();
        if (eat("(")) {
            or();
            if (!eat(")")) throw new IllegalArgumentException("нет «)» в «" + src + "»");
            return;
        }
        if (eat("{")) {
            int e = src.indexOf('}', at);
            if (e < 0) throw new IllegalArgumentException("нет «}» в «" + src + "»");
            code.add(new StringBuilder(src.substring(at, e).trim())); // имя переменной
            at = e + 1;
            return;
        }
        int b = at;
        while (at < src.length() && (Character.isDigit(src.charAt(at)) || src.charAt(at) == '.')) at++;
        if (b == at) throw new IllegalArgumentException("не понял выражение «" + src + "» у символа " + (at + 1));
        code.add(Double.valueOf(src.substring(b, at)));
    }

    /** Значение; неизвестная переменная — 0. */
    double eval(Map<String, Double> v) {
        double[] st = new double[code.size() + 1];
        int n = 0;
        for (Object o : code) {
            if (o instanceof Double) st[n++] = (Double) o;
            else if (o instanceof StringBuilder) {
                Double d = v.get(o.toString());
                st[n++] = d == null ? 0 : d;
            } else if (o.equals("neg")) st[n - 1] = -st[n - 1];
            else {
                double b = st[--n], a = st[--n], r;
                switch ((String) o) {
                    case "+": r = a + b; break;
                    case "-": r = a - b; break;
                    case "*": r = a * b; break;
                    case "/": r = b == 0 ? 0 : a / b; break;
                    case "%": r = b == 0 ? 0 : a % b; break;
                    case "<": r = a < b ? 1 : 0; break;
                    case ">": r = a > b ? 1 : 0; break;
                    case "<=": r = a <= b ? 1 : 0; break;
                    case ">=": r = a >= b ? 1 : 0; break;
                    case "==": r = Math.abs(a - b) < 1e-9 ? 1 : 0; break;
                    case "!=": r = Math.abs(a - b) >= 1e-9 ? 1 : 0; break;
                    case "&": r = a != 0 && b != 0 ? 1 : 0; break;
                    default: r = a != 0 || b != 0 ? 1 : 0; break;
                }
                st[n++] = r;
            }
        }
        return n == 1 && !Double.isNaN(st[0]) && !Double.isInfinite(st[0]) ? st[0] : 0;
    }

    /** Подставить {переменные} в текст: целые без «.0». */
    static String fill(String t, Map<String, Double> v) {
        if (t.indexOf('{') < 0) return t;
        StringBuilder o = new StringBuilder();
        for (int i = 0; i < t.length(); ) {
            int a = t.indexOf('{', i), b = a < 0 ? -1 : t.indexOf('}', a);
            if (a < 0 || b < 0) {
                o.append(t, i, t.length());
                break;
            }
            o.append(t, i, a);
            Double d = v.get(t.substring(a + 1, b).trim());
            if (d == null) o.append(t, a, b + 1);
            else o.append(d == Math.rint(d) ? String.valueOf(d.longValue()) : String.format(java.util.Locale.ROOT, "%.1f", d));
            i = b + 1;
        }
        return o.toString();
    }
}
