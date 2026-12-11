
package krxoid.memories.openbackrooms.world.geometry;

public record Aabb(
        float minX, float minY, float minZ,
        float maxX, float maxY, float maxZ
) {
    public Aabb {
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("Invalid AABB bounds");
        }
    }

    public static Aabb triangle(Vertex a, Vertex b, Vertex c) {
        return new Aabb(
                Math.min(a.position().x, Math.min(b.position().x, c.position().x)),
                Math.min(a.position().y, Math.min(b.position().y, c.position().y)),
                Math.min(a.position().z, Math.min(b.position().z, c.position().z)),
                Math.max(a.position().x, Math.max(b.position().x, c.position().x)),
                Math.max(a.position().y, Math.max(b.position().y, c.position().y)),
                Math.max(a.position().z, Math.max(b.position().z, c.position().z))
        );
    }

    public Aabb union(Aabb other) {
        return new Aabb(
                Math.min(minX, other.minX),
                Math.min(minY, other.minY),
                Math.min(minZ, other.minZ),
                Math.max(maxX, other.maxX),
                Math.max(maxY, other.maxY),
                Math.max(maxZ, other.maxZ)
        );
    }

    public float centroid(int axis) {
        return switch (axis) {
            case 0 -> (minX + maxX) * 0.5f;
            case 1 -> (minY + maxY) * 0.5f;
            case 2 -> (minZ + maxZ) * 0.5f;
            default -> throw new IllegalArgumentException("Invalid axis: " + axis);
        };
    }

    public float extent(int axis) {
        return switch (axis) {
            case 0 -> maxX - minX;
            case 1 -> maxY - minY;
            case 2 -> maxZ - minZ;
            default -> throw new IllegalArgumentException("Invalid axis: " + axis);
        };
    }

    public boolean intersects(Aabb other) {
        return minX <= other.maxX && maxX >= other.minX
                && minY <= other.maxY && maxY >= other.minY
                && minZ <= other.maxZ && maxZ >= other.minZ;
    }
}
