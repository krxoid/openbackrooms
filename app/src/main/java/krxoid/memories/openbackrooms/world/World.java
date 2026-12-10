package krxoid.memories.openbackrooms.world;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public final class World {

    private final UUID id;
    private final WorldConfig config;
    private final Map<RegionCoordinate, Region> regions = new HashMap<>();

    public World(WorldConfig config) {
        this.id = UUID.randomUUID();
        this.config = config;
    }

    public UUID id() {
        return id;
    }

    public WorldConfig config() {
        return config;
    }

    public WorldAddress addressOf(WorldPosition position) {
        double regionSize = config.regionSize();
        int chunkSize = config.chunkSize();

        double x = position.x();
        double y = position.y();
        double z = position.z();

        if (!Double.isFinite(x) ||
                !Double.isFinite(y) ||
                !Double.isFinite(z)) {
            throw new IllegalArgumentException("Position must be finite");
        }

        long rx = floorToLong(x / regionSize);
        long ry = floorToLong(y / regionSize);
        long rz = floorToLong(z / regionSize);

        double localX = x - rx * regionSize;
        double localY = y - ry * regionSize;
        double localZ = z - rz * regionSize;

        int cx = floorToInt(localX / chunkSize);
        int cy = floorToInt(localY / chunkSize);
        int cz = floorToInt(localZ / chunkSize);

        return new WorldAddress(
                new RegionCoordinate(rx, ry, rz),
                new ChunkCoordinate(cx, cy, cz)
        );
    }

    public Region getOrCreateRegion(RegionCoordinate coordinate) {
        return regions.computeIfAbsent(
                coordinate,
                Region::new
        );
    }

    public Optional<Chunk> getChunkAt(WorldPosition position) {
        WorldAddress address = addressOf(position);

        Region region = regions.get(address.region());

        if (region == null) {
            return Optional.empty();
        }

        return Optional.ofNullable(
                region.chunks().get(address.chunk())
        );
    }

    public Chunk getOrCreateChunk(WorldPosition position) {
        WorldAddress address = addressOf(position);

        return getOrCreateRegion(address.region())
                .getOrCreateChunk(address.chunk());
    }

    public Map<RegionCoordinate, Region> regions() {
        return Map.copyOf(regions);
    }

    private static long floorToLong(double value) {
        double result = Math.floor(value);

        if (result < -0x1.0p63 || result >= 0x1.0p63) {
            throw new IllegalArgumentException("Position exceeds world coordinate range");
        }

        return (long) result;
    }

    private static int floorToInt(double value) {
        double result = Math.floor(value);

        if (result < Integer.MIN_VALUE || result > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Chunk coordinate overflow");
        }

        return (int) result;
    }
}