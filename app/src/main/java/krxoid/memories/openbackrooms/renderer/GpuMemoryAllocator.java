
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT;

public final class GpuMemoryAllocator implements AutoCloseable {

    private static final long BLOCK_SIZE = 16L * 1024 * 1024;

    private final VulkanDevice device;
    private final List<MemoryBlock> blocks = new ArrayList<>();

    private boolean closed;
    private int liveAllocations;

    public GpuMemoryAllocator(VulkanDevice device) {
        if (device == null || device.device() == null) {
            throw new IllegalArgumentException(
                    "Initialized Vulkan device required"
            );
        }

        this.device = device;
    }

    public GpuMemoryAllocation allocate(
            long size,
            long alignment,
            int memoryTypeBits,
            int requiredFlags,
            boolean deviceAddress
    ) {
        ensureOpen();

        if (size <= 0 || alignment <= 0 || memoryTypeBits == 0) {
            throw new IllegalArgumentException(
                    "Invalid Vulkan memory requirements"
            );
        }

        int memoryType = findMemoryType(
                memoryTypeBits,
                requiredFlags
        );

        int allocationFlags = deviceAddress
                ? VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT
                : 0;

        for (MemoryBlock block : blocks) {
            if (block.memoryType != memoryType
                    || block.allocationFlags != allocationFlags) {
                continue;
            }

            long offset = block.allocate(size, alignment);

            if (offset >= 0) {
                liveAllocations++;

                return new GpuMemoryAllocation(
                        this, block, offset, size
                );
            }
        }

        long requestedBlockSize = Math.max(BLOCK_SIZE, size);

        MemoryBlock block = createBlock(
                requestedBlockSize,
                memoryType,
                allocationFlags,
                requiredFlags
        );

        blocks.add(block);

        long offset = block.allocate(size, alignment);

        if (offset < 0) {
            blocks.remove(block);
            block.close(device);

            throw new IllegalStateException(
                    "New Vulkan memory block cannot satisfy allocation"
            );
        }

        liveAllocations++;

        return new GpuMemoryAllocation(
                this, block, offset, size
        );
    }

    private MemoryBlock createBlock(
            long size,
            int memoryType,
            int allocationFlags,
            int memoryProperties
    ) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryAllocateInfo info =
                    VkMemoryAllocateInfo.calloc(stack)
                            .sType$Default()
                            .allocationSize(size)
                            .memoryTypeIndex(memoryType);

            if (allocationFlags != 0) {
                VkMemoryAllocateFlagsInfo flags =
                        VkMemoryAllocateFlagsInfo.calloc(stack)
                                .sType$Default()
                                .flags(allocationFlags);

                info.pNext(flags.address());
            }

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkAllocateMemory(
                            device.device(), info, null, pointer
                    ),
                    "Allocating Vulkan memory block"
            );

            long memory = pointer.get(0);
            long mappedAddress = 0;

            boolean hostVisible =
                    (memoryProperties
                            & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) != 0;

            if (hostVisible) {
                PointerBuffer mapped = stack.mallocPointer(1);

                int result = vkMapMemory(
                        device.device(),
                        memory,
                        0,
                        size,
                        0,
                        mapped
                );

                if (result != VK_SUCCESS) {
                    vkFreeMemory(device.device(), memory, null);
                    check(result, "Mapping Vulkan memory block");
                }

                mappedAddress = mapped.get(0);
            }

            return new MemoryBlock(
                    memory,
                    size,
                    memoryType,
                    allocationFlags,
                    hostVisible,
                    mappedAddress
            );
        }
    }

    private int findMemoryType(
            int typeBits,
            int requiredFlags
    ) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceMemoryProperties properties =
                    VkPhysicalDeviceMemoryProperties.malloc(stack);

            vkGetPhysicalDeviceMemoryProperties(
                    device.physicalDevice(),
                    properties
            );

            for (int i = 0; i < properties.memoryTypeCount(); i++) {
                int flags = properties.memoryTypes()
                        .get(i)
                        .propertyFlags();

                if ((typeBits & (1 << i)) != 0
                        && (flags & requiredFlags) == requiredFlags) {
                    return i;
                }
            }
        }

        throw new IllegalStateException(
                "No compatible Vulkan memory type"
        );
    }

    void release(GpuMemoryAllocation allocation) {
        ensureOpen();

        if (allocation == null || !blocks.contains(allocation.block)) {
            throw new IllegalStateException(
                    "Allocation belongs to another allocator"
            );
        }

        if (liveAllocations <= 0) {
            throw new IllegalStateException(
                    "GPU allocation accounting underflow"
            );
        }

        allocation.block.release(
                allocation.offset(),
                allocation.size()
        );

        liveAllocations--;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException(
                    "GPU memory allocator is closed"
            );
        }
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(
                    operation + " failed with VkResult " + result
            );
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }

        if (liveAllocations != 0) {
            throw new IllegalStateException(
                    "Cannot close GPU memory allocator with "
                            + liveAllocations + " live allocations"
            );
        }

        for (MemoryBlock block : blocks) {
            block.close(device);
        }

        blocks.clear();
        closed = true;
    }

    static final class MemoryBlock {

        final long memory;
        final long size;
        final int memoryType;
        final int allocationFlags;
        final boolean hostVisible;
        final long mappedAddress;

        private final TreeMap<Long, Long> freeRanges =
                new TreeMap<>();

        MemoryBlock(
                long memory,
                long size,
                int memoryType,
                int allocationFlags,
                boolean hostVisible,
                long mappedAddress
        ) {
            this.memory = memory;
            this.size = size;
            this.memoryType = memoryType;
            this.allocationFlags = allocationFlags;
            this.hostVisible = hostVisible;
            this.mappedAddress = mappedAddress;

            freeRanges.put(0L, size);
        }

        long allocate(long requestedSize, long alignment) {
            for (Map.Entry<Long, Long> entry
                    : new ArrayList<>(freeRanges.entrySet())) {

                long start = entry.getKey();
                long length = entry.getValue();

                long remainder = start % alignment;
                long alignedStart = remainder == 0
                        ? start
                        : Math.addExact(start, alignment - remainder);

                long padding = alignedStart - start;

                if (padding > length
                        || requestedSize > length - padding) {
                    continue;
                }

                long end = Math.addExact(
                        alignedStart, requestedSize
                );

                freeRanges.remove(start);

                if (padding > 0) {
                    freeRanges.put(start, padding);
                }

                long remaining = start + length - end;

                if (remaining > 0) {
                    freeRanges.put(end, remaining);
                }

                return alignedStart;
            }

            return -1;
        }

        void release(long offset, long size) {
            if (offset < 0 || size <= 0
                    || offset > this.size
                    || size > this.size - offset) {
                throw new IllegalArgumentException(
                        "Invalid Vulkan memory release range"
                );
            }

            long start = offset;
            long end = offset + size;

            Map.Entry<Long, Long> lower =
                    freeRanges.floorEntry(start);

            if (lower != null) {
                long lowerEnd = lower.getKey() + lower.getValue();

                if (lowerEnd > start) {
                    throw new IllegalStateException(
                            "Overlapping memory release"
                    );
                }

                if (lowerEnd == start) {
                    start = lower.getKey();
                    freeRanges.remove(lower.getKey());
                }
            }

            Map.Entry<Long, Long> higher =
                    freeRanges.ceilingEntry(start);

            if (higher != null) {
                if (higher.getKey() < end) {
                    throw new IllegalStateException(
                            "Overlapping memory release"
                    );
                }

                if (higher.getKey() == end) {
                    end = higher.getKey() + higher.getValue();
                    freeRanges.remove(higher.getKey());
                }
            }

            freeRanges.put(start, end - start);
        }

        void close(VulkanDevice device) {
            if (mappedAddress != 0) {
                vkUnmapMemory(device.device(), memory);
            }

            vkFreeMemory(device.device(), memory, null);
        }
    }
}
