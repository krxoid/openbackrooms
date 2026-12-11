
package krxoid.memories.openbackrooms.world.geometry;

public record BvhNode(
        Aabb bounds,
        int leftChild,
        int rightChild,
        int firstTriangle,
        int triangleCount
) {
    public BvhNode {
        if (bounds == null) {
            throw new IllegalArgumentException("Node bounds cannot be null");
        }

        if (triangleCount < 0) {
            throw new IllegalArgumentException("Negative triangle count");
        }

        if (triangleCount > 0) {
            if (leftChild != -1 || rightChild != -1) {
                throw new IllegalArgumentException(
                        "Leaf nodes cannot have children"
                );
            }

            if (firstTriangle < 0) {
                throw new IllegalArgumentException(
                        "Leaf triangle offset cannot be negative"
                );
            }
        } else {
            if (firstTriangle != -1) {
                throw new IllegalArgumentException(
                        "Internal nodes cannot reference triangles"
                );
            }

            if (leftChild < 0 || rightChild < 0 ||
                    leftChild == rightChild) {
                throw new IllegalArgumentException(
                        "Internal nodes must have two distinct children"
                );
            }
        }
    }

    public boolean isLeaf() {
        return triangleCount > 0;
    }
}
