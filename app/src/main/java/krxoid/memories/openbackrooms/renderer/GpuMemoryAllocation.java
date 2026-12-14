
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

public final class GpuMemoryAllocation implements AutoCloseable {

    private final GpuMemoryAllocator allocator;
    final GpuMemoryAllocator.MemoryBlock block;

    private final long offset;
    private final long size;
    private boolean closed;

    GpuMemoryAllocation(
            GpuMemoryAllocator allocator,
            GpuMemoryAllocator.MemoryBlock block,
            long offset,
            long size
    ) {
        this.allocator = allocator;
        this.block = block;
        this.offset = offset;
        this.size = size;
    }

    public long memory() {
        ensureOpen();
        return block.memory;
    }

    public long offset() {
        ensureOpen();
        return offset;
    }

    public long size() {
        return size;
    }

    public void upload(long relativeOffset, ByteBuffer data) {
        ensureOpen();

        if (!block.hostVisible) {
            throw new IllegalStateException(
                    "Cannot upload to non-host-visible memory"
            );
        }

        if (data == null || relativeOffset < 0
                || relativeOffset > size
                || data.remaining() > size - relativeOffset) {
            throw new IllegalArgumentException(
                    "Upload exceeds allocation bounds"
            );
        }

        if (data.remaining() == 0) {
            return;
        }

        MemoryUtil.memCopy(
                MemoryUtil.memAddress(data),
                block.mappedAddress + offset + relativeOffset,
                data.remaining()
        );
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException(
                    "Memory allocation has been released"
            );
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            allocator.release(this);
        }
    }
}
