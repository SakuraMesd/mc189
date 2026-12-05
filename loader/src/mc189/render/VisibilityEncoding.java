/*
 * Перенесено из Celeritas (https://github.com/GTNewHorizons/Celeritas, ветка nh-main,
 * org.embeddedt.embeddium.impl.render.chunk.occlusion.VisibilityEncoding) — форк Embeddium/Sodium.
 * Copyright (C) JellySquid (Sodium), embeddedt (Embeddium), Celeritas/GTNH contributors.
 * изменено для MC189 1.8.9: Java 8 (без var), без аннотаций jetbrains.
 *
 * This file is part of the mc189-render module and is licensed under the GNU Lesser General Public License,
 * version 3, as published by the Free Software Foundation (see LICENSE-LGPL-3.0.txt and LICENSE-GPL-3.0.txt
 * in this directory). This program is distributed WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
package mc189.render;

/** Связность сторон секции 6×6 в одном long: бит (from*8 + to) — через грань from видно грань to. */
public class VisibilityEncoding {
    public static final long NULL = 0L;
    public static final long EVERYTHING = everything();

    public static long encode(DataHolder holder) {
        long visibilityData = 0;

        for (int from = 0; from < GraphDirection.COUNT; from++) {
            for (int to = 0; to < GraphDirection.COUNT; to++) {
                if (holder.canFaceSeeFace(from, to)) {
                    visibilityData |= 1L << bit(from, to);
                }
            }
        }

        return visibilityData;
    }

    public interface DataHolder {
        /** true, если через грань fromDir видно грань toDir */
        boolean canFaceSeeFace(int fromDir, int toDir);
    }

    /** бит «из грани from видно грань to» */
    static int bit(int from, int to) {
        return (from * 8) + to;
    }

    private static long everything() {
        long visibilityData = 0;

        for (int from = 0; from < GraphDirection.COUNT; from++) {
            for (int to = 0; to < GraphDirection.COUNT; to++) {
                visibilityData |= 1L << bit(from, to);
            }
        }

        return visibilityData;
    }

    /** Все исходящие стороны для набора входящих. */
    public static int getConnections(long visibilityData, int incoming) {
        return foldOutgoingDirections(visibilityData & createMask(incoming));
    }

    /** Все исходящие стороны вообще. */
    public static int getConnections(long visibilityData) {
        return foldOutgoingDirections(visibilityData);
    }

    private static long createMask(int incoming) {
        long expanded = (0b0000001_0000001_0000001_0000001_0000001_0000001L * (incoming & 0xFFFFFFFFL));
        return (expanded & 0b00000001_00000001_00000001_00000001_00000001_00000001L) * 0xFF;
    }

    private static int foldOutgoingDirections(long data) {
        long folded = data;
        folded |= folded >> 32; // верхние 32 бита на нижние
        folded |= folded >> 16;
        folded |= folded >> 8;

        return (int) (folded & GraphDirectionSet.ALL);
    }

    public static String stringify(long data) {
        StringBuilder sb = new StringBuilder();
        sb.append("  ");
        for (char c : GraphDirection.LETTERS) {
            sb.append(c);
        }
        sb.append('\n');
        for (int from = 0; from < GraphDirection.COUNT; from++) {
            sb.append(GraphDirection.LETTERS[from]);
            sb.append('|');
            for (int to = 0; to < GraphDirection.COUNT; to++) {
                sb.append((data & (1L << bit(from, to))) != 0 ? 'x' : ' ');
            }
            sb.append('\n');
        }
        return sb.toString();
    }
}
