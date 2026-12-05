/*
 * По мотивам Celeritas (https://github.com/GTNewHorizons/Celeritas, ветка nh-main,
 * org.embeddedt.embeddium.impl.render.chunk.RenderSection) — форк Embeddium/Sodium.
 * Copyright (C) JellySquid (Sodium), embeddedt (Embeddium), Celeritas/GTNH contributors.
 * изменено для MC189 1.8.9: секция в кольце вокруг камеры (высокий мир, окно 0..2047), по VBO на слой,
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

    /** VBO и число вершин по слоям (SOLID, CUTOUT_MIPPED, CUTOUT, TRANSLUCENT) */
    final int[] vbo = new int[RenderSectionManager.LAYERS];
    public final int[] count = new int[RenderSectionManager.LAYERS];
    /** состояние прозрачного слоя для пересортировки (WorldRenderer.State игры) */
    Object translucentState;
    /** данные стороны игры: заглушка для renderInfos, блоки с содержимым */
    public Object extra;

    // обход видимости
    int visitFrame = -1, incoming;

    /** VBO слоя (0 — нет) */
    public int vbo(int layer) {
        return vbo[layer];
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
