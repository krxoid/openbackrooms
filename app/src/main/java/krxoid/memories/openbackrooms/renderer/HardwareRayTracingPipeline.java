
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.*;
import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.KHRRayTracingPipeline.*;

public final class HardwareRayTracingPipeline implements AutoCloseable {

    private static final int SHADER_GROUP_COUNT = 3;

    private final VulkanDevice device;

    private long descriptorSetLayout;
    private long pipelineLayout;
    private long pipeline;

    private long sbtBuffer;
    private long sbtMemory;
    private long sbtAddress;

    private long raygenAddress;
    private long missAddress;
    private long hitAddress;

    private long raygenStride;
    private long missStride;
    private long hitStride;

    private long raygenSize;
    private long missSize;
    private long hitSize;

    public HardwareRayTracingPipeline(VulkanDevice device) {
        this.device = device;
    }

    public void initialize() {
        if (!device.rayTracingSupported()) {
            throw new IllegalStateException(
                    "Hardware ray tracing is not enabled"
            );
        }

        if (pipeline != VK_NULL_HANDLE) {
            throw new IllegalStateException(
                    "Ray tracing pipeline already initialized"
            );
        }

        try {
            createDescriptorSetLayout();
            createPipelineLayout();
            createPipeline();
            createShaderBindingTable();
        } catch (RuntimeException exception) {
            close();
            throw exception;
        }
    }

    private void createDescriptorSetLayout() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer bindings =
                    VkDescriptorSetLayoutBinding.calloc(4, stack);

            bindings.get(0)
                    .binding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_RAYGEN_BIT_KHR);

            bindings.get(1)
                    .binding(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_RAYGEN_BIT_KHR);

            bindings.get(2)
                    .binding(2)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_CLOSEST_HIT_BIT_KHR);

            bindings.get(3)
                    .binding(3)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_CLOSEST_HIT_BIT_KHR);

            VkDescriptorSetLayoutCreateInfo createInfo =
                    VkDescriptorSetLayoutCreateInfo.calloc(stack)
                            .sType$Default()
                            .pBindings(bindings);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateDescriptorSetLayout(
                            device.device(),
                            createInfo,
                            null,
                            pointer
                    ),
                    "Creating RT descriptor set layout"
            );

            descriptorSetLayout = pointer.get(0);
        }
    }

    private static final int CAMERA_PUSH_CONSTANT_SIZE = 80;

    private void createPipelineLayout() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPushConstantRange.Buffer pushConstants =
                    VkPushConstantRange.calloc(1, stack);

            pushConstants.get(0)
                    .stageFlags(VK_SHADER_STAGE_RAYGEN_BIT_KHR)
                    .offset(0)
                    .size(CAMERA_PUSH_CONSTANT_SIZE);

            VkPipelineLayoutCreateInfo createInfo =
                    VkPipelineLayoutCreateInfo.calloc(stack)
                            .sType$Default()
                            .pSetLayouts(stack.longs(descriptorSetLayout))
                            .pPushConstantRanges(pushConstants);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreatePipelineLayout(
                            device.device(),
                            createInfo,
                            null,
                            pointer
                    ),
                    "Creating RT pipeline layout"
            );

            pipelineLayout = pointer.get(0);
        }
    }

    private void createPipeline() {
        long raygenModule = VK_NULL_HANDLE;
        long missModule = VK_NULL_HANDLE;
        long closestHitModule = VK_NULL_HANDLE;

        try {
            raygenModule = createShaderModule(
                    "/shaders/raygen.rgen",
                    org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_raygen_shader
            );

            missModule = createShaderModule(
                    "/shaders/miss.rmiss",
                    org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_miss_shader
            );

            closestHitModule = createShaderModule(
                    "/shaders/closesthit.rchit",
                    org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_closesthit_shader
            );

            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkPipelineShaderStageCreateInfo.Buffer stages =
                        VkPipelineShaderStageCreateInfo.calloc(
                                SHADER_GROUP_COUNT,
                                stack
                        );

                stages.get(0)
                        .sType$Default()
                        .stage(VK_SHADER_STAGE_RAYGEN_BIT_KHR)
                        .module(raygenModule)
                        .pName(stack.UTF8("main"));

                stages.get(1)
                        .sType$Default()
                        .stage(VK_SHADER_STAGE_MISS_BIT_KHR)
                        .module(missModule)
                        .pName(stack.UTF8("main"));

                stages.get(2)
                        .sType$Default()
                        .stage(VK_SHADER_STAGE_CLOSEST_HIT_BIT_KHR)
                        .module(closestHitModule)
                        .pName(stack.UTF8("main"));

                VkRayTracingShaderGroupCreateInfoKHR.Buffer groups =
                        VkRayTracingShaderGroupCreateInfoKHR.calloc(
                                SHADER_GROUP_COUNT,
                                stack
                        );

                groups.get(0)
                        .sType$Default()
                        .type(VK_RAY_TRACING_SHADER_GROUP_TYPE_GENERAL_KHR)
                        .generalShader(0)
                        .closestHitShader(VK_SHADER_UNUSED_KHR)
                        .anyHitShader(VK_SHADER_UNUSED_KHR)
                        .intersectionShader(VK_SHADER_UNUSED_KHR);

                groups.get(1)
                        .sType$Default()
                        .type(VK_RAY_TRACING_SHADER_GROUP_TYPE_GENERAL_KHR)
                        .generalShader(1)
                        .closestHitShader(VK_SHADER_UNUSED_KHR)
                        .anyHitShader(VK_SHADER_UNUSED_KHR)
                        .intersectionShader(VK_SHADER_UNUSED_KHR);

                groups.get(2)
                        .sType$Default()
                        .type(
                                VK_RAY_TRACING_SHADER_GROUP_TYPE_TRIANGLES_HIT_GROUP_KHR
                        )
                        .generalShader(VK_SHADER_UNUSED_KHR)
                        .closestHitShader(2)
                        .anyHitShader(VK_SHADER_UNUSED_KHR)
                        .intersectionShader(VK_SHADER_UNUSED_KHR);

                VkRayTracingPipelineCreateInfoKHR.Buffer createInfo =
                        VkRayTracingPipelineCreateInfoKHR.calloc(1, stack);

                createInfo.get(0)
                        .sType$Default()
                        .pStages(stages)
                        .pGroups(groups)
                        .maxPipelineRayRecursionDepth(1)
                        .layout(pipelineLayout);

                LongBuffer pointer = stack.mallocLong(1);

                check(
                        vkCreateRayTracingPipelinesKHR(
                                device.device(),
                                VK_NULL_HANDLE,
                                VK_NULL_HANDLE,
                                createInfo,
                                null,
                                pointer
                        ),
                        "Creating hardware RT pipeline"
                );

                pipeline = pointer.get(0);
            }
        } finally {
            if (raygenModule != VK_NULL_HANDLE) {
                vkDestroyShaderModule(device.device(), raygenModule, null);
            }

            if (missModule != VK_NULL_HANDLE) {
                vkDestroyShaderModule(device.device(), missModule, null);
            }

            if (closestHitModule != VK_NULL_HANDLE) {
                vkDestroyShaderModule(
                        device.device(),
                        closestHitModule,
                        null
                );
            }
        }
    }

    private long createShaderModule(
            String resource,
            int shaderKind
    ) {
        byte[] bytecode = ShaderCompiler.compileResource(
                resource,
                shaderKind
        );

        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer code = stack.malloc(bytecode.length);
            code.put(bytecode).flip();

            VkShaderModuleCreateInfo createInfo =
                    VkShaderModuleCreateInfo.calloc(stack)
                            .sType$Default()
                            .pCode(code);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateShaderModule(
                            device.device(),
                            createInfo,
                            null,
                            pointer
                    ),
                    "Creating shader module: " + resource
            );

            return pointer.get(0);
        }
    }

    private void createShaderBindingTable() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceRayTracingPipelinePropertiesKHR properties =
                    device.rayTracingProperties(stack);

            int handleSize = properties.shaderGroupHandleSize();
            int handleAlignment = properties.shaderGroupHandleAlignment();
            int baseAlignment = properties.shaderGroupBaseAlignment();

            if (handleSize <= 0 ||
                    handleAlignment <= 0 ||
                    baseAlignment <= 0) {
                throw new IllegalStateException(
                        "Invalid RT shader group alignment properties"
                );
            }

            long stride = alignUp(handleSize, handleAlignment);

            if (stride > properties.maxShaderGroupStride()) {
                throw new IllegalStateException(
                        "SBT stride exceeds maxShaderGroupStride"
                );
            }

            long allocationSize =
                    stride * SHADER_GROUP_COUNT +
                            (long) baseAlignment * SHADER_GROUP_COUNT;

            VkBufferCreateInfo bufferInfo =
                    VkBufferCreateInfo.calloc(stack)
                            .sType$Default()
                            .size(allocationSize)
                            .usage(
                                    VK_BUFFER_USAGE_SHADER_BINDING_TABLE_BIT_KHR |
                                            VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
                            )
                            .sharingMode(VK_SHARING_MODE_EXCLUSIVE);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateBuffer(
                            device.device(),
                            bufferInfo,
                            null,
                            pointer
                    ),
                    "Creating shader binding table buffer"
            );

            sbtBuffer = pointer.get(0);

            VkMemoryRequirements requirements =
                    VkMemoryRequirements.malloc(stack);

            vkGetBufferMemoryRequirements(
                    device.device(),
                    sbtBuffer,
                    requirements
            );

            VkMemoryAllocateFlagsInfo flags =
                    VkMemoryAllocateFlagsInfo.calloc(stack)
                            .sType$Default()
                            .flags(VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT);

            VkMemoryAllocateInfo allocationInfo =
                    VkMemoryAllocateInfo.calloc(stack)
                            .sType$Default()
                            .pNext(flags.address())
                            .allocationSize(requirements.size())
                            .memoryTypeIndex(
                                    findMemoryType(
                                            requirements.memoryTypeBits(),
                                            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT |
                                                    VK_MEMORY_PROPERTY_HOST_COHERENT_BIT
                                    )
                            );

            check(
                    vkAllocateMemory(
                            device.device(),
                            allocationInfo,
                            null,
                            pointer
                    ),
                    "Allocating shader binding table memory"
            );

            sbtMemory = pointer.get(0);

            check(
                    vkBindBufferMemory(
                            device.device(),
                            sbtBuffer,
                            sbtMemory,
                            0
                    ),
                    "Binding shader binding table memory"
            );

            VkBufferDeviceAddressInfo addressInfo =
                    VkBufferDeviceAddressInfo.calloc(stack)
                            .sType$Default()
                            .buffer(sbtBuffer);

            sbtAddress = vkGetBufferDeviceAddress(
                    device.device(),
                    addressInfo
            );

            if (sbtAddress == 0) {
                throw new IllegalStateException(
                        "Invalid SBT device address"
                );
            }

            ByteBuffer handles = stack.malloc(
                    Math.multiplyExact(handleSize, SHADER_GROUP_COUNT)
            );

            check(
                    vkGetRayTracingShaderGroupHandlesKHR(
                            device.device(),
                            pipeline,
                            0,
                            SHADER_GROUP_COUNT,
                            handles
                    ),
                    "Retrieving RT shader group handles"
            );

            long firstAddress = alignUp(sbtAddress, baseAlignment);
            long firstOffset = firstAddress - sbtAddress;

            long secondAddress = alignUp(
                    firstAddress + stride,
                    baseAlignment
            );

            long secondOffset = secondAddress - sbtAddress;

            long thirdAddress = alignUp(
                    secondAddress + stride,
                    baseAlignment
            );

            long thirdOffset = thirdAddress - sbtAddress;

            long requiredSize = thirdOffset + stride;

            if (requiredSize > requirements.size()) {
                throw new IllegalStateException(
                        "SBT allocation is too small"
                );
            }

            PointerBuffer mapped = stack.mallocPointer(1);

            check(
                    vkMapMemory(
                            device.device(),
                            sbtMemory,
                            0,
                            requirements.size(),
                            0,
                            mapped
                    ),
                    "Mapping SBT memory"
            );

            try {
                long destination = mapped.get(0);

                copyHandle(handles, 0, destination + firstOffset, handleSize);
                copyHandle(handles, handleSize, destination + secondOffset, handleSize);
                copyHandle(handles, handleSize * 2, destination + thirdOffset, handleSize);
            } finally {
                vkUnmapMemory(device.device(), sbtMemory);
            }

            raygenAddress = firstAddress;
            missAddress = secondAddress;
            hitAddress = thirdAddress;

            raygenStride = stride;
            missStride = stride;
            hitStride = stride;

            raygenSize = stride;
            missSize = stride;
            hitSize = stride;
        }
    }

    private static void copyHandle(
            ByteBuffer handles,
            int sourceOffset,
            long destination,
            int handleSize
    ) {
        for (int i = 0; i < handleSize; i++) {
            MemoryUtil.memPutByte(
                    destination + i,
                    handles.get(sourceOffset + i)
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
                boolean supported = (typeBits & (1 << i)) != 0;

                int flags = properties.memoryTypes()
                        .get(i)
                        .propertyFlags();

                if (supported &&
                        (flags & requiredFlags) == requiredFlags) {
                    return i;
                }
            }
        }

        throw new IllegalStateException(
                "No compatible Vulkan memory type found"
        );
    }

    private static long alignUp(long value, long alignment) {
        return ((value + alignment - 1) / alignment) * alignment;
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(
                    operation + " failed with VkResult " + result
            );
        }
    }

    public long pipeline() {
        return pipeline;
    }

    public long pipelineLayout() {
        return pipelineLayout;
    }

    public long descriptorSetLayout() {
        return descriptorSetLayout;
    }

    public long raygenAddress() {
        return raygenAddress;
    }

    public long missAddress() {
        return missAddress;
    }

    public long hitAddress() {
        return hitAddress;
    }

    public long raygenStride() {
        return raygenStride;
    }

    public long missStride() {
        return missStride;
    }

    public long hitStride() {
        return hitStride;
    }

    public long raygenSize() {
        return raygenSize;
    }

    public long missSize() {
        return missSize;
    }

    public long hitSize() {
        return hitSize;
    }

    @Override
    public void close() {
        if (device.device() == null) {
            return;
        }

        if (pipeline != VK_NULL_HANDLE) {
            vkDestroyPipeline(device.device(), pipeline, null);
            pipeline = VK_NULL_HANDLE;
        }

        if (pipelineLayout != VK_NULL_HANDLE) {
            vkDestroyPipelineLayout(
                    device.device(),
                    pipelineLayout,
                    null
            );
            pipelineLayout = VK_NULL_HANDLE;
        }

        if (descriptorSetLayout != VK_NULL_HANDLE) {
            vkDestroyDescriptorSetLayout(
                    device.device(),
                    descriptorSetLayout,
                    null
            );
            descriptorSetLayout = VK_NULL_HANDLE;
        }

        if (sbtBuffer != VK_NULL_HANDLE) {
            vkDestroyBuffer(device.device(), sbtBuffer, null);
            sbtBuffer = VK_NULL_HANDLE;
        }

        if (sbtMemory != VK_NULL_HANDLE) {
            vkFreeMemory(device.device(), sbtMemory, null);
            sbtMemory = VK_NULL_HANDLE;
        }

        sbtAddress = 0;
        raygenAddress = 0;
        missAddress = 0;
        hitAddress = 0;
    }
}
