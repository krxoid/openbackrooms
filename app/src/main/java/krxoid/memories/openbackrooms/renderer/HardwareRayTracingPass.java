
package krxoid.memories.openbackrooms.renderer;

import krxoid.memories.openbackrooms.world.geometry.AreaLight;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.List;

import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR;
import static org.lwjgl.vulkan.KHRRayTracingPipeline.*;
import static org.lwjgl.vulkan.VK10.*;

public final class HardwareRayTracingPass implements AutoCloseable {

    private static final int FRAMES_IN_FLIGHT = 2;

    private final VulkanDevice device;
    private final GeometryArena geometryArena;
    private final GeometryAllocation roomAllocation;
    private final int width;
    private final int height;
    private final List<AreaLight> lights;

    private BottomLevelAccelerationStructure roomBlas;
    private TopLevelAccelerationStructure roomTlas;
    private HardwareRayTracingPipeline pipeline;
    private GpuBuffer lightBuffer;

    private TextureArray albedoTextures;
    private TextureArray normalTextures;
    private TextureArray roughnessTextures;
    private TextureArray metallicTextures;

    private RayTracingOutput[] outputs = new RayTracingOutput[0];

    private long descriptorPool;
    private long[] descriptorSets = new long[0];

    private final boolean[] outputInitialized =
            new boolean[FRAMES_IN_FLIGHT];

    public HardwareRayTracingPass(
            VulkanDevice device,
            GeometryArena geometryArena,
            GeometryAllocation roomAllocation,
            List<AreaLight> lights,
            int width,
            int height
    ) {
        this.device = device;
        this.geometryArena = geometryArena;
        this.roomAllocation = roomAllocation;
        this.lights = List.copyOf(lights);
        this.width = width;
        this.height = height;
    }

    public void initialize() {
        try {
            roomBlas = new BottomLevelAccelerationStructure(
                    device,
                    geometryArena,
                    roomAllocation
            );
            roomBlas.build();

            roomTlas = new TopLevelAccelerationStructure(device, roomBlas);
            roomTlas.build();

            pipeline = new HardwareRayTracingPipeline(device);
            pipeline.initialize();

            createTextures();
            createOutputs();
            createLightBuffer();
            createDescriptors();

            System.out.println("Hardware RT pass initialized.");
        } catch (RuntimeException exception) {
            close();
            throw exception;
        }
    }

    private void createTextures() {
        albedoTextures = new TextureArray(
                device,
                TextureArray.MapType.ALBEDO
        );
        albedoTextures.create();

        normalTextures = new TextureArray(
                device,
                TextureArray.MapType.NORMAL
        );
        normalTextures.create();

        roughnessTextures = new TextureArray(
                device,
                TextureArray.MapType.ROUGHNESS
        );
        roughnessTextures.create();

        metallicTextures = new TextureArray(
                device,
                TextureArray.MapType.METALLIC
        );
        metallicTextures.create();
    }

    private void createOutputs() {
        outputs = new RayTracingOutput[FRAMES_IN_FLIGHT];

        for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
            outputs[i] = new RayTracingOutput(device, width, height);
            outputs[i].create();
        }
    }

    private VkDescriptorImageInfo.Buffer createImageInfo(
            TextureArray texture,
            MemoryStack stack
    ) {
        VkDescriptorImageInfo.Buffer info =
                VkDescriptorImageInfo.calloc(1, stack);

        info.get(0)
                .sampler(texture.sampler())
                .imageView(texture.view())
                .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

        return info;
    }

    private void createDescriptors() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer poolSizes =
                    VkDescriptorPoolSize.calloc(4, stack);

            poolSizes.get(0)
                    .type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                    .descriptorCount(FRAMES_IN_FLIGHT);

            poolSizes.get(1)
                    .type(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
                    .descriptorCount(FRAMES_IN_FLIGHT);

            poolSizes.get(2)
                    .type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(FRAMES_IN_FLIGHT * 7);

            poolSizes.get(3)
                    .type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(FRAMES_IN_FLIGHT * 7);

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

                // Binding 0: Output image.
                VkDescriptorImageInfo.Buffer outputInfo =
                        VkDescriptorImageInfo.calloc(1, stack);

                outputInfo.get(0)
                        .imageView(outputs[i].view())
                        .imageLayout(VK_IMAGE_LAYOUT_GENERAL);

                // Bindings 6-9: PBR texture arrays.
                VkDescriptorImageInfo.Buffer albedoInfo =
                        createImageInfo(albedoTextures, stack);

                VkDescriptorImageInfo.Buffer normalInfo =
                        createImageInfo(normalTextures, stack);

                VkDescriptorImageInfo.Buffer roughnessInfo =
                        createImageInfo(roughnessTextures, stack);

                VkDescriptorImageInfo.Buffer metallicInfo =
                        createImageInfo(metallicTextures, stack);

                // Binding 1: TLAS.
                VkWriteDescriptorSetAccelerationStructureKHR asInfo =
                        VkWriteDescriptorSetAccelerationStructureKHR
                                .calloc(stack)
                                .sType$Default()
                                .pAccelerationStructures(
                                        stack.longs(roomTlas.handle())
                                );

                // Binding 2: Vertices.
                VkDescriptorBufferInfo.Buffer vertexInfo =
                        VkDescriptorBufferInfo.calloc(1, stack);

                vertexInfo.get(0)
                        .buffer(geometryArena.vertexBuffer().buffer())
                        .offset(0)
                        .range(VK_WHOLE_SIZE);

                // Binding 3: Indices.
                VkDescriptorBufferInfo.Buffer indexInfo =
                        VkDescriptorBufferInfo.calloc(1, stack);

                indexInfo.get(0)
                        .buffer(geometryArena.indexBuffer().buffer())
                        .offset(0)
                        .range(VK_WHOLE_SIZE);

                // Binding 4: Triangle material indices.
                VkDescriptorBufferInfo.Buffer triangleMaterialInfo =
                        VkDescriptorBufferInfo.calloc(1, stack);

                triangleMaterialInfo.get(0)
                        .buffer(geometryArena.triangleMaterialBuffer().buffer())
                        .offset(0)
                        .range(VK_WHOLE_SIZE);

                // Binding 5: Material -> texture layer.
                VkDescriptorBufferInfo.Buffer materialLayerInfo =
                        VkDescriptorBufferInfo.calloc(1, stack);

                VkDescriptorBufferInfo.Buffer metadataInfo =
                        VkDescriptorBufferInfo.calloc(1, stack);

                metadataInfo.get(0)
                        .buffer(geometryArena.metadataBuffer().buffer())
                        .offset(0)
                        .range(VK_WHOLE_SIZE);

                VkDescriptorBufferInfo.Buffer emissionInfo =
                        VkDescriptorBufferInfo.calloc(1, stack);

                emissionInfo.get(0)
                        .buffer(geometryArena.materialEmissionBuffer().buffer())
                        .offset(0)
                        .range(VK_WHOLE_SIZE);

                VkDescriptorBufferInfo.Buffer lightInfo =
                        VkDescriptorBufferInfo.calloc(1, stack);

                lightInfo.get(0)
                        .buffer(lightBuffer.buffer())
                        .offset(0)
                        .range(VK_WHOLE_SIZE);

                materialLayerInfo.get(0)
                        .buffer(geometryArena.materialLayerBuffer().buffer())
                        .offset(0)
                        .range(VK_WHOLE_SIZE);

                VkWriteDescriptorSet.Buffer writes =
                        VkWriteDescriptorSet.calloc(13, stack);

                writes.get(0)
                        .sType$Default()
                        .dstSet(descriptorSets[i])
                        .dstBinding(0)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                        .pImageInfo(outputInfo);

                writes.get(1)
                        .sType$Default()
                        .pNext(asInfo.address())
                        .dstSet(descriptorSets[i])
                        .dstBinding(1)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR);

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

                writes.get(4)
                        .sType$Default()
                        .dstSet(descriptorSets[i])
                        .dstBinding(4)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .pBufferInfo(triangleMaterialInfo);

                writes.get(5)
                        .sType$Default()
                        .dstSet(descriptorSets[i])
                        .dstBinding(5)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .pBufferInfo(materialLayerInfo);

                writes.get(6)
                        .sType$Default()
                        .dstSet(descriptorSets[i])
                        .dstBinding(6)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .pImageInfo(albedoInfo);

                writes.get(7)
                        .sType$Default()
                        .dstSet(descriptorSets[i])
                        .dstBinding(7)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .pImageInfo(normalInfo);

                writes.get(8)
                        .sType$Default()
                        .dstSet(descriptorSets[i])
                        .dstBinding(8)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .pImageInfo(roughnessInfo);

                writes.get(9)
                        .sType$Default()
                        .dstSet(descriptorSets[i])
                        .dstBinding(9)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .pImageInfo(metallicInfo);

                writes.get(10)
                        .sType$Default()
                        .dstSet(descriptorSets[i])
                        .dstBinding(10)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .pBufferInfo(metadataInfo);

                writes.get(11)
                        .sType$Default()
                        .dstSet(descriptorSets[i])
                        .dstBinding(11)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .pBufferInfo(emissionInfo);

                writes.get(12)
                        .sType$Default()
                        .dstSet(descriptorSets[i])
                        .dstBinding(12)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .pBufferInfo(lightInfo);

                vkUpdateDescriptorSets(device.device(), writes, null);
            }
        }
    }

    private void createLightBuffer() {
        int lightCount = lights.size();

        if (lightCount < 0) {
            throw new IllegalStateException("Invalid area light count");
        }

        long bufferSize = Math.addExact(
                16L,
                Math.multiplyExact(64L, lightCount)
        );

        ByteBuffer data = MemoryUtil.memAlloc(Math.toIntExact(bufferSize));

        try {
            // std430 header: uint lightCount + three padding uints.
            data.putInt(lightCount);
            data.putInt(0);
            data.putInt(0);
            data.putInt(0);

            for (AreaLight light : lights) {
                putVector4(data, light.position());
                putVector4(data, light.right());
                putVector4(data, light.up());
                putVector4(data, light.radiance());
            }

            data.flip();

            lightBuffer = new GpuBuffer(device);
            lightBuffer.create(
                    bufferSize,
                    VK_BUFFER_USAGE_STORAGE_BUFFER_BIT,
                    null
            );
            lightBuffer.upload(0, data);
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    private static void putVector4(ByteBuffer buffer, org.joml.Vector3f vector) {
        buffer.putFloat(vector.x);
        buffer.putFloat(vector.y);
        buffer.putFloat(vector.z);
        buffer.putFloat(0.0f);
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

        if (lightBuffer != null) {
            lightBuffer.close();
            lightBuffer = null;
        }

        if (albedoTextures != null) {
            albedoTextures.close();
            albedoTextures = null;
        }

        if (normalTextures != null) {
            normalTextures.close();
            normalTextures = null;
        }

        if (roughnessTextures != null) {
            roughnessTextures.close();
            roughnessTextures = null;
        }

        if (metallicTextures != null) {
            metallicTextures.close();
            metallicTextures = null;
        }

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
