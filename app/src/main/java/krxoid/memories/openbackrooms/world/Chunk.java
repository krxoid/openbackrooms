package krxoid.memories.openbackrooms.world;

import krxoid.memories.openbackrooms.world.geometry.Mesh;

import java.util.ArrayList;
import java.util.List;

public final class Chunk {

    private final ChunkCoordinate coordinate;
    private final List<Mesh> meshes = new ArrayList<>();

    public Chunk(ChunkCoordinate coordinate) {
        this.coordinate = coordinate;
    }

    public ChunkCoordinate coordinate() {
        return coordinate;
    }

    public void addMesh(Mesh mesh) {
        meshes.add(mesh);
    }

    public List<Mesh> meshes() {
        return List.copyOf(meshes);
    }

    public void clearGeometry() {
        meshes.clear();
    }
}