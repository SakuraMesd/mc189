/*
 * По мотивам Celeritas (https://github.com/GTNewHorizons/Celeritas, ветка nh-main,
 * org.embeddedt.embeddium.impl.render.chunk.region.RenderRegion) — форк Embeddium/Sodium.
 * Copyright (C) JellySquid (Sodium), embeddedt (Embeddium), Celeritas/GTNH contributors.
 * изменено для MC189 1.8.9 (этап R2): регион 8×4×8 секций, на слой — своя RegionArena (формат BLOCK, 28 байт),
 * арены создаются лениво и удаляются пустыми; Y региона — от постоянного начала мира (с учётом сдвигов окна), Java 8.
 *
 * This file is part of the mc189-render module and is licensed under the GNU Lesser General Public License,
 * version 3, as published by the Free Software Foundation (see LICENSE-LGPL-3.0.txt and LICENSE-GPL-3.0.txt
 * in this directory). This program is distributed WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
package mc189.render;

import java.util.ArrayList;

/** Регион 8×4×8 секций: общие буферы вершин по слоям. Только главный поток (GL). */
public final class RenderRegion {
    public static final int SX = 8, SY = 4, SZ = 8;

    /**
     * Координаты региона: x = секция.x >> 3, z = секция.z >> 3, y = (секция.y + yBase) >> 2, где yBase — сумма сдвигов
     * окна высокого мира (Y секции + yBase от сдвигов не меняется — регион и данные в нём при сдвиге остаются).
     */
    public final int x, y, z;
    final long key;
    final RegionArena[] arenas = new RegionArena[RenderSectionManager.LAYERS];
    /** живых кусков по слоям */
    final int[] live = new int[RenderSectionManager.LAYERS];
    /** в слое были освобождения — проверить уплотнение */
    final boolean[] compact = new boolean[RenderSectionManager.LAYERS];
    boolean queued, dead;

    // отрисовка: секции региона в текущем слое (порядок обхода видимости)
    int stamp = -1;
    double dist;
    final ArrayList<RenderSection> batch = new ArrayList<RenderSection>();

    RenderRegion(int x, int y, int z) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.key = key(x, y, z);
    }

    static long key(int x, int y, int z) {
        return ((long) (x & 0x1FFFFF) << 42) | ((long) (y & 0x1FFFFF) << 21) | (z & 0x1FFFFF);
    }

    public RegionArena arena(int layer) {
        return arenas[layer];
    }

    int liveTotal() {
        int n = 0;
        for (int c : live) n += c;
        return n;
    }

    @Override
    public String toString() {
        return "RenderRegion[" + x + "," + y + "," + z + "]";
    }
}
