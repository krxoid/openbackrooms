
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import krxoid.memories.openbackrooms.world.geometry.Bvh;
import krxoid.memories.openbackrooms.world.geometry.BvhNode;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.List;

import static org.lwjgl.vulkan.VK10.*;

public final class GpuBvh implements AutoCloseable {

    public static final int NODE_SIZE = 48;

    public static final int FLAG_LEAF = 1;
    public static final int FLAG_INTERNAL = 0;

    private final VkDevice device;

    private long nodeBuffer;
    private long nodeMemory;

    private long triangleIndexBuffer;
    private long triangleIndexMemory;

    private final int nodeCount;
    private final int triangleCount;

    private boolean closed;

    private final VkPhysicalDevice physicalDevice;

    public GpuBvh(VulkanDevice vulkanDevice, Bvh bvh) {
        if (vulkanDevice == null || vulkanDevice.device() == null) {
            throw new IllegalArgumentException(
                    "Vulkan device must be initialized"
            );
        }

        if (bvh == null) {
            throw new IllegalArgumentException("BVH cannot be null");
        }

        if (!vulkanDevice.softwareRayTracingSupported()) {
            throw new IllegalStateException(
                    "A compute queue is required for GPU BVH traversal"
            );
        }

        device = vulkanDevice.device();
        physicalDevice = vulkanDevice.physicalDevice();

        nodeCount = bvh.nodeCount();
        triangleCount = bvh.triangleCount();

        if (nodeCount <= 0 || triangleCount <= 0) {
            throw new IllegalArgumentException("BVH cannot be empty");
        }

        ByteBuffer nodeData = serializeNodes(bvh);
        ByteBuffer triangleData = serializeTriangleIndices(bvh);

        try {
            BufferAllocation nodes = createStorageBuffer(nodeData);
            nodeBuffer = nodes.buffer();
            nodeMemory = nodes.memory();

            BufferAllocation triangles = createStorageBuffer(triangleData);
            triangleIndexBuffer = triangles.buffer();
            triangleIndexMemory = triangles.memory();

        } catch (RuntimeException exception) {
            close();
            throw exception;
        }
    }

    private static ByteBuffer serializeNodes(Bvh bvh) {
        int capacity = Math.multiplyExact(bvh.nodeCount(), NODE_SIZE);

        ByteBuffer data = ByteBuffer.allocateDirect(capacity)
                .order(ByteOrder.nativeOrder());

        List<BvhNode> nodes = bvh.nodes();

        for (BvhNode node : nodes) {
            var bounds = node.bounds();

            data.putFloat(bounds.minX());
            data.putFloat(bounds.minY());
            data.putFloat(bounds.minZ());

            data.putFloat(bounds.maxX());
            data.putFloat(bounds.maxY());
            data.putFloat(bounds.maxZ());

            data.putInt(node.leftChild());
            data.putInt(node.rightChild());

            data.putInt(node.firstTriangle());
            data.putInt(node.triangleCount());

            data.putInt(
                    node.isLeaf() ? FLAG_LEAF : FLAG_INTERNAL
            );

            data.putInt(0);
        }

        data.flip();

        return data;
    }

    private static ByteBuffer serializeTriangleIndices(Bvh bvh) {
        int[] indices = bvh.triangleIndices();

        int capacity = Math.multiplyExact(indices.length, Integer.BYTES);

        ByteBuffer data = ByteBuffer.allocateDirect(capacity)
                .order(ByteOrder.nativeOrder());

        for (int index : indices) {
            data.putInt(index);
        }

        data.flip();

        return data;
    }

    private BufferAllocation createStorageBuffer(ByteBuffer data) {
        long size = data.remaining();

        if (size <= 0) {
            throw new IllegalArgumentException(
                    "Cannot create an empty storage buffer"
            );
        }

        long buffer = 0;
        long memory = 0;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo bufferInfo =
                    VkBufferCreateInfo.calloc(stack)
                            .sType$Default()
                            .size(size)
                            .usage(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT)
                            .sharingMode(VK_SHARING_MODE_EXCLUSIVE);

            LongBufferPointer bufferPointer = new LongBufferPointer(stack);

            check(
                    vkCreateBuffer(
                            device,
                            bufferInfo,
                            null,
                            bufferPointer.buffer()
                    ),
                    "Creating BVH storage buffer"
            );

            buffer = bufferPointer.get();

            VkMemoryRequirements requirements =
                    VkMemoryRequirements.malloc(stack);

            vkGetBufferMemoryRequirements(
                    device,
                    buffer,
                    requirements
            );

            VkPhysicalDeviceMemoryProperties memoryProperties =
                    VkPhysicalDeviceMemoryProperties.malloc(stack);

            vkGetPhysicalDeviceMemoryProperties(
                    device.getPhysicalDevice(),
                    memoryProperties
            );

            int memoryType = findMemoryType(
                    requirements.memoryTypeBits(),
                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT
                            | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                    memoryProperties
            );

            VkMemoryAllocateInfo allocationInfo =
                    VkMemoryAllocateInfo.calloc(stack)
                            .sType$Default()
                            .allocationSize(requirements.size())
                            .memoryTypeIndex(memoryType);

            java.nio.LongBuffer memoryPointer = stack.mallocLong(1);

            check(
                    vkAllocateMemory(
                            device,
                            allocationInfo,
                            null,
                            memoryPointer
                    ),
                    "Allocating BVH storage memory"
            );

            memory = memoryPointer.get(0);

            check(
                    vkBindBufferMemory(
                            device,
                            buffer,
                            memory,
                            0
                    ),
                    "Binding BVH storage memory"
            );

            PointerBuffer mappedPointer = stack.mallocPointer(1);

            check(
                    vkMapMemory(
                            device,
                            memory,
                            0,
                            size,
                            0,
                            mappedPointer
                    ),
                    "Mapping BVH storage memory"
            );

            try {
                ByteBuffer mapped = MemoryUtil.memByteBuffer(
                        mappedPointer.get(0),
                        Math.toIntExact(size)
                );

                mapped.put(data.duplicate());
            } finally {
                vkUnmapMemory(device, memory);
            }

            return new BufferAllocation(buffer, memory);

        } catch (RuntimeException exception) {
            if (buffer != 0) {
                vkDestroyBuffer(device, buffer, null);
            }

            if (memory != 0) {
                vkFreeMemory(device, memory, null);
            }

            throw exception;
        }
    }

    private static int findMemoryType(
            int typeFilter,
            int requiredProperties,
            VkPhysicalDeviceMemoryProperties properties
    ) {
        for (int i = 0; i < properties.memoryTypeCount(); i++) {
            boolean supported =
                    (typeFilter & (1 << i)) != 0;

            int flags = properties.memoryTypes(i).propertyFlags();

            boolean hasRequiredProperties =
                    (flags & requiredProperties) == requiredProperties;

            if (supported && hasRequiredProperties) {
                return i;
            }
        }

        throw new IllegalStateException(
                "No compatible host-visible coherent memory type found"
        );
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(
                    operation + " failed with VkResult " + result
            );
        }
    }

    public long nodeBuffer() {
        ensureOpen();
        return nodeBuffer;
    }

    public long triangleIndexBuffer() {
        ensureOpen();
        return triangleIndexBuffer;
    }

    public int nodeCount() {
        return nodeCount;
    }

    public int triangleCount() {
        return triangleCount;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("GpuBvh is closed");
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }

        if (triangleIndexBuffer != 0) {
            vkDestroyBuffer(device, triangleIndexBuffer, null);
            triangleIndexBuffer = 0;
        }

        if (triangleIndexMemory != 0) {
            vkFreeMemory(device, triangleIndexMemory, null);
            triangleIndexMemory = 0;
        }

        if (nodeBuffer != 0) {
            vkDestroyBuffer(device, nodeBuffer, null);
            nodeBuffer = 0;
        }

        if (nodeMemory != 0) {
            vkFreeMemory(device, nodeMemory, null);
            nodeMemory = 0;
        }

        closed = true;
    }

    private record BufferAllocation(long buffer, long memory) {}

    private static final class LongBufferPointer {
        private final java.nio.LongBuffer buffer;

        private LongBufferPointer(MemoryStack stack) {
            buffer = stack.mallocLong(1);
        }

        private java.nio.LongBuffer buffer() {
            return buffer;
        }

        private long get() {
            return buffer.get(0);
        }
    }
}
