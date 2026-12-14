
package krxoid.memories.openbackrooms.renderer;

import krxoid.memories.openbackrooms.world.geometry.Material;
import krxoid.memories.openbackrooms.world.geometry.Mesh;
import krxoid.memories.openbackrooms.world.geometry.MeshBuilder;
import org.joml.Vector2f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class GeometryArenaTest {

    private Mesh createMesh() {
        MeshBuilder builder = new MeshBuilder();
        builder.material(Material.DEFAULT);

        builder.vertex(new Vector3f(0, 0, 0), new Vector3f(0, 1, 0), new Vector2f(0, 0));
        builder.vertex(new Vector3f(1, 0, 0), new Vector3f(0, 1, 0), new Vector2f(1, 0));
        builder.vertex(new Vector3f(0, 0, 1), new Vector3f(0, 1, 0), new Vector2f(0, 1));

        builder.triangle(0, 1, 2, Material.DEFAULT);
        return builder.build();
    }

    @Test
    void allocatesGeometryForChunk() {
        GeometryArena arena = new GeometryArena(100, 300, 100, 20, 4);
        UUID chunkId = UUID.randomUUID();

        GeometryAllocation allocation = arena.allocate(chunkId, createMesh());

        assertEquals(3, allocation.vertexCount());
        assertEquals(3, allocation.indexCount());
        assertEquals(1, allocation.triangleCount());
        assertEquals(1, arena.residentChunkCount());
    }

    @Test
    void rejectsDuplicateChunkAllocation() {
        GeometryArena arena = new GeometryArena(100, 300, 100, 20, 4);
        UUID chunkId = UUID.randomUUID();

        arena.allocate(chunkId, createMesh());

        assertThrows(
                IllegalStateException.class,
                () -> arena.allocate(chunkId, createMesh())
        );
    }

    @Test
    void releasesChunkAllocation() {
        GeometryArena arena = new GeometryArena(100, 300, 100, 20, 4);
        UUID chunkId = UUID.randomUUID();

        arena.allocate(chunkId, createMesh());
        arena.release(chunkId);

        assertNull(arena.allocation(chunkId));
        assertEquals(0, arena.residentChunkCount());
    }

    @Test
    void reusesReleasedAllocation() {
        GeometryArena arena = new GeometryArena(100, 300, 100, 20, 4);

        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        GeometryAllocation original = arena.allocate(first, createMesh());
        arena.release(first);

        GeometryAllocation reused = arena.allocate(second, createMesh());

        assertEquals(original.vertexOffset(), reused.vertexOffset());
        assertEquals(original.indexOffset(), reused.indexOffset());
    }
}
