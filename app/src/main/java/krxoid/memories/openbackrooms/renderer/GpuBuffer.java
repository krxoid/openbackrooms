
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.*;

public final class GpuBuffer implements AutoCloseable {

    private final VulkanDevice device;

    private long buffer;
    private long memory;
    private long address;
    private long size;

    public GpuBuffer(VulkanDevice device) {
        this.device = device;
    }

    public void create(
            long size,
            int additionalUsage,
            ByteBuffer initialData
    ) {
        if (buffer != VK_NULL_HANDLE) {
            throw new IllegalStateException("Buffer already created");
        }

        if (size <= 0) {
            throw new IllegalArgumentException("Buffer size must be positive");
        }

        if (initialData != null && initialData.remaining() > size) {
            throw new IllegalArgumentException("Initial data exceeds buffer size");
        }

        long createdBuffer = VK_NULL_HANDLE;
        long allocatedMemory = VK_NULL_HANDLE;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            int usage = additionalUsage | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;

            boolean hardwareRT = device.rayTracingSupported();

            if (hardwareRT) {
                usage |= VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
                        | VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
            }

            VkBufferCreateInfo bufferInfo =
                    VkBufferCreateInfo.calloc(stack)
                            .sType$Default()
                            .size(size)
                            .usage(usage)
                            .sharingMode(VK_SHARING_MODE_EXCLUSIVE);

            LongBuffer pointer = stack.mallocLong(1);

            check(
                    vkCreateBuffer(device.device(), bufferInfo, null, pointer),
                    "Creating GPU buffer"
            );

            createdBuffer = pointer.get(0);

            VkMemoryRequirements requirements =
                    VkMemoryRequirements.malloc(stack);

            vkGetBufferMemoryRequirements(
                    device.device(),
                    createdBuffer,
                    requirements
            );

            VkMemoryAllocateInfo allocationInfo =
                    VkMemoryAllocateInfo.calloc(stack)
                            .sType$Default()
                            .allocationSize(requirements.size())
                            .memoryTypeIndex(findMemoryType(
                                    requirements.memoryTypeBits(),
                                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT
                                            | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT
                            ));

            if (hardwareRT) {
                VkMemoryAllocateFlagsInfo flags =
                        VkMemoryAllocateFlagsInfo.calloc(stack)
                                .sType$Default()
                                .flags(VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT);

                allocationInfo.pNext(flags.address());
            }

            check(
                    vkAllocateMemory(
                            device.device(),
                            allocationInfo,
                            null,
                            pointer
                    ),
                    "Allocating GPU buffer memory"
            );

            allocatedMemory = pointer.get(0);

            check(
                    vkBindBufferMemory(
                            device.device(),
                            createdBuffer,
                            allocatedMemory,
                            0
                    ),
                    "Binding GPU buffer memory"
            );

            if (initialData != null && initialData.remaining() > 0) {
                PointerBuffer mapped = stack.mallocPointer(1);

                check(
                        vkMapMemory(
                                device.device(),
                                allocatedMemory,
                                0,
                                size,
                                0,
                                mapped
                        ),
                        "Mapping GPU buffer memory"
                );

                MemoryUtil.memCopy(
                        MemoryUtil.memAddress(initialData),
                        mapped.get(0),
                        initialData.remaining()
                );

                vkUnmapMemory(device.device(), allocatedMemory);
            }

            long deviceAddress = 0;

            if (hardwareRT) {
                VkBufferDeviceAddressInfo addressInfo =
                        VkBufferDeviceAddressInfo.calloc(stack)
                                .sType$Default()
                                .buffer(createdBuffer);

                deviceAddress = vkGetBufferDeviceAddress(
                        device.device(),
                        addressInfo
                );

                if (deviceAddress == 0) {
                    throw new IllegalStateException(
                            "Invalid GPU buffer device address"
                    );
                }
            }

            buffer = createdBuffer;
            memory = allocatedMemory;
            address = deviceAddress;
            this.size = size;

        } catch (RuntimeException exception) {
            if (createdBuffer != VK_NULL_HANDLE) {
                vkDestroyBuffer(device.device(), createdBuffer, null);
            }

            if (allocatedMemory != VK_NULL_HANDLE) {
                vkFreeMemory(device.device(), allocatedMemory, null);
            }

            throw exception;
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

                if ((typeBits & (1 << i)) != 0
                        && (flags & requiredFlags) == requiredFlags) {
                    return i;
                }
            }
        }

        throw new IllegalStateException("No compatible Vulkan memory type");
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(
                    operation + " failed with VkResult " + result
            );
        }
    }

    public void upload(long offset, ByteBuffer data) {
        if (buffer == VK_NULL_HANDLE) {
            throw new IllegalStateException("Buffer has not been created");
        }

        if (offset < 0 || data == null ||
                offset + data.remaining() > size) {
            throw new IllegalArgumentException("Upload exceeds buffer bounds");
        }

        if (data.remaining() == 0) {
            return;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer mapped = stack.mallocPointer(1);

            check(
                    vkMapMemory(
                            device.device(),
                            memory,
                            offset,
                            data.remaining(),
                            0,
                            mapped
                    ),
                    "Mapping GPU buffer for upload"
            );

            MemoryUtil.memCopy(
                    MemoryUtil.memAddress(data),
                    mapped.get(0),
                    data.remaining()
            );

            vkUnmapMemory(device.device(), memory);
        }
    }


    public long buffer() {
        return buffer;
    }

    public long memory() {
        return memory;
    }

    public long address() {
        return address;
    }

    public long size() {
        return size;
    }

    @Override
    public void close() {
        if (buffer != VK_NULL_HANDLE) {
            vkDestroyBuffer(device.device(), buffer, null);
            vkFreeMemory(device.device(), memory, null);

            buffer = VK_NULL_HANDLE;
            memory = VK_NULL_HANDLE;
            address = 0;
            size = 0;
        }
    }
}
