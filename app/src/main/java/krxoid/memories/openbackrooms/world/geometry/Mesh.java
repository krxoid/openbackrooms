
package krxoid.memories.openbackrooms.world.geometry;

import java.util.List;

public record Mesh(
        List<Vertex> vertices,
        int[] indices,
        int[] triangleMaterialIndices,
        List<Material> materials
) {
    public Mesh {
        vertices = List.copyOf(vertices);
        indices = indices.clone();
        triangleMaterialIndices = triangleMaterialIndices.clone();
        materials = List.copyOf(materials);

        if (indices.length % 3 != 0) {
            throw new IllegalArgumentException(
                    "Triangle mesh indices must be divisible by 3"
            );
        }

        if (triangleMaterialIndices.length != indices.length / 3) {
            throw new IllegalArgumentException(
                    "Every triangle must have one material index"
            );
        }

        if (materials.isEmpty()) {
            throw new IllegalArgumentException(
                    "Mesh must contain at least one material"
            );
        }

        for (int index : indices) {
            if (index < 0 || index >= vertices.size()) {
                throw new IllegalArgumentException(
                        "Mesh index out of bounds: " + index
                );
            }
        }

        for (int materialIndex : triangleMaterialIndices) {
            if (materialIndex < 0 || materialIndex >= materials.size()) {
                throw new IllegalArgumentException(
                        "Invalid triangle material index: " + materialIndex
                );
            }
        }
    }

    public Mesh(List<Vertex> vertices, int[] indices) {
        this(
                vertices,
                indices,
                defaultMaterialIndices(indices.length / 3),
                List.of(Material.DEFAULT)
        );
    }

    @Override
    public int[] indices() {
        return indices.clone();
    }

    @Override
    public int[] triangleMaterialIndices() {
        return triangleMaterialIndices.clone();
    }

    private static int[] defaultMaterialIndices(int count) {
        return new int[count];
    }
}
