
package krxoid.memories.openbackrooms.world.generation;

import krxoid.memories.openbackrooms.world.*;
import krxoid.memories.openbackrooms.world.geometry.*;

import org.joml.Vector2f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

public final class TerrainGenerator {

    private static final double CELL_SIZE = 2.0;
    private static final double CEILING_TILE_SIZE = 0.5;
    private static final int LIGHT_TILE_INTERVAL = 4;
    private static final float LIGHT_PANEL_SIZE = 0.42f;

    private static final Material LIGHT_PANEL = new Material(
            0.92f, 0.91f, 0.84f,
            0.25f, 0.0f,
            1.0f, 0.94f, 0.78f,
            5.0f
    );
    private static final float WALL_HEIGHT = 3.2f;
    private static final float DOOR_HEIGHT = 2.2f;
    private static final float DOOR_WIDTH = 1.0f;

    private static final int OPEN = 0;
    private static final int WALL = 1;
    private static final int DOOR = 2;

    private TerrainGenerator() {}

    /**
     * Compatibility entry point for callers that only need geometry.
     */
    public static Mesh generate(
            World world,
            RegionCoordinate region,
            ChunkCoordinate chunk
    ) {
        return generateChunk(world, region, chunk).mesh();
    }

    /**
     * Generates chunk geometry and its independently managed area lights.
     */
    public static GeneratedChunk generateChunk(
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

        if (Math.abs(chunkSize / CELL_SIZE
                - Math.rint(chunkSize / CELL_SIZE)) > 1e-9
                || Math.abs(regionSize / CELL_SIZE
                - Math.rint(regionSize / CELL_SIZE)) > 1e-9
                || Math.abs(chunkSize / CEILING_TILE_SIZE
                - Math.rint(chunkSize / CEILING_TILE_SIZE)) > 1e-9
                || Math.abs(regionSize / CEILING_TILE_SIZE
                - Math.rint(regionSize / CEILING_TILE_SIZE)) > 1e-9) {
            throw new IllegalArgumentException(
                    "Region and chunk dimensions must align to ceiling tiles"
            );
        }

        double originX =
                region.x() * regionSize + chunk.x() * chunkSize;

        double originZ =
                region.z() * regionSize + chunk.z() * chunkSize;

        long startX = alignedCellCoordinate(originX);
        long startZ = alignedCellCoordinate(originZ);

        long startTileX = alignedTileCoordinate(originX);
        long startTileZ = alignedTileCoordinate(originZ);

        int cells = (int) (chunkSize / CELL_SIZE);

        MeshBuilder builder = new MeshBuilder();
        List<AreaLight> lights = new ArrayList<>();

        generateSurfaces(
                builder,
                lights,
                startTileX,
                startTileZ,
                cells
        );

        generateWalls(builder, config.seed(), startX, startZ, cells);

        return new GeneratedChunk(builder.build(), lights);
    }

    private static long alignedTileCoordinate(double position) {
        double coordinate = position / CEILING_TILE_SIZE;
        long rounded = Math.round(coordinate);

        if (Math.abs(coordinate - rounded) > 1e-7) {
            throw new IllegalArgumentException(
                    "Chunk origin does not align to ceiling tiles"
            );
        }

        return rounded;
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
            List<AreaLight> lights,
            long startTileX,
            long startTileZ,
            int cells
    ) {
        int tilesPerAxis = (int) (CELL_SIZE / CEILING_TILE_SIZE) * cells;
        float tileSize = (float) CEILING_TILE_SIZE;
        float halfPanel = LIGHT_PANEL_SIZE * 0.5f;

        for (int z = 0; z < cells; z++) {
            for (int x = 0; x < cells; x++) {
                float x0 = x * (float) CELL_SIZE;
                float z0 = z * (float) CELL_SIZE;
                float x1 = x0 + (float) CELL_SIZE;
                float z1 = z0 + (float) CELL_SIZE;

                // Carpet floor.
                builder.material(Material.CARPET);
                quad(
                        builder,
                        new Vector3f(x0, 0, z0),
                        new Vector3f(x0, 0, z1),
                        new Vector3f(x1, 0, z1),
                        new Vector3f(x1, 0, z0),
                        new Vector3f(0, 1, 0)
                );
            }
        }

        // Globally aligned suspended ceiling grid.
        for (int tz = 0; tz < tilesPerAxis; tz++) {
            for (int tx = 0; tx < tilesPerAxis; tx++) {
                long globalTileX = startTileX + tx;
                long globalTileZ = startTileZ + tz;

                float x0 = tx * tileSize;
                float z0 = tz * tileSize;
                float x1 = x0 + tileSize;
                float z1 = z0 + tileSize;

                boolean lightTile =
                        Math.floorMod(globalTileX, LIGHT_TILE_INTERVAL)
                                == LIGHT_TILE_INTERVAL / 2
                        && Math.floorMod(globalTileZ, LIGHT_TILE_INTERVAL)
                                == LIGHT_TILE_INTERVAL / 2;

                if (lightTile) {
                    float centerX = (x0 + x1) * 0.5f;
                    float centerZ = (z0 + z1) * 0.5f;

                    // Recessed square luminous panel, slightly below the tiles.
                    builder.material(LIGHT_PANEL);
                    quad(
                            builder,
                            new Vector3f(centerX - halfPanel, WALL_HEIGHT - 0.005f,
                                    centerZ - halfPanel),
                            new Vector3f(centerX + halfPanel, WALL_HEIGHT - 0.005f,
                                    centerZ - halfPanel),
                            new Vector3f(centerX + halfPanel, WALL_HEIGHT - 0.005f,
                                    centerZ + halfPanel),
                            new Vector3f(centerX - halfPanel, WALL_HEIGHT - 0.005f,
                                    centerZ + halfPanel),
                            new Vector3f(0, -1, 0)
                    );

                    // The emitter faces down into the room.
                    lights.add(new AreaLight(
                            new Vector3f(centerX, WALL_HEIGHT - 0.055f, centerZ),
                            new Vector3f(halfPanel * 0.9f, 0, 0),
                            new Vector3f(0, 0, halfPanel * 0.9f),
                            new Vector3f(22.0f, 20.0f, 16.0f)
                    ));
                } else {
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
