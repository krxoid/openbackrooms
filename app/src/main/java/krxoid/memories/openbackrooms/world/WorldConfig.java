package krxoid.memories.openbackrooms.world;

public record WorldConfig(
        long seed,
        double regionSize,
        int chunkSize
) {
    public WorldConfig {
        if (regionSize <= 0 || chunkSize <= 0) {
            throw new IllegalArgumentException("Invalid world configuration");
        }
    }
}