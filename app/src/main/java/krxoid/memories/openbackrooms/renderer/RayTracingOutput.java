
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

public final class RayTracingOutput implements AutoCloseable {

    private static final int FORMAT = VK_FORMAT_R16G16B16A16_SFLOAT;

    private final VulkanDevice device;
    private final int width;
    private final int height;

    private long image;
    private long memory;
    private long view;

    public RayTracingOutput(
            VulkanDevice device,
            int width,
            int height
    ) {
        this.device = device;
        this.width = width;
        this.height = height;
    }

    public void create() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFormatProperties formatProperties =
                    VkFormatProperties.malloc(stack);

            vkGetPhysicalDeviceFormatProperties(
                    device.physicalDevice(),
                    FORMAT,
                    formatProperties
            );

            int requiredFeatures =
                    VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT |
                            VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;

            if ((formatProperties.optimalTilingFeatures()
                    & requiredFeatures) != requiredFeatures) {
                throw new IllegalStateException(
                        "RGBA16F must support optimal-tiled storage and sampled images"
                );
            }

            VkImageCreateInfo imageInfo =
                    VkImageCreateInfo.calloc(stack)
                            .sType$Default()
                            .imageType(VK_IMAGE_TYPE_2D)
                            .format(FORMAT)
                            .extent(extent -> extent
                                    .width(width)
                                    .height(height)
                                    .depth(1))
                            .mipLevels(1)
                            .arrayLayers(1)
                            .samples(VK_SAMPLE_COUNT_1_BIT)
                            .tiling(VK_IMAGE_TILING_OPTIMAL)
                            .usage(
                                    VK_IMAGE_USAGE_STORAGE_BIT |
                                            VK_IMAGE_USAGE_SAMPLED_BIT
                            )
                            .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                            .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateImage(
                            device.device(),
                            imageInfo,
                            null,
                            pointer
                    ),
                    "Creating HDR RT output image"
            );

            image = pointer.get(0);

            VkMemoryRequirements requirements =
                    VkMemoryRequirements.malloc(stack);

            vkGetImageMemoryRequirements(
                    device.device(),
                    image,
                    requirements
            );

            VkPhysicalDeviceMemoryProperties properties =
                    VkPhysicalDeviceMemoryProperties.malloc(stack);

            vkGetPhysicalDeviceMemoryProperties(
                    device.physicalDevice(),
                    properties
            );

            int memoryType = -1;

            for (int i = 0; i < properties.memoryTypeCount(); i++) {
                if ((requirements.memoryTypeBits() & (1 << i)) == 0) {
                    continue;
                }

                int flags = properties.memoryTypes()
                        .get(i)
                        .propertyFlags();

                if ((flags & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) != 0) {
                    memoryType = i;
                    break;
                }
            }

            if (memoryType < 0) {
                throw new IllegalStateException(
                        "No compatible device-local HDR image memory"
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
                    "Allocating HDR RT output image memory"
            );

            memory = pointer.get(0);

            check(
                    vkBindImageMemory(
                            device.device(),
                            image,
                            memory,
                            0
                    ),
                    "Binding HDR RT output image memory"
            );

            VkImageViewCreateInfo viewInfo =
                    VkImageViewCreateInfo.calloc(stack)
                            .sType$Default()
                            .image(image)
                            .viewType(VK_IMAGE_VIEW_TYPE_2D)
                            .format(FORMAT);

            viewInfo.subresourceRange()
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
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
                    "Creating HDR RT output image view"
            );

            view = pointer.get(0);
        } catch (RuntimeException exception) {
            close();
            throw exception;
        }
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
        return view;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    @Override
    public void close() {
        if (device.device() == null) {
            return;
        }

        if (view != VK_NULL_HANDLE) {
            vkDestroyImageView(device.device(), view, null);
            view = VK_NULL_HANDLE;
        }

        if (image != VK_NULL_HANDLE) {
            vkDestroyImage(device.device(), image, null);
            image = VK_NULL_HANDLE;
        }

        if (memory != VK_NULL_HANDLE) {
            vkFreeMemory(device.device(), memory, null);
            memory = VK_NULL_HANDLE;
        }
    }
}
