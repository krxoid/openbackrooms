
package krxoid.memories.openbackrooms.renderer;

public record GeometryAllocation(
        int vertexOffset,
        int vertexCount,
        int indexOffset,
        int indexCount,
        int triangleMaterialOffset,
        int materialTextureLayerOffset,
        int materialEmissionOffset,
        int materialCount
) {
    public GeometryAllocation {
        if (vertexOffset < 0 || vertexCount <= 0 ||
                indexOffset < 0 || indexCount <= 0 ||
                triangleMaterialOffset < 0 ||
                materialTextureLayerOffset < 0 ||
                materialEmissionOffset < 0 ||
                materialCount <= 0) {
            throw new IllegalArgumentException(
                    "Invalid geometry allocation"
            );
        }

        if (indexCount % 3 != 0) {
            throw new IllegalArgumentException(
                    "Index count must be divisible by three"
            );
        }
    }

    public int triangleCount() {
        return indexCount / 3;
    }
}
