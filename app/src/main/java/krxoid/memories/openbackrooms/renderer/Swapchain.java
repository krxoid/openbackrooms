package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

import static krxoid.memories.openbackrooms.renderer.VulkanContext.VALIDATION_LAYER;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.*;

public final class Swapchain implements AutoCloseable {

    private final VulkanContext context;
    private final VulkanDevice device;
    private final long window;

    private long swapchain;
    private int imageFormat;
    private int colorSpace;
    private int width;
    private int height;

    private long[] images = new long[0];
    private final List<Long> imageViews = new ArrayList<>();

    public Swapchain(
            VulkanContext context,
            VulkanDevice device,
            long window
    ) {
        this.context = context;
        this.device = device;
        this.window = window;
    }

    public void initialize() {
        if (swapchain != VK_NULL_HANDLE) {
            throw new IllegalStateException("Swapchain already initialized");
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDevice physicalDevice = device.physicalDevice();

            VkSurfaceCapabilitiesKHR capabilities =
                    VkSurfaceCapabilitiesKHR.malloc(stack);

            check(
                    vkGetPhysicalDeviceSurfaceCapabilitiesKHR(
                            physicalDevice,
                            context.surface(),
                            capabilities
                    ),
                    "Querying surface capabilities"
            );

            VkSurfaceFormatKHR format =
                    chooseSurfaceFormat(physicalDevice, stack);

            int presentMode =
                    choosePresentMode(physicalDevice, stack);

            VkExtent2D extent = chooseExtent(capabilities, stack);

            int imageCount = capabilities.minImageCount() + 1;

            if (capabilities.maxImageCount() > 0 &&
                    imageCount > capabilities.maxImageCount()) {
                imageCount = capabilities.maxImageCount();
            }

            this.imageFormat = format.format();
            this.colorSpace = format.colorSpace();
            this.width = extent.width();
            this.height = extent.height();

            int graphicsFamily = device.graphicsQueueFamily();
            int presentFamily = device.presentQueueFamily();

            VkSwapchainCreateInfoKHR createInfo =
                    VkSwapchainCreateInfoKHR.calloc(stack)
                            .sType$Default()
                            .surface(context.surface())
                            .minImageCount(imageCount)
                            .imageFormat(imageFormat)
                            .imageColorSpace(colorSpace)
                            .imageExtent(extent)
                            .imageArrayLayers(1)
                            .imageUsage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT)
                            .preTransform(capabilities.currentTransform())
                            .compositeAlpha(chooseCompositeAlpha(capabilities))
                            .presentMode(presentMode)
                            .clipped(true)
                            .oldSwapchain(VK_NULL_HANDLE);

            if (graphicsFamily != presentFamily) {
                createInfo.imageSharingMode(VK_SHARING_MODE_CONCURRENT)
                        .pQueueFamilyIndices(stack.ints(
                                graphicsFamily,
                                presentFamily
                        ));
            } else {
                createInfo.imageSharingMode(VK_SHARING_MODE_EXCLUSIVE);
            }

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateSwapchainKHR(
                            device.device(),
                            createInfo,
                            null,
                            pointer
                    ),
                    "Creating swapchain"
            );

            swapchain = pointer.get(0);

            createImages(stack);
            createImageViews(stack);
        }

        System.out.println("Swapchain created.");
        System.out.println("Extent: " + width + "x" + height);
        System.out.println("Images: " + images.length);
        System.out.println("Image format: " + imageFormat);
    }

    private VkSurfaceFormatKHR chooseSurfaceFormat(
            VkPhysicalDevice physicalDevice,
            MemoryStack stack
    ) {
        IntBuffer count = stack.mallocInt(1);

        check(
                vkGetPhysicalDeviceSurfaceFormatsKHR(
                        physicalDevice,
                        context.surface(),
                        count,
                        null
                ),
                "Querying surface format count"
        );

        if (count.get(0) == 0) {
            throw new IllegalStateException("No surface formats available");
        }

        VkSurfaceFormatKHR.Buffer formats =
                VkSurfaceFormatKHR.malloc(count.get(0), stack);

        check(
                vkGetPhysicalDeviceSurfaceFormatsKHR(
                        physicalDevice,
                        context.surface(),
                        count,
                        formats
                ),
                "Querying surface formats"
        );

        for (int i = 0; i < formats.capacity(); i++) {
            VkSurfaceFormatKHR format = formats.get(i);

            if (format.format() == VK_FORMAT_B8G8R8A8_SRGB &&
                    format.colorSpace() == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                return VkSurfaceFormatKHR.create(format.address());
            }
        }

        return VkSurfaceFormatKHR.create(formats.get(0).address());
    }

    private int choosePresentMode(
            VkPhysicalDevice physicalDevice,
            MemoryStack stack
    ) {
        IntBuffer count = stack.mallocInt(1);

        check(
                vkGetPhysicalDeviceSurfacePresentModesKHR(
                        physicalDevice,
                        context.surface(),
                        count,
                        null
                ),
                "Querying presentation mode count"
        );

        IntBuffer modes = stack.mallocInt(count.get(0));

        check(
                vkGetPhysicalDeviceSurfacePresentModesKHR(
                        physicalDevice,
                        context.surface(),
                        count,
                        modes
                ),
                "Querying presentation modes"
        );

        for (int i = 0; i < modes.capacity(); i++) {
            if (modes.get(i) == VK_PRESENT_MODE_MAILBOX_KHR) {
                return VK_PRESENT_MODE_MAILBOX_KHR;
            }
        }

        return VK_PRESENT_MODE_FIFO_KHR;
    }

    private VkExtent2D chooseExtent(
            VkSurfaceCapabilitiesKHR capabilities,
            MemoryStack stack
    ) {
        VkExtent2D current = capabilities.currentExtent();

        if (current.width() != 0xFFFFFFFF) {
            return VkExtent2D.calloc(stack)
                    .width(current.width())
                    .height(current.height());
        }

        IntBuffer framebufferWidth = stack.mallocInt(1);
        IntBuffer framebufferHeight = stack.mallocInt(1);

        glfwGetFramebufferSize(
                window,
                framebufferWidth,
                framebufferHeight
        );

        int actualWidth = Math.max(
                capabilities.minImageExtent().width(),
                Math.min(
                        capabilities.maxImageExtent().width(),
                        framebufferWidth.get(0)
                )
        );

        int actualHeight = Math.max(
                capabilities.minImageExtent().height(),
                Math.min(
                        capabilities.maxImageExtent().height(),
                        framebufferHeight.get(0)
                )
        );

        return VkExtent2D.calloc(stack)
                .width(actualWidth)
                .height(actualHeight);
    }

    private int chooseCompositeAlpha(
            VkSurfaceCapabilitiesKHR capabilities
    ) {
        int supported = capabilities.supportedCompositeAlpha();

        int[] choices = {
                VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR,
                VK_COMPOSITE_ALPHA_PRE_MULTIPLIED_BIT_KHR,
                VK_COMPOSITE_ALPHA_POST_MULTIPLIED_BIT_KHR,
                VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR
        };

        for (int choice : choices) {
            if ((supported & choice) != 0) {
                return choice;
            }
        }

        throw new IllegalStateException(
                "No supported composite alpha mode"
        );
    }

    private void createImages(MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);

        check(
                vkGetSwapchainImagesKHR(
                        device.device(),
                        swapchain,
                        count,
                        null
                ),
                "Querying swapchain image count"
        );

        LongBuffer imageHandles = stack.mallocLong(count.get(0));

        check(
                vkGetSwapchainImagesKHR(
                        device.device(),
                        swapchain,
                        count,
                        imageHandles
                ),
                "Retrieving swapchain images"
        );

        images = new long[count.get(0)];

        for (int i = 0; i < count.get(0); i++) {
            images[i] = imageHandles.get(i);
        }
    }

    private void createImageViews(MemoryStack stack) {
        for (long image : images) {
            VkImageViewCreateInfo createInfo =
                    VkImageViewCreateInfo.calloc(stack)
                            .sType$Default()
                            .image(image)
                            .viewType(VK_IMAGE_VIEW_TYPE_2D)
                            .format(imageFormat);

            createInfo.components()
                    .r(VK_COMPONENT_SWIZZLE_IDENTITY)
                    .g(VK_COMPONENT_SWIZZLE_IDENTITY)
                    .b(VK_COMPONENT_SWIZZLE_IDENTITY)
                    .a(VK_COMPONENT_SWIZZLE_IDENTITY);

            createInfo.subresourceRange()
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0)
                    .levelCount(1)
                    .baseArrayLayer(0)
                    .layerCount(1);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateImageView(
                            device.device(),
                            createInfo,
                            null,
                            pointer
                    ),
                    "Creating swapchain image view"
            );

            imageViews.add(pointer.get(0));
        }
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(
                    operation + " failed with VkResult " + result
            );
        }
    }

    public long handle() {
        return swapchain;
    }

    public long[] images() {
        return images.clone();
    }

    public List<Long> imageViews() {
        return List.copyOf(imageViews);
    }

    public int imageFormat() {
        return imageFormat;
    }

    public int colorSpace() {
        return colorSpace;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    @Override
    public void close() {
        if (device.device() != null) {
            for (long imageView : imageViews) {
                vkDestroyImageView(
                        device.device(),
                        imageView,
                        null
                );
            }

            imageViews.clear();

            if (swapchain != VK_NULL_HANDLE) {
                vkDestroySwapchainKHR(
                        device.device(),
                        swapchain,
                        null
                );

                swapchain = VK_NULL_HANDLE;
            }
        }

        images = new long[0];
    }
}
