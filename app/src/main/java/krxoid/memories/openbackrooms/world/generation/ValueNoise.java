package krxoid.memories.openbackrooms.world.generation;

public final class ValueNoise {

    private ValueNoise() {}

    public static double sample(long seed, double x, double z) {
        long x0 = (long) Math.floor(x);
        long z0 = (long) Math.floor(z);

        long x1 = x0 + 1;
        long z1 = z0 + 1;

        double tx = fade(x - x0);
        double tz = fade(z - z0);

        double a = interpolate(
                hash(seed, x0, z0),
                hash(seed, x1, z0),
                tx
        );

        double b = interpolate(
                hash(seed, x0, z1),
                hash(seed, x1, z1),
                tx
        );

        return interpolate(a, b, tz);
    }

    private static double hash(long seed, long x, long z) {
        long value = seed;

        value ^= x * 0x9E3779B97F4A7C15L;
        value ^= z * 0xC2B2AE3D27D4EB4FL;

        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        value *= 0x94D049BB133111EBL;
        value ^= value >>> 31;

        return (value >>> 11) * 0x1.0p-53 * 2.0 - 1.0;
    }

    private static double fade(double t) {
        return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }

    private static double interpolate(double a, double b, double t) {
        return a + (b - a) * t;
    }
}