
package krxoid.memories.openbackrooms.world.geometry;

import org.joml.Vector2f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

public final class MeshBuilder {

    private final List<Vertex> vertices = new ArrayList<>();
    private final List<Integer> indices = new ArrayList<>();
    private final List<Integer> triangleMaterials = new ArrayList<>();
    private final List<Material> materials = new ArrayList<>();

    private Material currentMaterial = Material.DEFAULT;

    public MeshBuilder() {
        registerMaterial(Material.DEFAULT);
    }

    public MeshBuilder material(Material material) {
        if (material == null) {
            throw new IllegalArgumentException("Material cannot be null");
        }

        currentMaterial = material;
        registerMaterial(material);
        return this;
    }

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

        triangleMaterials.add(registerMaterial(currentMaterial));

        return this;
    }

    public MeshBuilder triangle(
            int a,
            int b,
            int c,
            Material material
    ) {
        return material(material).triangle(a, b, c);
    }

    private int registerMaterial(Material material) {
        int index = materials.indexOf(material);

        if (index >= 0) {
            return index;
        }

        materials.add(material);
        return materials.size() - 1;
    }

    public Mesh build() {
        int[] indexArray = indices.stream()
                .mapToInt(Integer::intValue)
                .toArray();

        int[] materialArray = triangleMaterials.stream()
                .mapToInt(Integer::intValue)
                .toArray();

        return new Mesh(
                vertices,
                indexArray,
                materialArray,
                materials
        );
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
