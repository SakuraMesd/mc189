package ink.hoka.edit;

import mc189.loader.ClientModule;
import mc189.loader.Kit;

import java.util.ArrayList;
import java.util.List;

/** Редактор построек (docs/EDITOR.md): окно с инструментами и быстрая стройка в мире. Сервер — server/src/editor.rs, канал MC189|Ed, право edit. */
public final class EditorModule implements ClientModule {
    private Kit kit;
    Editor ed;
    View view;
    Build build;
    EditWindow window;
    BuildMenu menu;
    /** клавишу нажали, а прав ещё не знаем: открыть, когда сервер ответит */
    private String want = "";
    private long asked;
    private boolean bright;

    @Override
    public void enable(Kit k) throws Exception {
        kit = k;
        ed = new Editor(k, Game.make(k));
        ed.load();
        view = new View(ed);
        Keys keys = new Keys(ed);
        build = new Build(k, ed, view, keys);
        window = new EditWindow(k, ed, view, keys);
        menu = new BuildMenu(k, ed, build, keys, this::editor);
        k.listen(Editor.CH, d -> {
            ed.got(d);
            if (d.length > 0 && d[0] == 0 && !want.isEmpty()) {
                String w = want;
                want = "";
                if (ed.can && System.currentTimeMillis() - asked < 3000) open(w);
            }
        });
        for (Keys.Key q : Keys.ALL) if (!q.where.equals(Keys.WIN)) key(q.id, keys);
        k.every(() -> {
            boolean win = kit.current() == window;
            ed.tick();
            build.tick(win);
            if (win) window.tick();
            float b = (float) ed.get("bright", 0) / 100;
            if (ed.game.ready() && (b > 0 && ed.can || bright)) {
                bright = b > 0 && ed.can;
                ed.game.call("bright", bright ? b : -1f);
            }
        });
        k.world((w, h, pt) -> {
            if (!ed.can || !ed.game.ready()) return;
            boolean win = kit.current() == window;
            if (!win && !build.busy() && ed.sel.isEmpty() && ed.waiting() == null && ((Points.Notes) ed.find("notes")).all.isEmpty()) return; // нечего показывать
            view.capture(w, h, ed.game.player(pt));
            List<double[]> l = new ArrayList<>();
            if (!win) build.lines(l);
            view.draw(win, win ? null : build.ghost(), l);
        });
        k.hud((w, h, pt) -> {
            if (kit.current() == null && !kit.busy()) build.hud(w, h);
        });
        if (k.canHook()) {
            build.hooks = true;
            k.before("ave", "aw", "()V", (s, a) -> build.left() ? null : Kit.GO);
            k.before("ave", "ax", "()V", (s, a) -> build.right() ? null : Kit.GO);
            k.before("ave", "az", "()V", (s, a) -> build.middle() ? null : Kit.GO);
            k.before("ave", "b", "(Z)V", (s, a) -> build.hold() ? null : Kit.GO);
            k.before("wm", "d", "(I)V", (s, a) -> kit.current() == null && build.wheel((Integer) a[0]) ? null : Kit.GO);
        }
        ed.send(0);
    }

    /** Свои клавиши меняются на ходу: слушаем все коды, какие могли назначить. */
    private void key(String id, Keys keys) {
        for (int c = 2; c < 224; c++) {
            int code = c;
            keysOf(code).add(() -> {
                if (keys.is(id, code)) pressed(id);
            });
        }
    }

    private final java.util.Map<Integer, List<Runnable>> codes = new java.util.HashMap<>();

    private List<Runnable> keysOf(int code) {
        return codes.computeIfAbsent(code, c -> {
            List<Runnable> l = new ArrayList<>();
            kit.key(c, () -> l.forEach(Runnable::run));
            return l;
        });
    }

    private void pressed(String id) {
        if (!id.equals("open") && !id.equals("menu")) {
            build.key(id);
            return;
        }
        if (ed.can) {
            open(id);
            return;
        }
        if (System.currentTimeMillis() - asked < 2000) return;
        asked = System.currentTimeMillis();
        want = id;
        ed.send(0);
    }

    private void editor() {
        window.since = System.currentTimeMillis();
        kit.open(window);
    }

    private void open(String id) {
        if (kit.busy() || kit.current() != null) return;
        if (id.equals("open")) {
            build.reset();
            editor();
        } else if (build.may()) {
            menu.since = System.currentTimeMillis();
            kit.open(menu);
        }
    }

    @Override
    public String save() {
        ed.save();
        return kit.current() == window ? "open" : "";
    }

    @Override
    public void restore(String state) {
        if (!state.equals("open")) return;
        want = "open";
        asked = System.currentTimeMillis();
    }

    @Override
    public void disable() {
        if (view == null) return; // не загрузился
        ed.save();
        build.off();
        if (bright && ed.game.ready()) ed.game.call("bright", -1f);
        view.free();
    }
}
