
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static org.lwjgl.glfw.GLFWVulkan.glfwCreateWindowSurface;
import static org.lwjgl.vulkan.KHRSurface.vkDestroySurfaceKHR;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.VK_API_VERSION_1_2;

public final class VulkanContext implements AutoCloseable {

    private VkInstance instance;
    private long surface;

    public static final String VALIDATION_LAYER =
            "VK_LAYER_KHRONOS_validation";

    public void initialize(PointerBuffer requiredExtensions) {
        if (instance != null) {
            throw new IllegalStateException("Vulkan already initialized");
        }

        createInstance(requiredExtensions);
    }

    private void createInstance(PointerBuffer requiredExtensions) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkApplicationInfo appInfo = VkApplicationInfo.calloc(stack)
                    .sType$Default()
                    .pApplicationName(stack.UTF8("OpenBackrooms"))
                    .applicationVersion(VK_MAKE_VERSION(0, 1, 0))
                    .pEngineName(stack.UTF8("OpenBackrooms"))
                    .engineVersion(VK_MAKE_VERSION(0, 1, 0))
                    .apiVersion(VK_API_VERSION_1_2);

            PointerBuffer extensions =
                    stack.mallocPointer(requiredExtensions.remaining());

            for (int i = 0; i < requiredExtensions.remaining(); i++) {
                extensions.put(requiredExtensions.get(
                        requiredExtensions.position() + i
                ));
            }

            extensions.flip();

            VkInstanceCreateInfo createInfo =
                    VkInstanceCreateInfo.calloc(stack)
                            .sType$Default()
                            .pApplicationInfo(appInfo)
                            .ppEnabledExtensionNames(extensions);

            PointerBuffer layers = stack.pointers(
                    stack.UTF8("VK_LAYER_KHRONOS_validation")
            );

            createInfo.ppEnabledLayerNames(layers);

            PointerBuffer pointer = stack.mallocPointer(1);

            int result = vkCreateInstance(createInfo, null, pointer);

            if (result != VK_SUCCESS) {
                throw new IllegalStateException(
                        "Failed to create Vulkan instance: " + result
                );
            }

            instance = new VkInstance(pointer.get(0), createInfo);
        }
    }

    public void createSurface(long window) {
        if (instance == null) {
            throw new IllegalStateException("Vulkan instance not initialized");
        }

        if (surface != VK_NULL_HANDLE) {
            throw new IllegalStateException("Surface already exists");
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer pointer = stack.mallocLong(1);

            int result = glfwCreateWindowSurface(
                    instance,
                    window,
                    null,
                    pointer
            );

            if (result != VK_SUCCESS) {
                throw new IllegalStateException(
                        "Failed to create Vulkan surface: " + result
                );
            }

            surface = pointer.get(0);
        }
    }

    public VkInstance instance() {
        return instance;
    }

    public long surface() {
        return surface;
    }

    @Override
    public void close() {
        if (instance != null) {
            if (surface != VK_NULL_HANDLE) {
                vkDestroySurfaceKHR(instance, surface, null);
                surface = VK_NULL_HANDLE;
            }

            vkDestroyInstance(instance, null);
            instance = null;
        }
    }
}
