package krxoid.memories.openbackrooms.renderer;

import krxoid.memories.openbackrooms.world.geometry.Mesh;

public final class RendererFactory {

    private RendererFactory() {
    }

    public static Renderer create(
            RenderBackend backend,
            VulkanDevice device,
            Swapchain swapchain,
            Mesh roomGeometry,
            Camera camera
    ) {
        return switch (backend) {
            case RASTERIZATION ->
                    new RasterRenderer(
                            device,
                            swapchain,
                            roomGeometry,
                            camera,
                            false
                    );

            case RAY_TRACING ->
                    new RasterRenderer(
                            device,
                            swapchain,
                            roomGeometry,
                            camera,
                            true
                    );
        };
    }
}