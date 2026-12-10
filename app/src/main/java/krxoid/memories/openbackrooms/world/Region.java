package krxoid.memories.openbackrooms.world;

import java.util.HashMap;
import java.util.Map;

public final class Region {

    private final RegionCoordinate coordinate;
    private final Map<ChunkCoordinate, Chunk> chunks = new HashMap<>();

    public Region(RegionCoordinate coordinate) {
        this.coordinate = coordinate;
    }

    public RegionCoordinate coordinate() {
        return coordinate;
    }

    public Chunk getOrCreateChunk(ChunkCoordinate coordinate) {
        return chunks.computeIfAbsent(
                coordinate,
                Chunk::new
        );
    }

    public Map<ChunkCoordinate, Chunk> chunks() {
        return Map.copyOf(chunks);
    }
}