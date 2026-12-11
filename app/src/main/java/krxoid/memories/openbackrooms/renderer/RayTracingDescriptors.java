
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

public final class RayTracingDescriptors implements AutoCloseable {

    private static final int BUFFER_COUNT = 6;

    private final VkDevice device;

    private long descriptorPool;
    private long descriptorSet;


    public RayTracingDescriptors(
            VulkanDevice vulkanDevice,
            RayTracingPipeline pipeline,
            GpuBvh bvh,
            GpuMesh mesh,
            long rayBuffer,
            long rayBufferSize,
            long hitBuffer,
            long hitBufferSize
    ) {
        this(
                vulkanDevice,
                pipeline,
                new long[] {
                        bvh.nodeBuffer(),
                        bvh.triangleIndexBuffer(),
                        mesh.vertexBuffer(),
                        mesh.indexBuffer(),
                        rayBuffer,
                        hitBuffer
                },
                new long[] {
                        Math.multiplyExact((long) bvh.nodeCount(), GpuBvh.NODE_SIZE),
                        Math.multiplyExact((long) bvh.triangleCount(), Integer.BYTES),
                        Math.multiplyExact((long) mesh.vertexCount(), 32L),
                        Math.multiplyExact((long) mesh.indexCount(), Integer.BYTES),
                        rayBufferSize,
                        hitBufferSize
                }
        );
    }


    public RayTracingDescriptors(
            VulkanDevice vulkanDevice,
            RayTracingPipeline pipeline,
            long[] buffers,
            long[] bufferSizes
    ) {
        if (vulkanDevice == null || vulkanDevice.device() == null) {
            throw new IllegalArgumentException("Vulkan device is not initialized");
        }

        if (pipeline == null) {
            throw new IllegalArgumentException("Pipeline is required");
        }

        if (buffers == null || bufferSizes == null ||
                buffers.length != BUFFER_COUNT ||
                bufferSizes.length != BUFFER_COUNT) {
            throw new IllegalArgumentException(
                    "Exactly six buffers and six buffer sizes are required"
            );
        }

        for (int i = 0; i < BUFFER_COUNT; i++) {
            if (buffers[i] == VK_NULL_HANDLE || bufferSizes[i] <= 0) {
                throw new IllegalArgumentException(
                        "Invalid buffer at binding " + i
                );
            }
        }

        this.device = vulkanDevice.device();

        try {
            createDescriptorPool();
            allocateDescriptorSet(pipeline.descriptorSetLayout());
            updateDescriptors(buffers, bufferSizes);
        } catch (RuntimeException exception) {
            close();
            throw exception;
        }
    }

    private void createDescriptorPool() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer poolSizes =
                    VkDescriptorPoolSize.calloc(1, stack);

            poolSizes.get(0)
                    .type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(BUFFER_COUNT);

            VkDescriptorPoolCreateInfo createInfo =
                    VkDescriptorPoolCreateInfo.calloc(stack)
                            .sType$Default()
                            .maxSets(1)
                            .pPoolSizes(poolSizes);

            LongBuffer pointer = stack.mallocLong(1);

            check(vkCreateDescriptorPool(
                    device,
                    createInfo,
                    null,
                    pointer
            ), "create descriptor pool");

            descriptorPool = pointer.get(0);
        }
    }

    private void allocateDescriptorSet(long layout) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetAllocateInfo allocateInfo =
                    VkDescriptorSetAllocateInfo.calloc(stack)
                            .sType$Default()
                            .descriptorPool(descriptorPool)
                            .pSetLayouts(stack.longs(layout));

            LongBuffer pointer = stack.mallocLong(1);

            check(vkAllocateDescriptorSets(
                    device,
                    allocateInfo,
                    pointer
            ), "allocate descriptor set");

            descriptorSet = pointer.get(0);
        }
    }

    private void updateDescriptors(
            long[] buffers,
            long[] bufferSizes
    ) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorBufferInfo.Buffer bufferInfos =
                    VkDescriptorBufferInfo.calloc(BUFFER_COUNT, stack);

            VkWriteDescriptorSet.Buffer writes =
                    VkWriteDescriptorSet.calloc(BUFFER_COUNT, stack);

            for (int i = 0; i < BUFFER_COUNT; i++) {
                bufferInfos.get(i)
                        .buffer(buffers[i])
                        .offset(0)
                        .range(bufferSizes[i]);

                writes.get(i)
                        .sType$Default()
                        .dstSet(descriptorSet)
                        .dstBinding(i)
                        .dstArrayElement(0)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .descriptorCount(1)
                        .pBufferInfo(bufferInfos.position(i));
            }

            vkUpdateDescriptorSets(
                    device,
                    writes,
                    null
            );
        }
    }

    public long descriptorSet() {
        if (descriptorSet == VK_NULL_HANDLE) {
            throw new IllegalStateException("Descriptor set is not initialized");
        }

        return descriptorSet;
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
        if (descriptorPool != VK_NULL_HANDLE) {
            vkDestroyDescriptorPool(device, descriptorPool, null);
            descriptorPool = VK_NULL_HANDLE;
            descriptorSet = VK_NULL_HANDLE;
        }
    }
}
