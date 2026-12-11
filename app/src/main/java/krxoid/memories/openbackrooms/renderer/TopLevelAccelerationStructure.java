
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

public final class TopLevelAccelerationStructure implements AutoCloseable {

    private final VulkanDevice device;
    private final BottomLevelAccelerationStructure blas;

    private long instanceBuffer;
    private long instanceMemory;

    private long accelerationStructure;
    private long accelerationStructureBuffer;
    private long accelerationStructureMemory;
    private long accelerationStructureAddress;

    public TopLevelAccelerationStructure(
            VulkanDevice device,
            BottomLevelAccelerationStructure blas
    ) {
        this.device = device;
        this.blas = blas;
    }

    public void build() {
        if (accelerationStructure != VK_NULL_HANDLE ||
                accelerationStructureBuffer != VK_NULL_HANDLE) {
            throw new IllegalStateException("TLAS already built");
        }

        if (!device.rayTracingSupported()) {
            throw new IllegalStateException("Hardware ray tracing unavailable");
        }

        if (blas.handle() == VK_NULL_HANDLE || blas.address() == 0) {
            throw new IllegalStateException("BLAS has not been built");
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            createInstanceBuffer(stack);

            VkAccelerationStructureGeometryInstancesDataKHR instances =
                    VkAccelerationStructureGeometryInstancesDataKHR.calloc(stack)
                            .sType$Default()
                            .arrayOfPointers(false);

            instances.data().deviceAddress(getBufferAddress(instanceBuffer));

            VkAccelerationStructureGeometryKHR.Buffer geometry =
                    VkAccelerationStructureGeometryKHR.calloc(1, stack);

            geometry.get(0)
                    .sType$Default()
                    .geometryType(VK_GEOMETRY_TYPE_INSTANCES_KHR)
                    .geometry()
                    .instances(instances);

            IntBuffer primitiveCounts = stack.ints(1);

            VkAccelerationStructureBuildGeometryInfoKHR.Buffer buildInfos =
                    VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack);

            VkAccelerationStructureBuildGeometryInfoKHR buildInfo =
                    buildInfos.get(0);

            buildInfo
                    .sType$Default()
                    .type(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR)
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
                    primitiveCounts.put(0, 1),
                    sizes
            );

            createStorage(sizes.accelerationStructureSize());

            VkAccelerationStructureCreateInfoKHR createInfo =
                    VkAccelerationStructureCreateInfoKHR.calloc(stack)
                            .sType$Default()
                            .buffer(accelerationStructureBuffer)
                            .size(sizes.accelerationStructureSize())
                            .type(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateAccelerationStructureKHR(
                            device.device(),
                            createInfo,
                            null,
                            pointer
                    ),
                    "Creating TLAS"
            );

            accelerationStructure = pointer.get(0);

            long alignment = getScratchAlignment();

            BufferAllocation scratch = createBuffer(
                    Math.addExact(sizes.buildScratchSize(), alignment - 1),
                    VK_BUFFER_USAGE_STORAGE_BUFFER_BIT |
                            VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT,
                    VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT
            );

            try {
                long scratchAddress = getBufferAddress(scratch.buffer());
                long alignedAddress = alignUp(scratchAddress, alignment);

                buildInfo
                        .dstAccelerationStructure(accelerationStructure)
                        .scratchData()
                        .deviceAddress(alignedAddress);

                VkAccelerationStructureBuildRangeInfoKHR.Buffer range =
                        VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack);

                range.get(0)
                        .primitiveCount(1)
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
                throw new IllegalStateException("Invalid TLAS device address");
            }

            System.out.println("TLAS created.");
            System.out.println("TLAS device address: " +
                    Long.toUnsignedString(accelerationStructureAddress));
        } catch (RuntimeException exception) {
            close();
            throw exception;
        }
    }

    private void createInstanceBuffer(MemoryStack stack) {
        VkAccelerationStructureInstanceKHR.Buffer instance =
                VkAccelerationStructureInstanceKHR.calloc(1, stack);

        VkTransformMatrixKHR transform =
                VkTransformMatrixKHR.calloc(stack);

        transform.matrix(0, 1.0f);
        transform.matrix(5, 1.0f);
        transform.matrix(10, 1.0f);

        instance.get(0)
                .transform(transform)
                .instanceCustomIndex(0)
                .mask(0xFF)
                .instanceShaderBindingTableRecordOffset(0)
                .flags(VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR)
                .accelerationStructureReference(blas.address());

        BufferAllocation allocation = createBuffer(
                instance.get(0).sizeof(),
                VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR |
                        VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT |
                        VK_MEMORY_PROPERTY_HOST_COHERENT_BIT
        );

        instanceBuffer = allocation.buffer();
        instanceMemory = allocation.memory();

        PointerBuffer mapped = stack.mallocPointer(1);

        check(
                vkMapMemory(
                        device.device(),
                        instanceMemory,
                        0,
                        instance.get(0).sizeof(),
                        0,
                        mapped
                ),
                "Mapping TLAS instance memory"
        );

        VkAccelerationStructureInstanceKHR mappedInstance =
                VkAccelerationStructureInstanceKHR.create(mapped.get(0));

        mappedInstance.set(instance.get(0));

        vkUnmapMemory(device.device(), instanceMemory);
    }

    private void createStorage(long size) {
        BufferAllocation allocation = createBuffer(
                size,
                VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR |
                        VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT
        );

        accelerationStructureBuffer = allocation.buffer();
        accelerationStructureMemory = allocation.memory();
    }

    private BufferAllocation createBuffer(
            long size,
            int usage,
            int memoryFlags
    ) {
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
                    vkCreateBuffer(device.device(), bufferInfo, null, pointer),
                    "Creating TLAS buffer"
            );

            buffer = pointer.get(0);

            VkMemoryRequirements requirements =
                    VkMemoryRequirements.malloc(stack);

            vkGetBufferMemoryRequirements(device.device(), buffer, requirements);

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
                                            memoryFlags
                                    )
                            );

            check(
                    vkAllocateMemory(
                            device.device(),
                            allocationInfo,
                            null,
                            pointer
                    ),
                    "Allocating TLAS buffer memory"
            );

            memory = pointer.get(0);

            check(
                    vkBindBufferMemory(device.device(), buffer, memory, 0),
                    "Binding TLAS buffer memory"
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
                    vkCreateCommandPool(device.device(), poolInfo, null, pointer),
                    "Creating TLAS command pool"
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
                    "Allocating TLAS command buffer"
            );

            VkCommandBuffer commandBuffer =
                    new VkCommandBuffer(commandPointer.get(0), device.device());

            VkCommandBufferBeginInfo beginInfo =
                    VkCommandBufferBeginInfo.calloc(stack)
                            .sType$Default()
                            .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);

            check(
                    vkBeginCommandBuffer(commandBuffer, beginInfo),
                    "Beginning TLAS command buffer"
            );

            vkCmdBuildAccelerationStructuresKHR(
                    commandBuffer,
                    buildInfos,
                    stack.pointers(range.address())
            );

            check(
                    vkEndCommandBuffer(commandBuffer),
                    "Ending TLAS command buffer"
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
                    "Submitting TLAS build"
            );

            check(
                    vkQueueWaitIdle(device.graphicsQueue()),
                    "Waiting for TLAS build"
            );

        } finally {
            if (commandPool != VK_NULL_HANDLE) {
                vkDestroyCommandPool(device.device(), commandPool, null);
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
                int flags = properties.memoryTypes().get(i).propertyFlags();

                if ((typeBits & (1 << i)) != 0 &&
                        (flags & requiredFlags) == requiredFlags) {
                    return i;
                }
            }
        }

        throw new IllegalStateException("No compatible TLAS memory type found");
    }

    private static long alignUp(long value, long alignment) {
        if (alignment <= 0) {
            throw new IllegalArgumentException("Invalid scratch alignment");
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
        if (device.device() == null) {
            return;
        }

        if (accelerationStructure != VK_NULL_HANDLE) {
            vkDestroyAccelerationStructureKHR(
                    device.device(), accelerationStructure, null
            );
            accelerationStructure = VK_NULL_HANDLE;
        }

        if (accelerationStructureBuffer != VK_NULL_HANDLE) {
            vkDestroyBuffer(device.device(), accelerationStructureBuffer, null);
            accelerationStructureBuffer = VK_NULL_HANDLE;
        }

        if (accelerationStructureMemory != VK_NULL_HANDLE) {
            vkFreeMemory(device.device(), accelerationStructureMemory, null);
            accelerationStructureMemory = VK_NULL_HANDLE;
        }

        if (instanceBuffer != VK_NULL_HANDLE) {
            vkDestroyBuffer(device.device(), instanceBuffer, null);
            instanceBuffer = VK_NULL_HANDLE;
        }

        if (instanceMemory != VK_NULL_HANDLE) {
            vkFreeMemory(device.device(), instanceMemory, null);
            instanceMemory = VK_NULL_HANDLE;
        }

        accelerationStructureAddress = 0;
    }

    private record BufferAllocation(long buffer, long memory) {}
}
