package krxoid.memories.openbackrooms.world.generation;

import krxoid.memories.openbackrooms.world.*;
import krxoid.memories.openbackrooms.world.geometry.*;

public final class TerrainGenerator {

    private TerrainGenerator() {}

    public static Mesh generate(
            World world,
            RegionCoordinate region,
            ChunkCoordinate chunk
    ) {
        if (chunk.y() != 0) {
            throw new IllegalArgumentException(
                    "Surface terrain generation currently supports Y=0 chunks"
            );
        }

        WorldConfig config = world.config();

        double chunkSize = config.chunkSize();

        double originX =
                region.x() * config.regionSize()
                        + chunk.x() * chunkSize;

        double originZ =
                region.z() * config.regionSize()
                        + chunk.z() * chunkSize;

        long seed = config.seed();

        return GeometryGenerator.terrain(
                (float) chunkSize,
                (float) chunkSize,
                64,
                originX,
                originZ,
                (x, z) -> FractalNoise.sample(
                        seed,
                        x * 0.025,
                        z * 0.025,
                        5,
                        0.5,
                        2.0
                ) * 12.0
        );
    }
}