
package krxoid.memories.openbackrooms;

import krxoid.memories.openbackrooms.renderer.FrameRenderer;
import krxoid.memories.openbackrooms.renderer.SoftwareRayTracer;
import krxoid.memories.openbackrooms.renderer.Swapchain;
import krxoid.memories.openbackrooms.renderer.VulkanContext;
import krxoid.memories.openbackrooms.renderer.VulkanDevice;
import krxoid.memories.openbackrooms.world.geometry.Mesh;
import krxoid.memories.openbackrooms.world.geometry.RoomGeometry;
import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.glfw.GLFWVulkan.*;
import static org.lwjgl.vulkan.VK10.*;

public final class App {

    private App() {}

    public static void main(String[] args) {
        GLFWErrorCallback.createPrint(System.err).set();

        VulkanContext vulkan = new VulkanContext();
        VulkanDevice device = new VulkanDevice();

        Swapchain swapchain = null;
        FrameRenderer renderer = null;
        SoftwareRayTracer softwareRayTracer = null;

        long window = 0;
        boolean glfwInitialized = false;

        Mesh room = RoomGeometry.create();

        try {
            if (!glfwInit()) {
                throw new IllegalStateException("Failed to initialize GLFW");
            }

            glfwInitialized = true;

            if (!glfwVulkanSupported()) {
                throw new IllegalStateException("Vulkan is unavailable");
            }

            glfwDefaultWindowHints();
            glfwWindowHint(GLFW_CLIENT_API, GLFW_NO_API);
            glfwWindowHint(GLFW_RESIZABLE, GLFW_TRUE);

            window = glfwCreateWindow(
                    1280, 720,
                    "OpenBackrooms",
                    0, 0
            );

            if (window == 0) {
                throw new IllegalStateException("Failed to create window");
            }

            PointerBuffer extensions =
                    glfwGetRequiredInstanceExtensions();

            if (extensions == null) {
                throw new IllegalStateException(
                        "GLFW returned no Vulkan extensions"
                );
            }

            vulkan.initialize(extensions);
            vulkan.createSurface(window);
            device.initialize(vulkan);

            System.out.println("Running software ray tracing smoke test...");

            softwareRayTracer = new SoftwareRayTracer(device);

            var hit = softwareRayTracer.traceTestRay();

            System.out.println("Software ray tracing result:");
            System.out.println("  Hit: " + (hit.hit() == 1));
            System.out.println("  Distance: " + hit.distance());
            System.out.println("  Triangle: " + hit.triangleIndex());

            softwareRayTracer.close();
            softwareRayTracer = null;

            swapchain = new Swapchain(vulkan, device, window);
            swapchain.initialize();

            renderer = new FrameRenderer(device, swapchain, room);
            renderer.initialize();

            System.out.println("OpenBackrooms rendering.");

            while (!glfwWindowShouldClose(window)) {
                glfwPollEvents();

                int framebufferWidth;
                int framebufferHeight;

                try (MemoryStack stack = MemoryStack.stackPush()) {
                    IntBuffer width = stack.mallocInt(1);
                    IntBuffer height = stack.mallocInt(1);

                    glfwGetFramebufferSize(window, width, height);

                    framebufferWidth = width.get(0);
                    framebufferHeight = height.get(0);
                }

                if (framebufferWidth == 0 || framebufferHeight == 0) {
                    glfwWaitEvents();
                    continue;
                }

                boolean resized =
                        framebufferWidth != swapchain.width() ||
                                framebufferHeight != swapchain.height();

                if (resized || !renderer.drawFrame()) {
                    vkDeviceWaitIdle(device.device());

                    renderer.close();
                    swapchain.close();

                    swapchain.initialize();

                    renderer = new FrameRenderer(device, swapchain, room);
                    renderer.initialize();
                }
            }

            vkDeviceWaitIdle(device.device());

        } finally {
            if (softwareRayTracer != null) {
                softwareRayTracer.close();
            }

            if (renderer != null) {
                renderer.close();
            }

            if (swapchain != null) {
                swapchain.close();
            }

            device.close();
            vulkan.close();

            if (window != 0) {
                glfwDestroyWindow(window);
            }

            if (glfwInitialized) {
                glfwTerminate();
            }

            GLFWErrorCallback callback = glfwSetErrorCallback(null);
            if (callback != null) {
                callback.free();
            }
        }
    }
}
