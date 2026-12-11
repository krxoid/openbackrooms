
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR;
import static org.lwjgl.vulkan.KHRRayTracingPipeline.*;
import static org.lwjgl.vulkan.VK10.*;

public final class HardwareRayTracingPass implements AutoCloseable {

    private static final int FRAMES_IN_FLIGHT = 2;

    private final VulkanDevice device;
    private final GpuMesh roomMesh;
    private final int width;
    private final int height;

    private BottomLevelAccelerationStructure roomBlas;
    private TopLevelAccelerationStructure roomTlas;
    private HardwareRayTracingPipeline pipeline;

    private RayTracingOutput[] outputs = new RayTracingOutput[0];

    private long descriptorPool;
    private long[] descriptorSets = new long[0];

    private final boolean[] outputInitialized =
            new boolean[FRAMES_IN_FLIGHT];

    public HardwareRayTracingPass(
            VulkanDevice device,
            GpuMesh roomMesh,
            int width,
            int height
    ) {
        this.device = device;
        this.roomMesh = roomMesh;
        this.width = width;
        this.height = height;
    }

    public void initialize() {
        try {
            roomBlas = new BottomLevelAccelerationStructure(device, roomMesh);
            roomBlas.build();

            roomTlas = new TopLevelAccelerationStructure(device, roomBlas);
            roomTlas.build();

            pipeline = new HardwareRayTracingPipeline(device);
            pipeline.initialize();

            createOutputs();
            createDescriptors();

            System.out.println("Hardware RT pass initialized.");
        } catch (RuntimeException exception) {
            close();
            throw exception;
        }
    }

    private void createOutputs() {
        outputs = new RayTracingOutput[FRAMES_IN_FLIGHT];

        for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
            outputs[i] = new RayTracingOutput(device, width, height);
            outputs[i].create();
        }
    }

    private void createDescriptors() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer poolSizes =
                    VkDescriptorPoolSize.calloc(3, stack);

            poolSizes.get(0)
                    .type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                    .descriptorCount(FRAMES_IN_FLIGHT);

            poolSizes.get(1)
                    .type(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
                    .descriptorCount(FRAMES_IN_FLIGHT);

            poolSizes.get(2)
                    .type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(FRAMES_IN_FLIGHT * 2);

            VkDescriptorPoolCreateInfo poolInfo =
                    VkDescriptorPoolCreateInfo.calloc(stack)
                            .sType$Default()
                            .maxSets(FRAMES_IN_FLIGHT)
                            .pPoolSizes(poolSizes);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateDescriptorPool(
                            device.device(), poolInfo, null, pointer
                    ),
                    "Creating RT descriptor pool"
            );

            descriptorPool = pointer.get(0);

            LongBuffer layouts = stack.mallocLong(FRAMES_IN_FLIGHT);

            for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
                layouts.put(i, pipeline.descriptorSetLayout());
            }

            VkDescriptorSetAllocateInfo allocateInfo =
                    VkDescriptorSetAllocateInfo.calloc(stack)
                            .sType$Default()
                            .descriptorPool(descriptorPool)
                            .pSetLayouts(layouts);

            LongBuffer sets = stack.mallocLong(FRAMES_IN_FLIGHT);

            check(
                    vkAllocateDescriptorSets(
                            device.device(), allocateInfo, sets
                    ),
                    "Allocating RT descriptor sets"
            );

            descriptorSets = new long[FRAMES_IN_FLIGHT];

            for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
                descriptorSets[i] = sets.get(i);

                VkDescriptorImageInfo.Buffer imageInfo =
                        VkDescriptorImageInfo.calloc(1, stack);

                imageInfo.get(0)
                        .imageView(outputs[i].view())
                        .imageLayout(VK_IMAGE_LAYOUT_GENERAL);

                VkWriteDescriptorSetAccelerationStructureKHR asInfo =
                        VkWriteDescriptorSetAccelerationStructureKHR
                                .calloc(stack)
                                .sType$Default()
                                .pAccelerationStructures(
                                        stack.longs(roomTlas.handle())
                                );

                VkDescriptorBufferInfo.Buffer vertexInfo =
                        VkDescriptorBufferInfo.calloc(1, stack);

                vertexInfo.get(0)
                        .buffer(roomMesh.vertexBuffer())
                        .offset(0)
                        .range(VK_WHOLE_SIZE);

                VkDescriptorBufferInfo.Buffer indexInfo =
                        VkDescriptorBufferInfo.calloc(1, stack);

                indexInfo.get(0)
                        .buffer(roomMesh.indexBuffer())
                        .offset(0)
                        .range(VK_WHOLE_SIZE);

                VkWriteDescriptorSet.Buffer writes =
                        VkWriteDescriptorSet.calloc(4, stack);

                writes.get(0)
                        .sType$Default()
                        .dstSet(descriptorSets[i])
                        .dstBinding(0)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                        .pImageInfo(imageInfo);

                writes.get(1)
                        .sType$Default()
                        .pNext(asInfo.address())
                        .dstSet(descriptorSets[i])
                        .dstBinding(1)
                        .descriptorCount(1)
                        .descriptorType(
                                VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR
                        );

                writes.get(2)
                        .sType$Default()
                        .dstSet(descriptorSets[i])
                        .dstBinding(2)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .pBufferInfo(vertexInfo);

                writes.get(3)
                        .sType$Default()
                        .dstSet(descriptorSets[i])
                        .dstBinding(3)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .pBufferInfo(indexInfo);

                vkUpdateDescriptorSets(device.device(), writes, null);
            }
        }
    }

    public void record(
            VkCommandBuffer commandBuffer,
            int frame,
            Camera camera,
            MemoryStack stack
    ) {
        if (pipeline == null) {
            return;
        }

        RayTracingOutput output = outputs[frame];
        boolean initialized = outputInitialized[frame];

        VkImageMemoryBarrier.Buffer barrier =
                VkImageMemoryBarrier.calloc(1, stack);

        barrier.get(0)
                .sType$Default()
                .srcAccessMask(
                        initialized
                                ? VK_ACCESS_SHADER_READ_BIT
                                : 0
                )
                .dstAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                .oldLayout(
                        initialized
                                ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                                : VK_IMAGE_LAYOUT_UNDEFINED
                )
                .newLayout(VK_IMAGE_LAYOUT_GENERAL)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(output.image());

        barrier.get(0).subresourceRange()
                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                .baseMipLevel(0)
                .levelCount(1)
                .baseArrayLayer(0)
                .layerCount(1);

        vkCmdPipelineBarrier(
                commandBuffer,
                initialized
                        ? VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
                        : VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR,
                0,
                null,
                null,
                barrier
        );

        vkCmdBindPipeline(
                commandBuffer,
                VK_PIPELINE_BIND_POINT_RAY_TRACING_KHR,
                pipeline.pipeline()
        );

        vkCmdBindDescriptorSets(
                commandBuffer,
                VK_PIPELINE_BIND_POINT_RAY_TRACING_KHR,
                pipeline.pipelineLayout(),
                0,
                stack.longs(descriptorSets[frame]),
                null
        );

        ByteBuffer cameraData = stack.malloc(80);

        var position = camera.position();
        var front = camera.front();
        var right = camera.right();
        var up = camera.up();

        cameraData.putFloat(position.x).putFloat(position.y)
                .putFloat(position.z).putFloat(0.0f);

        cameraData.putFloat(front.x).putFloat(front.y)
                .putFloat(front.z).putFloat(0.0f);

        cameraData.putFloat(right.x).putFloat(right.y)
                .putFloat(right.z).putFloat(0.0f);

        cameraData.putFloat(up.x).putFloat(up.y)
                .putFloat(up.z).putFloat(0.0f);

        float aspect = (float) output.width() / output.height();
        float tanHalfFov = (float) Math.tan(Math.toRadians(70.0) * 0.5);

        cameraData.putFloat(aspect)
                .putFloat(tanHalfFov)
                .putFloat(0.0f)
                .putFloat(0.0f);

        cameraData.flip();

        vkCmdPushConstants(
                commandBuffer,
                pipeline.pipelineLayout(),
                VK_SHADER_STAGE_RAYGEN_BIT_KHR,
                0,
                cameraData
        );

        VkStridedDeviceAddressRegionKHR raygen =
                VkStridedDeviceAddressRegionKHR.calloc(stack)
                        .deviceAddress(pipeline.raygenAddress())
                        .stride(pipeline.raygenStride())
                        .size(pipeline.raygenSize());

        VkStridedDeviceAddressRegionKHR miss =
                VkStridedDeviceAddressRegionKHR.calloc(stack)
                        .deviceAddress(pipeline.missAddress())
                        .stride(pipeline.missStride())
                        .size(pipeline.missSize());

        VkStridedDeviceAddressRegionKHR hit =
                VkStridedDeviceAddressRegionKHR.calloc(stack)
                        .deviceAddress(pipeline.hitAddress())
                        .stride(pipeline.hitStride())
                        .size(pipeline.hitSize());

        VkStridedDeviceAddressRegionKHR callable =
                VkStridedDeviceAddressRegionKHR.calloc(stack);

        vkCmdTraceRaysKHR(
                commandBuffer,
                raygen,
                miss,
                hit,
                callable,
                output.width(),
                output.height(),
                1
        );

        outputInitialized[frame] = true;
    }


    public void prepareForSampling(
            VkCommandBuffer commandBuffer,
            int frame,
            MemoryStack stack
    ) {
        RayTracingOutput output = outputs[frame];

        VkImageMemoryBarrier.Buffer barrier =
                VkImageMemoryBarrier.calloc(1, stack);

        barrier.get(0)
                .sType$Default()
                .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                .oldLayout(VK_IMAGE_LAYOUT_GENERAL)
                .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(output.image());

        barrier.get(0).subresourceRange()
                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                .baseMipLevel(0)
                .levelCount(1)
                .baseArrayLayer(0)
                .layerCount(1);

        vkCmdPipelineBarrier(
                commandBuffer,
                VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                0,
                null,
                null,
                barrier
        );
    }

    public long outputView(int frame) {
        return outputs[frame].view();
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
        if (device.device() == null) {
            return;
        }

        vkDeviceWaitIdle(device.device());

        if (descriptorPool != VK_NULL_HANDLE) {
            vkDestroyDescriptorPool(
                    device.device(), descriptorPool, null
            );
            descriptorPool = VK_NULL_HANDLE;
        }

        descriptorSets = new long[0];

        for (RayTracingOutput output : outputs) {
            if (output != null) {
                output.close();
            }
        }

        outputs = new RayTracingOutput[0];

        if (pipeline != null) {
            pipeline.close();
            pipeline = null;
        }

        if (roomTlas != null) {
            roomTlas.close();
            roomTlas = null;
        }

        if (roomBlas != null) {
            roomBlas.close();
            roomBlas = null;
        }
    }
}
