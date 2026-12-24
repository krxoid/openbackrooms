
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
    private static final int MOVING_SAMPLES_PER_FRAME = 1;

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
    private GpuBuffer lightGridBuffer;

    private TextureArray albedoTextures;
    private TextureArray normalTextures;
    private TextureArray roughnessTextures;
    private TextureArray metallicTextures;

    private RayTracingOutput[] outputs = new RayTracingOutput[0];

    private long descriptorPool;
    private long[] descriptorSets = new long[0];

    private final boolean[] outputInitialized =
            new boolean[FRAMES_IN_FLIGHT];

    private int sampleSequence;
    private float[] previousCameraState;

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
            createLightGridBuffer();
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
                    .descriptorCount(FRAMES_IN_FLIGHT * 2);

            poolSizes.get(1)
                    .type(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
                    .descriptorCount(FRAMES_IN_FLIGHT);

            poolSizes.get(2)
                    .type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(FRAMES_IN_FLIGHT * 8);

            poolSizes.get(3)
                    .type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(FRAMES_IN_FLIGHT * 4);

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

                // Binding 13: Previous accumulated image.
                VkDescriptorImageInfo.Buffer historyInfo =
                        VkDescriptorImageInfo.calloc(1, stack);

                int historyFrame = 1 - i;

                historyInfo.get(0)
                        .imageView(outputs[historyFrame].view())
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

                VkDescriptorBufferInfo.Buffer lightGridInfo =
                        VkDescriptorBufferInfo.calloc(1, stack);

                lightGridInfo.get(0)
                        .buffer(lightGridBuffer.buffer())
                        .offset(0)
                        .range(VK_WHOLE_SIZE);

                materialLayerInfo.get(0)
                        .buffer(geometryArena.materialLayerBuffer().buffer())
                        .offset(0)
                        .range(VK_WHOLE_SIZE);

                VkWriteDescriptorSet.Buffer writes =
                        VkWriteDescriptorSet.calloc(15, stack);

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

                writes.get(13)
                        .sType$Default()
                        .dstSet(descriptorSets[i])
                        .dstBinding(13)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                        .pImageInfo(historyInfo);

                writes.get(14)
                        .sType$Default()
                        .dstSet(descriptorSets[i])
                        .dstBinding(14)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .pBufferInfo(lightGridInfo);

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
                Math.multiplyExact(80L, lightCount)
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

                float luminance =
                        light.radiance().x * 0.2126f +
                        light.radiance().y * 0.7152f +
                        light.radiance().z * 0.0722f;
                putVector4(data, light.radiance(), luminance);

                var normal = new org.joml.Vector3f(light.right())
                        .cross(light.up());
                float normalLength = normal.length();
                if (normalLength > 1e-6f) {
                    normal.div(normalLength);
                } else {
                    normal.set(0.0f, -1.0f, 0.0f);
                }

                float area = 4.0f
                        * light.right().length()
                        * light.up().length();
                putVector4(data, normal, area);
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
        putVector4(buffer, vector, 0.0f);
    }

    private static void putVector4(
            ByteBuffer buffer,
            org.joml.Vector3f vector,
            float w
    ) {
        buffer.putFloat(vector.x);
        buffer.putFloat(vector.y);
        buffer.putFloat(vector.z);
        buffer.putFloat(w);
    }

    private void createLightGridBuffer() {
        final float cellSize = 2.0f;
        int lightCount = lights.size();

        float minX = 0.0f;
        float minZ = 0.0f;
        float maxX = 0.0f;
        float maxZ = 0.0f;

        if (lightCount > 0) {
            minX = Float.POSITIVE_INFINITY;
            minZ = Float.POSITIVE_INFINITY;
            maxX = Float.NEGATIVE_INFINITY;
            maxZ = Float.NEGATIVE_INFINITY;

            for (AreaLight light : lights) {
                minX = Math.min(minX, light.position().x);
                minZ = Math.min(minZ, light.position().z);
                maxX = Math.max(maxX, light.position().x);
                maxZ = Math.max(maxZ, light.position().z);
            }

            minX -= 0.01f;
            minZ -= 0.01f;
            maxX += 0.01f;
            maxZ += 0.01f;
        }

        float inverseCellSize = 1.0f / cellSize;
        int cellsX = 1;
        int cellsZ = 1;

        if (lightCount > 0) {
            cellsX = Math.max(
                    1,
                    (int) Math.ceil((maxX - minX) * inverseCellSize)
            );
            cellsZ = Math.max(
                    1,
                    (int) Math.ceil((maxZ - minZ) * inverseCellSize)
            );
        }

        int cellCount = Math.multiplyExact(cellsX, cellsZ);
        int[] cellLightCounts = new int[cellCount];
        int[] lightCells = new int[lightCount];

        for (int i = 0; i < lightCount; i++) {
            var position = lights.get(i).position();
            int cellX = Math.clamp(
                    (int) Math.floor((position.x - minX) * inverseCellSize),
                    0,
                    cellsX - 1
            );
            int cellZ = Math.clamp(
                    (int) Math.floor((position.z - minZ) * inverseCellSize),
                    0,
                    cellsZ - 1
            );
            int cell = cellZ * cellsX + cellX;
            lightCells[i] = cell;
            cellLightCounts[cell]++;
        }

        int[] cellOffsets = new int[cellCount + 1];

        for (int cell = 0; cell < cellCount; cell++) {
            cellOffsets[cell + 1] = cellOffsets[cell] + cellLightCounts[cell];
        }

        int[] cursors = cellOffsets.clone();
        int[] lightEntries = new int[lightCount];

        for (int i = 0; i < lightCount; i++) {
            int cell = lightCells[i];
            lightEntries[cursors[cell]++] = i;
        }

        int headerSize = 8;
        long bufferSize = 4L * (
                headerSize + cellCount + 1L + lightCount
        );
        ByteBuffer data = MemoryUtil.memAlloc(Math.toIntExact(bufferSize));

        try {
            data.putInt(cellsX);
            data.putInt(cellsZ);
            data.putInt(Float.floatToRawIntBits(minX));
            data.putInt(Float.floatToRawIntBits(minZ));
            data.putInt(Float.floatToRawIntBits(inverseCellSize));
            data.putInt(0);
            data.putInt(0);
            data.putInt(0);

            for (int offset : cellOffsets) {
                data.putInt(offset);
            }

            for (int entry : lightEntries) {
                data.putInt(entry);
            }

            data.flip();

            lightGridBuffer = new GpuBuffer(device);
            lightGridBuffer.create(
                    bufferSize,
                    VK_BUFFER_USAGE_STORAGE_BUFFER_BIT,
                    null
            );
            lightGridBuffer.upload(0, data);
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    private static float[] captureCameraState(Camera camera, float aspect) {
        var position = camera.position();
        var front = camera.front();
        var right = camera.right();
        var up = camera.up();

        return new float[] {
                position.x, position.y, position.z,
                front.x, front.y, front.z,
                right.x, right.y, right.z,
                up.x, up.y, up.z,
                aspect
        };
    }

    private static boolean cameraStateDiffers(
            float[] state,
            float[] previousState
    ) {
        for (int i = 0; i < state.length; i++) {
            if (Math.abs(state[i] - previousState[i]) > 1e-4f) {
                return true;
            }
        }

        return false;
    }

    private static boolean shouldResetHistory(
            float[] state,
            float[] previousState
    ) {
        float dx = state[0] - previousState[0];
        float dy = state[1] - previousState[1];
        float dz = state[2] - previousState[2];

        if (dx * dx + dy * dy + dz * dz > 16.0f) {
            return true;
        }

        float frontDot =
                state[3] * previousState[3] +
                state[4] * previousState[4] +
                state[5] * previousState[5];

        if (frontDot < 0.0f) {
            return true;
        }

        return Math.abs(state[12] - previousState[12]) > 1e-4f;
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
        RayTracingOutput history = outputs[1 - frame];

        float aspect = (float) output.width() / output.height();
        float[] cameraState = captureCameraState(camera, aspect);
        boolean resetHistory = previousCameraState == null ||
                shouldResetHistory(cameraState, previousCameraState);
        boolean cameraMoved = resetHistory ||
                cameraStateDiffers(cameraState, previousCameraState);

        if (resetHistory) {
            sampleSequence = 0;
        }

        int samplesPerFrame = cameraMoved ? MOVING_SAMPLES_PER_FRAME : 1;
        int firstSample = sampleSequence + 1;

        VkImageMemoryBarrier.Buffer barriers =
                VkImageMemoryBarrier.calloc(2, stack);

        for (int i = 0; i < 2; i++) {
            boolean isOutput = i == 0;
            RayTracingOutput target = isOutput ? output : history;
            boolean initialized = outputInitialized[isOutput ? frame : 1 - frame];

            barriers.get(i)
                    .sType$Default()
                    .srcAccessMask(
                            initialized
                                    ? VK_ACCESS_SHADER_READ_BIT |
                                      VK_ACCESS_SHADER_WRITE_BIT
                                    : 0
                    )
                    .dstAccessMask(
                            isOutput
                                    ? VK_ACCESS_SHADER_WRITE_BIT
                                    : VK_ACCESS_SHADER_READ_BIT
                    )
                    .oldLayout(
                            initialized
                                    ? VK_IMAGE_LAYOUT_GENERAL
                                    : VK_IMAGE_LAYOUT_UNDEFINED
                    )
                    .newLayout(VK_IMAGE_LAYOUT_GENERAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(target.image());

            barriers.get(i).subresourceRange()
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0)
                    .levelCount(1)
                    .baseArrayLayer(0)
                    .layerCount(1);
        }

        vkCmdPipelineBarrier(
                commandBuffer,
                VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR |
                        VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR,
                0,
                null,
                null,
                barriers
        );

        outputInitialized[frame] = true;
        outputInitialized[1 - frame] = true;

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

        ByteBuffer cameraData = stack.malloc(176);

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

        float tanHalfFov = (float) Math.tan(Math.toRadians(70.0) * 0.5);
        float pixelAngularSize = 2.0f * tanHalfFov / height;

        cameraData.putFloat(aspect)
                .putFloat(tanHalfFov)
                .putFloat(pixelAngularSize)
                .putFloat(0.0f);

        cameraData.putInt(firstSample)
                .putInt(samplesPerFrame)
                .putInt(resetHistory ? 1 : 0)
                .putInt(cameraMoved ? 1 : 0);

        float[] previousCamera = previousCameraState != null
                ? previousCameraState
                : cameraState;

        cameraData.putFloat(previousCamera[0])
                .putFloat(previousCamera[1])
                .putFloat(previousCamera[2])
                .putFloat(0.0f);

        cameraData.putFloat(previousCamera[3])
                .putFloat(previousCamera[4])
                .putFloat(previousCamera[5])
                .putFloat(0.0f);

        cameraData.putFloat(previousCamera[6])
                .putFloat(previousCamera[7])
                .putFloat(previousCamera[8])
                .putFloat(0.0f);

        cameraData.putFloat(previousCamera[9])
                .putFloat(previousCamera[10])
                .putFloat(previousCamera[11])
                .putFloat(0.0f);

        cameraData.putFloat(previousCamera[12])
                .putFloat(tanHalfFov)
                .putFloat(pixelAngularSize)
                .putFloat(0.0f);

        cameraData.flip();

        sampleSequence += samplesPerFrame;
        previousCameraState = cameraState;

        vkCmdPushConstants(
                commandBuffer,
                pipeline.pipelineLayout(),
                VK_SHADER_STAGE_RAYGEN_BIT_KHR |
                        VK_SHADER_STAGE_CLOSEST_HIT_BIT_KHR,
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

        if (lightGridBuffer != null) {
            lightGridBuffer.close();
            lightGridBuffer = null;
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
