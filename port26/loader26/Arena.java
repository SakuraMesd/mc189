package honoka.loader26;

import com.mojang.blaze3d.platform.Lighting;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackRepository;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Правила мини-игры «Хамелеон» у всех одинаковые (перенос mc189.loader.Arena, ArenaShade, src-mc/Mc189Arena 1.8.9):
 * сервер шлёт honoka:arena (1 байт: 1 — да, 0 — нет). Пока да: без теней под игроками (Channels.shadow), игрок затенён
 * как блоки (верх 1, С/Ю 0,8, З/В 0,6, низ 0,5 — правка light.glsl, включается особым направлением света в Lighting),
 * яркость одна у всех и без мягкого света, без своих ресурс-паков (выключаются, поставить нельзя) и без пыли под ногами.
 * Настройки игрока не меняются: вставки подменяют их только на время; вышел — всё как было.
 */
final class Arena {
    private Arena() {}

    static volatile boolean on;
    /** новое подключение: если сервер за это время не скажет снова «мини-игра» — выключить */
    static volatile long offAt;
    static boolean applied, was;
    static long checkedAt, noWorldAt;

    static void set(boolean v) {
        on = v;
        offAt = 0;
    }

    /** Новое подключение: правила прошлого сервера — до ответа нового (чтобы не грузить паки дважды). */
    static void reset() {
        if (on) offAt = System.currentTimeMillis() + 5000;
    }

    /** Каждый тик. */
    static void tick(Minecraft mc) {
        if (!on && !applied) return;
        long now = System.currentTimeMillis();
        if (on) {
            if (offAt > 0 && now > offAt) on = false;
            if (mc.level != null) noWorldAt = 0;
            else if (noWorldAt == 0) noWorldAt = now;
            else if (now - noWorldAt > 15000) on = false; // вышел в меню
        }
        if (on == applied && (!on || now - checkedAt < 1000)) return;
        checkedAt = now;
        applied = on;
        apply(mc, on);
    }

    /** Раз в секунду, пока мини-игра идёт, и один раз — когда кончилась (Mc189Arena.apply). */
    static void apply(Minecraft mc, boolean on) {
        if (mc == null || mc.options == null) return;
        boolean first = on != was;
        was = on;
        boolean rebuild = first && mc.options.ambientOcclusion().get();
        PackRepository repo = mc.getResourcePackRepository();
        if (on) {
            if (repo != null && repo.getSelectedPacks().stream().anyMatch(p -> !keep(p))) {
                tell(mc, "В мини-игре ресурспаки выключены — вернутся, когда выйдешь.");
                repo.setSelected(new ArrayList<>(repo.getSelectedIds())); // packs уберёт лишние
                mc.reloadResourcePacks();
                rebuild = false; // перечитывание ресурсов мир уже перестроит
            }
        } else if (repo != null && first) {
            List<String> before = new ArrayList<>(repo.getSelectedIds());
            mc.options.loadSelectedResourcePacks(repo);
            if (!before.equals(new ArrayList<>(repo.getSelectedIds()))) {
                mc.reloadResourcePacks();
                rebuild = false;
            }
        }
        if (first) {
            try { // затенение игрока как блоков — особый свет мира (light)
                if (mc.level != null) mc.gameRenderer.lighting().updateLevel(mc.level.dimensionType().cardinalLightType());
            } catch (RuntimeException e) {
                Log.often("arena-light", "[arena] свет: " + e);
            }
        }
        if (rebuild && mc.level != null) mc.levelExtractor.allChanged();
    }

    static void tell(Minecraft mc, String s) {
        if (mc.player != null) mc.player.sendSystemMessage(Component.literal("§7" + s));
    }

    /** Пак остаётся в мини-игре: обязательные (ванильный, свои ресурсы загрузчика в нём). */
    static boolean keep(Pack p) {
        return p.isRequired();
    }

    // ---------- вшито в игру ----------

    /** Яркость из настроек (LightmapRenderStateExtractor.extract → brightness): у всех полная. */
    static float gamma(float v) {
        return on ? 1f : v;
    }

    /** Мягкое освещение блоков (SectionCompiler.compile): выключено у всех. */
    static boolean ao(boolean v) {
        return !on && v;
    }

    /** Пыль под ногами бегущего (Entity.spawnSprintParticle). */
    static boolean noDust() {
        return on;
    }

    /** Ресурс-паки, которые хотят поставить (PackRepository.setSelected): в мини-игре только обязательные. */
    static Collection<String> packs(Collection<String> ids, PackRepository repo) {
        if (!on || ids == null || repo == null) return ids;
        List<String> out = new ArrayList<>();
        for (String id : ids) {
            Pack p = repo.getPack(id);
            if (p == null || keep(p)) out.add(id);
        }
        return out;
    }

    /** Options.updateResourcePacks в мини-игре не сохраняет урезанный список поверх выбора игрока. */
    static boolean keepOptions() {
        return on;
    }

    /** особый свет мира: «затенять как блоки» (light.glsl узнаёт по y < −1,5) */
    static final Vector3fc MAGIC = new Vector3f(0, -2, 0);

    /** Начало Lighting.updateBuffer: в мини-игре свет мира — особый. */
    static Vector3fc light(Lighting.Entry e, Vector3fc v, int which) {
        return on && which == 0 && e == Lighting.Entry.LEVEL ? MAGIC : v;
    }

    static final Pattern COMPUTE = Pattern.compile("vec2\\s+minecraft_compute_light\\s*\\([^)]*\\)\\s*\\{[^}]*\\}");
    static volatile String shade;

    /** Своя minecraft_compute_light из res26/cham/light_compute.glsl. */
    static String shade() {
        if (shade == null) {
            try (InputStream in = Arena.class.getResourceAsStream("/cham/light_compute.glsl")) {
                // строки-комментарии (по-русски) не вставлять: компилятор шейдеров может не принять не-ASCII
                shade = in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .filter(l -> !l.trim().startsWith("//")).collect(java.util.stream.Collectors.joining("\n"));
            } catch (Exception e) {
                shade = "";
            }
        }
        return shade;
    }

    /** ShaderManager.loadInclude: в light.glsl — затенение по сторонам света, когда свет особый. */
    static String include(String src, Identifier id) {
        if (src == null || id == null || !id.getPath().endsWith("include/light.glsl")) return src;
        String own = shade();
        Matcher m = COMPUTE.matcher(src);
        if (own.isEmpty() || !m.find()) {
            Log.often("arena-shade", "[arena] light.glsl: своё затенение не вставлено (" + (own.isEmpty() ? "нет файла" : "нет функции") + ")");
            return src;
        }
        Log.often("arena-shade", "[arena] light.glsl: затенение как у блоков вставлено");
        return src.substring(0, m.start()) + own.trim() + src.substring(m.end());
    }
}
