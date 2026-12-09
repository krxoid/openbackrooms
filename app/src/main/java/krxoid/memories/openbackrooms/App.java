package krxoid.memories.openbackrooms;

import org.lwjgl.glfw.GLFWErrorCallback;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.glfw.GLFWVulkan.glfwVulkanSupported;
import krxoid.memories.openbackrooms.renderer.VulkanContext;

public class App {
    public static void main(String[] args) {
        GLFWErrorCallback.createPrint(System.err).set();
        VulkanContext vulkan = new VulkanContext();
        vulkan.initialize();

        if (!glfwInit()) {
            throw new IllegalStateException("Failed to initialize GLFW");
        }

        if (!glfwVulkanSupported()) {
            throw new IllegalStateException("Vulkan is not supported");
        }

        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_CLIENT_API, GLFW_NO_API);
        glfwWindowHint(GLFW_RESIZABLE, GLFW_TRUE);

        long window = glfwCreateWindow(
                1280,
                720,
                "OpenBackrooms",
                0,
                0
        );

        if (window == 0) {
            throw new IllegalStateException("Failed to create window");
        }

        System.out.println("OpenBackrooms initialized.");
        System.out.println("Vulkan loader available.");

        while (!glfwWindowShouldClose(window)) {
            glfwPollEvents();
        }

        glfwDestroyWindow(window);
        vulkan.close();
        glfwTerminate();
        GLFWErrorCallback callback = glfwSetErrorCallback(null);
        if (callback != null) {
            callback.free();
        }
    }
}