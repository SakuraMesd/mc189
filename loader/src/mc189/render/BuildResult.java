/*
 * По мотивам Celeritas (ChunkBuildOutput / ChunkSortOutput, https://github.com/GTNewHorizons/Celeritas, ветка nh-main).
 * Copyright (C) JellySquid (Sodium), embeddedt (Embeddium), Celeritas/GTNH contributors.
 * изменено для MC189 1.8.9: данные — буферы WorldRenderer игры по слоям (формат BLOCK, 28 байт на вершину);
 * R2 — группы граней по сторонам (FaceGroups).
 *
 * This file is part of the mc189-render module and is licensed under the GNU Lesser General Public License,
 * version 3, as published by the Free Software Foundation (see LICENSE-LGPL-3.0.txt and LICENSE-GPL-3.0.txt
 * in this directory). This program is distributed WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
package mc189.render;

import java.nio.ByteBuffer;

/** Итог сборки или пересортировки секции. Буферы принадлежат контексту ctx до загрузки в GL. */
public final class BuildResult {
    public final ByteBuffer[] data = new ByteBuffer[RenderSectionManager.LAYERS];
    public final int[] vertices = new int[RenderSectionManager.LAYERS];
    /** R2: начала групп сторон (FaceGroups, 8 чисел в квадах) и крайние плоскости групп; null — без групп (прозрачный) */
    public final int[][] groups = new int[RenderSectionManager.LAYERS][];
    public final float[][] planes = new float[RenderSectionManager.LAYERS][];
    public long visibility = VisibilityEncoding.EVERYTHING;
    public Object translucentState;
    public Object extras;
    public boolean sortOnly;
    public Throwable error;
    /** -Dmc189.bb.rebuild=1: моделей Blockbench в секции (иначе 0) */
    public int models;

    // заполняет менеджер
    RenderSection section;
    Object ctx;
    int version, posVersion, epoch;
}
