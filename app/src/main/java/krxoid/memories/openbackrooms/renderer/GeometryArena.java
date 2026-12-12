
package krxoid.memories.openbackrooms.renderer;

import krxoid.memories.openbackrooms.world.geometry.Material;
import krxoid.memories.openbackrooms.world.geometry.Mesh;
import krxoid.memories.openbackrooms.world.geometry.Vertex;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class GeometryArena implements AutoCloseable {

    private static final int VERTEX_STRIDE = 32;
    private static final int METADATA_STRIDE = 8 * Integer.BYTES;

    private final RangeAllocator metadataSlots;
    private final Map<UUID, Integer> chunkSlots = new HashMap<>();

    private final RangeAllocator vertices;
    private final RangeAllocator indices;
    private final RangeAllocator triangleMaterials;
    private final RangeAllocator materialLayers;

    private final Map<UUID, GeometryAllocation> allocations =
            new HashMap<>();

    private GpuBuffer vertexBuffer;
    private GpuBuffer indexBuffer;
    private GpuBuffer triangleMaterialBuffer;
    private GpuBuffer materialLayerBuffer;
    private GpuBuffer metadataBuffer;

    public GeometryArena(
            int vertexCapacity,
            int indexCapacity,
            int triangleMaterialCapacity,
            int materialLayerCapacity,
            int metadataCapacity
    ) {
        vertices = new RangeAllocator(vertexCapacity);
        indices = new RangeAllocator(indexCapacity);
        triangleMaterials = new RangeAllocator(triangleMaterialCapacity);
        materialLayers = new RangeAllocator(materialLayerCapacity);
        metadataSlots = new RangeAllocator(metadataCapacity);
    }

    public void initializeGpu(VulkanDevice device) {
        if (vertexBuffer != null) {
            throw new IllegalStateException("GPU arena already initialized");
        }

        try {
            vertexBuffer = createBuffer(
                    device, vertices.capacity(), VERTEX_STRIDE
            );
            indexBuffer = createBuffer(
                    device, indices.capacity(), Integer.BYTES
            );
            triangleMaterialBuffer = createBuffer(
                    device, triangleMaterials.capacity(), Integer.BYTES
            );
            materialLayerBuffer = createBuffer(
                    device, materialLayers.capacity(), Integer.BYTES
            );
        } catch (RuntimeException exception) {
            close();
            throw exception;
        }
    }

    private GpuBuffer createBuffer(
            VulkanDevice device,
            int capacity,
            int elementSize
    ) {
        GpuBuffer buffer = new GpuBuffer(device);
        buffer.create(
                Math.multiplyExact((long) capacity, elementSize),
                0,
                null
        );
        return buffer;
    }

    public GeometryAllocation allocate(UUID chunkId, Mesh mesh) {
        if (chunkId == null || mesh == null) {
            throw new IllegalArgumentException("Chunk ID and mesh are required");
        }

        if (allocations.containsKey(chunkId)) {
            throw new IllegalStateException("Chunk already allocated");
        }

        int vertexCount = mesh.vertices().size();
        int indexCount = mesh.indices().length;
        int triangleCount = mesh.triangleMaterialIndices().length;
        int materialCount = mesh.materials().size();

        int vertexOffset = -1;
        int indexOffset = -1;
        int triangleMaterialOffset = -1;
        int materialLayerOffset = -1;

        try {
            vertexOffset = vertices.allocate(vertexCount, 1);
            indexOffset = indices.allocate(indexCount, 1);
            triangleMaterialOffset =
                    triangleMaterials.allocate(triangleCount, 1);
            materialLayerOffset = materialLayers.allocate(materialCount, 1);

            GeometryAllocation allocation = new GeometryAllocation(
                    vertexOffset,
                    vertexCount,
                    indexOffset,
                    indexCount,
                    triangleMaterialOffset,
                    materialLayerOffset,
                    materialCount
            );

            int metadataSlot = metadataSlots.allocate(1, 1);

            try {
                allocations.put(chunkId, allocation);
                chunkSlots.put(chunkId, metadataSlot);
                return allocation;
            } catch (RuntimeException exception) {
                metadataSlots.release(metadataSlot, 1);
                throw exception;
            }

        } catch (RuntimeException exception) {
            if (materialLayerOffset >= 0) {
                materialLayers.release(materialLayerOffset, materialCount);
            }
            if (triangleMaterialOffset >= 0) {
                triangleMaterials.release(triangleMaterialOffset, triangleCount);
            }
            if (indexOffset >= 0) {
                indices.release(indexOffset, indexCount);
            }
            if (vertexOffset >= 0) {
                vertices.release(vertexOffset, vertexCount);
            }

            throw exception;
        }
    }

    public GeometryAllocation upload(UUID chunkId, Mesh mesh) {
        if (vertexBuffer == null) {
            throw new IllegalStateException("GPU arena is not initialized");
        }

        GeometryAllocation allocation = allocate(chunkId, mesh);

        try {
            uploadVertices(allocation, mesh);
            uploadIndices(allocation, mesh);
            uploadTriangleMaterials(allocation, mesh);
            uploadMaterialLayers(allocation, mesh);
            uploadMetadata(chunkId, allocation);
            return allocation;
        } catch (RuntimeException exception) {
            release(chunkId);
            throw exception;
        }
    }

    private void uploadVertices(GeometryAllocation allocation, Mesh mesh) {
        ByteBuffer data = MemoryUtil.memAlloc(
                allocation.vertexCount() * VERTEX_STRIDE
        );

        try {
            for (Vertex vertex : mesh.vertices()) {
                data.putFloat(vertex.position().x);
                data.putFloat(vertex.position().y);
                data.putFloat(vertex.position().z);

                data.putFloat(vertex.normal().x);
                data.putFloat(vertex.normal().y);
                data.putFloat(vertex.normal().z);

                data.putFloat(vertex.texCoord().x);
                data.putFloat(vertex.texCoord().y);
            }

            data.flip();
            vertexBuffer.upload(
                    (long) allocation.vertexOffset() * VERTEX_STRIDE,
                    data
            );
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    private void uploadIndices(GeometryAllocation allocation, Mesh mesh) {
        ByteBuffer data = MemoryUtil.memAlloc(
                allocation.indexCount() * Integer.BYTES
        );

        try {
            for (int index : mesh.indices()) {
                data.putInt(index);
            }

            data.flip();
            indexBuffer.upload(
                    (long) allocation.indexOffset() * Integer.BYTES,
                    data
            );
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    private void uploadTriangleMaterials(
            GeometryAllocation allocation,
            Mesh mesh
    ) {
        ByteBuffer data = MemoryUtil.memAlloc(
                allocation.triangleCount() * Integer.BYTES
        );

        try {
            for (int index : mesh.triangleMaterialIndices()) {
                data.putInt(index);
            }

            data.flip();
            triangleMaterialBuffer.upload(
                    (long) allocation.triangleMaterialOffset() * Integer.BYTES,
                    data
            );
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    private void uploadMaterialLayers(
            GeometryAllocation allocation,
            Mesh mesh
    ) {
        ByteBuffer data = MemoryUtil.memAlloc(
                allocation.materialCount() * Integer.BYTES
        );

        try {
            for (Material material : mesh.materials()) {
                data.putInt(textureLayerFor(material));
            }

            data.flip();
            materialLayerBuffer.upload(
                    (long) allocation.materialTextureLayerOffset()
                            * Integer.BYTES,
                    data
            );
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    private void uploadMetadata(
            UUID chunkId,
            GeometryAllocation allocation
    ) {
        int slot = chunkSlots.get(chunkId);

        ByteBuffer data = MemoryUtil.memAlloc(METADATA_STRIDE);

        try {
            data.putInt(allocation.vertexOffset());
            data.putInt(allocation.vertexCount());
            data.putInt(allocation.indexOffset());
            data.putInt(allocation.indexCount());
            data.putInt(allocation.triangleMaterialOffset());
            data.putInt(allocation.triangleCount());
            data.putInt(allocation.materialTextureLayerOffset());
            data.putInt(allocation.materialCount());

            data.flip();

            metadataBuffer.upload(
                    (long) slot * METADATA_STRIDE,
                    data
            );
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    private int textureLayerFor(Material material) {
        if (material.equals(Material.DEFAULT)) return 0;
        if (material.equals(Material.WALLPAPER)) return 1;
        if (material.equals(Material.CARPET)) return 2;
        if (material.equals(Material.CEILING)) return 3;

        throw new IllegalArgumentException(
                "Unsupported material: " + material
        );
    }

    public void release(UUID chunkId) {
        GeometryAllocation allocation = allocations.remove(chunkId);

        if (allocation == null) {
            throw new IllegalStateException("Chunk has no allocation");
        }

        Integer slot = chunkSlots.remove(chunkId);

        if (slot == null) {
            throw new IllegalStateException("Chunk has no metadata slot");
        }

        metadataSlots.release(slot, 1);

        vertices.release(
                allocation.vertexOffset(), allocation.vertexCount()
        );
        indices.release(
                allocation.indexOffset(), allocation.indexCount()
        );
        triangleMaterials.release(
                allocation.triangleMaterialOffset(), allocation.triangleCount()
        );
        materialLayers.release(
                allocation.materialTextureLayerOffset(), allocation.materialCount()
        );
    }

    public GeometryAllocation allocation(UUID chunkId) {
        return allocations.get(chunkId);
    }

    public int residentChunkCount() {
        return allocations.size();
    }

    public GpuBuffer vertexBuffer() {
        return vertexBuffer;
    }

    public GpuBuffer indexBuffer() {
        return indexBuffer;
    }

    public GpuBuffer triangleMaterialBuffer() {
        return triangleMaterialBuffer;
    }

    public GpuBuffer materialLayerBuffer() {
        return materialLayerBuffer;
    }

    public GpuBuffer metadataBuffer() {
        return metadataBuffer;
    }

    public int metadataSlot(UUID chunkId) {
        Integer slot = chunkSlots.get(chunkId);

        if (slot == null) {
            throw new IllegalStateException("Chunk has no metadata slot");
        }

        return slot;
    }

    @Override
    public void close() {
        if (materialLayerBuffer != null) {
            materialLayerBuffer.close();
            materialLayerBuffer = null;
        }
        if (metadataBuffer != null) {
            metadataBuffer.close();
            materialLayerBuffer = null;
        }
        if (triangleMaterialBuffer != null) {
            triangleMaterialBuffer.close();
            triangleMaterialBuffer = null;
        }
        if (indexBuffer != null) {
            indexBuffer.close();
            indexBuffer = null;
        }
        if (vertexBuffer != null) {
            vertexBuffer.close();
            vertexBuffer = null;
        }
    }
}
