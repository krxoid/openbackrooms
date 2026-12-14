
package krxoid.memories.openbackrooms.world.geometry;

public record Material(
        float red,
        float green,
        float blue,
        float roughness,
        float metallic,
        float emissionRed,
        float emissionGreen,
        float emissionBlue,
        float emissionStrength
) {
    public static final Material DEFAULT = new Material(
            0.78f, 0.72f, 0.58f,
            0.85f, 0.0f,
            0.0f, 0.0f, 0.0f,
            0.0f
    );

    public static final Material WALLPAPER = new Material(
            0.72f, 0.65f, 0.36f,
            0.88f, 0.0f,
            0.0f, 0.0f, 0.0f,
            0.0f
    );

    public static final Material CARPET = new Material(
            0.32f, 0.29f, 0.22f,
            0.96f, 0.0f,
            0.0f, 0.0f, 0.0f,
            0.0f
    );

    public static final Material CEILING = new Material(
            0.72f, 0.71f, 0.64f,
            0.92f, 0.0f,
            0.0f, 0.0f, 0.0f,
            0.0f
    );

    public static final Material LIGHT_PANEL = new Material(
            0.92f, 0.91f, 0.84f,
            0.25f, 0.0f,
            1.0f, 0.94f, 0.78f,
            5.0f
    );

    public Material {
        if (!validColor(red) ||
                !validColor(green) ||
                !validColor(blue) ||
                !validColor(emissionRed) ||
                !validColor(emissionGreen) ||
                !validColor(emissionBlue)) {
            throw new IllegalArgumentException("Invalid material color");
        }

        if (!Float.isFinite(roughness) ||
                roughness < 0.0f || roughness > 1.0f) {
            throw new IllegalArgumentException("Invalid roughness");
        }

        if (!Float.isFinite(metallic) ||
                metallic < 0.0f || metallic > 1.0f) {
            throw new IllegalArgumentException("Invalid metallic value");
        }

        if (!Float.isFinite(emissionStrength) ||
                emissionStrength < 0.0f) {
            throw new IllegalArgumentException("Invalid emission strength");
        }
    }

    private static boolean validColor(float value) {
        return Float.isFinite(value) && value >= 0.0f;
    }
}
