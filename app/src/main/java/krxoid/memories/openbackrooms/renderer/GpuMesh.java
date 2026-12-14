
package krxoid.memories.openbackrooms.renderer;

import krxoid.memories.openbackrooms.world.geometry.Material;
import krxoid.memories.openbackrooms.world.geometry.Mesh;
import krxoid.memories.openbackrooms.world.geometry.Vertex;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.List;

import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.*;
import static org.lwjgl.vulkan.KHRAccelerationStructure.*;

public final class GpuMesh implements AutoCloseable {

    private final VulkanDevice device;

    private long vertexBuffer;
    private long vertexMemory;
    private long vertexAddress;

    private long indexBuffer;
    private long indexMemory;
    private long indexAddress;

    private long triangleMaterialBuffer;
    private long triangleMaterialMemory;

    private long materialTextureLayerBuffer;
    private long materialTextureLayerMemory;

    private int vertexCount;
    private int indexCount;
    private int triangleCount;
    private int materialCount;

    public GpuMesh(VulkanDevice device) {
        this.device = device;
    }

    public void upload(Mesh mesh) {
        if (vertexBuffer != VK_NULL_HANDLE ||
                indexBuffer != VK_NULL_HANDLE ||
                triangleMaterialBuffer != VK_NULL_HANDLE ||
                materialTextureLayerBuffer != VK_NULL_HANDLE) {
            throw new IllegalStateException("Mesh already uploaded");
        }

        List<Vertex> vertices = mesh.vertices();
        List<Material> materials = mesh.materials();

        int[] indices = mesh.indices();
        int[] triangleMaterialIndices = mesh.triangleMaterialIndices();

        if (vertices.isEmpty() || indices.length == 0) {
            throw new IllegalArgumentException("Cannot upload an empty mesh");
        }

        boolean hardwareRT = device.rayTracingSupported();

        ByteBuffer vertexData = MemoryUtil.memAlloc(
                Math.multiplyExact(vertices.size(), 32)
        );

        ByteBuffer indexData = MemoryUtil.memAlloc(
                Math.multiplyExact(indices.length, Integer.BYTES)
        );

        ByteBuffer triangleMaterialData = MemoryUtil.memAlloc(
                Math.multiplyExact(
                        triangleMaterialIndices.length,
                        Integer.BYTES
                )
        );

        ByteBuffer materialTextureLayerData = MemoryUtil.memAlloc(
                Math.multiplyExact(materials.size(), Integer.BYTES)
        );

        try {
            for (Vertex vertex : vertices) {
                vertexData.putFloat(vertex.position().x);
                vertexData.putFloat(vertex.position().y);
                vertexData.putFloat(vertex.position().z);

                vertexData.putFloat(vertex.normal().x);
                vertexData.putFloat(vertex.normal().y);
                vertexData.putFloat(vertex.normal().z);

                vertexData.putFloat(vertex.texCoord().x);
                vertexData.putFloat(vertex.texCoord().y);
            }

            vertexData.flip();

            for (int index : indices) {
                indexData.putInt(index);
            }

            indexData.flip();

            for (int materialIndex : triangleMaterialIndices) {
                triangleMaterialData.putInt(materialIndex);
            }

            triangleMaterialData.flip();

            for (Material material : materials) {
                materialTextureLayerData.putInt(
                        textureLayerFor(material)
                );
            }

            materialTextureLayerData.flip();

            BufferAllocation vertexAllocation = createBuffer(
                    vertexData,
                    VK_BUFFER_USAGE_VERTEX_BUFFER_BIT,
                    hardwareRT
            );

            vertexBuffer = vertexAllocation.buffer();
            vertexMemory = vertexAllocation.memory();
            vertexAddress = vertexAllocation.address();

            BufferAllocation indexAllocation = createBuffer(
                    indexData,
                    VK_BUFFER_USAGE_INDEX_BUFFER_BIT,
                    hardwareRT
            );

            indexBuffer = indexAllocation.buffer();
            indexMemory = indexAllocation.memory();
            indexAddress = indexAllocation.address();

            BufferAllocation triangleMaterialAllocation = createBuffer(
                    triangleMaterialData,
                    0,
                    false
            );

            triangleMaterialBuffer = triangleMaterialAllocation.buffer();
            triangleMaterialMemory = triangleMaterialAllocation.memory();

            BufferAllocation materialTextureLayerAllocation = createBuffer(
                    materialTextureLayerData,
                    0,
                    false
            );

            materialTextureLayerBuffer =
                    materialTextureLayerAllocation.buffer();

            materialTextureLayerMemory =
                    materialTextureLayerAllocation.memory();

            vertexCount = vertices.size();
            indexCount = indices.length;
            triangleCount = triangleMaterialIndices.length;
            materialCount = materials.size();

        } catch (RuntimeException exception) {
            close();
            throw exception;
        } finally {
            MemoryUtil.memFree(vertexData);
            MemoryUtil.memFree(indexData);
            MemoryUtil.memFree(triangleMaterialData);
            MemoryUtil.memFree(materialTextureLayerData);
        }
    }

    private int textureLayerFor(Material material) {
        if (material.equals(Material.DEFAULT)) {
            return 0;
        }

        if (material.equals(Material.WALLPAPER)) {
            return 1;
        }

        if (material.equals(Material.CARPET)) {
            return 2;
        }

        if (material.equals(Material.CEILING)) {
            return 3;
        }

        if (material.equals(Material.LIGHT_PANEL)) {
            return 3;
        }

        throw new IllegalArgumentException(
                "No texture layer assigned to material: " + material
        );
    }

    private BufferAllocation createBuffer(
            ByteBuffer data,
            int additionalUsage,
            boolean hardwareRT
    ) {
        long buffer = VK_NULL_HANDLE;
        long memory = VK_NULL_HANDLE;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            int usage =
                    additionalUsage |
                            VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;

            if (hardwareRT) {
                usage |=
                        VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT |
                                VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
            }

            VkBufferCreateInfo bufferInfo =
                    VkBufferCreateInfo.calloc(stack)
                            .sType$Default()
                            .size(data.remaining())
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
                    "Creating mesh buffer"
            );

            buffer = pointer.get(0);

            VkMemoryRequirements requirements =
                    VkMemoryRequirements.malloc(stack);

            vkGetBufferMemoryRequirements(
                    device.device(),
                    buffer,
                    requirements
            );

            VkMemoryAllocateInfo allocationInfo =
                    VkMemoryAllocateInfo.calloc(stack)
                            .sType$Default()
                            .allocationSize(requirements.size())
                            .memoryTypeIndex(
                                    findMemoryType(
                                            requirements.memoryTypeBits(),
                                            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT |
                                                    VK_MEMORY_PROPERTY_HOST_COHERENT_BIT
                                    )
                            );

            if (hardwareRT) {
                VkMemoryAllocateFlagsInfo allocationFlags =
                        VkMemoryAllocateFlagsInfo.calloc(stack)
                                .sType$Default()
                                .flags(VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT);

                allocationInfo.pNext(allocationFlags.address());
            }

            check(
                    vkAllocateMemory(
                            device.device(),
                            allocationInfo,
                            null,
                            pointer
                    ),
                    "Allocating mesh memory"
            );

            memory = pointer.get(0);

            check(
                    vkBindBufferMemory(
                            device.device(),
                            buffer,
                            memory,
                            0
                    ),
                    "Binding mesh memory"
            );

            PointerBuffer mapped = stack.mallocPointer(1);

            check(
                    vkMapMemory(
                            device.device(),
                            memory,
                            0,
                            data.remaining(),
                            0,
                            mapped
                    ),
                    "Mapping mesh memory"
            );

            MemoryUtil.memCopy(
                    MemoryUtil.memAddress(data),
                    mapped.get(0),
                    data.remaining()
            );

            vkUnmapMemory(device.device(), memory);

            long address = 0;

            if (hardwareRT) {
                VkBufferDeviceAddressInfo addressInfo =
                        VkBufferDeviceAddressInfo.calloc(stack)
                                .sType$Default()
                                .buffer(buffer);

                address = vkGetBufferDeviceAddress(
                        device.device(),
                        addressInfo
                );

                if (address == 0) {
                    throw new IllegalStateException(
                            "Vulkan returned an invalid buffer device address"
                    );
                }
            }

            return new BufferAllocation(buffer, memory, address);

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

    private int findMemoryType(int typeBits, int requiredFlags) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceMemoryProperties properties =
                    VkPhysicalDeviceMemoryProperties.malloc(stack);

            vkGetPhysicalDeviceMemoryProperties(
                    device.physicalDevice(),
                    properties
            );

            for (int i = 0; i < properties.memoryTypeCount(); i++) {
                boolean supported = (typeBits & (1 << i)) != 0;

                int flags = properties.memoryTypes()
                        .get(i)
                        .propertyFlags();

                if (supported &&
                        (flags & requiredFlags) == requiredFlags) {
                    return i;
                }
            }
        }

        throw new IllegalStateException(
                "No compatible Vulkan memory type found"
        );
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(
                    operation + " failed with VkResult " + result
            );
        }
    }

    public long vertexBuffer() {
        return vertexBuffer;
    }

    public long indexBuffer() {
        return indexBuffer;
    }

    public long triangleMaterialBuffer() {
        return triangleMaterialBuffer;
    }

    public long materialTextureLayerBuffer() {
        return materialTextureLayerBuffer;
    }

    public long vertexAddress() {
        return vertexAddress;
    }

    public long indexAddress() {
        return indexAddress;
    }

    public int vertexCount() {
        return vertexCount;
    }

    public int indexCount() {
        return indexCount;
    }

    public int triangleCount() {
        return triangleCount;
    }

    public int materialCount() {
        return materialCount;
    }

    @Override
    public void close() {
        if (device.device() == null) {
            return;
        }

        if (vertexBuffer != VK_NULL_HANDLE) {
            vkDestroyBuffer(device.device(), vertexBuffer, null);
            vertexBuffer = VK_NULL_HANDLE;
        }

        if (vertexMemory != VK_NULL_HANDLE) {
            vkFreeMemory(device.device(), vertexMemory, null);
            vertexMemory = VK_NULL_HANDLE;
        }

        if (indexBuffer != VK_NULL_HANDLE) {
            vkDestroyBuffer(device.device(), indexBuffer, null);
            indexBuffer = VK_NULL_HANDLE;
        }

        if (indexMemory != VK_NULL_HANDLE) {
            vkFreeMemory(device.device(), indexMemory, null);
            indexMemory = VK_NULL_HANDLE;
        }

        if (triangleMaterialBuffer != VK_NULL_HANDLE) {
            vkDestroyBuffer(
                    device.device(),
                    triangleMaterialBuffer,
                    null
            );
            triangleMaterialBuffer = VK_NULL_HANDLE;
        }

        if (triangleMaterialMemory != VK_NULL_HANDLE) {
            vkFreeMemory(
                    device.device(),
                    triangleMaterialMemory,
                    null
            );
            triangleMaterialMemory = VK_NULL_HANDLE;
        }

        if (materialTextureLayerBuffer != VK_NULL_HANDLE) {
            vkDestroyBuffer(
                    device.device(),
                    materialTextureLayerBuffer,
                    null
            );
            materialTextureLayerBuffer = VK_NULL_HANDLE;
        }

        if (materialTextureLayerMemory != VK_NULL_HANDLE) {
            vkFreeMemory(
                    device.device(),
                    materialTextureLayerMemory,
                    null
            );
            materialTextureLayerMemory = VK_NULL_HANDLE;
        }

        vertexAddress = 0;
        indexAddress = 0;
        vertexCount = 0;
        indexCount = 0;
        triangleCount = 0;
        materialCount = 0;
    }

    private record BufferAllocation(
            long buffer,
            long memory,
            long address
    ) {}
}
