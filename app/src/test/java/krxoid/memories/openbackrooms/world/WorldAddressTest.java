package krxoid.memories.openbackrooms.world;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WorldAddressTest {

    private final World world =
            new World(new WorldConfig(12345L, 240.0, 16));

    @Test
    void resolvesPositiveCoordinates() {
        assertEquals(
                new ChunkCoordinate(1, 0, 0),
                world.addressOf(new WorldPosition(16, 0, 0)).chunk()
        );
    }

    @Test
    void resolvesNegativeCoordinates() {
        WorldAddress address =
                world.addressOf(new WorldPosition(-1, 0, 0));

        assertEquals(new RegionCoordinate(-1, 0, 0), address.region());
        assertEquals(new ChunkCoordinate(14, 0, 0), address.chunk());
    }

    @Test
    void resolvesRegionBoundary() {
        WorldAddress address =
                world.addressOf(new WorldPosition(240, 0, 0));

        assertEquals(new RegionCoordinate(1, 0, 0), address.region());
        assertEquals(new ChunkCoordinate(0, 0, 0), address.chunk());
    }

    @Test
    void rejectsNonFinitePositions() {
        assertThrows(IllegalArgumentException.class,
                () -> world.addressOf(new WorldPosition(Double.NaN, 0, 0)));

        assertThrows(IllegalArgumentException.class,
                () -> world.addressOf(new WorldPosition(0, Double.POSITIVE_INFINITY, 0)));
    }
}
