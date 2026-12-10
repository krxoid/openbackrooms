package krxoid.memories.openbackrooms.world;

import krxoid.memories.openbackrooms.world.generation.FractalNoise;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FractalNoiseTest {

    @Test
    void producesDeterministicResults() {
        double first = FractalNoise.sample(12345L, 12.5, 40.25, 5, 0.5, 2.0);
        double second = FractalNoise.sample(12345L, 12.5, 40.25, 5, 0.5, 2.0);

        assertEquals(first, second);
    }

    @Test
    void rejectsInvalidParameters() {
        assertThrows(IllegalArgumentException.class,
                () -> FractalNoise.sample(1L, 0, 0, 0, 0.5, 2.0));

        assertThrows(IllegalArgumentException.class,
                () -> FractalNoise.sample(1L, 0, 0, 5, -0.5, 2.0));

        assertThrows(IllegalArgumentException.class,
                () -> FractalNoise.sample(1L, 0, 0, 5, 0.5, 0));
    }
}
