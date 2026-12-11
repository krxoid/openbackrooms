
package krxoid.memories.openbackrooms;

import krxoid.memories.openbackrooms.renderer.*;
import krxoid.memories.openbackrooms.world.geometry.Mesh;
import krxoid.memories.openbackrooms.world.geometry.RoomGeometry;
import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.system.MemoryStack;

import java.nio.DoubleBuffer;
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

            Camera camera = new Camera();

            glfwSetInputMode(
                    window,
                    GLFW_CURSOR,
                    GLFW_CURSOR_DISABLED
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

            renderer = new FrameRenderer(
                    device, swapchain, room, camera
            );
            renderer.initialize();

            System.out.println("OpenBackrooms rendering.");

            double lastFrameTime = glfwGetTime();

            double lastMouseX = 0.0;
            double lastMouseY = 0.0;

            boolean firstMouse = true;
            boolean cursorCaptured = true;

            boolean escapeWasPressed = false;
            boolean leftMouseWasPressed = false;

            while (!glfwWindowShouldClose(window)) {
                glfwPollEvents();

                // Frame timing
                double currentFrameTime = glfwGetTime();

                float deltaTime = (float) Math.min(
                        currentFrameTime - lastFrameTime,
                        0.1
                );

                lastFrameTime = currentFrameTime;

// Escape toggles mouse capture
                boolean escapePressed =
                        glfwGetKey(window, GLFW_KEY_ESCAPE) == GLFW_PRESS;

                if (escapePressed && !escapeWasPressed) {
                    cursorCaptured = !cursorCaptured;

                    glfwSetInputMode(
                            window,
                            GLFW_CURSOR,
                            cursorCaptured
                                    ? GLFW_CURSOR_DISABLED
                                    : GLFW_CURSOR_NORMAL
                    );

                    firstMouse = true;
                }

                escapeWasPressed = escapePressed;

// Left click recaptures the cursor
                boolean leftMousePressed =
                        glfwGetMouseButton(window, GLFW_MOUSE_BUTTON_LEFT)
                                == GLFW_PRESS;

                if (leftMousePressed && !leftMouseWasPressed
                        && !cursorCaptured) {
                    cursorCaptured = true;

                    glfwSetInputMode(
                            window,
                            GLFW_CURSOR,
                            GLFW_CURSOR_DISABLED
                    );

                    firstMouse = true;
                }

                leftMouseWasPressed = leftMousePressed;

// Mouse look
                if (cursorCaptured) {
                    try (MemoryStack stack = MemoryStack.stackPush()) {
                        DoubleBuffer mouseX = stack.mallocDouble(1);
                        DoubleBuffer mouseY = stack.mallocDouble(1);

                        glfwGetCursorPos(window, mouseX, mouseY);

                        double x = mouseX.get(0);
                        double y = mouseY.get(0);

                        if (firstMouse) {
                            lastMouseX = x;
                            lastMouseY = y;
                            firstMouse = false;
                        }

                        float deltaX = (float) (x - lastMouseX);
                        float deltaY = (float) (y - lastMouseY);

                        lastMouseX = x;
                        lastMouseY = y;

                        camera.rotate(deltaX, deltaY);
                    }
                }

// Keyboard movement
                float forward = 0.0f;
                float strafe = 0.0f;
                float vertical = 0.0f;

                if (glfwGetKey(window, GLFW_KEY_W) == GLFW_PRESS)
                    forward += 1.0f;

                if (glfwGetKey(window, GLFW_KEY_S) == GLFW_PRESS)
                    forward -= 1.0f;

                if (glfwGetKey(window, GLFW_KEY_D) == GLFW_PRESS)
                    strafe += 1.0f;

                if (glfwGetKey(window, GLFW_KEY_A) == GLFW_PRESS)
                    strafe -= 1.0f;

                if (glfwGetKey(window, GLFW_KEY_SPACE) == GLFW_PRESS)
                    vertical += 1.0f;

                if (glfwGetKey(window, GLFW_KEY_LEFT_CONTROL) == GLFW_PRESS)
                    vertical -= 1.0f;

// Normalize diagonal movement
                float movementLength = (float) Math.sqrt(
                        forward * forward +
                                strafe * strafe +
                                vertical * vertical
                );

                if (movementLength > 1.0f) {
                    forward /= movementLength;
                    strafe /= movementLength;
                    vertical /= movementLength;
                }

                camera.move(
                        forward,
                        strafe,
                        vertical,
                        deltaTime
                );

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

                    renderer = new FrameRenderer(
                            device, swapchain, room, camera
                    );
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
