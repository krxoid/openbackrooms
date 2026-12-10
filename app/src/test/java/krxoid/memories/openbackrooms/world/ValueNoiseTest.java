package krxoid.memories.openbackrooms.world;

import krxoid.memories.openbackrooms.world.generation.ValueNoise;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ValueNoiseTest {

    @Test
    void producesDeterministicResults() {
        double first = ValueNoise.sample(12345L, 12.5, 40.25);
        double second = ValueNoise.sample(12345L, 12.5, 40.25);

        assertEquals(first, second);
    }

    @Test
    void differentCoordinatesProduceDifferentSamples() {
        double first = ValueNoise.sample(12345L, 12.5, 40.25);
        double second = ValueNoise.sample(12345L, 13.5, 40.25);

        assertNotEquals(first, second);
    }

    @Test
    void outputStaysWithinExpectedRange() {
        for (int x = -100; x <= 100; x++) {
            for (int z = -100; z <= 100; z++) {
                double value = ValueNoise.sample(12345L, x * 0.37, z * 0.37);

                assertTrue(value >= -1.0 && value <= 1.0);
            }
        }
    }
}
