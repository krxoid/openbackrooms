
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.IntBuffer;
import java.util.Set;

import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.VK_API_VERSION_1_2;

public final class VulkanContext implements AutoCloseable {

    private VkInstance instance;

    private static final Set<String> RAY_TRACING_EXTENSIONS = Set.of(
            "VK_KHR_acceleration_structure",
            "VK_KHR_ray_tracing_pipeline",
            "VK_KHR_deferred_host_operations",
            "VK_KHR_buffer_device_address",
            "VK_KHR_spirv_1_4",
            "VK_KHR_shader_float_controls"
    );

    public void initialize() {
        createInstance();
        enumerateDevices();
    }

    private void createInstance() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkApplicationInfo appInfo = VkApplicationInfo.calloc(stack)
                    .sType$Default()
                    .pApplicationName(stack.UTF8("OpenBackrooms"))
                    .applicationVersion(VK_MAKE_VERSION(0, 1, 0))
                    .pEngineName(stack.UTF8("OpenBackrooms Engine"))
                    .engineVersion(VK_MAKE_VERSION(0, 1, 0))
                    .apiVersion(VK_API_VERSION_1_2);

            VkInstanceCreateInfo createInfo = VkInstanceCreateInfo.calloc(stack)
                    .sType$Default()
                    .pApplicationInfo(appInfo);

            PointerBuffer instancePointer = stack.mallocPointer(1);

            int result = vkCreateInstance(
                    createInfo,
                    null,
                    instancePointer
            );

            if (result != VK_SUCCESS) {
                throw new IllegalStateException(
                        "Failed to create Vulkan instance: " + result
                );
            }

            instance = new VkInstance(
                    instancePointer.get(0),
                    createInfo
            );
        }
    }

    private void enumerateDevices() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.mallocInt(1);

            int result = vkEnumeratePhysicalDevices(
                    instance,
                    count,
                    null
            );

            check(result, "Enumerating physical devices");

            if (count.get(0) == 0) {
                throw new IllegalStateException("No Vulkan GPUs found.");
            }

            PointerBuffer devices = stack.mallocPointer(count.get(0));

            check(
                    vkEnumeratePhysicalDevices(instance, count, devices),
                    "Reading physical devices"
            );

            System.out.println("Found " + count.get(0) + " Vulkan device(s):");

            for (int i = 0; i < count.get(0); i++) {
                VkPhysicalDevice device = new VkPhysicalDevice(
                        devices.get(i),
                        instance
                );

                VkPhysicalDeviceProperties properties =
                        VkPhysicalDeviceProperties.malloc(stack);

                vkGetPhysicalDeviceProperties(device, properties);

                String name = properties.deviceNameString();

                Set<String> extensions = getDeviceExtensions(device, stack);

                boolean supportsRayTracing =
                        extensions.containsAll(RAY_TRACING_EXTENSIONS);

                System.out.println();
                System.out.println("GPU: " + name);
                System.out.println("Vulkan API: " +
                        VK_VERSION_MAJOR(properties.apiVersion()) + "." +
                        VK_VERSION_MINOR(properties.apiVersion()) + "." +
                        VK_VERSION_PATCH(properties.apiVersion()));

                System.out.println("Ray tracing extensions: " +
                        (supportsRayTracing ? "AVAILABLE" : "INCOMPLETE"));

                for (String extension : RAY_TRACING_EXTENSIONS) {
                    System.out.println(
                            "  " + extension + ": " +
                                    (extensions.contains(extension) ? "YES" : "NO")
                    );
                }
            }
        }
    }

    private Set<String> getDeviceExtensions(
            VkPhysicalDevice device,
            MemoryStack stack
    ) {
        IntBuffer count = stack.mallocInt(1);

        check(
                vkEnumerateDeviceExtensionProperties(
                        device, (String) null, count, null
                ),
                "Enumerating device extensions"
        );

        Set<String> extensions = new java.util.HashSet<>();

        try (VkExtensionProperties.Buffer properties =
                     VkExtensionProperties.malloc(count.get(0))) {

            check(
                    vkEnumerateDeviceExtensionProperties(
                            device, (String) null, count, properties
                    ),
                    "Reading device extensions"
            );

            for (int i = 0; i < properties.capacity(); i++) {
                extensions.add(properties.get(i).extensionNameString());
            }
        }

        return extensions;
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
        if (instance != null) {
            vkDestroyInstance(instance, null);
            instance = null;
        }

        VK.destroy();
    }
}
