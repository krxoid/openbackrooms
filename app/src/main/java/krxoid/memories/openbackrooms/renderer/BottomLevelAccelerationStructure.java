
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.IntBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.*;
import static org.lwjgl.vulkan.VK12.*;
import static org.lwjgl.vulkan.KHRAccelerationStructure.*;

public final class BottomLevelAccelerationStructure implements AutoCloseable {

    private static final int VERTEX_STRIDE = 32;

    private final VulkanDevice device;
    private final GeometryArena arena;
    private final GeometryAllocation allocation;

    private long accelerationStructure;
    private long accelerationStructureBuffer;
    private long accelerationStructureMemory;
    private long accelerationStructureAddress;

    public BottomLevelAccelerationStructure(
            VulkanDevice device,
            GeometryArena arena,
            GeometryAllocation allocation
    ) {
        this.device = device;
        this.arena = arena;
        this.allocation = allocation;
    }

    public void build() {
        if (accelerationStructure != VK_NULL_HANDLE ||
                accelerationStructureBuffer != VK_NULL_HANDLE ||
                accelerationStructureMemory != VK_NULL_HANDLE) {
            throw new IllegalStateException(
                    "BLAS already built or partially initialized"
            );
        }

        if (!device.rayTracingSupported()) {
            throw new IllegalStateException("Ray tracing is unavailable");
        }

        if (arena.vertexBuffer() == null ||
                arena.indexBuffer() == null ||
                arena.vertexBuffer().address() == 0 ||
                arena.indexBuffer().address() == 0) {
            throw new IllegalStateException(
                    "Geometry arena buffers are not uploaded"
            );
        }

        if (allocation == null ||
                allocation.vertexCount() <= 0 ||
                allocation.indexCount() < 3 ||
                allocation.indexCount() % 3 != 0) {
            throw new IllegalArgumentException(
                    "Invalid geometry allocation"
            );
        }

        try {
            try (MemoryStack stack = MemoryStack.stackPush()) {

                long vertexAddress = Math.addExact(
                        arena.vertexBuffer().address(),
                        (long) allocation.vertexOffset() * VERTEX_STRIDE
                );

                long indexAddress = Math.addExact(
                        arena.indexBuffer().address(),
                        (long) allocation.indexOffset() * Integer.BYTES
                );

                VkAccelerationStructureGeometryTrianglesDataKHR triangles =
                        VkAccelerationStructureGeometryTrianglesDataKHR.calloc(stack)
                                .sType$Default()
                                .vertexFormat(VK_FORMAT_R32G32B32_SFLOAT)
                                .vertexStride(VERTEX_STRIDE)
                                .maxVertex(allocation.vertexCount() - 1)
                                .indexType(VK_INDEX_TYPE_UINT32);

                triangles.vertexData().deviceAddress(vertexAddress);
                triangles.indexData().deviceAddress(indexAddress);

                VkAccelerationStructureGeometryKHR.Buffer geometry =
                        VkAccelerationStructureGeometryKHR.calloc(1, stack);

                geometry.get(0)
                        .sType$Default()
                        .geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR)
                        .flags(VK_GEOMETRY_OPAQUE_BIT_KHR)
                        .geometry()
                        .triangles(triangles);

                IntBuffer primitiveCounts =
                        stack.ints(allocation.triangleCount());

                VkAccelerationStructureBuildGeometryInfoKHR.Buffer buildInfos =
                        VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack);

                VkAccelerationStructureBuildGeometryInfoKHR buildInfo =
                        buildInfos.get(0);

                buildInfo
                        .sType$Default()
                        .type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
                        .flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
                        .mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
                        .geometryCount(1)
                        .pGeometries(geometry);

                VkAccelerationStructureBuildSizesInfoKHR sizes =
                        VkAccelerationStructureBuildSizesInfoKHR.calloc(stack)
                                .sType$Default();

                vkGetAccelerationStructureBuildSizesKHR(
                        device.device(),
                        VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR,
                        buildInfo,
                        primitiveCounts,
                        sizes
                );

                createStorage(sizes.accelerationStructureSize());

                VkAccelerationStructureCreateInfoKHR createInfo =
                        VkAccelerationStructureCreateInfoKHR.calloc(stack)
                                .sType$Default()
                                .buffer(accelerationStructureBuffer)
                                .size(sizes.accelerationStructureSize())
                                .type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR);

                LongBuffer pointer = stack.mallocLong(1);

                check(
                        vkCreateAccelerationStructureKHR(
                                device.device(),
                                createInfo,
                                null,
                                pointer
                        ),
                        "Creating BLAS"
                );

                accelerationStructure = pointer.get(0);

                long alignment = getScratchAlignment();
                long scratchSize = Math.addExact(
                        sizes.buildScratchSize(),
                        alignment - 1
                );

                BufferAllocation scratch = createBuffer(
                        scratchSize,
                        VK_BUFFER_USAGE_STORAGE_BUFFER_BIT |
                                VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
                );

                try {
                    long scratchAddress = getBufferAddress(scratch.buffer());
                    long alignedScratchAddress =
                            alignUp(scratchAddress, alignment);

                    buildInfo
                            .dstAccelerationStructure(accelerationStructure)
                            .scratchData()
                            .deviceAddress(alignedScratchAddress);

                    VkAccelerationStructureBuildRangeInfoKHR.Buffer range =
                            VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack);

                    range.get(0)
                            .primitiveCount(allocation.triangleCount())
                            .primitiveOffset(0)
                            .firstVertex(0)
                            .transformOffset(0);

                    recordBuild(buildInfos, range, stack);

                } finally {
                    destroyBuffer(scratch);
                }

                VkAccelerationStructureDeviceAddressInfoKHR addressInfo =
                        VkAccelerationStructureDeviceAddressInfoKHR.calloc(stack)
                                .sType$Default()
                                .accelerationStructure(accelerationStructure);

                accelerationStructureAddress =
                        vkGetAccelerationStructureDeviceAddressKHR(
                                device.device(),
                                addressInfo
                        );

                if (accelerationStructureAddress == 0) {
                    throw new IllegalStateException(
                            "Invalid BLAS device address"
                    );
                }

                System.out.println("BLAS created.");
                System.out.println(
                        "BLAS device address: " +
                                Long.toUnsignedString(accelerationStructureAddress)
                );
            }
        } catch (RuntimeException exception) {
            close();
            throw exception;
        }
    }

    private void createStorage(long size) {
        BufferAllocation allocation = createBuffer(
                size,
                VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR |
                        VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
        );

        accelerationStructureBuffer = allocation.buffer();
        accelerationStructureMemory = allocation.memory();
    }

    private BufferAllocation createBuffer(long size, int usage) {
        long buffer = VK_NULL_HANDLE;
        long memory = VK_NULL_HANDLE;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo bufferInfo =
                    VkBufferCreateInfo.calloc(stack)
                            .sType$Default()
                            .size(size)
                            .usage(usage)
                            .sharingMode(VK_SHARING_MODE_EXCLUSIVE);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateBuffer(
                            device.device(),
                            bufferInfo,
                            null,
                            pointer
                    ),
                    "Creating acceleration buffer"
            );

            buffer = pointer.get(0);

            VkMemoryRequirements requirements =
                    VkMemoryRequirements.malloc(stack);

            vkGetBufferMemoryRequirements(
                    device.device(),
                    buffer,
                    requirements
            );

            VkMemoryAllocateFlagsInfo flags =
                    VkMemoryAllocateFlagsInfo.calloc(stack)
                            .sType$Default()
                            .flags(VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT);

            VkMemoryAllocateInfo allocationInfo =
                    VkMemoryAllocateInfo.calloc(stack)
                            .sType$Default()
                            .pNext(flags.address())
                            .allocationSize(requirements.size())
                            .memoryTypeIndex(
                                    findMemoryType(
                                            requirements.memoryTypeBits(),
                                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT
                                    )
                            );

            check(
                    vkAllocateMemory(
                            device.device(),
                            allocationInfo,
                            null,
                            pointer
                    ),
                    "Allocating acceleration buffer memory"
            );

            memory = pointer.get(0);

            check(
                    vkBindBufferMemory(
                            device.device(),
                            buffer,
                            memory,
                            0
                    ),
                    "Binding acceleration buffer memory"
            );

            return new BufferAllocation(buffer, memory);

        } catch (RuntimeException exception) {
            if (buffer != VK_NULL_HANDLE) {
                vkDestroyBuffer(device.device(), buffer, null);
            }

            if (memory != VK_NULL_HANDLE) {
                vkFreeMemory(device.device(), memory, null);
            }

            throw exception;
        }
    }

    private void recordBuild(
            VkAccelerationStructureBuildGeometryInfoKHR.Buffer buildInfos,
            VkAccelerationStructureBuildRangeInfoKHR.Buffer range,
            MemoryStack stack
    ) {
        long commandPool = VK_NULL_HANDLE;

        try {
            VkCommandPoolCreateInfo poolInfo =
                    VkCommandPoolCreateInfo.calloc(stack)
                            .sType$Default()
                            .flags(VK_COMMAND_POOL_CREATE_TRANSIENT_BIT)
                            .queueFamilyIndex(device.graphicsQueueFamily());

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateCommandPool(
                            device.device(),
                            poolInfo,
                            null,
                            pointer
                    ),
                    "Creating BLAS command pool"
            );

            commandPool = pointer.get(0);

            VkCommandBufferAllocateInfo allocateInfo =
                    VkCommandBufferAllocateInfo.calloc(stack)
                            .sType$Default()
                            .commandPool(commandPool)
                            .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                            .commandBufferCount(1);

            PointerBuffer commandPointer = stack.mallocPointer(1);

            check(
                    vkAllocateCommandBuffers(
                            device.device(),
                            allocateInfo,
                            commandPointer
                    ),
                    "Allocating BLAS command buffer"
            );

            VkCommandBuffer commandBuffer =
                    new VkCommandBuffer(
                            commandPointer.get(0),
                            device.device()
                    );

            VkCommandBufferBeginInfo beginInfo =
                    VkCommandBufferBeginInfo.calloc(stack)
                            .sType$Default()
                            .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);

            check(
                    vkBeginCommandBuffer(commandBuffer, beginInfo),
                    "Beginning BLAS command buffer"
            );

            vkCmdBuildAccelerationStructuresKHR(
                    commandBuffer,
                    buildInfos,
                    stack.pointers(range.address())
            );

            check(
                    vkEndCommandBuffer(commandBuffer),
                    "Ending BLAS command buffer"
            );

            VkSubmitInfo submitInfo =
                    VkSubmitInfo.calloc(stack)
                            .sType$Default()
                            .pCommandBuffers(commandPointer);

            check(
                    vkQueueSubmit(
                            device.graphicsQueue(),
                            submitInfo,
                            VK_NULL_HANDLE
                    ),
                    "Submitting BLAS build"
            );

            check(
                    vkQueueWaitIdle(device.graphicsQueue()),
                    "Waiting for BLAS build"
            );

        } finally {
            if (commandPool != VK_NULL_HANDLE) {
                vkDestroyCommandPool(
                        device.device(),
                        commandPool,
                        null
                );
            }
        }
    }

    private long getBufferAddress(long buffer) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferDeviceAddressInfo info =
                    VkBufferDeviceAddressInfo.calloc(stack)
                            .sType$Default()
                            .buffer(buffer);

            return vkGetBufferDeviceAddress(device.device(), info);
        }
    }

    private long getScratchAlignment() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceAccelerationStructurePropertiesKHR properties =
                    VkPhysicalDeviceAccelerationStructurePropertiesKHR.calloc(stack)
                            .sType$Default();

            VkPhysicalDeviceProperties2 properties2 =
                    VkPhysicalDeviceProperties2.calloc(stack)
                            .sType$Default()
                            .pNext(properties.address());

            vkGetPhysicalDeviceProperties2(
                    device.physicalDevice(),
                    properties2
            );

            return properties.minAccelerationStructureScratchOffsetAlignment();
        }
    }

    private int findMemoryType(int typeBits, int requiredFlags) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceMemoryProperties properties =
                    VkPhysicalDeviceMemoryProperties.malloc(stack);

            vkGetPhysicalDeviceMemoryProperties(
                    device.physicalDevice(),
                    properties
            );

            for (int i = 0; i < properties.memoryTypeCount(); i++) {
                int flags = properties.memoryTypes()
                        .get(i)
                        .propertyFlags();

                if ((typeBits & (1 << i)) != 0 &&
                        (flags & requiredFlags) == requiredFlags) {
                    return i;
                }
            }
        }

        throw new IllegalStateException(
                "No compatible memory type found"
        );
    }

    private static long alignUp(long value, long alignment) {
        if (alignment <= 0) {
            throw new IllegalArgumentException("Invalid alignment");
        }

        long remainder = Long.remainderUnsigned(value, alignment);

        return remainder == 0
                ? value
                : Math.addExact(value, alignment - remainder);
    }

    private void destroyBuffer(BufferAllocation allocation) {
        if (allocation.buffer() != VK_NULL_HANDLE) {
            vkDestroyBuffer(device.device(), allocation.buffer(), null);
        }

        if (allocation.memory() != VK_NULL_HANDLE) {
            vkFreeMemory(device.device(), allocation.memory(), null);
        }
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(
                    operation + " failed with VkResult " + result
            );
        }
    }

    public long handle() {
        return accelerationStructure;
    }

    public long address() {
        return accelerationStructureAddress;
    }

    @Override
    public void close() {
        if (accelerationStructure != VK_NULL_HANDLE) {
            vkDestroyAccelerationStructureKHR(
                    device.device(),
                    accelerationStructure,
                    null
            );
            accelerationStructure = VK_NULL_HANDLE;
        }

        if (accelerationStructureBuffer != VK_NULL_HANDLE) {
            vkDestroyBuffer(
                    device.device(),
                    accelerationStructureBuffer,
                    null
            );
            accelerationStructureBuffer = VK_NULL_HANDLE;
        }

        if (accelerationStructureMemory != VK_NULL_HANDLE) {
            vkFreeMemory(
                    device.device(),
                    accelerationStructureMemory,
                    null
            );
            accelerationStructureMemory = VK_NULL_HANDLE;
        }

        accelerationStructureAddress = 0;
    }

    private record BufferAllocation(long buffer, long memory) {}
}
