
package krxoid.memories.openbackrooms.world.generation;

import krxoid.memories.openbackrooms.world.*;
import krxoid.memories.openbackrooms.world.geometry.*;

import org.joml.Vector2f;
import org.joml.Vector3f;

public final class TerrainGenerator {

    private static final double CELL_SIZE = 2.0;
    private static final float WALL_HEIGHT = 3.2f;
    private static final float DOOR_HEIGHT = 2.2f;
    private static final float DOOR_WIDTH = 1.0f;

    private static final int OPEN = 0;
    private static final int WALL = 1;
    private static final int DOOR = 2;

    private TerrainGenerator() {}

    public static Mesh generate(
            World world,
            RegionCoordinate region,
            ChunkCoordinate chunk
    ) {
        if (chunk.y() != 0 || region.y() != 0) {
            throw new IllegalArgumentException(
                    "Architectural generation currently supports Y=0"
            );
        }

        WorldConfig config = world.config();

        double chunkSize = config.chunkSize();
        double regionSize = config.regionSize();

        if (config.chunkSize() % CELL_SIZE != 0 ||
                Math.abs(regionSize / CELL_SIZE
                        - Math.rint(regionSize / CELL_SIZE)) > 1e-9) {
            throw new IllegalArgumentException(
                    "Region and chunk dimensions must align to 2m cells"
            );
        }

        double originX =
                region.x() * regionSize + chunk.x() * chunkSize;

        double originZ =
                region.z() * regionSize + chunk.z() * chunkSize;

        long startX = alignedCellCoordinate(originX);
        long startZ = alignedCellCoordinate(originZ);

        int cells = (int) (chunkSize / CELL_SIZE);

        MeshBuilder builder = new MeshBuilder();

        generateSurfaces(builder, cells);
        generateWalls(builder, config.seed(), startX, startZ, cells);

        return builder.build();
    }

    private static long alignedCellCoordinate(double position) {
        double coordinate = position / CELL_SIZE;
        long rounded = Math.round(coordinate);

        if (Math.abs(coordinate - rounded) > 1e-7) {
            throw new IllegalArgumentException(
                    "Chunk origin does not align to architectural cells"
            );
        }

        return rounded;
    }

    private static void generateSurfaces(
            MeshBuilder builder,
            int cells
    ) {
        for (int z = 0; z < cells; z++) {
            for (int x = 0; x < cells; x++) {
                float x0 = x * (float) CELL_SIZE;
                float z0 = z * (float) CELL_SIZE;
                float x1 = x0 + (float) CELL_SIZE;
                float z1 = z0 + (float) CELL_SIZE;

                // Carpet floor, normal pointing upward.
                builder.material(Material.CARPET);

                quad(
                        builder,
                        new Vector3f(x0, 0, z0),
                        new Vector3f(x0, 0, z1),
                        new Vector3f(x1, 0, z1),
                        new Vector3f(x1, 0, z0),
                        new Vector3f(0, 1, 0)
                );

                // Ceiling, normal pointing downward.
                builder.material(Material.CEILING);

                quad(
                        builder,
                        new Vector3f(x0, WALL_HEIGHT, z0),
                        new Vector3f(x1, WALL_HEIGHT, z0),
                        new Vector3f(x1, WALL_HEIGHT, z1),
                        new Vector3f(x0, WALL_HEIGHT, z1),
                        new Vector3f(0, -1, 0)
                );
            }
        }
    }

    private static void generateWalls(
            MeshBuilder builder,
            long seed,
            long startX,
            long startZ,
            int cells
    ) {
        builder.material(Material.WALLPAPER);

        for (int z = 0; z < cells; z++) {
            for (int x = 0; x < cells; x++) {

                long gx = startX + x;
                long gz = startZ + z;

                // East edge: vertical grid line.
                int east = edgeType(seed, gx + 1, gz, 0);

                if (east != OPEN) {
                    generateVerticalEdge(
                            builder,
                            (x + 1) * (float) CELL_SIZE,
                            z * (float) CELL_SIZE,
                            east
                    );
                }

                // South edge: horizontal grid line.
                int south = edgeType(seed, gx, gz + 1, 1);

                if (south != OPEN) {
                    generateHorizontalEdge(
                            builder,
                            x * (float) CELL_SIZE,
                            (z + 1) * (float) CELL_SIZE,
                            south
                    );
                }
            }
        }

        /*
         * Edge ownership:
         * Every edge belongs to the cell on its west or north side.
         * This chunk generates its east and south edges.
         * Its west and north edges are generated by neighboring chunks.
         *
         * This prevents duplicate geometry at chunk boundaries.
         */
    }

    private static int edgeType(
            long seed,
            long x,
            long z,
            int orientation
    ) {
        long hash = seed;

        hash ^= x * 0x9E3779B97F4A7C15L;
        hash = Long.rotateLeft(hash, 27);

        hash ^= z * 0xC2B2AE3D27D4EB4FL;
        hash = Long.rotateLeft(hash, 31);

        hash ^= orientation * 0x165667B19E3779F9L;

        hash ^= hash >>> 30;
        hash *= 0xBF58476D1CE4E5B9L;
        hash ^= hash >>> 27;
        hash *= 0x94D049BB133111EBL;
        hash ^= hash >>> 31;

        double value = (hash >>> 11) * 0x1.0p-53;

        if (value < 0.20) {
            return WALL;
        }

        if (value < 0.29) {
            return DOOR;
        }

        return OPEN;
    }

    private static void generateVerticalEdge(
            MeshBuilder builder,
            float x,
            float z,
            int type
    ) {
        float cell = (float) CELL_SIZE;

        if (type == WALL) {
            verticalQuad(
                    builder, x, z, z + cell,
                    0, WALL_HEIGHT
            );
            return;
        }

        float sideWidth = (cell - DOOR_WIDTH) * 0.5f;

        // Left door jamb.
        verticalQuad(
                builder, x, z, z + sideWidth,
                0, WALL_HEIGHT
        );

        // Right door jamb.
        verticalQuad(
                builder, x, z + sideWidth + DOOR_WIDTH, z + cell,
                0, WALL_HEIGHT
        );

        // Door lintel.
        verticalQuad(
                builder, x, z + sideWidth,
                z + sideWidth + DOOR_WIDTH,
                DOOR_HEIGHT, WALL_HEIGHT
        );
    }

    private static void generateHorizontalEdge(
            MeshBuilder builder,
            float x,
            float z,
            int type
    ) {
        float cell = (float) CELL_SIZE;

        if (type == WALL) {
            horizontalQuad(
                    builder, x, x + cell, z,
                    0, WALL_HEIGHT
            );
            return;
        }

        float sideWidth = (cell - DOOR_WIDTH) * 0.5f;

        horizontalQuad(
                builder, x, x + sideWidth, z,
                0, WALL_HEIGHT
        );

        horizontalQuad(
                builder,
                x + sideWidth + DOOR_WIDTH,
                x + cell,
                z,
                0, WALL_HEIGHT
        );

        horizontalQuad(
                builder,
                x + sideWidth,
                x + sideWidth + DOOR_WIDTH,
                z,
                DOOR_HEIGHT,
                WALL_HEIGHT
        );
    }

    private static void verticalQuad(
            MeshBuilder builder,
            float x,
            float z0,
            float z1,
            float y0,
            float y1
    ) {
        quad(
                builder,
                new Vector3f(x, y0, z0),
                new Vector3f(x, y1, z0),
                new Vector3f(x, y1, z1),
                new Vector3f(x, y0, z1),
                new Vector3f(1, 0, 0)
        );
    }

    private static void horizontalQuad(
            MeshBuilder builder,
            float x0,
            float x1,
            float z,
            float y0,
            float y1
    ) {
        quad(
                builder,
                new Vector3f(x0, y0, z),
                new Vector3f(x1, y0, z),
                new Vector3f(x1, y1, z),
                new Vector3f(x0, y1, z),
                new Vector3f(0, 0, -1)
        );
    }

    private static void quad(
            MeshBuilder builder,
            Vector3f a,
            Vector3f b,
            Vector3f c,
            Vector3f d,
            Vector3f normal
    ) {
        int first = builder.vertexCount();

        builder.vertex(a, normal, new Vector2f(0, 0));
        builder.vertex(b, normal, new Vector2f(0, 1));
        builder.vertex(c, normal, new Vector2f(1, 1));
        builder.vertex(d, normal, new Vector2f(1, 0));

        builder.triangle(first, first + 1, first + 2);
        builder.triangle(first, first + 2, first + 3);
    }
}
