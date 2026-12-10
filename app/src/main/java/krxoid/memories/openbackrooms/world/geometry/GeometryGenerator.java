package krxoid.memories.openbackrooms.world.geometry;

import org.joml.Vector2f;
import org.joml.Vector3f;

public final class GeometryGenerator {

    private GeometryGenerator() {}

    public static Mesh plane(float width, float depth, int subdivisions) {
        if (width <= 0 || depth <= 0 || subdivisions < 1) {
            throw new IllegalArgumentException("Invalid plane dimensions");
        }

        MeshBuilder builder = new MeshBuilder();

        int side = subdivisions + 1;

        for (int z = 0; z <= subdivisions; z++) {
            for (int x = 0; x <= subdivisions; x++) {
                float u = (float) x / subdivisions;
                float v = (float) z / subdivisions;

                builder.vertex(
                        new Vector3f(
                                (u - 0.5f) * width,
                                0,
                                (v - 0.5f) * depth
                        ),
                        new Vector3f(0, 1, 0),
                        new Vector2f(u, v)
                );
            }
        }

        for (int z = 0; z < subdivisions; z++) {
            for (int x = 0; x < subdivisions; x++) {
                int a = z * side + x;
                int b = a + 1;
                int c = a + side;
                int d = c + 1;

                builder.triangle(a, c, b);
                builder.triangle(b, c, d);
            }
        }

        return builder.build();
    }

    public static Mesh terrain(
            float width,
            float depth,
            int subdivisions,
            double originX,
            double originZ,
            HeightFunction heightFunction
    ) {
        if (width <= 0 || depth <= 0 || subdivisions < 1) {
            throw new IllegalArgumentException("Invalid terrain dimensions");
        }

        MeshBuilder builder = new MeshBuilder();

        int side = subdivisions + 1;

        double stepX = width / subdivisions;
        double stepZ = depth / subdivisions;
        double epsilon = Math.min(stepX, stepZ) * 0.5;

        for (int z = 0; z <= subdivisions; z++) {
            for (int x = 0; x <= subdivisions; x++) {
                double localX = x * stepX;
                double localZ = z * stepZ;

                double worldX = originX + localX;
                double worldZ = originZ + localZ;

                double height = heightFunction.height(worldX, worldZ);

                double dx = (
                        heightFunction.height(worldX + epsilon, worldZ)
                                - heightFunction.height(worldX - epsilon, worldZ)
                ) / (2.0 * epsilon);

                double dz = (
                        heightFunction.height(worldX, worldZ + epsilon)
                                - heightFunction.height(worldX, worldZ - epsilon)
                ) / (2.0 * epsilon);

                Vector3f normal = new Vector3f(
                        (float) -dx,
                        1.0f,
                        (float) -dz
                ).normalize();

                builder.vertex(
                        new Vector3f(
                                (float) localX,
                                (float) height,
                                (float) localZ
                        ),
                        normal,
                        new Vector2f(
                                (float) x / subdivisions,
                                (float) z / subdivisions
                        )
                );
            }
        }

        for (int z = 0; z < subdivisions; z++) {
            for (int x = 0; x < subdivisions; x++) {
                int a = z * side + x;
                int b = a + 1;
                int c = a + side;
                int d = c + 1;

                builder.triangle(a, c, b);
                builder.triangle(b, c, d);
            }
        }

        return builder.build();
    }
}