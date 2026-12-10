package krxoid.memories.openbackrooms.world;

import krxoid.memories.openbackrooms.world.generation.TerrainGenerator;
import krxoid.memories.openbackrooms.world.geometry.Mesh;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TerrainGeneratorTest {

    private World createWorld() {
        return new World(new WorldConfig(12345L, 240.0, 16));
    }

    @Test
    void generatesExpectedGeometry() {
        World world = createWorld();

        Mesh mesh = TerrainGenerator.generate(
                world,
                new RegionCoordinate(0, 0, 0),
                new ChunkCoordinate(0, 0, 0)
        );

        assertEquals(4225, mesh.vertices().size());
        assertEquals(24576, mesh.indices().length);
    }

    @Test
    void generatesDeterministicTerrain() {
        World world = createWorld();

        Mesh first = TerrainGenerator.generate(
                world,
                new RegionCoordinate(0, 0, 0),
                new ChunkCoordinate(0, 0, 0)
        );

        Mesh second = TerrainGenerator.generate(
                world,
                new RegionCoordinate(0, 0, 0),
                new ChunkCoordinate(0, 0, 0)
        );

        assertEquals(first.vertices(), second.vertices());
        assertArrayEquals(first.indices(), second.indices());
    }

    @Test
    void rejectsUnsupportedVerticalChunks() {
        assertThrows(IllegalArgumentException.class,
                () -> TerrainGenerator.generate(
                        createWorld(),
                        new RegionCoordinate(0, 0, 0),
                        new ChunkCoordinate(0, 1, 0)
                ));
    }
}
