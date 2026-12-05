/*
 * Перенесено из Celeritas (https://github.com/GTNewHorizons/Celeritas, ветка nh-main,
 * org.embeddedt.embeddium.impl.render.chunk.occlusion.GraphDirection) — форк Embeddium/Sodium.
 * Copyright (C) JellySquid (Sodium), embeddedt (Embeddium), Celeritas/GTNH contributors.
 * изменено для MC189 1.8.9: порядок сторон = EnumFacing 1.8.9 (cq.ordinal), смещения по осям, Java 8.
 *
 * This file is part of the mc189-render module and is licensed under the GNU Lesser General Public License,
 * version 3, as published by the Free Software Foundation (see LICENSE-LGPL-3.0.txt and LICENSE-GPL-3.0.txt
 * in this directory). This program is distributed WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
package mc189.render;

/** Стороны секции; номера совпадают с EnumFacing.ordinal() в 1.8.9 (DOWN, UP, NORTH, SOUTH, WEST, EAST). */
public final class GraphDirection {
    public static final int DOWN = 0, UP = 1, NORTH = 2, SOUTH = 3, WEST = 4, EAST = 5, COUNT = 6;
    public static final char[] LETTERS = {'D', 'U', 'N', 'S', 'W', 'E'};
    public static final int[] X = {0, 0, 0, 0, -1, 1}, Y = {-1, 1, 0, 0, 0, 0}, Z = {0, 0, -1, 1, 0, 0};

    public static int opposite(int dir) {
        return dir ^ 1;
    }

    private GraphDirection() {}
}
