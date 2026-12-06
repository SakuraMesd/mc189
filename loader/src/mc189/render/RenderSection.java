/*
 * По мотивам Celeritas (https://github.com/GTNewHorizons/Celeritas, ветка nh-main,
 * org.embeddedt.embeddium.impl.render.chunk.RenderSection) — форк Embeddium/Sodium.
 * Copyright (C) JellySquid (Sodium), embeddedt (Embeddium), Celeritas/GTNH contributors.
 * изменено для MC189 1.8.9: секция в кольце вокруг камеры (высокий мир, окно 0..2047), R2 — кусок общего буфера
 * региона (RegionArena.Slice) на слой и группы граней по сторонам,
 * версии «грязи»/позиции для отбрасывания устаревших сборок, Java 8.
 *
 * This file is part of the mc189-render module and is licensed under the GNU Lesser General Public License,
 * version 3, as published by the Free Software Foundation (see LICENSE-LGPL-3.0.txt and LICENSE-GPL-3.0.txt
 * in this directory). This program is distributed WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
package mc189.render;

/** Секция 16×16×16 в кольце менеджера. Координаты — в секциях, Y — в окне клиента (0..127 внутри мира). */
public final class RenderSection {
    /** место в кольце (меняется только при сдвиге окна) */
    int index;
    public int x = Integer.MIN_VALUE, y = Integer.MIN_VALUE, z = Integer.MIN_VALUE;

    /** связность сторон (VisibilityEncoding); NULL — не собрана, через неё обход не идёт */
    public long visibility = VisibilityEncoding.NULL;
    public boolean built;
    /** растёт при каждой пометке «перестроить»; собрана версия builtVersion */
    int dirtyVersion = 1, builtVersion;
    /** растёт при переезде секции на другое место — результаты старых сборок выбрасываются */
    int posVersion;
    boolean building, sorting;
    /** -Dmc189.bb.rebuild=1 (ModelRebuilds): моделей Blockbench в последней сборке, кадр той сборки, счёт пересборок в секунде mdlSecond */
    int models, mdlTick = Integer.MIN_VALUE / 2, mdlCount;
    long mdlSecond;

    /** кусок буфера региона и число вершин по слоям (SOLID, CUTOUT_MIPPED, CUTOUT, TRANSLUCENT) */
    final RegionArena.Slice[] slice = new RegionArena.Slice[RenderSectionManager.LAYERS];
    public final int[] count = new int[RenderSectionManager.LAYERS];
    /** группы сторон по слоям (FaceGroups: 8 начал в квадах; null — без групп) и крайние плоскости групп */
    final int[][] groups = new int[RenderSectionManager.LAYERS][];
    final float[][] planes = new float[RenderSectionManager.LAYERS][];
    /** регион, в аренах которого лежат куски (null — кусков нет) */
    RenderRegion region;
    /** состояние прозрачного слоя для пересортировки (WorldRenderer.State игры) */
    Object translucentState;
    /** данные стороны игры: заглушка для renderInfos, блоки с содержимым */
    public Object extra;
    /** запись renderInfos игры для этой секции (из extra; отдельно — на одно разыменование меньше на кадр) */
    public Object gameInfo;

    // обход видимости
    int visitFrame = -1, incoming;
    /** ячейки в RenderRegion.Layer по слоям (−1 — нет куска) */
    final int[] slot = {-1, -1, -1, -1};
    /** кадр обхода, в котором секция видна, и её место в visible; метка списков отрисовки; кадр списка грязных */
    int visFrame = -1, visIdx, listStamp = -1, dirtyListed = -1;

    /** Кусок буфера региона для слоя (null — нет). */
    public RegionArena.Slice slice(int layer) {
        return slice[layer];
    }

    /** Арена региона для слоя (null — нет куска). */
    public RegionArena arena(int layer) {
        return region == null || slice[layer] == null ? null : region.arenas[layer];
    }

    /** Начала групп сторон слоя (в квадах) или null. */
    public int[] groups(int layer) {
        return groups[layer];
    }

    public boolean isDirty() {
        return dirtyVersion != builtVersion;
    }

    public boolean inWorld() {
        return y >= 0 && y < RenderSectionManager.WORLD_SECTIONS;
    }

    public boolean hasGeometry() {
        for (int c : count) if (c > 0) return true;
        return false;
    }

    @Override
    public String toString() {
        return "RenderSection[" + x + "," + y + "," + z + (built ? " built" : "") + (isDirty() ? " dirty" : "") + "]";
    }
}
