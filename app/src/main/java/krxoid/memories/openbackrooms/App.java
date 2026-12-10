
package krxoid.memories.openbackrooms;

import krxoid.memories.openbackrooms.renderer.VulkanContext;
import org.lwjgl.glfw.GLFWErrorCallback;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.glfw.GLFWVulkan.glfwVulkanSupported;

public final class App {

    private App() {}

    public static void main(String[] args) {
        GLFWErrorCallback.createPrint(System.err).set();

        VulkanContext vulkan = new VulkanContext();
        long window = 0;
        boolean glfwInitialized = false;

        try {
            vulkan.initialize();

            if (!glfwInit()) {
                throw new IllegalStateException(
                        "Failed to initialize GLFW"
                );
            }

            glfwInitialized = true;

            if (!glfwVulkanSupported()) {
                throw new IllegalStateException(
                        "GLFW reports that Vulkan is unavailable"
                );
            }

            glfwDefaultWindowHints();
            glfwWindowHint(GLFW_CLIENT_API, GLFW_NO_API);
            glfwWindowHint(GLFW_RESIZABLE, GLFW_TRUE);

            window = glfwCreateWindow(
                    1280,
                    720,
                    "OpenBackrooms",
                    0,
                    0
            );

            if (window == 0) {
                throw new IllegalStateException(
                        "Failed to create GLFW window"
                );
            }

            System.out.println("OpenBackrooms initialized.");
            System.out.println("Vulkan loader available.");

            while (!glfwWindowShouldClose(window)) {
                glfwPollEvents();
            }

        } finally {
            if (window != 0) {
                glfwDestroyWindow(window);
            }

            if (glfwInitialized) {
                glfwTerminate();
            }

            vulkan.close();

            GLFWErrorCallback callback = glfwSetErrorCallback(null);
            if (callback != null) {
                callback.free();
            }
        }
    }
}
