package krxoid.memories.openbackrooms.world.geometry;

import org.joml.Vector3f;
import org.joml.Vector2f;

public record Vertex(
        Vector3f position,
        Vector3f normal,
        Vector2f texCoord
) {}