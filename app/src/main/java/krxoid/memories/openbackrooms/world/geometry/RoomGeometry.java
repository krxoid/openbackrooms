
package krxoid.memories.openbackrooms.world.geometry;

import org.joml.Vector2f;
import org.joml.Vector3f;

public final class RoomGeometry {

    private static final float HALF_WIDTH = 6.0f;
    private static final float HALF_DEPTH = 6.0f;
    private static final float HEIGHT = 4.0f;

    private static final float DOOR_WIDTH = 1.4f;
    private static final float DOOR_HEIGHT = 2.5f;

    private RoomGeometry() {}

    public static Mesh create() {
        MeshBuilder builder = new MeshBuilder();

        // Carpet floor.
        builder.material(Material.CARPET);

        quad(
                builder,
                new Vector3f(-HALF_WIDTH, 0, -HALF_DEPTH),
                new Vector3f(-HALF_WIDTH, 0, HALF_DEPTH),
                new Vector3f(HALF_WIDTH, 0, HALF_DEPTH),
                new Vector3f(HALF_WIDTH, 0, -HALF_DEPTH),
                new Vector3f(0, 1, 0)
        );

        // Acoustic ceiling tiles.
        builder.material(Material.CEILING);

        quad(
                builder,
                new Vector3f(-HALF_WIDTH, HEIGHT, -HALF_DEPTH),
                new Vector3f(HALF_WIDTH, HEIGHT, -HALF_DEPTH),
                new Vector3f(HALF_WIDTH, HEIGHT, HALF_DEPTH),
                new Vector3f(-HALF_WIDTH, HEIGHT, HALF_DEPTH),
                new Vector3f(0, -1, 0)
        );

        // Yellow wallpaper.
        builder.material(Material.WALLPAPER);

        // North wall.
        quad(
                builder,
                new Vector3f(-HALF_WIDTH, 0, -HALF_DEPTH),
                new Vector3f(-HALF_WIDTH, HEIGHT, -HALF_DEPTH),
                new Vector3f(HALF_WIDTH, HEIGHT, -HALF_DEPTH),
                new Vector3f(HALF_WIDTH, 0, -HALF_DEPTH),
                new Vector3f(0, 0, -1)
        );

        // West wall.
        quad(
                builder,
                new Vector3f(-HALF_WIDTH, 0, -HALF_DEPTH),
                new Vector3f(-HALF_WIDTH, 0, HALF_DEPTH),
                new Vector3f(-HALF_WIDTH, HEIGHT, HALF_DEPTH),
                new Vector3f(-HALF_WIDTH, HEIGHT, -HALF_DEPTH),
                new Vector3f(-1, 0, 0)
        );

        // East wall.
        quad(
                builder,
                new Vector3f(HALF_WIDTH, 0, -HALF_DEPTH),
                new Vector3f(HALF_WIDTH, HEIGHT, -HALF_DEPTH),
                new Vector3f(HALF_WIDTH, HEIGHT, HALF_DEPTH),
                new Vector3f(HALF_WIDTH, 0, HALF_DEPTH),
                new Vector3f(1, 0, 0)
        );

        // South wall, left of doorway.
        float doorHalf = DOOR_WIDTH * 0.5f;

        quad(
                builder,
                new Vector3f(-HALF_WIDTH, 0, HALF_DEPTH),
                new Vector3f(-doorHalf, 0, HALF_DEPTH),
                new Vector3f(-doorHalf, HEIGHT, HALF_DEPTH),
                new Vector3f(-HALF_WIDTH, HEIGHT, HALF_DEPTH),
                new Vector3f(0, 0, 1)
        );

        // South wall, right of doorway.
        quad(
                builder,
                new Vector3f(doorHalf, 0, HALF_DEPTH),
                new Vector3f(HALF_WIDTH, 0, HALF_DEPTH),
                new Vector3f(HALF_WIDTH, HEIGHT, HALF_DEPTH),
                new Vector3f(doorHalf, HEIGHT, HALF_DEPTH),
                new Vector3f(0, 0, 1)
        );

        // Wall section above doorway.
        quad(
                builder,
                new Vector3f(-doorHalf, DOOR_HEIGHT, HALF_DEPTH),
                new Vector3f(doorHalf, DOOR_HEIGHT, HALF_DEPTH),
                new Vector3f(doorHalf, HEIGHT, HALF_DEPTH),
                new Vector3f(-doorHalf, HEIGHT, HALF_DEPTH),
                new Vector3f(0, 0, 1)
        );

        return builder.build();
    }

    private static void quad(
            MeshBuilder builder,
            Vector3f p0,
            Vector3f p1,
            Vector3f p2,
            Vector3f p3,
            Vector3f normal
    ) {
        int first = builder.vertexCount();

        builder.vertex(p0, normal, new Vector2f(0, 0));
        builder.vertex(p1, normal, new Vector2f(0, 1));
        builder.vertex(p2, normal, new Vector2f(1, 1));
        builder.vertex(p3, normal, new Vector2f(1, 0));

        builder.triangle(first, first + 1, first + 2);
        builder.triangle(first, first + 2, first + 3);
    }
}
