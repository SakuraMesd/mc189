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

    // отрисовка
    double dist;
    /** плоские данные отрисовки по слоям (null — в слое ещё не было кусков) */
    final Layer[] layers = new Layer[RenderSectionManager.LAYERS];

    /**
     * Данные отрисовки слоя региона без хождения по объектам секций (по мотивам ChunkRenderList Sodium): у каждой
     * секции с куском в слое — своя ячейка (slot); список ячеек видимых секций в порядке обхода собирается при обходе.
     */
    static final class Layer {
        /** начало и число вершин куска в арене; count 0 — ячейка свободна */
        int[] first = new int[8], count = new int[8];
        /** начала групп граней (FaceGroups, STRIDE на ячейку; groups[slot*STRIDE] &lt; 0 — без групп) и крайние плоскости (PLANES) */
        int[] groups = new int[8 * FaceGroups.STRIDE];
        float[] planes = new float[8 * FaceGroups.PLANES];
        /** угол секции от угла региона (блоки): x, y, z */
        int[] local = new int[8 * 3];
        RenderSection[] sec = new RenderSection[8];
        int used;
        int[] free = new int[8];
        int freeN;
        // список ячеек видимых секций (порядок обхода)
        int[] list = new int[16];
        int listN, stamp = -1;

        int alloc() {
            if (freeN > 0) return free[--freeN];
            if (used == first.length) {
                int c = used * 2;
                first = java.util.Arrays.copyOf(first, c);
                count = java.util.Arrays.copyOf(count, c);
                groups = java.util.Arrays.copyOf(groups, c * FaceGroups.STRIDE);
                planes = java.util.Arrays.copyOf(planes, c * FaceGroups.PLANES);
                local = java.util.Arrays.copyOf(local, c * 3);
                sec = java.util.Arrays.copyOf(sec, c);
            }
            return used++;
        }

        void release(int slot) {
            count[slot] = 0;
            first[slot] = 0;
            sec[slot] = null;
            if (freeN == free.length) free = java.util.Arrays.copyOf(free, freeN * 2);
            free[freeN++] = slot;
        }

        void addToList(int slot) {
            if (listN == list.length) list = java.util.Arrays.copyOf(list, listN * 2);
            list[listN++] = slot;
        }
    }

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
