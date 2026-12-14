package krxoid.memories.openbackrooms.world.geometry;

import org.joml.Vector3f;

public record AreaLight(
        Vector3f position,
        Vector3f right,
        Vector3f up,
        Vector3f radiance
) {
    public AreaLight {
        if (position == null || right == null ||
                up == null || radiance == null) {
            throw new IllegalArgumentException(
                    "Area light vectors cannot be null"
            );
        }

        position = new Vector3f(position);
        right = new Vector3f(right);
        up = new Vector3f(up);
        radiance = new Vector3f(radiance);
    }
}
