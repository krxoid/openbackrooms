
package krxoid.memories.openbackrooms.world.geometry;

import java.util.ArrayList;
import java.util.List;

public final class Bvh {

    public static final int MAX_TRIANGLES_PER_LEAF = 4;

    private final List<BvhNode> nodes;
    private final int[] triangleIndices;

    private Bvh(List<BvhNode> nodes, int[] triangleIndices) {
        this.nodes = List.copyOf(nodes);
        this.triangleIndices = triangleIndices.clone();
    }

    public static Bvh build(Mesh mesh) {
        if (mesh == null) {
            throw new IllegalArgumentException("Mesh cannot be null");
        }

        List<Vertex> vertices = mesh.vertices();
        int[] indices = mesh.indices();

        int triangleCount = indices.length / 3;

        if (triangleCount == 0) {
            throw new IllegalArgumentException(
                    "Cannot build a BVH for an empty mesh"
            );
        }

        for (int i = 0; i < vertices.size(); i++) {
            Vertex vertex = vertices.get(i);

            if (vertex == null || vertex.position() == null) {
                throw new IllegalArgumentException(
                        "Invalid vertex at index " + i
                );
            }

            float x = vertex.position().x;
            float y = vertex.position().y;
            float z = vertex.position().z;

            if (!Float.isFinite(x) ||
                    !Float.isFinite(y) ||
                    !Float.isFinite(z)) {
                throw new IllegalArgumentException(
                        "Non-finite vertex position at index " + i
                );
            }
        }

        Aabb[] triangleBounds = new Aabb[triangleCount];

        for (int i = 0; i < triangleCount; i++) {
            Vertex a = vertices.get(indices[i * 3]);
            Vertex b = vertices.get(indices[i * 3 + 1]);
            Vertex c = vertices.get(indices[i * 3 + 2]);

            triangleBounds[i] = Aabb.triangle(a, b, c);
        }

        int[] triangleOrder = new int[triangleCount];

        for (int i = 0; i < triangleCount; i++) {
            triangleOrder[i] = i;
        }

        Builder builder = new Builder(triangleBounds, triangleOrder);
        builder.buildNode(0, triangleCount);

        return new Bvh(builder.finish(), triangleOrder);
    }

    public List<BvhNode> nodes() {
        return nodes;
    }

    public BvhNode root() {
        return nodes.get(0);
    }

    public int[] triangleIndices() {
        return triangleIndices.clone();
    }

    public int nodeCount() {
        return nodes.size();
    }

    public int triangleCount() {
        return triangleIndices.length;
    }

    private static final class Builder {

        private final Aabb[] triangleBounds;
        private final int[] triangleOrder;
        private final List<MutableNode> nodes = new ArrayList<>();

        private Builder(Aabb[] triangleBounds, int[] triangleOrder) {
            this.triangleBounds = triangleBounds;
            this.triangleOrder = triangleOrder;
        }

        private int buildNode(int start, int end) {
            int count = end - start;

            Aabb bounds = triangleBounds[triangleOrder[start]];
            Aabb centroidBounds = centroidBounds(triangleOrder[start]);

            for (int i = start + 1; i < end; i++) {
                int triangle = triangleOrder[i];

                bounds = bounds.union(triangleBounds[triangle]);
                centroidBounds = centroidBounds.union(
                        centroidBounds(triangle)
                );
            }

            int nodeIndex = nodes.size();
            MutableNode node = new MutableNode(bounds);
            nodes.add(node);

            if (count <= MAX_TRIANGLES_PER_LEAF) {
                node.firstTriangle = start;
                node.triangleCount = count;
                return nodeIndex;
            }

            int axis = longestAxis(centroidBounds);

            sort(start, end - 1, axis);

            int middle = start + count / 2;

            node.leftChild = buildNode(start, middle);
            node.rightChild = buildNode(middle, end);

            return nodeIndex;
        }

        private Aabb centroidBounds(int triangle) {
            Aabb bounds = triangleBounds[triangle];

            float x = bounds.centroid(0);
            float y = bounds.centroid(1);
            float z = bounds.centroid(2);

            return new Aabb(x, y, z, x, y, z);
        }

        private int longestAxis(Aabb bounds) {
            float x = bounds.extent(0);
            float y = bounds.extent(1);
            float z = bounds.extent(2);

            if (x >= y && x >= z) {
                return 0;
            }

            return y >= z ? 1 : 2;
        }

        private void sort(int low, int high, int axis) {
            int i = low;
            int j = high;

            float pivot = centroid(
                    triangleOrder[low + (high - low) / 2],
                    axis
            );

            while (i <= j) {
                while (i <= high &&
                        compare(triangleOrder[i], pivot, axis) < 0) {
                    i++;
                }

                while (j >= low &&
                        compare(triangleOrder[j], pivot, axis) > 0) {
                    j--;
                }

                if (i <= j) {
                    int temporary = triangleOrder[i];
                    triangleOrder[i] = triangleOrder[j];
                    triangleOrder[j] = temporary;

                    i++;
                    j--;
                }
            }

            if (low < j) {
                sort(low, j, axis);
            }

            if (i < high) {
                sort(i, high, axis);
            }
        }

        private int compare(int triangle, float pivot, int axis) {
            return Float.compare(centroid(triangle, axis), pivot);
        }

        private float centroid(int triangle, int axis) {
            return triangleBounds[triangle].centroid(axis);
        }

        private List<BvhNode> finish() {
            List<BvhNode> result = new ArrayList<>(nodes.size());

            for (MutableNode node : nodes) {
                result.add(new BvhNode(
                        node.bounds,
                        node.leftChild,
                        node.rightChild,
                        node.firstTriangle,
                        node.triangleCount
                ));
            }

            return result;
        }
    }

    private static final class MutableNode {

        private final Aabb bounds;

        private int leftChild = -1;
        private int rightChild = -1;

        private int firstTriangle = -1;
        private int triangleCount;

        private MutableNode(Aabb bounds) {
            this.bounds = bounds;
        }
    }
}
