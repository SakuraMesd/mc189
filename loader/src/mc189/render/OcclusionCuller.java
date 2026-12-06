/*
 * Перенесено из Celeritas (https://github.com/GTNewHorizons/Celeritas, ветка nh-main,
 * org.embeddedt.embeddium.impl.render.chunk.occlusion.OcclusionCuller) — форк Embeddium/Sodium.
 * Copyright (C) JellySquid (Sodium), embeddedt (Embeddium), Celeritas/GTNH contributors.
 * изменено для MC189 1.8.9: вместо SectionLattice/регионов — кольцо секций менеджера (Graph), без растрового
 * отсечения и сужения апертуры; состояние обхода в самих секциях (кадр + входящие стороны); пропуск пустых
 * столбцов высокого мира через Graph.canEnter; Java 8.
 *
 * This file is part of the mc189-render module and is licensed under the GNU Lesser General Public License,
 * version 3, as published by the Free Software Foundation (see LICENSE-LGPL-3.0.txt and LICENSE-GPL-3.0.txt
 * in this directory). This program is distributed WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
package mc189.render;

/**
 * Поиск видимых секций обходом в ширину от секции камеры.
 *
 * <p>Обход копит стороны, через которые секция достигнута, и спрашивает {@link VisibilityEncoding}, через какие
 * стороны из неё можно выйти. Выход дополнительно ограничен сторонами «от камеры» — путь не возвращается назад
 * (как у Celeritas). Несобранная секция (связность NULL) видна, но обход через неё не идёт — как CompiledChunk.DUMMY
 * у игры: дальше откроется, когда она соберётся.
 */
public final class OcclusionCuller {
    /** Кольцо секций. */
    public interface Graph {
        /** секция ровно с такими координатами или null */
        RenderSection get(int x, int y, int z);

        /** можно ли заходить (в мире по высоте, столбец не пустой) */
        boolean canEnter(RenderSection s);
    }

    /** Пирамида видимости в мировых координатах клиента. */
    public interface Frustum {
        boolean isBoxVisible(double minX, double minY, double minZ, double maxX, double maxY, double maxZ);
    }

    public interface Visitor {
        void visit(RenderSection s, boolean visible);
    }

    // When stepping from a cell in dir, the neighbour is entered from the opposite face.
    static final int[] INCOMING = new int[GraphDirection.COUNT];
    private static final long X_OPPOSITE_FACE_PAIRS = (1L << VisibilityEncoding.bit(GraphDirection.WEST, GraphDirection.EAST))
            | (1L << VisibilityEncoding.bit(GraphDirection.EAST, GraphDirection.WEST));
    private static final long Y_OPPOSITE_FACE_PAIRS = (1L << VisibilityEncoding.bit(GraphDirection.DOWN, GraphDirection.UP))
            | (1L << VisibilityEncoding.bit(GraphDirection.UP, GraphDirection.DOWN));
    private static final long Z_OPPOSITE_FACE_PAIRS = (1L << VisibilityEncoding.bit(GraphDirection.NORTH, GraphDirection.SOUTH))
            | (1L << VisibilityEncoding.bit(GraphDirection.SOUTH, GraphDirection.NORTH));

    /*
     * Маска связности без «сквозных» пар граней по осям, которые не главные в направлении от камеры к секции
     * (смотреть насквозь вдоль оси нельзя, если по другой оси секция дальше).
     */
    static final long[] ANGLE_REFINEMENT_MASKS = new long[8];

    // Fixed-point sub-section resolution for the angle refinement's axis comparisons.
    private static final int ANGLE_SHIFT = 8;

    static {
        for (int dir = 0; dir < GraphDirection.COUNT; dir++) {
            INCOMING[dir] = GraphDirectionSet.of(GraphDirection.opposite(dir));
        }

        for (int sel = 0; sel < ANGLE_REFINEMENT_MASKS.length; sel++) {
            long mask = VisibilityEncoding.EVERYTHING;

            if ((sel & 1) != 0) mask &= ~X_OPPOSITE_FACE_PAIRS;
            // MC189: сквозной проход по Y (низ↔верх) не убираем. Отсечение пустого высокого мира (TallView) пускает
            // обход по высоте только внутри столбцов с блоками: дальняя глыба выше/ниже камеры достижима лишь подъёмом
            // прямо по своему столбцу — без этой пары её передние секции не обходились (двойник астероида сквозь дыры).
            if ((sel & 4) != 0) mask &= ~Z_OPPOSITE_FACE_PAIRS;

            ANGLE_REFINEMENT_MASKS[sel] = mask;
        }
    }

    /** половина секции + выступ моделей + запас (как у Celeritas, GH#2132) */
    static final float CHUNK_SECTION_SIZE = 8.0f + 1.0f + 0.125f;

    private RenderSection[] queue = new RenderSection[256];
    private int tail;
    /** итог последнего обхода */
    public int visitedCount, visibleCount;

    public void ensureCapacity(int sections) {
        if (queue.length < sections + 1) queue = new RenderSection[sections + 1];
    }

    /**
     * Обход: camX/Y/Z — глаз камеры (мировые координаты клиента), секции мира по высоте [minSectionY, maxSectionY),
     * radius — дальность в секциях (для старта снаружи мира по высоте). frame — новое число на каждый обход.
     */
    public void findVisible(Visitor visitor, Graph graph, Frustum frustum, double camX, double camY, double camZ,
                            int minSectionY, int maxSectionY, int radius, boolean useOcclusionCulling, int frame) {
        this.tail = 0;
        this.visitedCount = 0;
        this.visibleCount = 0;

        int cx = floor16(camX), cy = floor16(camY), cz = floor16(camZ);

        if (cy < minSectionY) {
            // Below the world: seed the lowest plane with an incoming path from below.
            initOutsideWorldHeight(graph, frustum, cx, minSectionY, cz, radius, GraphDirectionSet.of(GraphDirection.DOWN), frame);
        } else if (cy >= maxSectionY) {
            // Above the world: seed the highest plane with an incoming path from above.
            initOutsideWorldHeight(graph, frustum, cx, maxSectionY - 1, cz, radius, GraphDirectionSet.of(GraphDirection.UP), frame);
        } else {
            RenderSection origin = graph.get(cx, cy, cz);
            if (origin == null) {
                // камера в секции вне кольца — обход без отсечения невидимого, от плоскости камеры
                initOutsideWorldHeight(graph, frustum, cx, cy, cz, radius,
                        GraphDirectionSet.of(GraphDirection.UP) | GraphDirectionSet.of(GraphDirection.DOWN), frame);
                useOcclusionCulling = false;
            } else {
                // The camera section is the root: visited immediately, its paths seed the search.
                origin.visitFrame = frame;
                origin.incoming = 0;
                visitedCount++;
                visibleCount++;
                visitor.visit(origin, true);
                int outgoing = useOcclusionCulling && origin.built
                        ? VisibilityEncoding.getConnections(origin.visibility) : GraphDirectionSet.ALL;
                for (int dir = 0; dir < GraphDirection.COUNT; dir++) {
                    if ((outgoing & (1 << dir)) != 0) {
                        visit(graph, origin.x + GraphDirection.X[dir], origin.y + GraphDirection.Y[dir], origin.z + GraphDirection.Z[dir],
                                INCOMING[dir], frame);
                    }
                }
            }
        }

        process(visitor, graph, frustum, camX, camY, camZ, cx, cy, cz, useOcclusionCulling, frame);
    }

    static int floor16(double v) {
        return ((int) Math.floor(v)) >> 4;
    }

    /**
     * Обход очереди: секция проверяется один раз, сообщается посетителю, и расширяется только видимая.
     * Связность выбирает возможные выходы, маска «от камеры» запрещает путь назад.
     */
    private void process(Visitor visitor, Graph graph, Frustum frustum, double camX, double camY, double camZ,
                         int camSX, int camSY, int camSZ, boolean useOcclusionCulling, int frame) {
        final int camAngleX = angleOrigin(camX);
        final int camAngleY = angleOrigin(camY);
        final int camAngleZ = angleOrigin(camZ);
        RenderSection[] queue = this.queue;
        int head = 0;

        while (head < tail) {
            RenderSection s = queue[head++];
            visitedCount++;
            boolean visible = isWithinFrustum(frustum, s.x, s.y, s.z);
            visitor.visit(s, visible);

            if (!visible) {
                continue;
            }
            visibleCount++;

            int connections;

            if (useOcclusionCulling) {
                connections = VisibilityEncoding.getConnections(
                        s.visibility & angleRefinementMask(camAngleX, camAngleY, camAngleZ, s.x, s.y, s.z), s.incoming);
            } else {
                connections = GraphDirectionSet.ALL;
            }

            // We can only traverse outwards from the centre of the search.
            connections &= getOutwardDirections(s.x, s.y, s.z, camSX, camSY, camSZ);

            while (connections != 0) {
                int dir = Integer.numberOfTrailingZeros(connections);
                connections &= connections - 1;
                visit(graph, s.x + GraphDirection.X[dir], s.y + GraphDirection.Y[dir], s.z + GraphDirection.Z[dir], INCOMING[dir], frame);
            }
            queue = this.queue; // мог вырасти
        }
    }

    /*
     * Enqueues a new section if it has not yet been visited this frame. Successive visits record the additional
     * incoming directions.
     */
    private void visit(Graph graph, int x, int y, int z, int incoming, int frame) {
        RenderSection n = graph.get(x, y, z);
        if (n == null || !graph.canEnter(n)) {
            return;
        }
        if (n.visitFrame != frame) {
            n.visitFrame = frame;
            n.incoming = 0;
            if (tail == queue.length) queue = java.util.Arrays.copyOf(queue, queue.length * 2);
            queue[tail++] = n;
        }
        n.incoming |= incoming;
    }

    // Allow movement only away from the camera on each axis. A coordinate
    // equal to the camera coordinate permits both directions on that axis.
    static int getOutwardDirections(int chunkX, int chunkY, int chunkZ, int camX, int camY, int camZ) {
        int planes = 0;

        planes |= chunkX <= camX ? 1 << GraphDirection.WEST : 0;
        planes |= chunkX >= camX ? 1 << GraphDirection.EAST : 0;

        planes |= chunkY <= camY ? 1 << GraphDirection.DOWN : 0;
        planes |= chunkY >= camY ? 1 << GraphDirection.UP : 0;

        planes |= chunkZ <= camZ ? 1 << GraphDirection.NORTH : 0;
        planes |= chunkZ >= camZ ? 1 << GraphDirection.SOUTH : 0;

        return planes;
    }

    // Camera coordinate in the fixed-point section space the angle refinement compares in.
    private static int angleOrigin(double blockCoordinate) {
        return (int) Math.round(blockCoordinate * (1 << ANGLE_SHIFT) / 16.0) - (1 << (ANGLE_SHIFT - 1));
    }

    /** Убрать сквозную связность по осям, не главным в направлении от камеры к секции. */
    static long angleRefinementMask(int camAngleX, int camAngleY, int camAngleZ, int chunkX, int chunkY, int chunkZ) {
        int dx = Math.abs((chunkX << ANGLE_SHIFT) - camAngleX);
        int dy = Math.abs((chunkY << ANGLE_SHIFT) - camAngleY);
        int dz = Math.abs((chunkZ << ANGLE_SHIFT) - camAngleZ);

        int sel = ((dx - Math.max(dy, dz)) >>> 31)
                | (((dy - Math.max(dx, dz)) >>> 31) << 1)
                | (((dz - Math.max(dx, dy)) >>> 31) << 2);

        return ANGLE_REFINEMENT_MASKS[sel];
    }

    /** Секция с запасом против пирамиды видимости. */
    public static boolean isWithinFrustum(Frustum frustum, int chunkX, int chunkY, int chunkZ) {
        double cx = (chunkX << 4) + 8, cy = (chunkY << 4) + 8, cz = (chunkZ << 4) + 8;
        double h = CHUNK_SECTION_SIZE;
        return frustum.isBoxVisible(cx - h, cy - h, cz - h, cx + h, cy + h, cz + h);
    }

    /**
     * Камера снаружи мира по высоте: старт со слоя height ромбом от камеры (как у Celeritas — сначала ближние),
     * каждой секции даётся входящая сторона direction.
     */
    private void initOutsideWorldHeight(Graph graph, Frustum frustum, int ox, int height, int oz, int radius, int direction, int frame) {
        tryVisitNode(graph, frustum, ox, height, oz, direction, frame);

        for (int layer = 1; layer <= radius; layer++) {
            for (int z = -layer; z < layer; z++) {
                int x = Math.abs(z) - layer;
                tryVisitNode(graph, frustum, ox + x, height, oz + z, direction, frame);
            }

            for (int z = layer; z > -layer; z--) {
                int x = layer - Math.abs(z);
                tryVisitNode(graph, frustum, ox + x, height, oz + z, direction, frame);
            }
        }

        for (int layer = radius + 1; layer <= 2 * radius; layer++) {
            int l = layer - radius;

            for (int z = -radius; z <= -l; z++) {
                int x = -z - layer;
                tryVisitNode(graph, frustum, ox + x, height, oz + z, direction, frame);
            }

            for (int z = l; z <= radius; z++) {
                int x = z - layer;
                tryVisitNode(graph, frustum, ox + x, height, oz + z, direction, frame);
            }

            for (int z = radius; z >= l; z--) {
                int x = layer - z;
                tryVisitNode(graph, frustum, ox + x, height, oz + z, direction, frame);
            }

            for (int z = -l; z >= -radius; z--) {
                int x = layer + z;
                tryVisitNode(graph, frustum, ox + x, height, oz + z, direction, frame);
            }
        }
    }

    private void tryVisitNode(Graph graph, Frustum frustum, int x, int y, int z, int direction, int frame) {
        RenderSection n = graph.get(x, y, z);
        if (n == null || !graph.canEnter(n) || !isWithinFrustum(frustum, x, y, z)) {
            return;
        }
        visit(graph, x, y, z, direction, frame);
    }
}
