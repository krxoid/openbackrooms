
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR;
import static org.lwjgl.vulkan.VK10.*;

public final class TextureArray implements AutoCloseable {

    public enum MapType {
        ALBEDO("albedo", VK_FORMAT_R8G8B8A8_SRGB),
        NORMAL("normal", VK_FORMAT_R8G8B8A8_UNORM),
        ROUGHNESS("roughness", VK_FORMAT_R8G8B8A8_UNORM),
        METALLIC("metallic", VK_FORMAT_R8G8B8A8_UNORM),
        HEIGHT("height", VK_FORMAT_R16_UNORM);

        private final String resourceName;
        private final int format;

        MapType(String resourceName, int format) {
            this.resourceName = resourceName;
            this.format = format;
        }
    }

    private static final int WIDTH = 2048;
    private static final int HEIGHT = 2048;
    private static final int LAYERS = 4;
    private static final int MIP_LEVELS = 12;

    private int bytesPerPixel() {
        return mapType == MapType.HEIGHT ? 2 : 4;
    }

    private long layerSize() {
        return (long) WIDTH * HEIGHT * bytesPerPixel();
    }

    private long imageSize() {
        return layerSize() * LAYERS;
    }

    private static final String[] MATERIALS = {
            "default",
            "wallpaper",
            "carpet",
            "ceiling"
    };

    private static final String[] HEIGHT_RESOURCES = {
            null,
            "/textures/wallpaper/beige_wall_001_displacement_2k.png",
            "/textures/wallpaper/Carpet001_2K-PNG_Displacement.png",
            "/textures/ceiling/ceiling_interior_disp_2k.png"
    };

    private final VulkanDevice device;
    private final MapType mapType;

    private long image;
    private long imageMemory;
    private long imageView;
    private long sampler;

    public TextureArray(VulkanDevice device, MapType mapType) {
        this.device = device;
        this.mapType = mapType;
    }

    public void create() {
        if (image != VK_NULL_HANDLE) {
            throw new IllegalStateException(
                    "Texture array already created"
            );
        }

        try {
            checkFormatSupport();
            createImage();
            uploadTextures();
            createImageView();
            createSampler();
        } catch (RuntimeException exception) {
            close();
            throw exception;
        }
    }

    private void checkFormatSupport() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFormatProperties properties =
                    VkFormatProperties.malloc(stack);

            vkGetPhysicalDeviceFormatProperties(
                    device.physicalDevice(),
                    mapType.format,
                    properties
            );

            int required =
                    VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT |
                            VK_FORMAT_FEATURE_BLIT_SRC_BIT |
                            VK_FORMAT_FEATURE_BLIT_DST_BIT |
                            VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;

            int supported = properties.optimalTilingFeatures();

            if ((supported & required) != required) {
                throw new IllegalStateException(
                        "Texture format lacks required Vulkan features: "
                                + mapType
                                + " (format=" + mapType.format
                                + ", supported=0x"
                                + Integer.toHexString(supported)
                                + ", required=0x"
                                + Integer.toHexString(required)
                                + ")"
                );
            }
        }
    }

    private void createImage() {
        VkDevice logicalDevice = device.device();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imageInfo =
                    VkImageCreateInfo.calloc(stack)
                            .sType$Default()
                            .imageType(VK_IMAGE_TYPE_2D)
                            .format(mapType.format)
                            .extent(extent -> extent
                                    .width(WIDTH)
                                    .height(HEIGHT)
                                    .depth(1))
                            .mipLevels(MIP_LEVELS)
                            .arrayLayers(LAYERS)
                            .samples(VK_SAMPLE_COUNT_1_BIT)
                            .tiling(VK_IMAGE_TILING_OPTIMAL)
                            .usage(
                                    VK_IMAGE_USAGE_TRANSFER_SRC_BIT |
                                            VK_IMAGE_USAGE_TRANSFER_DST_BIT |
                                            VK_IMAGE_USAGE_SAMPLED_BIT
                            )
                            .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                            .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateImage(
                            logicalDevice,
                            imageInfo,
                            null,
                            pointer
                    ),
                    "Creating " + mapType + " image"
            );

            image = pointer.get(0);

            VkMemoryRequirements requirements =
                    VkMemoryRequirements.malloc(stack);

            vkGetImageMemoryRequirements(
                    logicalDevice,
                    image,
                    requirements
            );

            VkMemoryAllocateInfo allocationInfo =
                    VkMemoryAllocateInfo.calloc(stack)
                            .sType$Default()
                            .allocationSize(requirements.size())
                            .memoryTypeIndex(findMemoryType(
                                    requirements.memoryTypeBits(),
                                    VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT
                            ));

            check(
                    vkAllocateMemory(
                            logicalDevice,
                            allocationInfo,
                            null,
                            pointer
                    ),
                    "Allocating " + mapType + " image memory"
            );

            imageMemory = pointer.get(0);

            check(
                    vkBindImageMemory(
                            logicalDevice,
                            image,
                            imageMemory,
                            0
                    ),
                    "Binding " + mapType + " image memory"
            );
        }
    }

    private void uploadTextures() {
        VkDevice logicalDevice = device.device();

        ByteBuffer pixels =
                MemoryUtil.memAlloc((int) imageSize());

        long stagingBuffer = VK_NULL_HANDLE;
        long stagingMemory = VK_NULL_HANDLE;
        long commandPool = VK_NULL_HANDLE;

        try {
            loadTextureLayers(pixels);
            pixels.flip();

            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkBufferCreateInfo bufferInfo =
                        VkBufferCreateInfo.calloc(stack)
                                .sType$Default()
                                .size(imageSize())
                                .usage(VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
                                .sharingMode(VK_SHARING_MODE_EXCLUSIVE);

                LongBuffer pointer = stack.mallocLong(1);

                check(
                        vkCreateBuffer(
                                logicalDevice,
                                bufferInfo,
                                null,
                                pointer
                        ),
                        "Creating texture staging buffer"
                );

                stagingBuffer = pointer.get(0);

                VkMemoryRequirements requirements =
                        VkMemoryRequirements.malloc(stack);

                vkGetBufferMemoryRequirements(
                        logicalDevice,
                        stagingBuffer,
                        requirements
                );

                VkMemoryAllocateInfo allocationInfo =
                        VkMemoryAllocateInfo.calloc(stack)
                                .sType$Default()
                                .allocationSize(requirements.size())
                                .memoryTypeIndex(findMemoryType(
                                        requirements.memoryTypeBits(),
                                        VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT |
                                                VK_MEMORY_PROPERTY_HOST_COHERENT_BIT
                                ));

                check(
                        vkAllocateMemory(
                                logicalDevice,
                                allocationInfo,
                                null,
                                pointer
                        ),
                        "Allocating texture staging memory"
                );

                stagingMemory = pointer.get(0);

                check(
                        vkBindBufferMemory(
                                logicalDevice,
                                stagingBuffer,
                                stagingMemory,
                                0
                        ),
                        "Binding texture staging memory"
                );

                PointerBuffer mappedPointer = stack.mallocPointer(1);

                check(
                        vkMapMemory(
                                logicalDevice,
                                stagingMemory,
                                0,
                                imageSize(),
                                0,
                                mappedPointer
                        ),
                        "Mapping texture staging memory"
                );

                MemoryUtil.memCopy(
                        MemoryUtil.memAddress(pixels),
                        mappedPointer.get(0),
                        imageSize()
                );

                vkUnmapMemory(logicalDevice, stagingMemory);

                commandPool = createCommandPool();

                VkCommandBuffer commandBuffer =
                        beginOneTimeCommands(commandPool);

                recordUpload(commandBuffer, stagingBuffer);

                endOneTimeCommands(commandPool, commandBuffer);
            }
        } finally {
            MemoryUtil.memFree(pixels);

            if (commandPool != VK_NULL_HANDLE) {
                vkDestroyCommandPool(
                        logicalDevice,
                        commandPool,
                        null
                );
            }

            if (stagingBuffer != VK_NULL_HANDLE) {
                vkDestroyBuffer(
                        logicalDevice,
                        stagingBuffer,
                        null
                );
            }

            if (stagingMemory != VK_NULL_HANDLE) {
                vkFreeMemory(
                        logicalDevice,
                        stagingMemory,
                        null
                );
            }
        }
    }

    private void loadTextureLayers(ByteBuffer output) {

        if (mapType == MapType.HEIGHT) {
            for (int layer = 0; layer < LAYERS; layer++) {
                long offset = (long) layer * layerSize();

                if (layer == 0) {
                    // Neutral displacement for DEFAULT material.
                    for (int i = 0; i < WIDTH * HEIGHT; i++) {
                        output.putShort((int) offset + i * 2, (short) 32768);
                    }
                    continue;
                }

                try (HeightTextureImage texture =
                             HeightTextureImage.load(HEIGHT_RESOURCES[layer])) {
                    if (texture.width() != WIDTH || texture.height() != HEIGHT) {
                        throw new IllegalStateException(
                                "Height texture dimensions do not match: "
                                        + HEIGHT_RESOURCES[layer]
                        );
                    }

                    MemoryUtil.memCopy(
                            MemoryUtil.memAddress(texture.pixels()),
                            MemoryUtil.memAddress(output) + offset,
                            layerSize()
                    );
                }
            }

            output.position((int) imageSize());
            return;
        }

        if (mapType == MapType.METALLIC) {
            for (long i = 0; i < imageSize(); i += 4) {
                output.put((byte) 0);
                output.put((byte) 0);
                output.put((byte) 0);
                output.put((byte) 255);
            }

            return;
        }

        for (int layer = 0; layer < LAYERS; layer++) {
            String resourcePath =
                    "/textures/" + MATERIALS[layer] + "/"
                            + mapType.resourceName + "_final.png";

            try (TextureImage texture =
                         TextureImage.load(resourcePath)) {

                if (texture.width() != WIDTH ||
                        texture.height() != HEIGHT) {
                    throw new IllegalStateException(
                            "Unexpected texture dimensions for "
                                    + resourcePath + ": "
                                    + texture.width() + "x"
                                    + texture.height()
                    );
                }

                MemoryUtil.memCopy(
                        MemoryUtil.memAddress(texture.pixels()),
                        MemoryUtil.memAddress(output) +
                                (long) layer * layerSize(),
                        layerSize()
                );
            } catch (Exception exception) {
                throw new IllegalStateException(
                        "Failed to load texture: " + resourcePath,
                        exception
                );
            }
        }

        output.position((int) imageSize());
    }

    private long createCommandPool() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandPoolCreateInfo poolInfo =
                    VkCommandPoolCreateInfo.calloc(stack)
                            .sType$Default()
                            .flags(VK_COMMAND_POOL_CREATE_TRANSIENT_BIT)
                            .queueFamilyIndex(device.graphicsQueueFamily());

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateCommandPool(
                            device.device(),
                            poolInfo,
                            null,
                            pointer
                    ),
                    "Creating texture upload command pool"
            );

            return pointer.get(0);
        }
    }

    private VkCommandBuffer beginOneTimeCommands(long commandPool) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferAllocateInfo allocationInfo =
                    VkCommandBufferAllocateInfo.calloc(stack)
                            .sType$Default()
                            .commandPool(commandPool)
                            .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                            .commandBufferCount(1);

            PointerBuffer pointer = stack.mallocPointer(1);

            check(
                    vkAllocateCommandBuffers(
                            device.device(),
                            allocationInfo,
                            pointer
                    ),
                    "Allocating texture upload command buffer"
            );

            VkCommandBuffer commandBuffer =
                    new VkCommandBuffer(
                            pointer.get(0),
                            device.device()
                    );

            VkCommandBufferBeginInfo beginInfo =
                    VkCommandBufferBeginInfo.calloc(stack)
                            .sType$Default()
                            .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);

            check(
                    vkBeginCommandBuffer(commandBuffer, beginInfo),
                    "Beginning texture upload command buffer"
            );

            return commandBuffer;
        }
    }

    private void recordUpload(
            VkCommandBuffer commandBuffer,
            long stagingBuffer
    ) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier =
                    VkImageMemoryBarrier.calloc(1, stack);

            barrier.get(0)
                    .sType$Default()
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image)
                    .subresourceRange(range -> range
                            .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0)
                            .levelCount(MIP_LEVELS)
                            .baseArrayLayer(0)
                            .layerCount(LAYERS))
                    .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);

            vkCmdPipelineBarrier(
                    commandBuffer,
                    VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0,
                    null,
                    null,
                    barrier
            );

            VkBufferImageCopy.Buffer copy =
                    VkBufferImageCopy.calloc(1, stack);

            copy.get(0)
                    .bufferOffset(0)
                    .bufferRowLength(0)
                    .bufferImageHeight(0)
                    .imageSubresource(subresource -> subresource
                            .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .mipLevel(0)
                            .baseArrayLayer(0)
                            .layerCount(LAYERS))
                    .imageOffset(offset -> offset.set(0, 0, 0))
                    .imageExtent(extent -> extent.set(
                            WIDTH,
                            HEIGHT,
                            1
                    ));

            vkCmdCopyBufferToImage(
                    commandBuffer,
                    stagingBuffer,
                    image,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    copy
            );

            generateMipmaps(commandBuffer, stack);
        }
    }

    private void generateMipmaps(
            VkCommandBuffer commandBuffer,
            MemoryStack stack
    ) {
        VkImageMemoryBarrier.Buffer barrier =
                VkImageMemoryBarrier.calloc(1, stack);

        VkImageMemoryBarrier mipBarrier = barrier.get(0);

        mipBarrier.sType$Default()
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(image)
                .subresourceRange(range -> range
                        .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .baseArrayLayer(0)
                        .layerCount(LAYERS)
                        .levelCount(1));

        VkImageBlit.Buffer blit =
                VkImageBlit.calloc(1, stack);

        VkImageBlit region = blit.get(0);

        region.srcSubresource()
                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                .baseArrayLayer(0)
                .layerCount(LAYERS);

        region.dstSubresource()
                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                .baseArrayLayer(0)
                .layerCount(LAYERS);

        int sourceWidth = WIDTH;
        int sourceHeight = HEIGHT;

        for (int level = 1; level < MIP_LEVELS; level++) {
            int destinationWidth = Math.max(1, sourceWidth / 2);
            int destinationHeight = Math.max(1, sourceHeight / 2);

            mipBarrier.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);

            mipBarrier.subresourceRange()
                    .baseMipLevel(level - 1);

            vkCmdPipelineBarrier(
                    commandBuffer,
                    VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0,
                    null,
                    null,
                    barrier
            );

            region.srcSubresource().mipLevel(level - 1);
            region.dstSubresource().mipLevel(level);

            region.srcOffsets(0).set(0, 0, 0);
            region.srcOffsets(1).set(
                    sourceWidth,
                    sourceHeight,
                    1
            );

            region.dstOffsets(0).set(0, 0, 0);
            region.dstOffsets(1).set(
                    destinationWidth,
                    destinationHeight,
                    1
            );

            vkCmdBlitImage(
                    commandBuffer,
                    image,
                    VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    image,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    blit,
                    VK_FILTER_LINEAR
            );

            mipBarrier.srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

            mipBarrier.subresourceRange()
                    .baseMipLevel(level - 1);

            vkCmdPipelineBarrier(
                    commandBuffer,
                    VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR,
                    0,
                    null,
                    null,
                    barrier
            );

            sourceWidth = destinationWidth;
            sourceHeight = destinationHeight;
        }

        mipBarrier.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

        mipBarrier.subresourceRange()
                .baseMipLevel(MIP_LEVELS - 1);

        vkCmdPipelineBarrier(
                commandBuffer,
                VK_PIPELINE_STAGE_TRANSFER_BIT,
                VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR,
                0,
                null,
                null,
                barrier
        );
    }

    private void endOneTimeCommands(
            long commandPool,
            VkCommandBuffer commandBuffer
    ) {
        check(
                vkEndCommandBuffer(commandBuffer),
                "Ending texture upload command buffer"
        );

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSubmitInfo submitInfo =
                    VkSubmitInfo.calloc(stack)
                            .sType$Default()
                            .pCommandBuffers(stack.pointers(
                                    commandBuffer.address()
                            ));

            check(
                    vkQueueSubmit(
                            device.graphicsQueue(),
                            submitInfo,
                            VK_NULL_HANDLE
                    ),
                    "Submitting texture upload"
            );

            check(
                    vkQueueWaitIdle(device.graphicsQueue()),
                    "Waiting for texture upload"
            );
        }
    }

    private void createImageView() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageViewCreateInfo viewInfo =
                    VkImageViewCreateInfo.calloc(stack)
                            .sType$Default()
                            .image(image)
                            .viewType(VK_IMAGE_VIEW_TYPE_2D_ARRAY)
                            .format(mapType.format)
                            .subresourceRange(range -> range
                                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                                    .baseMipLevel(0)
                                    .levelCount(MIP_LEVELS)
                                    .baseArrayLayer(0)
                                    .layerCount(LAYERS));

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateImageView(
                            device.device(),
                            viewInfo,
                            null,
                            pointer
                    ),
                    "Creating texture array image view"
            );

            imageView = pointer.get(0);
        }
    }

    private void createSampler() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo samplerInfo =
                    VkSamplerCreateInfo.calloc(stack)
                            .sType$Default()
                            .magFilter(VK_FILTER_LINEAR)
                            .minFilter(VK_FILTER_LINEAR)
                            .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                            .addressModeU(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                            .addressModeV(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                            .addressModeW(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                            .mipLodBias(0.0f)
                            .anisotropyEnable(false)
                            .maxAnisotropy(1.0f)
                            .compareEnable(false)
                            .compareOp(VK_COMPARE_OP_ALWAYS)
                            .minLod(0.0f)
                            .maxLod(MIP_LEVELS - 1)
                            .borderColor(VK_BORDER_COLOR_INT_OPAQUE_BLACK)
                            .unnormalizedCoordinates(false);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateSampler(
                            device.device(),
                            samplerInfo,
                            null,
                            pointer
                    ),
                    "Creating texture sampler"
            );

            sampler = pointer.get(0);
        }
    }

    private int findMemoryType(int typeBits, int properties) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceMemoryProperties memoryProperties =
                    VkPhysicalDeviceMemoryProperties.malloc(stack);

            vkGetPhysicalDeviceMemoryProperties(
                    device.physicalDevice(),
                    memoryProperties
            );

            for (int i = 0;
                 i < memoryProperties.memoryTypeCount();
                 i++) {

                if ((typeBits & (1 << i)) != 0 &&
                        (memoryProperties.memoryTypes(i).propertyFlags()
                                & properties) == properties) {
                    return i;
                }
            }
        }

        throw new IllegalStateException(
                "No compatible Vulkan memory type found"
        );
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(
                    operation + " failed with VkResult " + result
            );
        }
    }

    public long image() {
        return image;
    }

    public long view() {
        return imageView;
    }

    public long sampler() {
        return sampler;
    }

    @Override
    public void close() {
        VkDevice logicalDevice = device.device();

        if (logicalDevice == null) {
            return;
        }

        if (sampler != VK_NULL_HANDLE) {
            vkDestroySampler(logicalDevice, sampler, null);
            sampler = VK_NULL_HANDLE;
        }

        if (imageView != VK_NULL_HANDLE) {
            vkDestroyImageView(logicalDevice, imageView, null);
            imageView = VK_NULL_HANDLE;
        }

        if (image != VK_NULL_HANDLE) {
            vkDestroyImage(logicalDevice, image, null);
            image = VK_NULL_HANDLE;
        }

        if (imageMemory != VK_NULL_HANDLE) {
            vkFreeMemory(logicalDevice, imageMemory, null);
            imageMemory = VK_NULL_HANDLE;
        }
    }
}
