package krxoid.memories.openbackrooms.world.geometry;

import org.joml.Vector2f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

public final class MeshBuilder {

    private final List<Vertex> vertices = new ArrayList<>();
    private final List<Integer> indices = new ArrayList<>();

    public MeshBuilder vertex(
            Vector3f position,
            Vector3f normal,
            Vector2f texCoord
    ) {
        vertices.add(new Vertex(
                new Vector3f(position),
                new Vector3f(normal),
                new Vector2f(texCoord)
        ));

        return this;
    }

    public MeshBuilder triangle(int a, int b, int c) {
        checkIndex(a);
        checkIndex(b);
        checkIndex(c);

        indices.add(a);
        indices.add(b);
        indices.add(c);

        return this;
    }

    public Mesh build() {
        int[] indexArray = indices.stream()
                .mapToInt(Integer::intValue)
                .toArray();

        return new Mesh(vertices, indexArray);
    }

    private void checkIndex(int index) {
        if (index < 0 || index >= vertices.size()) {
            throw new IllegalArgumentException(
                    "Invalid vertex index: " + index
            );
        }
    }

    public int vertexCount() {
        return vertices.size();
    }
}