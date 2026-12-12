
package krxoid.memories.openbackrooms.world;

import krxoid.memories.openbackrooms.world.generation.TerrainGenerator;
import krxoid.memories.openbackrooms.world.geometry.Mesh;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TerrainGeneratorTest {

    private World createWorld(long seed) {
        return new World(new WorldConfig(seed, 240.0, 16));
    }

    private Mesh generate(World world, int x, int z) {
        return TerrainGenerator.generate(
                world,
                new RegionCoordinate(0, 0, 0),
                new ChunkCoordinate(x, 0, z)
        );
    }

    @Test
    void generatesArchitecturalGeometry() {
        Mesh mesh = generate(createWorld(12345L), 0, 0);

        assertFalse(mesh.vertices().isEmpty());
        assertTrue(mesh.indices().length > 0);
        assertEquals(
                mesh.indices().length / 3,
                mesh.triangleMaterialIndices().length
        );
    }

    @Test
    void generatesDeterministicArchitecture() {
        World world = createWorld(12345L);

        Mesh first = generate(world, 0, 0);
        Mesh second = generate(world, 0, 0);

        assertEquals(first.vertices(), second.vertices());
        assertArrayEquals(first.indices(), second.indices());
        assertArrayEquals(
                first.triangleMaterialIndices(),
                second.triangleMaterialIndices()
        );
    }

    @Test
    void differentSeedsProduceDifferentArchitecture() {
        Mesh first = generate(createWorld(12345L), 0, 0);
        Mesh second = generate(createWorld(54321L), 0, 0);

        assertNotEquals(first.vertices(), second.vertices());
    }

    @Test
    void supportsAdjacentChunks() {
        World world = createWorld(12345L);

        Mesh first = generate(world, 0, 0);
        Mesh second = generate(world, 1, 0);

        assertFalse(first.vertices().isEmpty());
        assertFalse(second.vertices().isEmpty());
    }

    @Test
    void rejectsUnsupportedVerticalChunks() {
        assertThrows(
                IllegalArgumentException.class,
                () -> TerrainGenerator.generate(
                        createWorld(12345L),
                        new RegionCoordinate(0, 0, 0),
                        new ChunkCoordinate(0, 1, 0)
                )
        );
    }
}
