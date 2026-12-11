
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

public final class RayTracingPipeline implements AutoCloseable {

    private final VkDevice device;

    private long descriptorSetLayout;
    private long pipelineLayout;
    private long pipeline;

    public RayTracingPipeline(VulkanDevice vulkanDevice) {
        if (vulkanDevice == null || vulkanDevice.device() == null) {
            throw new IllegalArgumentException(
                    "Vulkan device is not initialized"
            );
        }

        device = vulkanDevice.device();

        try {
            createDescriptorSetLayout();
            createPipelineLayout();
            createComputePipeline();
        } catch (RuntimeException exception) {
            close();
            throw exception;
        }
    }

    private void createDescriptorSetLayout() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer bindings =
                    VkDescriptorSetLayoutBinding.calloc(6, stack);

            for (int i = 0; i < 6; i++) {
                bindings.get(i)
                        .binding(i)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .descriptorCount(1)
                        .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }

            VkDescriptorSetLayoutCreateInfo createInfo =
                    VkDescriptorSetLayoutCreateInfo.calloc(stack)
                            .sType$Default()
                            .pBindings(bindings);

            LongBuffer pointer = stack.mallocLong(1);

            check(vkCreateDescriptorSetLayout(
                    device, createInfo, null, pointer
            ), "create descriptor set layout");

            descriptorSetLayout = pointer.get(0);
        }
    }

    private void createPipelineLayout() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPushConstantRange.Buffer pushConstants =
                    VkPushConstantRange.calloc(1, stack)
                            .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT)
                            .offset(0)
                            .size(Integer.BYTES);

            VkPipelineLayoutCreateInfo createInfo =
                    VkPipelineLayoutCreateInfo.calloc(stack)
                            .sType$Default()
                            .pSetLayouts(stack.longs(descriptorSetLayout))
                            .pPushConstantRanges(pushConstants);

            LongBuffer pointer = stack.mallocLong(1);

            check(vkCreatePipelineLayout(
                    device, createInfo, null, pointer
            ), "create pipeline layout");

            pipelineLayout = pointer.get(0);
        }
    }

    private void createComputePipeline() {
        long shaderModule = createShaderModule();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineShaderStageCreateInfo stage =
                    VkPipelineShaderStageCreateInfo.calloc(stack)
                            .sType$Default()
                            .stage(VK_SHADER_STAGE_COMPUTE_BIT)
                            .module(shaderModule)
                            .pName(stack.UTF8("main"));

            VkComputePipelineCreateInfo.Buffer createInfo =
                    VkComputePipelineCreateInfo.calloc(1, stack);

            createInfo.get(0)
                    .sType$Default()
                    .stage(stage)
                    .layout(pipelineLayout);

            LongBuffer pointer = stack.mallocLong(1);

            check(vkCreateComputePipelines(
                    device,
                    VK_NULL_HANDLE,
                    createInfo,
                    null,
                    pointer
            ), "create compute pipeline");

            pipeline = pointer.get(0);
        } finally {
            vkDestroyShaderModule(device, shaderModule, null);
        }
    }

    private long createShaderModule() {
        byte[] shaderBytes = ShaderCompiler.compileResource(
                "/shaders/raytrace.comp",
                Shaderc.shaderc_compute_shader
        );

        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer code = stack.malloc(shaderBytes.length)
                    .order(ByteOrder.nativeOrder());

            code.put(shaderBytes).flip();

            VkShaderModuleCreateInfo createInfo =
                    VkShaderModuleCreateInfo.calloc(stack)
                            .sType$Default()
                            .pCode(code);

            LongBuffer pointer = stack.mallocLong(1);

            check(vkCreateShaderModule(
                    device, createInfo, null, pointer
            ), "create shader module");

            return pointer.get(0);
        }
    }

    public void dispatch(
            VkCommandBuffer commandBuffer,
            long descriptorSet,
            int rayCount
    ) {
        if (pipeline == VK_NULL_HANDLE ||
                pipelineLayout == VK_NULL_HANDLE) {
            throw new IllegalStateException(
                    "Pipeline is not initialized"
            );
        }

        if (commandBuffer == null || descriptorSet == VK_NULL_HANDLE) {
            throw new IllegalArgumentException(
                    "Command buffer and descriptor set are required"
            );
        }

        if (rayCount <= 0) {
            throw new IllegalArgumentException(
                    "Ray count must be positive"
            );
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdBindPipeline(
                    commandBuffer,
                    VK_PIPELINE_BIND_POINT_COMPUTE,
                    pipeline
            );

            vkCmdBindDescriptorSets(
                    commandBuffer,
                    VK_PIPELINE_BIND_POINT_COMPUTE,
                    pipelineLayout,
                    0,
                    stack.longs(descriptorSet),
                    null
            );

            ByteBuffer pushConstants = stack.malloc(Integer.BYTES);
            pushConstants.putInt(rayCount).flip();

            vkCmdPushConstants(
                    commandBuffer,
                    pipelineLayout,
                    VK_SHADER_STAGE_COMPUTE_BIT,
                    0,
                    pushConstants
            );

            int workgroups = (rayCount + 63) / 64;

            vkCmdDispatch(
                    commandBuffer,
                    workgroups,
                    1,
                    1
            );
        }
    }

    public long descriptorSetLayout() {
        return descriptorSetLayout;
    }

    public long pipelineLayout() {
        return pipelineLayout;
    }

    public long pipeline() {
        return pipeline;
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
        if (pipeline != VK_NULL_HANDLE) {
            vkDestroyPipeline(device, pipeline, null);
            pipeline = VK_NULL_HANDLE;
        }

        if (pipelineLayout != VK_NULL_HANDLE) {
            vkDestroyPipelineLayout(device, pipelineLayout, null);
            pipelineLayout = VK_NULL_HANDLE;
        }

        if (descriptorSetLayout != VK_NULL_HANDLE) {
            vkDestroyDescriptorSetLayout(
                    device, descriptorSetLayout, null
            );
            descriptorSetLayout = VK_NULL_HANDLE;
        }
    }
}
