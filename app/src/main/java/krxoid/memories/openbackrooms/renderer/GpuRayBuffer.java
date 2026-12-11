
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;

import static org.lwjgl.vulkan.VK10.*;

public final class GpuRayBuffer implements AutoCloseable {

    public static final int RAY_SIZE = 32;
    public static final int HIT_SIZE = 16;

    private final VulkanDevice vulkanDevice;
    private final int rayCount;

    private long rayBuffer;
    private long rayMemory;

    private long hitBuffer;
    private long hitMemory;

    private boolean closed;

    public record Hit(
            float distance,
            int triangleIndex,
            int hit,
            int padding
    ) {}

    private record BufferAllocation(long buffer, long memory) {}

    public GpuRayBuffer(VulkanDevice vulkanDevice, int rayCount) {
        if (vulkanDevice == null || vulkanDevice.device() == null) {
            throw new IllegalArgumentException(
                    "Vulkan device is not initialized"
            );
        }

        if (rayCount <= 0) {
            throw new IllegalArgumentException(
                    "Ray count must be positive"
            );
        }

        this.vulkanDevice = vulkanDevice;
        this.rayCount = rayCount;

        long raySize = Math.multiplyExact((long) rayCount, RAY_SIZE);
        long hitSize = Math.multiplyExact((long) rayCount, HIT_SIZE);

        try {
            BufferAllocation rays = createBuffer(raySize, true);
            rayBuffer = rays.buffer();
            rayMemory = rays.memory();

            BufferAllocation hits = createBuffer(hitSize, false);
            hitBuffer = hits.buffer();
            hitMemory = hits.memory();

        } catch (RuntimeException exception) {
            close();
            throw exception;
        }
    }

    private BufferAllocation createBuffer(
            long size,
            boolean hostWritable
    ) {
        long buffer = VK_NULL_HANDLE;
        long memory = VK_NULL_HANDLE;

        VkDevice device = vulkanDevice.device();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo bufferInfo =
                    VkBufferCreateInfo.calloc(stack)
                            .sType$Default()
                            .size(size)
                            .usage(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT)
                            .sharingMode(VK_SHARING_MODE_EXCLUSIVE);

            var pointer = stack.mallocLong(1);

            check(vkCreateBuffer(
                    device,
                    bufferInfo,
                    null,
                    pointer
            ), "create storage buffer");

            buffer = pointer.get(0);

            VkMemoryRequirements requirements =
                    VkMemoryRequirements.malloc(stack);

            vkGetBufferMemoryRequirements(
                    device,
                    buffer,
                    requirements
            );

            VkPhysicalDeviceMemoryProperties properties =
                    VkPhysicalDeviceMemoryProperties.malloc(stack);

            vkGetPhysicalDeviceMemoryProperties(
                    vulkanDevice.physicalDevice(),
                    properties
            );

            int requiredFlags =
                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT |
                            VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;

            int memoryType = findMemoryType(
                    requirements.memoryTypeBits(),
                    requiredFlags,
                    properties
            );

            VkMemoryAllocateInfo allocationInfo =
                    VkMemoryAllocateInfo.calloc(stack)
                            .sType$Default()
                            .allocationSize(requirements.size())
                            .memoryTypeIndex(memoryType);

            check(vkAllocateMemory(
                    device,
                    allocationInfo,
                    null,
                    pointer
            ), "allocate storage memory");

            memory = pointer.get(0);

            check(vkBindBufferMemory(
                    device,
                    buffer,
                    memory,
                    0
            ), "bind storage memory");

            if (hostWritable) {
                PointerBuffer mapped = stack.mallocPointer(1);

                check(vkMapMemory(
                        device,
                        memory,
                        0,
                        size,
                        0,
                        mapped
                ), "map ray memory");

                MemoryUtil.memSet(mapped.get(0), 0, size);

                vkUnmapMemory(device, memory);
            }

            return new BufferAllocation(buffer, memory);

        } catch (RuntimeException exception) {
            if (buffer != VK_NULL_HANDLE) {
                vkDestroyBuffer(device, buffer, null);
            }

            if (memory != VK_NULL_HANDLE) {
                vkFreeMemory(device, memory, null);
            }

            throw exception;
        }
    }

    public void uploadRays(float[] values) {
        ensureOpen();

        if (values == null || values.length != rayCount * 8) {
            throw new IllegalArgumentException(
                    "Expected " + rayCount + " rays with 8 floats each"
            );
        }

        VkDevice device = vulkanDevice.device();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer mapped = stack.mallocPointer(1);

            check(vkMapMemory(
                    device,
                    rayMemory,
                    0,
                    rayBufferSize(),
                    0,
                    mapped
            ), "map ray input memory");

            try {
                FloatBuffer destination = MemoryUtil.memByteBuffer(
                        mapped.get(0),
                        Math.toIntExact(rayBufferSize())
                ).order(ByteOrder.nativeOrder()).asFloatBuffer();

                destination.put(values);

            } finally {
                vkUnmapMemory(device, rayMemory);
            }
        }
    }

    public Hit[] readHits() {
        ensureOpen();

        Hit[] results = new Hit[rayCount];

        VkDevice device = vulkanDevice.device();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer mapped = stack.mallocPointer(1);

            check(vkMapMemory(
                    device,
                    hitMemory,
                    0,
                    hitBufferSize(),
                    0,
                    mapped
            ), "map hit output memory");

            try {
                ByteBuffer source = MemoryUtil.memByteBuffer(
                        mapped.get(0),
                        Math.toIntExact(hitBufferSize())
                ).order(ByteOrder.nativeOrder());

                for (int i = 0; i < rayCount; i++) {
                    results[i] = new Hit(
                            source.getFloat(),
                            source.getInt(),
                            source.getInt(),
                            source.getInt()
                    );
                }

            } finally {
                vkUnmapMemory(device, hitMemory);
            }
        }

        return results;
    }

    private static int findMemoryType(
            int typeFilter,
            int requiredProperties,
            VkPhysicalDeviceMemoryProperties properties
    ) {
        for (int i = 0; i < properties.memoryTypeCount(); i++) {
            boolean supported = (typeFilter & (1 << i)) != 0;

            int flags = properties.memoryTypes(i).propertyFlags();

            if (supported &&
                    (flags & requiredProperties) == requiredProperties) {
                return i;
            }
        }

        throw new IllegalStateException(
                "No compatible host-visible coherent memory type"
        );
    }

    public long rayBuffer() {
        ensureOpen();
        return rayBuffer;
    }

    public long hitBuffer() {
        ensureOpen();
        return hitBuffer;
    }

    public long rayBufferSize() {
        return (long) rayCount * RAY_SIZE;
    }

    public long hitBufferSize() {
        return (long) rayCount * HIT_SIZE;
    }

    public int rayCount() {
        return rayCount;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("Ray buffer is closed");
        }
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(
                    "Failed to " + operation + ": " + result
            );
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }

        VkDevice device = vulkanDevice.device();

        if (device != null) {
            if (hitBuffer != VK_NULL_HANDLE) {
                vkDestroyBuffer(device, hitBuffer, null);
                hitBuffer = VK_NULL_HANDLE;
            }

            if (hitMemory != VK_NULL_HANDLE) {
                vkFreeMemory(device, hitMemory, null);
                hitMemory = VK_NULL_HANDLE;
            }

            if (rayBuffer != VK_NULL_HANDLE) {
                vkDestroyBuffer(device, rayBuffer, null);
                rayBuffer = VK_NULL_HANDLE;
            }

            if (rayMemory != VK_NULL_HANDLE) {
                vkFreeMemory(device, rayMemory, null);
                rayMemory = VK_NULL_HANDLE;
            }
        }

        closed = true;
    }
}
