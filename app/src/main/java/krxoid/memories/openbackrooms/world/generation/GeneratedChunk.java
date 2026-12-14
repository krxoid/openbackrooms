package krxoid.memories.openbackrooms.world.generation;

import krxoid.memories.openbackrooms.world.geometry.AreaLight;
import krxoid.memories.openbackrooms.world.geometry.Mesh;

import java.util.List;

public record GeneratedChunk(
        Mesh mesh,
        List<AreaLight> lights
) {
    public GeneratedChunk {
        if (mesh == null || lights == null) {
            throw new IllegalArgumentException(
                    "Generated chunk data cannot be null"
            );
        }

        lights = List.copyOf(lights);
    }
}
