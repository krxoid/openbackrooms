
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.vulkan.KHRPipelineLibrary.VK_KHR_PIPELINE_LIBRARY_EXTENSION_NAME;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.*;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.KHRBufferDeviceAddress.*;
import static org.lwjgl.vulkan.KHRDeferredHostOperations.*;
import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.KHRRayTracingPipeline.*;
import static org.lwjgl.vulkan.KHRSpirv14.*;
import static org.lwjgl.vulkan.KHRShaderFloatControls.*;

public final class VulkanDevice implements AutoCloseable {

    private static final String[] RAY_TRACING_EXTENSIONS = {
            VK_KHR_DEFERRED_HOST_OPERATIONS_EXTENSION_NAME,
            VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME,
            VK_KHR_RAY_TRACING_PIPELINE_EXTENSION_NAME,
            VK_KHR_PIPELINE_LIBRARY_EXTENSION_NAME
    };

    private VkPhysicalDevice physicalDevice;
    private VkDevice device;

    private VkQueue graphicsQueue;
    private VkQueue presentQueue;
    private VkQueue computeQueue;

    private int graphicsQueueFamily = -1;
    private int presentQueueFamily = -1;
    private int computeQueueFamily = -1;

    private boolean rayTracingAvailable;
    private boolean rayTracingSupported;

    public void initialize(VulkanContext context) {
        if (device != null) {
            throw new IllegalStateException("Device already initialized");
        }

        selectPhysicalDevice(context);
        createLogicalDevice();
    }

    private void selectPhysicalDevice(VulkanContext context) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.mallocInt(1);

            check(
                    vkEnumeratePhysicalDevices(
                            context.instance(), count, null
                    ),
                    "Enumerating physical devices"
            );

            if (count.get(0) == 0) {
                throw new IllegalStateException("No Vulkan GPUs found");
            }

            PointerBuffer devices = stack.mallocPointer(count.get(0));

            check(
                    vkEnumeratePhysicalDevices(
                            context.instance(), count, devices
                    ),
                    "Reading physical devices"
            );

            for (int i = 0; i < count.get(0); i++) {
                VkPhysicalDevice candidate =
                        new VkPhysicalDevice(
                                devices.get(i),
                                context.instance()
                        );

                if (isSuitable(candidate, context.surface(), stack)) {
                    physicalDevice = candidate;
                    break;
                }
            }

            if (physicalDevice == null) {
                throw new IllegalStateException(
                        "No suitable Vulkan graphics, presentation, and compute device found"
                );
            }

            VkPhysicalDeviceProperties properties =
                    VkPhysicalDeviceProperties.malloc(stack);

            vkGetPhysicalDeviceProperties(physicalDevice, properties);

            System.out.println("Selected GPU: " +
                    properties.deviceNameString());

            System.out.println("Graphics queue family: " +
                    graphicsQueueFamily);

            System.out.println("Present queue family: " +
                    presentQueueFamily);

            System.out.println("Compute queue family: " +
                    computeQueueFamily);

            System.out.println("Software RT compute support: " +
                    (computeQueueFamily >= 0 ? "AVAILABLE" : "UNAVAILABLE"));
        }
    }

    private boolean isSuitable(
            VkPhysicalDevice candidate,
            long surface,
            MemoryStack stack
    ) {
        if (!findQueueFamilies(candidate, surface, stack)) {
            return false;
        }

        return supportsSwapchain(candidate, surface, stack);
    }

    private boolean supportsRequiredExtensions(
            VkPhysicalDevice candidate,
            String[] required,
            MemoryStack stack
    ) {
        IntBuffer count = stack.mallocInt(1);

        if (vkEnumerateDeviceExtensionProperties(
                candidate, (String) null, count, null
        ) != VK_SUCCESS) {
            return false;
        }

        VkExtensionProperties.Buffer extensions =
                VkExtensionProperties.malloc(count.get(0), stack);

        if (vkEnumerateDeviceExtensionProperties(
                candidate, (String) null, count, extensions
        ) != VK_SUCCESS) {
            return false;
        }

        List<String> available = new ArrayList<>();

        for (int i = 0; i < extensions.capacity(); i++) {
            available.add(extensions.get(i).extensionNameString());
        }

        for (String extension : required) {
            if (!available.contains(extension)) {
                return false;
            }
        }

        return true;
    }

    private boolean findQueueFamilies(
            VkPhysicalDevice candidate,
            long surface,
            MemoryStack stack
    ) {
        IntBuffer count = stack.mallocInt(1);

        vkGetPhysicalDeviceQueueFamilyProperties(
                candidate, count, null
        );

        if (count.get(0) == 0) {
            return false;
        }

        VkQueueFamilyProperties.Buffer families =
                VkQueueFamilyProperties.malloc(count.get(0), stack);

        vkGetPhysicalDeviceQueueFamilyProperties(
                candidate, count, families
        );

        int graphics = -1;
        int present = -1;
        int compute = -1;

        IntBuffer supported = stack.mallocInt(1);

        for (int i = 0; i < families.capacity(); i++) {
            VkQueueFamilyProperties family = families.get(i);
            int flags = family.queueFlags();

            if (graphics < 0 &&
                    (flags & VK_QUEUE_GRAPHICS_BIT) != 0) {
                graphics = i;
            }

            if (compute < 0 &&
                    (flags & VK_QUEUE_COMPUTE_BIT) != 0) {
                compute = i;
            }

            supported.put(0, VK_FALSE);

            int result = vkGetPhysicalDeviceSurfaceSupportKHR(
                    candidate, i, surface, supported
            );

            if (result == VK_SUCCESS && supported.get(0) == VK_TRUE) {
                if (present < 0) {
                    present = i;
                }
            }
        }

        if (graphics < 0 || present < 0 || compute < 0) {
            return false;
        }

        graphicsQueueFamily = graphics;
        presentQueueFamily = present;
        computeQueueFamily = compute;

        return true;
    }

    private boolean supportsSwapchain(
            VkPhysicalDevice candidate,
            long surface,
            MemoryStack stack
    ) {
        IntBuffer count = stack.mallocInt(1);

        if (vkGetPhysicalDeviceSurfaceFormatsKHR(
                candidate, surface, count, null
        ) != VK_SUCCESS || count.get(0) == 0) {
            return false;
        }

        if (vkGetPhysicalDeviceSurfacePresentModesKHR(
                candidate, surface, count, null
        ) != VK_SUCCESS || count.get(0) == 0) {
            return false;
        }

        return supportsRequiredExtensions(
                candidate,
                new String[]{VK_KHR_SWAPCHAIN_EXTENSION_NAME},
                stack
        );
    }

    private boolean supportsRayTracingFeatures(
            VkPhysicalDevice candidate,
            MemoryStack stack
    ) {
        if (!supportsRequiredExtensions(
                candidate, RAY_TRACING_EXTENSIONS, stack
        )) {
            return false;
        }

        VkPhysicalDeviceFeatures2 features =
                VkPhysicalDeviceFeatures2.calloc(stack)
                        .sType$Default();

        VkPhysicalDeviceBufferDeviceAddressFeatures addressFeatures =
                VkPhysicalDeviceBufferDeviceAddressFeatures.calloc(stack)
                        .sType$Default();

        VkPhysicalDeviceAccelerationStructureFeaturesKHR accelerationFeatures =
                VkPhysicalDeviceAccelerationStructureFeaturesKHR.calloc(stack)
                        .sType$Default();

        VkPhysicalDeviceRayTracingPipelineFeaturesKHR rayTracingFeatures =
                VkPhysicalDeviceRayTracingPipelineFeaturesKHR.calloc(stack)
                        .sType$Default();

        features.pNext(addressFeatures.address());
        addressFeatures.pNext(accelerationFeatures.address());
        accelerationFeatures.pNext(rayTracingFeatures.address());

        vkGetPhysicalDeviceFeatures2(candidate, features);

        return addressFeatures.bufferDeviceAddress()
                && accelerationFeatures.accelerationStructure()
                && rayTracingFeatures.rayTracingPipeline()
                && features.features().shaderStorageImageExtendedFormats();
    }


    private void createLogicalDevice() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            rayTracingAvailable =
                    supportsRayTracingFeatures(physicalDevice, stack);
        }

        System.out.println("Hardware ray tracing: " +
                (rayTracingAvailable ? "AVAILABLE" : "UNAVAILABLE"));

        if (rayTracingAvailable) {
            try {
                createLogicalDevice(true);
            } catch (RuntimeException exception) {
                System.err.println(
                        "Hardware RT device creation failed; falling back to compute."
                );
                exception.printStackTrace();
                createLogicalDevice(false);
            }
        } else {
            createLogicalDevice(false);
        }

        System.out.println("Logical device created.");
        System.out.println("Hardware RT enabled: " + rayTracingSupported);
        System.out.println("Compute queue available: " + (computeQueue != null));
    }


    private void createLogicalDevice(boolean enableRayTracing) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            List<Integer> families = new ArrayList<>();

            addUnique(families, graphicsQueueFamily);
            addUnique(families, presentQueueFamily);

            if (computeQueueFamily >= 0) {
                addUnique(families, computeQueueFamily);
            }

            VkDeviceQueueCreateInfo.Buffer queueInfos =
                    VkDeviceQueueCreateInfo.calloc(families.size(), stack);

            for (int i = 0; i < families.size(); i++) {
                queueInfos.get(i)
                        .sType$Default()
                        .queueFamilyIndex(families.get(i))
                        .pQueuePriorities(stack.floats(1.0f));
            }

            VkPhysicalDeviceFeatures2 features =
                    VkPhysicalDeviceFeatures2.calloc(stack)
                            .sType$Default();

            if (enableRayTracing) {
                features.features().shaderStorageImageExtendedFormats(true);
            }

            VkPhysicalDeviceBufferDeviceAddressFeatures addressFeatures = null;
            VkPhysicalDeviceAccelerationStructureFeaturesKHR accelerationFeatures = null;
            VkPhysicalDeviceRayTracingPipelineFeaturesKHR rayTracingFeatures = null;

            if (enableRayTracing) {
                addressFeatures =
                        VkPhysicalDeviceBufferDeviceAddressFeatures.calloc(stack)
                                .sType$Default()
                                .bufferDeviceAddress(true);

                accelerationFeatures =
                        VkPhysicalDeviceAccelerationStructureFeaturesKHR.calloc(stack)
                                .sType$Default()
                                .accelerationStructure(true);

                rayTracingFeatures =
                        VkPhysicalDeviceRayTracingPipelineFeaturesKHR.calloc(stack)
                                .sType$Default()
                                .rayTracingPipeline(true);

                features.pNext(addressFeatures.address());
                addressFeatures.pNext(accelerationFeatures.address());
                accelerationFeatures.pNext(rayTracingFeatures.address());
            }

            int extensionCount = enableRayTracing
                    ? RAY_TRACING_EXTENSIONS.length + 1
                    : 1;

            PointerBuffer extensions = stack.mallocPointer(extensionCount);
            extensions.put(stack.UTF8(VK_KHR_SWAPCHAIN_EXTENSION_NAME));

            if (enableRayTracing) {
                for (String extension : RAY_TRACING_EXTENSIONS) {
                    extensions.put(stack.UTF8(extension));
                }
            }

            extensions.flip();

            VkDeviceCreateInfo createInfo =
                    VkDeviceCreateInfo.calloc(stack)
                            .sType$Default()
                            .pNext(enableRayTracing ? features.address() : 0)
                            .pQueueCreateInfos(queueInfos)
                            .ppEnabledExtensionNames(extensions);

            PointerBuffer pointer = stack.mallocPointer(1);

            check(
                    vkCreateDevice(
                            physicalDevice,
                            createInfo,
                            null,
                            pointer
                    ),
                    "Creating logical device"
            );

            device = new VkDevice(
                    pointer.get(0),
                    physicalDevice,
                    createInfo
            );

            PointerBuffer queue = stack.mallocPointer(1);

            vkGetDeviceQueue(device, graphicsQueueFamily, 0, queue);
            graphicsQueue = new VkQueue(queue.get(0), device);

            vkGetDeviceQueue(device, presentQueueFamily, 0, queue);
            presentQueue = new VkQueue(queue.get(0), device);

            if (computeQueueFamily >= 0) {
                vkGetDeviceQueue(device, computeQueueFamily, 0, queue);
                computeQueue = new VkQueue(queue.get(0), device);
            }

            rayTracingSupported = enableRayTracing;
        }
    }


    public VkPhysicalDeviceRayTracingPipelinePropertiesKHR
    rayTracingProperties(MemoryStack stack) {
        if (!rayTracingSupported) {
            throw new IllegalStateException(
                    "Hardware ray tracing is not enabled"
            );
        }

        VkPhysicalDeviceRayTracingPipelinePropertiesKHR properties =
                VkPhysicalDeviceRayTracingPipelinePropertiesKHR
                        .calloc(stack)
                        .sType$Default();

        VkPhysicalDeviceProperties2 properties2 =
                VkPhysicalDeviceProperties2.calloc(stack)
                        .sType$Default()
                        .pNext(properties.address());

        vkGetPhysicalDeviceProperties2(
                physicalDevice,
                properties2
        );

        return properties;
    }

    private static void addUnique(List<Integer> families, int family) {
        if (!families.contains(family)) {
            families.add(family);
        }
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(
                    operation + " failed with VkResult " + result
            );
        }
    }

    public VkPhysicalDevice physicalDevice() {
        return physicalDevice;
    }

    public VkDevice device() {
        return device;
    }

    public VkQueue graphicsQueue() {
        return graphicsQueue;
    }

    public VkQueue presentQueue() {
        return presentQueue;
    }

    public VkQueue computeQueue() {
        return computeQueue;
    }

    public int graphicsQueueFamily() {
        return graphicsQueueFamily;
    }

    public int presentQueueFamily() {
        return presentQueueFamily;
    }

    public int computeQueueFamily() {
        return computeQueueFamily;
    }

    public boolean rayTracingSupported() {
        return rayTracingSupported;
    }

    public boolean softwareRayTracingSupported() {
        return computeQueue != null;
    }

    @Override
    public void close() {
        if (device != null) {
            vkDeviceWaitIdle(device);
            vkDestroyDevice(device, null);
            device = null;
        }

        graphicsQueue = null;
        presentQueue = null;
        computeQueue = null;
        physicalDevice = null;

        graphicsQueueFamily = -1;
        presentQueueFamily = -1;
        computeQueueFamily = -1;

        rayTracingAvailable = false;
        rayTracingSupported = false;
    }
}
