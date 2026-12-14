
package krxoid.memories.openbackrooms.renderer;

import krxoid.memories.openbackrooms.world.geometry.AreaLight;
import krxoid.memories.openbackrooms.world.geometry.Mesh;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.List;
import java.util.UUID;

import static org.lwjgl.util.shaderc.Shaderc.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.KHRSwapchain.*;

public final class RasterRenderer implements Renderer {

    private static final int FRAMES_IN_FLIGHT = 2;
    private static final int VERTEX_STRIDE = 32;
    private static final int PUSH_CONSTANT_SIZE = 128;

    private final VulkanDevice device;
    private final Swapchain swapchain;
    private final Mesh roomGeometry;
    private final Camera camera;
    private final List<AreaLight> lights;
    private final boolean enableHardwareRayTracing;

    private GpuMesh roomMesh;

    private long renderPass;
    private long pipelineLayout;
    private long graphicsPipeline;
    private long commandPool;

    private int depthFormat;

    private long[] depthImages = new long[0];
    private long[] depthMemories = new long[0];
    private long[] depthViews = new long[0];
    private long[] framebuffers = new long[0];

    private VkCommandBuffer[] commandBuffers = new VkCommandBuffer[0];
    private HardwareRayTracingPass hardwareRayTracingPass;
    private RayTracingPresentationPass rayTracingPresentationPass;
    private GeometryArena geometryArena;
    private GeometryAllocation roomAllocation;
    private UUID roomChunkId;

    private final long[] imageAvailable = new long[FRAMES_IN_FLIGHT];
    private final long[] inFlightFences = new long[FRAMES_IN_FLIGHT];

    private long[] renderFinished;

    private long[] imagesInFlight = new long[0];

    private int currentFrame;

    public RasterRenderer(
            VulkanDevice device,
            Swapchain swapchain,
            Mesh roomGeometry,
            Camera camera,
            List<AreaLight> lights,
            boolean enableHardwareRayTracing
    ) {
        this.device = device;
        this.swapchain = swapchain;
        this.roomGeometry = roomGeometry;
        this.camera = camera;
        this.lights = List.copyOf(lights);
        this.enableHardwareRayTracing = enableHardwareRayTracing;
    }

    public void initialize() {
        roomMesh = new GpuMesh(device);
        roomMesh.upload(roomGeometry);

        if (enableHardwareRayTracing) {
            geometryArena = new GeometryArena(
                    roomGeometry.vertices().size(),
                    roomGeometry.indices().length,
                    roomGeometry.triangleMaterialIndices().length,
                    roomGeometry.materials().size(),
                    1
            );

            geometryArena.initializeGpu(device);

            roomChunkId = UUID.randomUUID();
            roomAllocation = geometryArena.upload(roomChunkId, roomGeometry);
        }

        if (enableHardwareRayTracing) {
            if (!device.rayTracingSupported()) {
                throw new IllegalStateException(
                        "Hardware ray tracing was requested, but the device " +
                                "does not support the required Vulkan ray-tracing features."
                );
            }

            hardwareRayTracingPass = new HardwareRayTracingPass(
                    device,
                    geometryArena,
                    roomAllocation,
                    lights,
                    swapchain.width(),
                    swapchain.height()
            );

            hardwareRayTracingPass.initialize();
        }

        depthFormat = findDepthFormat();

        createRenderPass();

        if (hardwareRayTracingPass != null) {
            rayTracingPresentationPass = new RayTracingPresentationPass(
                    device,
                    renderPass,
                    hardwareRayTracingPass,
                    swapchain.width(),
                    swapchain.height()
            );

            rayTracingPresentationPass.initialize();
        }

        createDepthResources();
        createFramebuffers();
        createGraphicsPipeline();
        createCommandPool();
        createCommandBuffers();
        createSynchronization();
    }

    private int findDepthFormat() {
        int[] candidates = {
                VK_FORMAT_D32_SFLOAT,
                VK_FORMAT_D32_SFLOAT_S8_UINT,
                VK_FORMAT_D24_UNORM_S8_UINT
        };

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFormatProperties properties =
                    VkFormatProperties.malloc(stack);

            for (int format : candidates) {
                vkGetPhysicalDeviceFormatProperties(
                        device.physicalDevice(),
                        format,
                        properties
                );

                if ((properties.optimalTilingFeatures() &
                        VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT) != 0) {
                    return format;
                }
            }
        }

        throw new IllegalStateException(
                "No supported depth attachment format found"
        );
    }

    private void createRenderPass() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAttachmentDescription.Buffer attachments =
                    VkAttachmentDescription.calloc(2, stack);

            attachments.get(0)
                    .format(swapchain.imageFormat())
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .finalLayout(VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);

            attachments.get(1)
                    .format(depthFormat)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR)
                    .storeOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .finalLayout(
                            VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL
                    );

            VkAttachmentReference.Buffer colorReference =
                    VkAttachmentReference.calloc(1, stack);

            colorReference.get(0)
                    .attachment(0)
                    .layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);

            VkAttachmentReference depthReference =
                    VkAttachmentReference.calloc(stack)
                            .attachment(1)
                            .layout(
                                    VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL
                            );

            VkSubpassDescription.Buffer subpasses =
                    VkSubpassDescription.calloc(1, stack);

            subpasses.get(0)
                    .pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(1)
                    .pColorAttachments(colorReference)
                    .pDepthStencilAttachment(depthReference);

            VkSubpassDependency.Buffer dependencies =
                    VkSubpassDependency.calloc(1, stack);

            dependencies.get(0)
                    .srcSubpass(VK_SUBPASS_EXTERNAL)
                    .dstSubpass(0)
                    .srcStageMask(
                            VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT |
                                    VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
                    )
                    .dstStageMask(
                            VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT |
                                    VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
                    )
                    .dstAccessMask(
                            VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT |
                                    VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                    );

            VkRenderPassCreateInfo createInfo =
                    VkRenderPassCreateInfo.calloc(stack)
                            .sType$Default()
                            .pAttachments(attachments)
                            .pSubpasses(subpasses)
                            .pDependencies(dependencies);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateRenderPass(
                            device.device(), createInfo, null, pointer
                    ),
                    "Creating render pass"
            );

            renderPass = pointer.get(0);
        }
    }

    private void createDepthResources() {
        int count = swapchain.imageViews().size();

        depthImages = new long[count];
        depthMemories = new long[count];
        depthViews = new long[count];

        for (int i = 0; i < count; i++) {
            createDepthImage(i);
        }
    }

    private void createDepthImage(int index) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imageInfo =
                    VkImageCreateInfo.calloc(stack)
                            .sType$Default()
                            .imageType(VK_IMAGE_TYPE_2D)
                            .format(depthFormat)
                            .extent(extent -> extent
                                    .width(swapchain.width())
                                    .height(swapchain.height())
                                    .depth(1))
                            .mipLevels(1)
                            .arrayLayers(1)
                            .samples(VK_SAMPLE_COUNT_1_BIT)
                            .tiling(VK_IMAGE_TILING_OPTIMAL)
                            .usage(VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT)
                            .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                            .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateImage(
                            device.device(), imageInfo, null, pointer
                    ),
                    "Creating depth image"
            );

            depthImages[index] = pointer.get(0);

            VkMemoryRequirements requirements =
                    VkMemoryRequirements.malloc(stack);

            vkGetImageMemoryRequirements(
                    device.device(),
                    depthImages[index],
                    requirements
            );

            VkPhysicalDeviceMemoryProperties memoryProperties =
                    VkPhysicalDeviceMemoryProperties.malloc(stack);

            vkGetPhysicalDeviceMemoryProperties(
                    device.physicalDevice(),
                    memoryProperties
            );

            int memoryType = -1;

            for (int i = 0;
                 i < memoryProperties.memoryTypeCount();
                 i++) {

                if ((requirements.memoryTypeBits() & (1 << i)) != 0) {
                    int flags = memoryProperties.memoryTypes()
                            .get(i)
                            .propertyFlags();

                    if ((flags & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) != 0) {
                        memoryType = i;
                        break;
                    }
                }
            }

            if (memoryType < 0) {
                throw new IllegalStateException(
                        "No compatible device-local depth memory"
                );
            }

            VkMemoryAllocateInfo allocationInfo =
                    VkMemoryAllocateInfo.calloc(stack)
                            .sType$Default()
                            .allocationSize(requirements.size())
                            .memoryTypeIndex(memoryType);

            check(
                    vkAllocateMemory(
                            device.device(),
                            allocationInfo,
                            null,
                            pointer
                    ),
                    "Allocating depth image memory"
            );

            depthMemories[index] = pointer.get(0);

            check(
                    vkBindImageMemory(
                            device.device(),
                            depthImages[index],
                            depthMemories[index],
                            0
                    ),
                    "Binding depth image memory"
            );

            VkImageViewCreateInfo viewInfo =
                    VkImageViewCreateInfo.calloc(stack)
                            .sType$Default()
                            .image(depthImages[index])
                            .viewType(VK_IMAGE_VIEW_TYPE_2D)
                            .format(depthFormat);

            viewInfo.subresourceRange()
                    .aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT)
                    .baseMipLevel(0)
                    .levelCount(1)
                    .baseArrayLayer(0)
                    .layerCount(1);

            check(
                    vkCreateImageView(
                            device.device(),
                            viewInfo,
                            null,
                            pointer
                    ),
                    "Creating depth image view"
            );

            depthViews[index] = pointer.get(0);
        }
    }

    private void createFramebuffers() {
        List<Long> views = swapchain.imageViews();

        framebuffers = new long[views.size()];

        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (int i = 0; i < views.size(); i++) {
                VkFramebufferCreateInfo createInfo =
                        VkFramebufferCreateInfo.calloc(stack)
                                .sType$Default()
                                .renderPass(renderPass)
                                .pAttachments(stack.longs(
                                        views.get(i),
                                        depthViews[i]
                                ))
                                .width(swapchain.width())
                                .height(swapchain.height())
                                .layers(1);

                LongBuffer pointer = stack.mallocLong(1);

                check(
                        vkCreateFramebuffer(
                                device.device(), createInfo, null, pointer
                        ),
                        "Creating framebuffer"
                );

                framebuffers[i] = pointer.get(0);
            }
        }
    }

    private void createGraphicsPipeline() {
        long vertexShader = createShaderModule(
                "/shaders/room.vert",
                shaderc_vertex_shader
        );

        long fragmentShader = VK_NULL_HANDLE;

        try {
            fragmentShader = createShaderModule(
                    "/shaders/room.frag",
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

                VkVertexInputBindingDescription.Buffer binding =
                        VkVertexInputBindingDescription.calloc(1, stack);

                binding.get(0)
                        .binding(0)
                        .stride(VERTEX_STRIDE)
                        .inputRate(VK_VERTEX_INPUT_RATE_VERTEX);

                VkVertexInputAttributeDescription.Buffer attributes =
                        VkVertexInputAttributeDescription.calloc(3, stack);

                attributes.get(0)
                        .location(0)
                        .binding(0)
                        .format(VK_FORMAT_R32G32B32_SFLOAT)
                        .offset(0);

                attributes.get(1)
                        .location(1)
                        .binding(0)
                        .format(VK_FORMAT_R32G32B32_SFLOAT)
                        .offset(12);

                attributes.get(2)
                        .location(2)
                        .binding(0)
                        .format(VK_FORMAT_R32G32_SFLOAT)
                        .offset(24);

                VkPipelineVertexInputStateCreateInfo vertexInput =
                        VkPipelineVertexInputStateCreateInfo.calloc(stack)
                                .sType$Default()
                                .pVertexBindingDescriptions(binding)
                                .pVertexAttributeDescriptions(attributes);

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
                                .depthTestEnable(true)
                                .depthWriteEnable(true)
                                .depthCompareOp(VK_COMPARE_OP_LESS)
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

                VkPushConstantRange.Buffer pushConstants =
                        VkPushConstantRange.calloc(1, stack)
                                .stageFlags(
                                        VK_SHADER_STAGE_VERTEX_BIT |
                                                VK_SHADER_STAGE_FRAGMENT_BIT
                                )
                                .offset(0)
                                .size(PUSH_CONSTANT_SIZE);

                VkPipelineLayoutCreateInfo layoutInfo =
                        VkPipelineLayoutCreateInfo.calloc(stack)
                                .sType$Default()
                                .pPushConstantRanges(pushConstants);

                LongBuffer pointer = stack.mallocLong(1);

                check(
                        vkCreatePipelineLayout(
                                device.device(), layoutInfo, null, pointer
                        ),
                        "Creating graphics pipeline layout"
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
                        "Creating graphics pipeline"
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
                            device.device(), createInfo, null, pointer
                    ),
                    "Creating shader module: " + resource
            );

            return pointer.get(0);
        }
    }

    private void createCommandPool() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandPoolCreateInfo createInfo =
                    VkCommandPoolCreateInfo.calloc(stack)
                            .sType$Default()
                            .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
                            .queueFamilyIndex(device.graphicsQueueFamily());

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateCommandPool(
                            device.device(), createInfo, null, pointer
                    ),
                    "Creating command pool"
            );

            commandPool = pointer.get(0);
        }
    }

    private void createCommandBuffers() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferAllocateInfo allocateInfo =
                    VkCommandBufferAllocateInfo.calloc(stack)
                            .sType$Default()
                            .commandPool(commandPool)
                            .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                            .commandBufferCount(framebuffers.length);

            PointerBuffer pointers =
                    stack.mallocPointer(framebuffers.length);

            check(
                    vkAllocateCommandBuffers(
                            device.device(), allocateInfo, pointers
                    ),
                    "Allocating command buffers"
            );

            commandBuffers = new VkCommandBuffer[framebuffers.length];

            for (int i = 0; i < commandBuffers.length; i++) {
                commandBuffers[i] = new VkCommandBuffer(
                        pointers.get(i), device.device()
                );
            }

            imagesInFlight = new long[framebuffers.length];
        }
    }

    private void createSynchronization() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSemaphoreCreateInfo semaphoreInfo =
                    VkSemaphoreCreateInfo.calloc(stack)
                            .sType$Default();

            VkFenceCreateInfo fenceInfo =
                    VkFenceCreateInfo.calloc(stack)
                            .sType$Default()
                            .flags(VK_FENCE_CREATE_SIGNALED_BIT);

            LongBuffer pointer = stack.mallocLong(1);

            // One acquire semaphore and fence per frame in flight.
            for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
                check(
                        vkCreateSemaphore(
                                device.device(), semaphoreInfo, null, pointer
                        ),
                        "Creating image-available semaphore"
                );
                imageAvailable[i] = pointer.get(0);

                check(
                        vkCreateFence(
                                device.device(), fenceInfo, null, pointer
                        ),
                        "Creating frame fence"
                );
                inFlightFences[i] = pointer.get(0);
            }

            // One presentation semaphore per swapchain image.
            renderFinished = new long[swapchain.imageViews().size()];

            for (int i = 0; i < renderFinished.length; i++) {
                check(
                        vkCreateSemaphore(
                                device.device(), semaphoreInfo, null, pointer
                        ),
                        "Creating render-finished semaphore"
                );
                renderFinished[i] = pointer.get(0);
            }
        }
    }

    public boolean drawFrame() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long fence = inFlightFences[currentFrame];

            check(
                    vkWaitForFences(
                            device.device(), fence, true, -1L
                    ),
                    "Waiting for frame fence"
            );

            IntBuffer imageIndex = stack.mallocInt(1);

            int acquireResult = vkAcquireNextImageKHR(
                    device.device(),
                    swapchain.handle(),
                    -1L,
                    imageAvailable[currentFrame],
                    VK_NULL_HANDLE,
                    imageIndex
            );

            if (acquireResult == VK_ERROR_OUT_OF_DATE_KHR) {
                return false;
            }

            if (acquireResult != VK_SUCCESS &&
                    acquireResult != VK_SUBOPTIMAL_KHR) {
                throw new IllegalStateException(
                        "Acquiring swapchain image failed: " + acquireResult
                );
            }

            int index = imageIndex.get(0);

            if (imagesInFlight[index] != VK_NULL_HANDLE) {
                check(
                        vkWaitForFences(
                                device.device(),
                                imagesInFlight[index],
                                true,
                                -1L
                        ),
                        "Waiting for image fence"
                );
            }

            imagesInFlight[index] = fence;

            check(
                    vkResetFences(device.device(), fence),
                    "Resetting frame fence"
            );

            VkCommandBuffer commandBuffer = commandBuffers[index];

            check(
                    vkResetCommandBuffer(commandBuffer, 0),
                    "Resetting command buffer"
            );

            recordCommandBuffer(commandBuffer, index, stack);

            VkSubmitInfo submitInfo =
                    VkSubmitInfo.calloc(stack)
                            .sType$Default()
                            .waitSemaphoreCount(1)
                            .pWaitSemaphores(stack.longs(
                                    imageAvailable[currentFrame]
                            ))
                            .pWaitDstStageMask(stack.ints(
                                    VK_PIPELINE_STAGE_ALL_COMMANDS_BIT
                            ))
                            .pCommandBuffers(stack.pointers(
                                    commandBuffer.address()
                            ))
                            .pSignalSemaphores(stack.longs(
                                    renderFinished[index]
                            ));

            System.out.println(
                    "Submit wait count: " + submitInfo.waitSemaphoreCount()
            );
            System.out.println(
                    "Submit wait semaphore: " +
                            submitInfo.pWaitSemaphores().get(0)
            );
            System.out.println(
                    "Expected acquire semaphore: " +
                            imageAvailable[currentFrame]
            );
            System.out.println(
                    "Submit wait stage: " +
                            submitInfo.pWaitDstStageMask().get(0)
            );

            check(
                    vkQueueSubmit(
                            device.graphicsQueue(),
                            submitInfo,
                            fence
                    ),
                    "Submitting graphics work"
            );

            VkPresentInfoKHR presentInfo =
                    VkPresentInfoKHR.calloc(stack)
                            .sType$Default()
                            .pWaitSemaphores(stack.longs(renderFinished[index]))
                            .swapchainCount(1)
                            .pSwapchains(stack.longs(swapchain.handle()))
                            .pImageIndices(stack.ints(index));

            int presentResult = vkQueuePresentKHR(
                    device.presentQueue(), presentInfo
            );

            boolean recreate =
                    acquireResult == VK_SUBOPTIMAL_KHR ||
                            presentResult == VK_ERROR_OUT_OF_DATE_KHR ||
                            presentResult == VK_SUBOPTIMAL_KHR;

            if (presentResult != VK_SUCCESS &&
                    presentResult != VK_ERROR_OUT_OF_DATE_KHR &&
                    presentResult != VK_SUBOPTIMAL_KHR) {
                throw new IllegalStateException(
                        "Presenting frame failed: " + presentResult
                );
            }

            currentFrame = (currentFrame + 1) % FRAMES_IN_FLIGHT;

            return !recreate;
        }
    }


    private void recordCommandBuffer(
            VkCommandBuffer commandBuffer,
            int imageIndex,
            MemoryStack stack
    ) {
        VkCommandBufferBeginInfo beginInfo =
                VkCommandBufferBeginInfo.calloc(stack)
                        .sType$Default();

        check(
                vkBeginCommandBuffer(commandBuffer, beginInfo),
                "Beginning command buffer"
        );

        // Generate the ray-traced image once per frame.
        if (hardwareRayTracingPass != null) {
            hardwareRayTracingPass.record(
                    commandBuffer,
                    currentFrame,
                    camera,
                    stack
            );

            hardwareRayTracingPass.prepareForSampling(
                    commandBuffer,
                    currentFrame,
                    stack
            );
        }

        VkClearValue.Buffer clearValues =
                VkClearValue.calloc(2, stack);

        clearValues.get(0).color()
                .float32(0, 0.12f)
                .float32(1, 0.105f)
                .float32(2, 0.075f)
                .float32(3, 1.0f);

        clearValues.get(1).depthStencil()
                .depth(1.0f)
                .stencil(0);

        VkRenderPassBeginInfo renderInfo =
                VkRenderPassBeginInfo.calloc(stack)
                        .sType$Default()
                        .renderPass(renderPass)
                        .framebuffer(framebuffers[imageIndex])
                        .pClearValues(clearValues);

        renderInfo.renderArea()
                .offset().set(0, 0);

        renderInfo.renderArea()
                .extent()
                .set(swapchain.width(), swapchain.height());

        vkCmdBeginRenderPass(
                commandBuffer,
                renderInfo,
                VK_SUBPASS_CONTENTS_INLINE
        );

        VkViewport.Buffer viewport =
                VkViewport.calloc(1, stack);

        viewport.get(0)
                .x(0)
                .y(0)
                .width(swapchain.width())
                .height(swapchain.height())
                .minDepth(0)
                .maxDepth(1);

        VkRect2D.Buffer scissor =
                VkRect2D.calloc(1, stack);

        scissor.get(0)
                .offset().set(0, 0);

        scissor.get(0)
                .extent()
                .set(swapchain.width(), swapchain.height());

        vkCmdSetViewport(commandBuffer, 0, viewport);
        vkCmdSetScissor(commandBuffer, 0, scissor);

        if (rayTracingPresentationPass != null) {
            // Hardware RT gameplay path.
            rayTracingPresentationPass.record(
                    commandBuffer,
                    currentFrame,
                    stack
            );
        } else {
            // Rasterization fallback / inspection path.
            vkCmdBindPipeline(
                    commandBuffer,
                    VK_PIPELINE_BIND_POINT_GRAPHICS,
                    graphicsPipeline
            );

            vkCmdBindVertexBuffers(
                    commandBuffer,
                    0,
                    stack.longs(roomMesh.vertexBuffer()),
                    stack.longs(0)
            );

            vkCmdBindIndexBuffer(
                    commandBuffer,
                    roomMesh.indexBuffer(),
                    0,
                    VK_INDEX_TYPE_UINT32
            );

            Matrix4f view = camera.viewMatrix();

            Matrix4f projection = new Matrix4f().perspective(
                    (float) Math.toRadians(70.0),
                    (float) swapchain.width() / swapchain.height(),
                    0.1f,
                    100.0f,
                    true
            );

            projection.m11(-projection.m11());

            Matrix4f viewProjection = new Matrix4f(projection).mul(view);

            ByteBuffer pushConstants =
                    stack.malloc(PUSH_CONSTANT_SIZE);

            viewProjection.get(0, pushConstants);
            pushConstants.position(64);

            pushConstants.putFloat(-0.4f);
            pushConstants.putFloat(0.8f);
            pushConstants.putFloat(0.3f);
            pushConstants.putFloat(0.0f);

            pushConstants.putFloat(1.0f);
            pushConstants.putFloat(0.96f);
            pushConstants.putFloat(0.88f);
            pushConstants.putFloat(3.0f);

            Vector3f cameraPosition = camera.position();

            pushConstants.putFloat(cameraPosition.x);
            pushConstants.putFloat(cameraPosition.y);
            pushConstants.putFloat(cameraPosition.z);
            pushConstants.putFloat(1.0f);

            pushConstants.putFloat(0.72f);
            pushConstants.putFloat(0.65f);
            pushConstants.putFloat(0.43f);
            pushConstants.putFloat(0.82f);

            pushConstants.flip();

            vkCmdPushConstants(
                    commandBuffer,
                    pipelineLayout,
                    VK_SHADER_STAGE_VERTEX_BIT |
                            VK_SHADER_STAGE_FRAGMENT_BIT,
                    0,
                    pushConstants
            );

            vkCmdDrawIndexed(
                    commandBuffer,
                    roomMesh.indexCount(),
                    1,
                    0,
                    0,
                    0
            );
        }

        vkCmdEndRenderPass(commandBuffer);

        check(
                vkEndCommandBuffer(commandBuffer),
                "Ending command buffer"
        );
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

        if (rayTracingPresentationPass != null) {
            rayTracingPresentationPass.close();
            rayTracingPresentationPass = null;
        }

        if (hardwareRayTracingPass != null) {
            hardwareRayTracingPass.close();
            hardwareRayTracingPass = null;
        }

        if (geometryArena != null) {
            geometryArena.close();
            geometryArena = null;
        }

        for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
            if (imageAvailable[i] != VK_NULL_HANDLE) {
                vkDestroySemaphore(
                        device.device(), imageAvailable[i], null
                );
                imageAvailable[i] = VK_NULL_HANDLE;
            }

            if (inFlightFences[i] != VK_NULL_HANDLE) {
                vkDestroyFence(
                        device.device(), inFlightFences[i], null
                );
                inFlightFences[i] = VK_NULL_HANDLE;
            }
        }

        if (renderFinished != null) {
            for (int i = 0; i < renderFinished.length; i++) {
                if (renderFinished[i] != VK_NULL_HANDLE) {
                    vkDestroySemaphore(
                            device.device(),
                            renderFinished[i],
                            null
                    );

                    renderFinished[i] = VK_NULL_HANDLE;
                }
            }

            renderFinished = null;
        }

        if (commandPool != VK_NULL_HANDLE) {
            vkDestroyCommandPool(
                    device.device(), commandPool, null
            );
            commandPool = VK_NULL_HANDLE;
        }

        for (long framebuffer : framebuffers) {
            if (framebuffer != VK_NULL_HANDLE) {
                vkDestroyFramebuffer(
                        device.device(), framebuffer, null
                );
            }
        }

        framebuffers = new long[0];
        commandBuffers = new VkCommandBuffer[0];
        imagesInFlight = new long[0];

        for (int i = 0; i < depthViews.length; i++) {
            if (depthViews[i] != VK_NULL_HANDLE) {
                vkDestroyImageView(
                        device.device(), depthViews[i], null
                );
            }

            if (depthImages[i] != VK_NULL_HANDLE) {
                vkDestroyImage(
                        device.device(), depthImages[i], null
                );
            }

            if (depthMemories[i] != VK_NULL_HANDLE) {
                vkFreeMemory(
                        device.device(), depthMemories[i], null
                );
            }
        }

        depthViews = new long[0];
        depthImages = new long[0];
        depthMemories = new long[0];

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

        if (renderPass != VK_NULL_HANDLE) {
            vkDestroyRenderPass(
                    device.device(), renderPass, null
            );
            renderPass = VK_NULL_HANDLE;
        }

        if (roomMesh != null) {
            roomMesh.close();
            roomMesh = null;
        }
    }
}
