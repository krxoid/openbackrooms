
package krxoid.memories.openbackrooms.renderer;

import krxoid.memories.openbackrooms.world.geometry.Bvh;
import krxoid.memories.openbackrooms.world.geometry.Mesh;
import krxoid.memories.openbackrooms.world.geometry.Vertex;
import org.joml.Vector2f;
import org.joml.Vector3f;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;
import java.util.List;

import static org.lwjgl.vulkan.VK10.*;

public final class SoftwareRayTracer implements AutoCloseable {

    private final VulkanDevice device;

    private GpuMesh gpuMesh;
    private GpuBvh gpuBvh;
    private GpuRayBuffer rayBuffer;

    private RayTracingPipeline pipeline;
    private RayTracingDescriptors descriptors;

    private long commandPool;
    private VkCommandBuffer commandBuffer;
    private long fence;

    private boolean closed;

    public SoftwareRayTracer(VulkanDevice device) {
        if (device == null ||
                device.device() == null ||
                !device.softwareRayTracingSupported()) {
            throw new IllegalArgumentException(
                    "A Vulkan compute-capable device is required"
            );
        }

        this.device = device;

        try {
            initialize();
        } catch (RuntimeException exception) {
            close();
            throw exception;
        }
    }

    private void initialize() {
        Mesh mesh = createTestMesh();
        Bvh bvh = Bvh.build(mesh);

        gpuMesh = new GpuMesh(device);
        gpuMesh.upload(mesh);

        gpuBvh = new GpuBvh(device, bvh);

        rayBuffer = new GpuRayBuffer(device, 1);

        pipeline = new RayTracingPipeline(device);

        descriptors = new RayTracingDescriptors(
                device,
                pipeline,
                gpuBvh,
                gpuMesh,
                rayBuffer.rayBuffer(),
                rayBuffer.rayBufferSize(),
                rayBuffer.hitBuffer(),
                rayBuffer.hitBufferSize()
        );

        createCommandPool();
        allocateCommandBuffer();
        createFence();
    }

    private Mesh createTestMesh() {
        Vector3f normal = new Vector3f(0, 0, 1);

        return new Mesh(
                List.of(
                        new Vertex(
                                new Vector3f(-1, -1, 0),
                                new Vector3f(normal),
                                new Vector2f(0, 0)
                        ),
                        new Vertex(
                                new Vector3f(1, -1, 0),
                                new Vector3f(normal),
                                new Vector2f(1, 0)
                        ),
                        new Vertex(
                                new Vector3f(0, 1, 0),
                                new Vector3f(normal),
                                new Vector2f(0.5f, 1)
                        )
                ),
                new int[]{0, 1, 2}
        );
    }

    private void createCommandPool() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandPoolCreateInfo createInfo =
                    VkCommandPoolCreateInfo.calloc(stack)
                            .sType$Default()
                            .flags(
                                    VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT
                            )
                            .queueFamilyIndex(device.computeQueueFamily());

            LongBuffer pointer = stack.mallocLong(1);

            check(vkCreateCommandPool(
                    device.device(),
                    createInfo,
                    null,
                    pointer
            ), "create compute command pool");

            commandPool = pointer.get(0);
        }
    }

    private void allocateCommandBuffer() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferAllocateInfo allocateInfo =
                    VkCommandBufferAllocateInfo.calloc(stack)
                            .sType$Default()
                            .commandPool(commandPool)
                            .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                            .commandBufferCount(1);

            PointerBuffer pointer = stack.mallocPointer(1);

            check(vkAllocateCommandBuffers(
                    device.device(),
                    allocateInfo,
                    pointer
            ), "allocate compute command buffer");

            commandBuffer = new VkCommandBuffer(
                    pointer.get(0),
                    device.device()
            );
        }
    }

    private void createFence() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFenceCreateInfo createInfo =
                    VkFenceCreateInfo.calloc(stack)
                            .sType$Default();

            LongBuffer pointer = stack.mallocLong(1);

            check(vkCreateFence(
                    device.device(),
                    createInfo,
                    null,
                    pointer
            ), "create compute fence");

            fence = pointer.get(0);
        }
    }

    public GpuRayBuffer.Hit traceTestRay() {
        ensureOpen();

        // Ray origin: (0, 0, 2)
        // Ray direction: (0, 0, -1)
        rayBuffer.uploadRays(new float[]{
                0, 0, 2, 0,
                0, 0, -1, 0
        });

        try (MemoryStack stack = MemoryStack.stackPush()) {
            check(vkResetCommandBuffer(commandBuffer, 0),
                    "reset compute command buffer");

            VkCommandBufferBeginInfo beginInfo =
                    VkCommandBufferBeginInfo.calloc(stack)
                            .sType$Default()
                            .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);

            check(vkBeginCommandBuffer(commandBuffer, beginInfo),
                    "begin compute command buffer");

            recordInputBarrier(stack);

            pipeline.dispatch(
                    commandBuffer,
                    descriptors.descriptorSet(),
                    rayBuffer.rayCount()
            );

            recordOutputBarrier(stack);

            check(vkEndCommandBuffer(commandBuffer),
                    "end compute command buffer");

            check(vkResetFences(device.device(), fence),
                    "reset compute fence");

            VkSubmitInfo submitInfo =
                    VkSubmitInfo.calloc(stack)
                            .sType$Default()
                            .pCommandBuffers(stack.pointers(
                                    commandBuffer.address()
                            ));

            check(vkQueueSubmit(
                    device.computeQueue(),
                    submitInfo,
                    fence
            ), "submit compute dispatch");

            check(vkWaitForFences(
                    device.device(),
                    fence,
                    true,
                    -1L
            ), "wait for compute dispatch");

            return rayBuffer.readHits()[0];
        }
    }

    private void recordInputBarrier(MemoryStack stack) {
        VkBufferMemoryBarrier.Buffer barrier =
                VkBufferMemoryBarrier.calloc(1, stack);

        barrier.get(0)
                .sType$Default()
                .srcAccessMask(VK_ACCESS_HOST_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .buffer(rayBuffer.rayBuffer())
                .offset(0)
                .size(rayBuffer.rayBufferSize());

        vkCmdPipelineBarrier(
                commandBuffer,
                VK_PIPELINE_STAGE_HOST_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                0,
                null,
                barrier,
                null
        );
    }

    private void recordOutputBarrier(MemoryStack stack) {
        VkBufferMemoryBarrier.Buffer barrier =
                VkBufferMemoryBarrier.calloc(1, stack);

        barrier.get(0)
                .sType$Default()
                .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_HOST_READ_BIT)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .buffer(rayBuffer.hitBuffer())
                .offset(0)
                .size(rayBuffer.hitBufferSize());

        vkCmdPipelineBarrier(
                commandBuffer,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_PIPELINE_STAGE_HOST_BIT,
                0,
                null,
                barrier,
                null
        );
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException(
                    "Software ray tracer is closed"
            );
        }
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(
                    "Failed to " + operation + ": " + result
            );
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }

        if (device.device() != null) {
            vkDeviceWaitIdle(device.device());

            if (fence != VK_NULL_HANDLE) {
                vkDestroyFence(device.device(), fence, null);
                fence = VK_NULL_HANDLE;
            }

            if (commandPool != VK_NULL_HANDLE) {
                vkDestroyCommandPool(
                        device.device(),
                        commandPool,
                        null
                );
                commandPool = VK_NULL_HANDLE;
            }
        }

        commandBuffer = null;

        if (descriptors != null) {
            descriptors.close();
            descriptors = null;
        }

        if (pipeline != null) {
            pipeline.close();
            pipeline = null;
        }

        if (rayBuffer != null) {
            rayBuffer.close();
            rayBuffer = null;
        }

        if (gpuBvh != null) {
            gpuBvh.close();
            gpuBvh = null;
        }

        if (gpuMesh != null) {
            gpuMesh.close();
            gpuMesh = null;
        }

        closed = true;
    }
}
