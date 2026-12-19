package honoka.loader26.mods.holo;

import java.awt.Color;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Текст слоя (docs/HOLO2.md §3): разметка как у прежних голограмм — &amp;0-f, &amp;#RRGGBB, &lt;#RRGGBB&gt;, &lt;gradient:#A:#B&gt;, &lt;rainbow&gt;,
 * &lt;b&gt; &lt;i&gt; &lt;u&gt; &lt;s&gt; &lt;obf&gt; &lt;wave&gt; &lt;shake&gt; &lt;font:…&gt; &lt;img:…&gt;, закрываются &lt;/…&gt; — и раскладка по строкам с переносом слов.
 */
final class Text {
    static final int B = 1, I = 2, U = 4, S = 8, WAVE = 16, SHAKE = 32, RAINBOW = 64, OBF = 128;
    static final int[] MC = {0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA, 0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF};
    private static final String[] NAMES = {"black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple", "gold", "gray", "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow", "white"};

    /** Буква; img — картинка в строке высотой imgH строк. */
    static final class Ch {
        int cp, rgb, fx;
        String font, img;
        float imgH = 1, speed = 1;
        int grad = -1;
        /** место в слое (единицы — высота строки) и номер в тексте; заполняет раскладка */
        float x, y, adv;
        int line, index;
    }

    static final class Laid {
        final List<Ch> all = new ArrayList<>();
        final List<float[]> lines = new ArrayList<>(); // {ширина, высота, верх}
        float w, h;
        String from;
        /** ширина переноса в высотах строки; 0 — без переноса */
        float wrap;
        /** шрифты и картинки ещё качались: раскладку повторить */
        boolean draft;
    }

    private static int hex(String s) {
        s = s.trim();
        if (s.startsWith("#")) s = s.substring(1);
        if (s.length() == 3) s = "" + s.charAt(0) + s.charAt(0) + s.charAt(1) + s.charAt(1) + s.charAt(2) + s.charAt(2);
        try {
            return s.length() == 6 ? Integer.parseInt(s, 16) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static int named(String s) {
        for (int i = 0; i < NAMES.length; i++) if (NAMES[i].equals(s)) return MC[i];
        return -1;
    }

    /** Меняется со временем сам (радуга, волна, часы). */
    static boolean lively(String s) {
        String t = s.toLowerCase();
        return t.contains("<rainbow") || t.contains("<wave") || t.contains("<shake") || t.contains("<obf") || t.contains("&k") || t.contains("{time}") || t.contains("{date}");
    }

    /** Без разметки. */
    static String plain(String s) {
        StringBuilder b = new StringBuilder();
        for (Ch c : parse(s, 0)) if (c.img == null) b.appendCodePoint(c.cp == '\n' ? ' ' : c.cp);
        return b.toString();
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm"), DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    /** Подстановки клиента; {online} сервер подставил сам. */
    /** игроков онлайн — с сервера, вместе с голограммой */
    static int online;

    static String subst(String s) {
        if (s.indexOf('{') < 0) return s;
        if (s.contains("{time}")) s = s.replace("{time}", LocalDateTime.now().format(TIME));
        if (s.contains("{date}")) s = s.replace("{date}", LocalDateTime.now().format(DATE));
        if (s.contains("{online}")) s = s.replace("{online}", String.valueOf(online));
        if (s.contains("{player}")) s = s.replace("{player}", Media.playerName());
        return s;
    }

    static List<Ch> parse(String s, int def) {
        List<Ch> out = new ArrayList<>();
        List<int[]> grads = new ArrayList<>();
        int color = def, fx = 0, grad = -1;
        String font = null;
        float speed = 1;
        for (int i = 0; i < s.length(); ) {
            char c = s.charAt(i);
            if ((c == '&' || c == '§') && i + 1 < s.length()) {
                char k = Character.toLowerCase(s.charAt(i + 1));
                if (k == '#' && i + 8 <= s.length() && hex(s.substring(i + 2, i + 8)) >= 0) {
                    color = hex(s.substring(i + 2, i + 8));
                    grad = -1;
                    i += 8;
                    continue;
                }
                int d = "0123456789abcdef".indexOf(k), f = "lonmk".indexOf(k);
                if (d >= 0 || k == 'r') {
                    color = d >= 0 ? MC[d] : def;
                    fx = 0;
                    grad = -1;
                    if (d < 0) font = null;
                    i += 2;
                    continue;
                }
                if (f >= 0) {
                    fx |= new int[] {B, I, U, S, OBF}[f];
                    i += 2;
                    continue;
                }
            }
            int e = c == '<' ? s.indexOf('>', i) : -1;
            if (e > i) {
                String tag = s.substring(i + 1, e), t = tag.toLowerCase();
                int colon = t.indexOf(':'), bit = bit(t.startsWith("/") ? t.substring(1) : colon > 0 ? t.substring(0, colon) : t);
                boolean ok = true;
                if (t.startsWith("/")) {
                    String n = t.substring(1);
                    if (bit != 0) fx &= ~bit;
                    else if (n.equals("gradient")) grad = -1;
                    else if (n.equals("font")) font = null;
                    else if (n.equals("color") || n.equals("c") || n.startsWith("#") || named(n) >= 0) color = def;
                    else ok = false;
                } else if (t.startsWith("#") && hex(t) >= 0 || (t.startsWith("color:") || t.startsWith("c:")) && hex(t.substring(colon + 1)) >= 0 || named(t) >= 0) {
                    color = t.startsWith("#") ? hex(t) : colon > 0 ? hex(t.substring(colon + 1)) : named(t);
                    grad = -1;
                } else if (t.startsWith("gradient")) {
                    List<Integer> cs = new ArrayList<>();
                    for (String p : tag.split(":")) if (hex(p) >= 0) cs.add(hex(p));
                    if (cs.size() < 2) {
                        cs.clear();
                        cs.add(0xFF5555);
                        cs.add(0x5555FF);
                    }
                    grads.add(cs.stream().mapToInt(Integer::intValue).toArray());
                    grad = grads.size() - 1;
                } else if (bit != 0) {
                    fx |= bit;
                    if (bit == RAINBOW) speed = num(colon > 0 ? t.substring(colon + 1) : "1", 1);
                } else if (t.equals("reset") || t.equals("r")) {
                    color = def;
                    fx = 0;
                    grad = -1;
                    font = null;
                } else if (t.startsWith("font:")) font = tag.substring(5).trim();
                else if (t.startsWith("img:")) {
                    String[] p = tag.substring(4).split(":");
                    Ch ch = new Ch();
                    ch.img = p[0].trim();
                    ch.imgH = p.length > 1 ? Math.max(0.2f, Math.min(16, num(p[1], 1))) : 1;
                    ch.rgb = 0xFFFFFF;
                    out.add(ch);
                } else ok = false;
                if (ok) {
                    i = e + 1;
                    continue;
                }
            }
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\r') continue;
            Ch ch = new Ch();
            ch.cp = cp;
            ch.rgb = color;
            ch.fx = fx;
            ch.font = font;
            ch.grad = cp == '\n' ? -1 : grad;
            ch.speed = speed;
            out.add(ch);
        }
        for (int g = 0; g < grads.size(); g++) {
            int n = 0, k = 0;
            for (Ch ch : out) if (ch.grad == g) n++;
            int[] cs = grads.get(g);
            for (Ch ch : out) {
                if (ch.grad != g) continue;
                float at = (n <= 1 ? 0 : (float) k++ / (n - 1)) * (cs.length - 1);
                int a = Math.min(cs.length - 2, (int) at);
                ch.rgb = mix(cs[a], cs[a + 1], at - a);
            }
        }
        for (int i = 0; i < out.size(); i++) out.get(i).index = i;
        return out;
    }

    private static int bit(String n) {
        return switch (n) {
            case "b", "bold" -> B;
            case "i", "italic" -> I;
            case "u", "underline" -> U;
            case "s", "st", "strike" -> S;
            case "wave" -> WAVE;
            case "shake" -> SHAKE;
            case "rainbow" -> RAINBOW;
            case "obf", "obfuscated" -> OBF;
            default -> 0;
        };
    }

    private static float num(String s, float d) {
        try {
            return Float.parseFloat(s);
        } catch (NumberFormatException e) {
            return d;
        }
    }

    static int mix(int a, int b, double t) {
        int r = 0;
        for (int s = 0; s < 24; s += 8) r |= (int) Math.round((a >> s & 255) * (1 - t) + (b >> s & 255) * t) << s;
        return r;
    }

    static int rainbow(double h) {
        return Color.HSBtoRGB((float) (h - Math.floor(h)), 0.75f, 1f) & 0xFFFFFF;
    }

    /** Раскладка слоя: строки, переносы, выравнивание по горизонтали. Меняется редко — хранится в слое. */
    static Laid layout(Layer l, Media m) {
        String s = subst(l.text);
        float wrap = l.auto ? 0 : (float) (l.w / l.size);
        String from = s + "\u0000" + l.font + "\u0000" + l.align + l.spacing + l.textColor;
        if (l.laid != null && !l.laid.draft && l.laid.wrap == wrap && l.laid.from.equals(from)) return l.laid;
        Laid r = new Laid();
        r.from = from;
        r.wrap = wrap;
        List<Ch> all = parse(s, l.textColor & 0xFFFFFF);
        for (Ch c : all) {
            if (c.font == null) c.font = l.font;
            if (c.img != null) {
                Media.Pic p = m.image(c.img);
                r.draft |= p == null;
                c.adv = c.imgH * (p == null ? 1 : (float) p.w / p.h) + 0.1f;
            } else if (c.cp != '\n') {
                Fonts.Glyph g = m.font(c.font, (c.fx & B) != 0).glyph(c.cp);
                c.adv = (g == null ? 0.5f : g.adv) + ((c.fx & B) != 0 ? 0.06f : 0);
            }
            r.draft |= !m.ready(c.font);
        }
        // строки: по переводам и по ширине; слово длиннее строки рвётся
        List<List<Ch>> lines = new ArrayList<>();
        List<Ch> line = new ArrayList<>();
        float x = 0;
        int space = -1;
        for (int i = 0; i < all.size(); i++) {
            Ch c = all.get(i);
            if (c.img == null && c.cp == '\n') {
                lines.add(line);
                line = new ArrayList<>();
                x = 0;
                space = -1;
                continue;
            }
            if (wrap > 0 && x + c.adv > wrap + 0.001f && !line.isEmpty()) {
                List<Ch> next = new ArrayList<>();
                if (c.cp == ' ' && c.img == null) {
                    lines.add(line);
                    line = next;
                    x = 0;
                    space = -1;
                    continue;
                }
                if (space >= 0) {
                    next.addAll(line.subList(space + 1, line.size()));
                    line = new ArrayList<>(line.subList(0, space));
                }
                lines.add(line);
                line = next;
                x = 0;
                for (Ch q : line) x += q.adv;
                space = -1;
            }
            if (c.img == null && c.cp == ' ') space = line.size();
            line.add(c);
            x += c.adv;
        }
        lines.add(line);
        float y = 0;
        for (List<Ch> q : lines) {
            float w = 0, h = 1;
            for (Ch c : q) {
                w += c.adv;
                if (c.img != null) h = Math.max(h, c.imgH);
            }
            h *= (float) l.spacing;
            r.lines.add(new float[] {w, h, y});
            r.w = Math.max(r.w, w);
            y += h;
        }
        r.h = y;
        float box = wrap > 0 ? wrap : r.w;
        for (int k = 0; k < lines.size(); k++) {
            float[] q = r.lines.get(k);
            float px = l.align.equals("left") ? 0 : l.align.equals("right") ? box - q[0] : (box - q[0]) / 2;
            for (Ch c : lines.get(k)) {
                c.x = px;
                c.y = q[2] + q[1] - (float) l.spacing;
                c.line = k;
                px += c.adv;
                r.all.add(c);
            }
        }
        if (wrap > 0) r.w = wrap;
        l.laid = r;
        return r;
    }

    private Text() {}
}
