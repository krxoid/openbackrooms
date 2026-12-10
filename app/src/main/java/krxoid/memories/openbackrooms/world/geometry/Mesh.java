package krxoid.memories.openbackrooms.world.geometry;

import java.util.List;

public record Mesh(
        List<Vertex> vertices,
        int[] indices
) {
    public Mesh {
        vertices = List.copyOf(vertices);
        indices = indices.clone();

        if (indices.length % 3 != 0) {
            throw new IllegalArgumentException(
                    "Triangle mesh indices must be divisible by 3"
            );
        }

        for (int index : indices) {
            if (index < 0 || index >= vertices.size()) {
                throw new IllegalArgumentException(
                        "Mesh index out of bounds: " + index
                );
            }
        }
    }

    @Override
    public int[] indices() {
        return indices.clone();
    }
}