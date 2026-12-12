
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.util.shaderc.Shaderc.*;
import static org.lwjgl.vulkan.VK10.*;

public final class RayTracingPresentationPass implements AutoCloseable {

    private static final int FRAMES_IN_FLIGHT = 2;

    private final VulkanDevice device;
    private final long renderPass;
    private final HardwareRayTracingPass rayTracingPass;

    private final int width;
    private final int height;

    private long sampler;
    private long descriptorSetLayout;
    private long descriptorPool;
    private long pipelineLayout;
    private long graphicsPipeline;

    private long[] descriptorSets = new long[0];

    public RayTracingPresentationPass(
            VulkanDevice device,
            long renderPass,
            HardwareRayTracingPass rayTracingPass,
            int width,
            int height
    ) {
        this.device = device;
        this.renderPass = renderPass;
        this.rayTracingPass = rayTracingPass;
        this.width = width;
        this.height = height;
    }

    public void initialize() {
        createSampler();
        createDescriptorSetLayout();
        createDescriptorSets();
        createPipeline();
    }

    private void createSampler() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo info =
                    VkSamplerCreateInfo.calloc(stack)
                            .sType$Default()
                            .magFilter(VK_FILTER_LINEAR)
                            .minFilter(VK_FILTER_LINEAR)
                            .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                            .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                            .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                            .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                            .mipLodBias(0.0f)
                            .anisotropyEnable(false)
                            .compareEnable(false)
                            .minLod(0.0f)
                            .maxLod(0.0f)
                            .borderColor(VK_BORDER_COLOR_FLOAT_OPAQUE_BLACK)
                            .unnormalizedCoordinates(false);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateSampler(
                            device.device(), info, null, pointer
                    ),
                    "Creating RT presentation sampler"
            );

            sampler = pointer.get(0);
        }
    }

    private void createDescriptorSetLayout() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer bindings =
                    VkDescriptorSetLayoutBinding.calloc(1, stack);

            bindings.get(0)
                    .binding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);

            VkDescriptorSetLayoutCreateInfo info =
                    VkDescriptorSetLayoutCreateInfo.calloc(stack)
                            .sType$Default()
                            .pBindings(bindings);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateDescriptorSetLayout(
                            device.device(), info, null, pointer
                    ),
                    "Creating RT presentation descriptor layout"
            );

            descriptorSetLayout = pointer.get(0);
        }
    }

    private void createDescriptorSets() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer poolSizes =
                    VkDescriptorPoolSize.calloc(1, stack);

            poolSizes.get(0)
                    .type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(FRAMES_IN_FLIGHT);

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
                    "Creating RT presentation descriptor pool"
            );

            descriptorPool = pointer.get(0);

            LongBuffer layouts = stack.mallocLong(FRAMES_IN_FLIGHT);

            for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
                layouts.put(i, descriptorSetLayout);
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
                    "Allocating RT presentation descriptor sets"
            );

            descriptorSets = new long[FRAMES_IN_FLIGHT];

            for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
                descriptorSets[i] = sets.get(i);

                VkDescriptorImageInfo.Buffer imageInfo =
                        VkDescriptorImageInfo.calloc(1, stack);

                imageInfo.get(0)
                        .sampler(sampler)
                        .imageView(rayTracingPass.outputView(i))
                        .imageLayout(
                                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                        );

                VkWriteDescriptorSet.Buffer write =
                        VkWriteDescriptorSet.calloc(1, stack);

                write.get(0)
                        .sType$Default()
                        .dstSet(descriptorSets[i])
                        .dstBinding(0)
                        .descriptorCount(1)
                        .descriptorType(
                                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER
                        )
                        .pImageInfo(imageInfo);

                vkUpdateDescriptorSets(
                        device.device(), write, null
                );
            }
        }
    }

    private void createPipeline() {

        long shadowMissModule = VK_NULL_HANDLE;

        long vertexShader = createShaderModule(
                "/shaders/fullscreen.vert",
                shaderc_vertex_shader
        );

        long fragmentShader = VK_NULL_HANDLE;

        try {
            fragmentShader = createShaderModule(
                    "/shaders/fullscreen.frag",
                    shaderc_fragment_shader
            );

            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkPipelineShaderStageCreateInfo.Buffer stages =
                        VkPipelineShaderStageCreateInfo.calloc(2, stack);

                stages.get(0)
                        .sType$Default()
                        .stage(VK_SHADER_STAGE_VERTEX_BIT)
                        .module(vertexShader)
                        .pName(stack.UTF8("main"));

                stages.get(1)
                        .sType$Default()
                        .stage(VK_SHADER_STAGE_FRAGMENT_BIT)
                        .module(fragmentShader)
                        .pName(stack.UTF8("main"));

                VkPipelineVertexInputStateCreateInfo vertexInput =
                        VkPipelineVertexInputStateCreateInfo.calloc(stack)
                                .sType$Default();

                VkPipelineInputAssemblyStateCreateInfo inputAssembly =
                        VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                                .sType$Default()
                                .topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST)
                                .primitiveRestartEnable(false);

                VkPipelineViewportStateCreateInfo viewportState =
                        VkPipelineViewportStateCreateInfo.calloc(stack)
                                .sType$Default()
                                .viewportCount(1)
                                .scissorCount(1);

                VkPipelineRasterizationStateCreateInfo rasterization =
                        VkPipelineRasterizationStateCreateInfo.calloc(stack)
                                .sType$Default()
                                .depthClampEnable(false)
                                .rasterizerDiscardEnable(false)
                                .polygonMode(VK_POLYGON_MODE_FILL)
                                .cullMode(VK_CULL_MODE_NONE)
                                .frontFace(VK_FRONT_FACE_COUNTER_CLOCKWISE)
                                .depthBiasEnable(false)
                                .lineWidth(1.0f);

                VkPipelineMultisampleStateCreateInfo multisampling =
                        VkPipelineMultisampleStateCreateInfo.calloc(stack)
                                .sType$Default()
                                .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT)
                                .sampleShadingEnable(false);

                VkPipelineDepthStencilStateCreateInfo depthState =
                        VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                                .sType$Default()
                                .depthTestEnable(false)
                                .depthWriteEnable(false)
                                .depthBoundsTestEnable(false)
                                .stencilTestEnable(false);

                VkPipelineColorBlendAttachmentState.Buffer blendAttachment =
                        VkPipelineColorBlendAttachmentState.calloc(1, stack);

                blendAttachment.get(0)
                        .blendEnable(false)
                        .colorWriteMask(
                                VK_COLOR_COMPONENT_R_BIT |
                                        VK_COLOR_COMPONENT_G_BIT |
                                        VK_COLOR_COMPONENT_B_BIT |
                                        VK_COLOR_COMPONENT_A_BIT
                        );

                VkPipelineColorBlendStateCreateInfo colorBlend =
                        VkPipelineColorBlendStateCreateInfo.calloc(stack)
                                .sType$Default()
                                .logicOpEnable(false)
                                .pAttachments(blendAttachment);

                VkPipelineDynamicStateCreateInfo dynamicState =
                        VkPipelineDynamicStateCreateInfo.calloc(stack)
                                .sType$Default()
                                .pDynamicStates(stack.ints(
                                        VK_DYNAMIC_STATE_VIEWPORT,
                                        VK_DYNAMIC_STATE_SCISSOR
                                ));

                VkPipelineLayoutCreateInfo layoutInfo =
                        VkPipelineLayoutCreateInfo.calloc(stack)
                                .sType$Default()
                                .pSetLayouts(stack.longs(descriptorSetLayout));

                LongBuffer pointer = stack.mallocLong(1);

                check(
                        vkCreatePipelineLayout(
                                device.device(), layoutInfo, null, pointer
                        ),
                        "Creating RT presentation pipeline layout"
                );

                pipelineLayout = pointer.get(0);

                VkGraphicsPipelineCreateInfo.Buffer pipelineInfo =
                        VkGraphicsPipelineCreateInfo.calloc(1, stack);

                pipelineInfo.get(0)
                        .sType$Default()
                        .pStages(stages)
                        .pVertexInputState(vertexInput)
                        .pInputAssemblyState(inputAssembly)
                        .pViewportState(viewportState)
                        .pRasterizationState(rasterization)
                        .pMultisampleState(multisampling)
                        .pDepthStencilState(depthState)
                        .pColorBlendState(colorBlend)
                        .pDynamicState(dynamicState)
                        .layout(pipelineLayout)
                        .renderPass(renderPass)
                        .subpass(0)
                        .basePipelineHandle(VK_NULL_HANDLE)
                        .basePipelineIndex(-1);

                check(
                        vkCreateGraphicsPipelines(
                                device.device(),
                                VK_NULL_HANDLE,
                                pipelineInfo,
                                null,
                                pointer
                        ),
                        "Creating RT presentation graphics pipeline"
                );

                graphicsPipeline = pointer.get(0);
            }
        } finally {
            vkDestroyShaderModule(device.device(), vertexShader, null);

            if (fragmentShader != VK_NULL_HANDLE) {
                vkDestroyShaderModule(
                        device.device(), fragmentShader, null
                );
            }
        }
    }

    private long createShaderModule(String resource, int shaderKind) {
        byte[] bytecode = ShaderCompiler.compileResource(
                resource, shaderKind
        );

        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer code = stack.malloc(bytecode.length);
            code.put(bytecode).flip();

            VkShaderModuleCreateInfo info =
                    VkShaderModuleCreateInfo.calloc(stack)
                            .sType$Default()
                            .pCode(code);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateShaderModule(
                            device.device(), info, null, pointer
                    ),
                    "Creating shader module: " + resource
            );

            return pointer.get(0);
        }
    }

    public void record(
            VkCommandBuffer commandBuffer,
            int frame,
            MemoryStack stack
    ) {
        vkCmdBindPipeline(
                commandBuffer,
                VK_PIPELINE_BIND_POINT_GRAPHICS,
                graphicsPipeline
        );

        vkCmdBindDescriptorSets(
                commandBuffer,
                VK_PIPELINE_BIND_POINT_GRAPHICS,
                pipelineLayout,
                0,
                stack.longs(descriptorSets[frame]),
                null
        );

        vkCmdDraw(commandBuffer, 3, 1, 0, 0);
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

        if (graphicsPipeline != VK_NULL_HANDLE) {
            vkDestroyPipeline(
                    device.device(), graphicsPipeline, null
            );
            graphicsPipeline = VK_NULL_HANDLE;
        }

        if (pipelineLayout != VK_NULL_HANDLE) {
            vkDestroyPipelineLayout(
                    device.device(), pipelineLayout, null
            );
            pipelineLayout = VK_NULL_HANDLE;
        }

        if (descriptorPool != VK_NULL_HANDLE) {
            vkDestroyDescriptorPool(
                    device.device(), descriptorPool, null
            );
            descriptorPool = VK_NULL_HANDLE;
        }

        descriptorSets = new long[0];

        if (descriptorSetLayout != VK_NULL_HANDLE) {
            vkDestroyDescriptorSetLayout(
                    device.device(), descriptorSetLayout, null
            );
            descriptorSetLayout = VK_NULL_HANDLE;
        }

        if (sampler != VK_NULL_HANDLE) {
            vkDestroySampler(
                    device.device(), sampler, null
            );
            sampler = VK_NULL_HANDLE;
        }
    }
}
