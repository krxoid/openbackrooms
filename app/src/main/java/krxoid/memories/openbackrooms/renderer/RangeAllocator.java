
package krxoid.memories.openbackrooms.renderer;

import java.util.Map;
import java.util.TreeMap;

public final class RangeAllocator {

    private final int capacity;
    private final TreeMap<Integer, Integer> free = new TreeMap<>();

    public RangeAllocator(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("Capacity must be positive");
        }

        this.capacity = capacity;
        free.put(0, capacity);
    }

    public int allocate(int size, int alignment) {
        if (size <= 0 || alignment <= 0) {
            throw new IllegalArgumentException("Invalid allocation");
        }

        for (Map.Entry<Integer, Integer> entry : free.entrySet()) {
            int start = entry.getKey();
            int length = entry.getValue();

            int aligned = alignUp(start, alignment);
            long end = (long) aligned + size;
            long blockEnd = (long) start + length;

            if (end > blockEnd) {
                continue;
            }

            free.remove(start);

            if (aligned > start) {
                free.put(start, aligned - start);
            }

            if (end < blockEnd) {
                free.put((int) end, (int) (blockEnd - end));
            }

            return aligned;
        }

        throw new IllegalStateException("Geometry arena capacity exhausted");
    }

    public void release(int offset, int size) {
        if (offset < 0 || size <= 0 ||
                (long) offset + size > capacity) {
            throw new IllegalArgumentException("Invalid released range");
        }

        int start = offset;
        int end = offset + size;

        Map.Entry<Integer, Integer> lower = free.floorEntry(start);

        if (lower != null) {
            int lowerEnd = lower.getKey() + lower.getValue();

            if (lowerEnd > start) {
                throw new IllegalStateException("Released range overlaps free space");
            }

            if (lowerEnd == start) {
                start = lower.getKey();
                free.remove(lower.getKey());
            }
        }

        Map.Entry<Integer, Integer> higher = free.ceilingEntry(start);

        if (higher != null) {
            if (higher.getKey() < end) {
                throw new IllegalStateException("Released range overlaps free space");
            }

            if (higher.getKey() == end) {
                end = higher.getKey() + higher.getValue();
                free.remove(higher.getKey());
            }
        }

        free.put(start, end - start);
    }

    private static int alignUp(int value, int alignment) {
        long result = ((long) value + alignment - 1) / alignment * alignment;

        if (result > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Alignment overflow");
        }

        return (int) result;
    }

    public int capacity() {
        return capacity;
    }

    public int freeCapacity() {
        return free.values().stream().mapToInt(Integer::intValue).sum();
    }
}
