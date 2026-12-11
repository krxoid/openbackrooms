
package krxoid.memories.openbackrooms.world.geometry;

import org.joml.Vector2f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BvhTest {

    @Test
    void singleTriangleProducesOneLeaf() {
        Bvh bvh = Bvh.build(mesh(1));

        assertEquals(1, bvh.nodeCount());
        assertTrue(bvh.root().isLeaf());
        assertEquals(1, bvh.root().triangleCount());
        assertEquals(1, bvh.triangleCount());
    }

    @Test
    void largeMeshProducesMultipleNodes() {
        Bvh bvh = Bvh.build(mesh(10));

        assertTrue(bvh.nodeCount() > 1);
        assertEquals(10, bvh.triangleCount());
    }

    @Test
    void everyTriangleAppearsExactlyOnce() {
        int triangleCount = 37;
        Bvh bvh = Bvh.build(mesh(triangleCount));

        int[] references = bvh.triangleIndices();
        boolean[] visited = new boolean[triangleCount];

        assertEquals(triangleCount, references.length);

        for (int triangle : references) {
            assertTrue(triangle >= 0 && triangle < triangleCount);
            assertFalse(visited[triangle]);
            visited[triangle] = true;
        }

        for (boolean present : visited) {
            assertTrue(present);
        }
    }

    @Test
    void leafCapacityIsRespected() {
        Bvh bvh = Bvh.build(mesh(31));

        for (BvhNode node : bvh.nodes()) {
            if (node.isLeaf()) {
                assertTrue(
                        node.triangleCount() <= Bvh.MAX_TRIANGLES_PER_LEAF
                );
            }
        }
    }

    @Test
    void parentBoundsContainChildBounds() {
        Bvh bvh = Bvh.build(mesh(20));

        for (BvhNode node : bvh.nodes()) {
            if (node.isLeaf()) {
                continue;
            }

            Aabb parent = node.bounds();
            Aabb left = bvh.nodes().get(node.leftChild()).bounds();
            Aabb right = bvh.nodes().get(node.rightChild()).bounds();

            assertContains(parent, left);
            assertContains(parent, right);
        }
    }

    @Test
    void identicalCentroidsStillBuildValidHierarchy() {
        Bvh bvh = Bvh.build(identicalCentroidMesh(12));

        assertEquals(12, bvh.triangleCount());
        assertTrue(bvh.nodeCount() > 1);
    }

    @Test
    void emptyMeshIsRejected() {
        Mesh mesh = new Mesh(List.of(), new int[0]);

        assertThrows(
                IllegalArgumentException.class,
                () -> Bvh.build(mesh)
        );
    }

    @Test
    void nonFinitePositionIsRejected() {
        Vertex invalid = new Vertex(
                new Vector3f(Float.NaN, 0, 0),
                new Vector3f(0, 1, 0),
                new Vector2f()
        );

        Mesh mesh = new Mesh(
                List.of(
                        invalid,
                        vertex(1, 0, 0),
                        vertex(0, 1, 0)
                ),
                new int[]{0, 1, 2}
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> Bvh.build(mesh)
        );
    }

    @Test
    void triangleReferencesAreDefensivelyCopied() {
        Bvh bvh = Bvh.build(mesh(5));

        int[] references = bvh.triangleIndices();
        references[0] = -100;

        assertNotEquals(-100, bvh.triangleIndices()[0]);
    }

    private static void assertContains(Aabb outer, Aabb inner) {
        assertTrue(outer.minX() <= inner.minX());
        assertTrue(outer.minY() <= inner.minY());
        assertTrue(outer.minZ() <= inner.minZ());

        assertTrue(outer.maxX() >= inner.maxX());
        assertTrue(outer.maxY() >= inner.maxY());
        assertTrue(outer.maxZ() >= inner.maxZ());
    }

    private static Mesh mesh(int triangleCount) {
        List<Vertex> vertices = new ArrayList<>();
        int[] indices = new int[triangleCount * 3];

        for (int i = 0; i < triangleCount; i++) {
            float x = i * 3.0f;

            int base = vertices.size();

            vertices.add(vertex(x, 0, 0));
            vertices.add(vertex(x + 1, 0, 0));
            vertices.add(vertex(x, 1, 0));

            indices[i * 3] = base;
            indices[i * 3 + 1] = base + 1;
            indices[i * 3 + 2] = base + 2;
        }

        return new Mesh(vertices, indices);
    }

    private static Mesh identicalCentroidMesh(int triangleCount) {
        List<Vertex> vertices = new ArrayList<>();
        int[] indices = new int[triangleCount * 3];

        for (int i = 0; i < triangleCount; i++) {
            int base = vertices.size();

            vertices.add(vertex(-1, -1, 0));
            vertices.add(vertex(1, -1, 0));
            vertices.add(vertex(0, 2, 0));

            indices[i * 3] = base;
            indices[i * 3 + 1] = base + 1;
            indices[i * 3 + 2] = base + 2;
        }

        return new Mesh(vertices, indices);
    }

    private static Vertex vertex(float x, float y, float z) {
        return new Vertex(
                new Vector3f(x, y, z),
                new Vector3f(0, 1, 0),
                new Vector2f()
        );
    }
}
