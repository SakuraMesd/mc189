/*
 * Своё (MC189): связь менеджера секций (mc189-render, LGPL-3.0) с игрой. Реализация — Mc189Render (закрытая часть).
 *
 * This file is part of the mc189-render module and is licensed under the GNU Lesser General Public License,
 * version 3 (see LICENSE-LGPL-3.0.txt in this directory). изменено для MC189 1.8.9 (своё API модуля).
 */
package mc189.render;

/** То, что менеджеру нужно от игры. Потоки указаны у каждого метода. */
public interface Backend {
    /** Маркер «секция пустая» из {@link #snapshot}. */
    Object EMPTY = new Object();

    /** главный поток: новый набор буферов сборки (по одному на сборку в полёте) */
    Object newContext();

    /** главный поток: снимок мира для сборки секции; EMPTY — в области нет блоков */
    Object snapshot(RenderSection s);

    /**
     * главный поток, дёшево (без снимка): источник для снимка в потоке сборки или EMPTY, если в области секции
     * (с соседями по блоку) нет блоков — как снимок вернул бы EMPTY. Источник передаётся в {@link #build} вместо
     * снимка — тогда снимок берётся в потоке сборки, как в RenderChunk.rebuildChunk игры. Всё, что требует
     * главного потока (поиск чанков в таблице мира), делается здесь.
     */
    Object deferredSource(RenderSection s);

    /** поток сборки (или главный для ближних): геометрия секции в буферы ctx; камера — для сортировки прозрачного.
     *  snapshot — из {@link #snapshot} или {@link #deferredSource} (тогда снимок берётся здесь же). */
    BuildResult build(Object snapshot, int x, int y, int z, Object ctx, float camX, float camY, float camZ);

    /** поток сборки: пересортировка прозрачного слоя по состоянию state */
    BuildResult resort(Object state, int x, int y, int z, Object ctx, float camX, float camY, float camZ);

    /** главный поток: после загрузки — блоки с содержимым, связь с renderInfos */
    void applyExtras(RenderSection s, Object extras);

    /** главный поток: секция очищена (переехала, мир выгружен) */
    void clearExtras(RenderSection s);

    /** главный поток: координаты секции поменялись */
    void positionChanged(RenderSection s);

    /** главный поток: список видимых обновлён (порядок — от камеры) */
    void visibleChanged(java.util.List<RenderSection> visible);

    /** главный поток: состояние GL до/после слоя (как RenderGlobal игры) и указатели массивов на VBO */
    void beginLayer(int layer);

    void setupPointers();

    void endLayer(int layer);

    /** профайлер игры (секции видны в F7) */
    void profiler(int op, String name);

    int PROF_START = 0, PROF_END_START = 1, PROF_END = 2;
}
