
package krxoid.memories.openbackrooms.renderer;

import org.joml.Vector2f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.lwjgl.PointerBuffer;

import krxoid.memories.openbackrooms.world.geometry.Bvh;
import krxoid.memories.openbackrooms.world.geometry.Mesh;
import krxoid.memories.openbackrooms.world.geometry.Vertex;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.glfw.GLFWVulkan.*;
import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;

class GpuBvhTest {

    @Test
    void uploadsBvhToGpu() {
        boolean glfwInitialized = glfwInit();

        Assumptions.assumeTrue(
                glfwInitialized,
                "GLFW initialization unavailable; skipping Vulkan integration test"
        );

        long window = VK_NULL_HANDLE;

        VulkanContext context = null;
        VulkanDevice device = null;
        GpuBvh gpuBvh = null;

        try {
            Assumptions.assumeTrue(
                    glfwVulkanSupported(),
                    "Vulkan unavailable; skipping integration test"
            );

            glfwWindowHint(GLFW_CLIENT_API, GLFW_NO_API);
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);

            window = glfwCreateWindow(
                    64,
                    64,
                    "OpenBackrooms BVH Test",
                    0,
                    0
            );

            Assumptions.assumeTrue(
                    window != VK_NULL_HANDLE,
                    "Could not create GLFW test window"
            );

            PointerBuffer extensions =
                    glfwGetRequiredInstanceExtensions();

            Assumptions.assumeTrue(
                    extensions != null,
                    "Required Vulkan instance extensions unavailable"
            );

            context = new VulkanContext();
            context.initialize(extensions);
            context.createSurface(window);

            device = new VulkanDevice();
            device.initialize(context);

            Assumptions.assumeTrue(
                    device.softwareRayTracingSupported(),
                    "No compute queue available; skipping BVH upload test"
            );

            Mesh mesh = createTestMesh();

            Bvh bvh = Bvh.build(mesh);

            gpuBvh = new GpuBvh(device, bvh);

            assertTrue(gpuBvh.nodeBuffer() != VK_NULL_HANDLE);
            assertTrue(
                    gpuBvh.triangleIndexBuffer() != VK_NULL_HANDLE
            );

            assertEquals(bvh.nodeCount(), gpuBvh.nodeCount());
            assertEquals(bvh.triangleCount(), gpuBvh.triangleCount());

            System.out.println("GPU BVH upload successful.");
            System.out.println("Nodes: " + gpuBvh.nodeCount());
            System.out.println("Triangles: " + gpuBvh.triangleCount());

        } finally {
            if (gpuBvh != null) {
                gpuBvh.close();
            }

            if (device != null) {
                device.close();
            }

            if (context != null) {
                context.close();
            }

            if (window != VK_NULL_HANDLE) {
                glfwDestroyWindow(window);
            }

            glfwTerminate();
        }
    }

    private static Mesh createTestMesh() {
        List<Vertex> vertices = List.of(
                new Vertex(
                        new Vector3f(0, 0, 0),
                        new Vector3f(0, 0, 1),
                        new Vector2f(0, 0)
                ),
                new Vertex(
                        new Vector3f(1, 0, 0),
                        new Vector3f(0, 0, 1),
                        new Vector2f(1, 0)
                ),
                new Vertex(
                        new Vector3f(0, 1, 0),
                        new Vector3f(0, 0, 1),
                        new Vector2f(0, 1)
                )
        );

        return new Mesh(
                vertices,
                new int[]{0, 1, 2}
        );
    }
}
