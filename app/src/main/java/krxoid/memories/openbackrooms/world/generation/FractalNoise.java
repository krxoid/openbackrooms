package krxoid.memories.openbackrooms.world.generation;

public final class FractalNoise {

    private FractalNoise() {}

    public static double sample(
            long seed,
            double x,
            double z,
            int octaves,
            double persistence,
            double lacunarity
    ) {
        if (octaves < 1 || persistence < 0 || lacunarity <= 0) {
            throw new IllegalArgumentException("Invalid noise parameters");
        }

        double amplitude = 1.0;
        double frequency = 1.0;
        double total = 0.0;
        double maxAmplitude = 0.0;

        for (int i = 0; i < octaves; i++) {
            total += ValueNoise.sample(
                    seed + i * 0x9E3779B97F4A7C15L,
                    x * frequency,
                    z * frequency
            ) * amplitude;

            maxAmplitude += amplitude;
            amplitude *= persistence;
            frequency *= lacunarity;
        }

        return total / maxAmplitude;
    }
}