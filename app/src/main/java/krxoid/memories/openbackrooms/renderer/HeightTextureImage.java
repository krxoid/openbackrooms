
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.system.MemoryUtil;
import org.lwjgl.stb.STBImage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ShortBuffer;
import java.nio.IntBuffer;

import org.lwjgl.system.MemoryStack;

public final class HeightTextureImage implements AutoCloseable {

    private final int width;
    private final int height;
    private final ShortBuffer pixels;

    private HeightTextureImage(
            int width,
            int height,
            ShortBuffer pixels
    ) {
        this.width = width;
        this.height = height;
        this.pixels = pixels;
    }

    public static HeightTextureImage load(String resourcePath) {
        ByteBuffer encoded = null;
        ShortBuffer decoded = null;
        ShortBuffer pixels = null;

        try (InputStream stream =
                     HeightTextureImage.class.getResourceAsStream(resourcePath)) {

            if (stream == null) {
                throw new IllegalArgumentException(
                        "Height texture not found: " + resourcePath
                );
            }

            byte[] bytes = stream.readAllBytes();

            encoded = MemoryUtil.memAlloc(bytes.length);
            encoded.put(bytes).flip();

            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer widthBuffer = stack.mallocInt(1);
                IntBuffer heightBuffer = stack.mallocInt(1);
                IntBuffer channelsBuffer = stack.mallocInt(1);

                // Decode to 16-bit RGB so grayscale and RGB sources
                // follow the same explicit luminance conversion.
                decoded = STBImage.stbi_load_16_from_memory(
                        encoded,
                        widthBuffer,
                        heightBuffer,
                        channelsBuffer,
                        3
                );

                if (decoded == null) {
                    throw new IllegalStateException(
                            "Failed to decode height texture "
                                    + resourcePath + ": "
                                    + STBImage.stbi_failure_reason()
                    );
                }

                int width = widthBuffer.get(0);
                int height = heightBuffer.get(0);

                pixels = MemoryUtil.memAllocShort(width * height);

                for (int i = 0; i < width * height; i++) {
                    int red = decoded.get(i * 3) & 0xFFFF;
                    int green = decoded.get(i * 3 + 1) & 0xFFFF;
                    int blue = decoded.get(i * 3 + 2) & 0xFFFF;

                    // Rec. 709 luminance, retaining 16-bit precision.
                    int luminance = (int) (
                            (red * 13933L
                                    + green * 46871L
                                    + blue * 4732L
                                    + 32768L) >> 16
                    );

                    pixels.put((short) luminance);
                }

                pixels.flip();

                HeightTextureImage result =
                        new HeightTextureImage(width, height, pixels);

                pixels = null;
                return result;
            }

        } catch (IOException exception) {
            throw new IllegalStateException(
                    "Could not read height texture: " + resourcePath,
                    exception
            );
        } finally {
            if (decoded != null) {
                STBImage.stbi_image_free(decoded);
            }

            if (encoded != null) {
                MemoryUtil.memFree(encoded);
            }

            if (pixels != null) {
                MemoryUtil.memFree(pixels);
            }
        }
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public ShortBuffer pixels() {
        return pixels;
    }

    @Override
    public void close() {
        MemoryUtil.memFree(pixels);
    }
}
