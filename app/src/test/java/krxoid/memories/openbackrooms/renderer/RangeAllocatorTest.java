
package krxoid.memories.openbackrooms.renderer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RangeAllocatorTest {

    @Test
    void allocatesSequentialRanges() {
        RangeAllocator allocator = new RangeAllocator(100);

        assertEquals(0, allocator.allocate(20, 1));
        assertEquals(20, allocator.allocate(30, 1));
        assertEquals(50, allocator.freeCapacity());
    }

    @Test
    void respectsAlignment() {
        RangeAllocator allocator = new RangeAllocator(100);

        assertEquals(0, allocator.allocate(3, 1));
        assertEquals(8, allocator.allocate(10, 8));
    }

    @Test
    void coalescesReleasedRanges() {
        RangeAllocator allocator = new RangeAllocator(100);

        int a = allocator.allocate(20, 1);
        int b = allocator.allocate(20, 1);
        int c = allocator.allocate(20, 1);

        allocator.release(b, 20);
        allocator.release(a, 20);

        assertEquals(0, allocator.allocate(40, 1));
        assertEquals(40, allocator.freeCapacity());

        allocator.release(c, 20);
    }

    @Test
    void reusesReleasedRange() {
        RangeAllocator allocator = new RangeAllocator(100);

        int first = allocator.allocate(25, 1);
        allocator.release(first, 25);

        assertEquals(0, allocator.allocate(25, 1));
    }

    @Test
    void rejectsCapacityOverflow() {
        RangeAllocator allocator = new RangeAllocator(10);

        assertThrows(
                IllegalStateException.class,
                () -> allocator.allocate(11, 1)
        );
    }

    @Test
    void rejectsDoubleRelease() {
        RangeAllocator allocator = new RangeAllocator(100);
        int offset = allocator.allocate(20, 1);

        allocator.release(offset, 20);

        assertThrows(
                IllegalStateException.class,
                () -> allocator.release(offset, 20)
        );
    }
}
