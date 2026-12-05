/*
 * Перенесено из Celeritas (https://github.com/GTNewHorizons/Celeritas, ветка nh-main,
 * org.embeddedt.embeddium.impl.render.chunk.occlusion.GraphDirectionSet) — форк Embeddium/Sodium.
 * Copyright (C) JellySquid (Sodium), embeddedt (Embeddium), Celeritas/GTNH contributors.
 * изменено для MC189 1.8.9: только нужные операции, Java 8.
 *
 * This file is part of the mc189-render module and is licensed under the GNU Lesser General Public License,
 * version 3, as published by the Free Software Foundation (see LICENSE-LGPL-3.0.txt and LICENSE-GPL-3.0.txt
 * in this directory). This program is distributed WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
package mc189.render;

/** Набор сторон — биты 1 << GraphDirection. */
public final class GraphDirectionSet {
    public static final int NONE = 0;
    public static final int ALL = (1 << GraphDirection.COUNT) - 1;

    public static int of(int dir) {
        return 1 << dir;
    }

    public static boolean contains(int set, int dir) {
        return (set & (1 << dir)) != 0;
    }

    private GraphDirectionSet() {}
}
