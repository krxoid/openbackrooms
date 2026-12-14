
package krxoid.memories.openbackrooms;

import krxoid.memories.openbackrooms.renderer.*;
import krxoid.memories.openbackrooms.world.ChunkCoordinate;
import krxoid.memories.openbackrooms.world.RegionCoordinate;
import krxoid.memories.openbackrooms.world.World;
import krxoid.memories.openbackrooms.world.WorldConfig;
import krxoid.memories.openbackrooms.world.generation.TerrainGenerator;
import krxoid.memories.openbackrooms.world.generation.GeneratedChunk;
import krxoid.memories.openbackrooms.world.geometry.*;
import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFWCursorPosCallback;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.system.MemoryStack;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

import java.nio.IntBuffer;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.glfw.GLFWVulkan.*;
import static org.lwjgl.vulkan.VK10.*;

public final class App {

    private App() {}

    public static void main(String[] args) {
        boolean rasterMode = false;

        for (String arg : args) {
            if ("--raster".equals(arg)) {
                rasterMode = true;
            } else {
                throw new IllegalArgumentException(
                        "Unknown argument: " + arg +
                                "\nUsage: ./gradlew run [--args=\"--raster\"]"
                );
            }
        }

        GLFWErrorCallback.createPrint(System.err).set();

        VulkanContext vulkan = new VulkanContext();
        VulkanDevice device = new VulkanDevice();

        Swapchain swapchain = null;
        RasterRenderer renderer = null;
        GLFWCursorPosCallback mouseCallback = null;

        long window = 0;
        boolean glfwInitialized = false;

        WorldConfig worldConfig = new WorldConfig(
                12345L,
                240.0,
                16
        );

        World world = new World(worldConfig);

        MeshBuilder worldMesh = new MeshBuilder();
        List<AreaLight> worldLights = new ArrayList<>();

        for (int z = 0; z < 3; z++) {
            for (int x = 0; x < 3; x++) {
                GeneratedChunk generated = TerrainGenerator.generateChunk(
                        world,
                        new RegionCoordinate(0, 0, 0),
                        new ChunkCoordinate(x, 0, z)
                );

                float offsetX = (float) (x * worldConfig.chunkSize());
                float offsetZ = (float) (z * worldConfig.chunkSize());

                appendMesh(
                        worldMesh,
                        generated.mesh(),
                        offsetX,
                        offsetZ
                );

                for (AreaLight light : generated.lights()) {
                    worldLights.add(new AreaLight(
                            new Vector3f(light.position()).add(
                                    offsetX, 0.0f, offsetZ
                            ),
                            light.right(),
                            light.up(),
                            light.radiance()
                    ));
                }
            }
        }

        Mesh room = worldMesh.build();

        try {
            if (!glfwInit()) {
                throw new IllegalStateException(
                        "Failed to initialize GLFW"
                );
            }

            glfwInitialized = true;

            if (!glfwVulkanSupported()) {
                throw new IllegalStateException(
                        "Vulkan is unavailable"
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
                        "Failed to create window"
                );
            }

            Camera camera = new Camera();

            double[] mouseDelta = {0.0, 0.0};
            double[] lastMouseX = {0.0};
            double[] lastMouseY = {0.0};

            boolean[] firstMouse = {true};
            boolean[] cursorCaptured = {true};

            mouseCallback = GLFWCursorPosCallback.create(
                    (handle, x, y) -> {
                        if (!cursorCaptured[0]) {
                            lastMouseX[0] = x;
                            lastMouseY[0] = y;
                            firstMouse[0] = true;
                            return;
                        }

                        if (firstMouse[0]) {
                            lastMouseX[0] = x;
                            lastMouseY[0] = y;
                            firstMouse[0] = false;
                            return;
                        }

                        mouseDelta[0] += x - lastMouseX[0];
                        mouseDelta[1] += y - lastMouseY[0];

                        lastMouseX[0] = x;
                        lastMouseY[0] = y;
                    }
            );

            glfwSetCursorPosCallback(window, mouseCallback);

            glfwSetInputMode(
                    window,
                    GLFW_CURSOR,
                    GLFW_CURSOR_DISABLED
            );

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

            if (!rasterMode && !device.rayTracingSupported()) {
                throw new IllegalStateException(
                        "Hardware ray tracing was requested, but this " +
                                "Vulkan device does not support it. Use --raster " +
                                "to run the raster renderer."
                );
            }

            swapchain = new Swapchain(
                    vulkan,
                    device,
                    window
            );

            swapchain.initialize();

            renderer = new RasterRenderer(
                    device,
                    swapchain,
                    room,
                    camera,
                    worldLights,
                    !rasterMode
            );

            renderer.initialize();

            System.out.println(
                    rasterMode
                            ? "OpenBackrooms: Raster renderer"
                            : "OpenBackrooms: Hardware ray-tracing renderer"
            );

            double lastFrameTime = glfwGetTime();

            boolean escapeWasPressed = false;
            boolean leftMouseWasPressed = false;

            while (!glfwWindowShouldClose(window)) {
                glfwPollEvents();

                double currentFrameTime = glfwGetTime();

                float deltaTime = (float) Math.min(
                        currentFrameTime - lastFrameTime,
                        0.1
                );

                lastFrameTime = currentFrameTime;

                boolean escapePressed =
                        glfwGetKey(window, GLFW_KEY_ESCAPE) == GLFW_PRESS;

                if (escapePressed && !escapeWasPressed) {
                    cursorCaptured[0] = !cursorCaptured[0];

                    glfwSetInputMode(
                            window,
                            GLFW_CURSOR,
                            cursorCaptured[0]
                                    ? GLFW_CURSOR_DISABLED
                                    : GLFW_CURSOR_NORMAL
                    );

                    firstMouse[0] = true;
                    mouseDelta[0] = 0.0;
                    mouseDelta[1] = 0.0;
                }

                escapeWasPressed = escapePressed;

                boolean leftMousePressed =
                        glfwGetMouseButton(
                                window,
                                GLFW_MOUSE_BUTTON_LEFT
                        ) == GLFW_PRESS;

                if (leftMousePressed &&
                        !leftMouseWasPressed &&
                        !cursorCaptured[0]) {

                    cursorCaptured[0] = true;

                    glfwSetInputMode(
                            window,
                            GLFW_CURSOR,
                            GLFW_CURSOR_DISABLED
                    );

                    firstMouse[0] = true;
                    mouseDelta[0] = 0.0;
                    mouseDelta[1] = 0.0;
                }

                leftMouseWasPressed = leftMousePressed;

                if (cursorCaptured[0]) {
                    camera.rotate(
                            (float) mouseDelta[0],
                            (float) mouseDelta[1]
                    );
                }

                mouseDelta[0] = 0.0;
                mouseDelta[1] = 0.0;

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

                    glfwGetFramebufferSize(
                            window,
                            width,
                            height
                    );

                    framebufferWidth = width.get(0);
                    framebufferHeight = height.get(0);
                }

                if (framebufferWidth == 0 ||
                        framebufferHeight == 0) {
                    glfwWaitEvents();
                    continue;
                }

                boolean resized =
                        framebufferWidth != swapchain.width() ||
                                framebufferHeight != swapchain.height();

                if (resized || !renderer.drawFrame()) {
                    vkDeviceWaitIdle(device.device());

                    renderer.close();
                    renderer = null;

                    swapchain.close();
                    swapchain.initialize();

                    renderer = new RasterRenderer(
                            device,
                            swapchain,
                            room,
                            camera,
                            worldLights,
                            !rasterMode
                    );

                    renderer.initialize();
                }
            }

            vkDeviceWaitIdle(device.device());

        } finally {
            if (renderer != null) {
                renderer.close();
            }

            if (swapchain != null) {
                swapchain.close();
            }

            device.close();
            vulkan.close();

            if (window != 0) {
                glfwSetCursorPosCallback(window, null);

                if (mouseCallback != null) {
                    mouseCallback.free();
                }

                glfwDestroyWindow(window);
            }

            if (glfwInitialized) {
                glfwTerminate();
            }

            GLFWErrorCallback callback =
                    glfwSetErrorCallback(null);

            if (callback != null) {
                callback.free();
            }
        }
    }

    private static void appendMesh(
            MeshBuilder target,
            Mesh source,
            float offsetX,
            float offsetZ
    ) {
        int offset = target.vertexCount();

        for (Material material : source.materials()) {
            target.material(material);
        }

        for (Vertex vertex : source.vertices()) {
            Vector3f translatedPosition = new Vector3f(
                    vertex.position()
            ).add(offsetX, 0.0f, offsetZ);

            target.vertex(
                    translatedPosition,
                    vertex.normal(),
                    vertex.texCoord()
            );
        }

        int[] indices = source.indices();
        int[] materialIndices = source.triangleMaterialIndices();

        for (int i = 0; i < indices.length; i += 3) {
            int materialIndex = materialIndices[i / 3];

            target.triangle(
                    indices[i] + offset,
                    indices[i + 1] + offset,
                    indices[i + 2] + offset,
                    source.materials().get(materialIndex)
            );
        }
    }
}
