
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.stb.STBImage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;

import static org.lwjgl.stb.STBImage.STBI_rgb_alpha;

public final class TextureImage implements AutoCloseable {

    private final int width;
    private final int height;
    private final ByteBuffer pixels;

    private TextureImage(int width, int height, ByteBuffer pixels) {
        this.width = width;
        this.height = height;
        this.pixels = pixels;
    }

    public static TextureImage load(String resourcePath) {
        ByteBuffer encoded = null;
        ByteBuffer decoded = null;

        try (InputStream stream =
                     TextureImage.class.getResourceAsStream(resourcePath)) {

            if (stream == null) {
                throw new IllegalArgumentException(
                        "Texture resource not found: " + resourcePath
                );
            }

            byte[] bytes = stream.readAllBytes();

            encoded = MemoryUtil.memAlloc(bytes.length);
            encoded.put(bytes).flip();

            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer widthBuffer = stack.mallocInt(1);
                IntBuffer heightBuffer = stack.mallocInt(1);
                IntBuffer channelsBuffer = stack.mallocInt(1);

                decoded = STBImage.stbi_load_from_memory(
                        encoded,
                        widthBuffer,
                        heightBuffer,
                        channelsBuffer,
                        STBI_rgb_alpha
                );

                if (decoded == null) {
                    throw new IllegalStateException(
                            "Failed to load texture " + resourcePath
                                    + ": " + STBImage.stbi_failure_reason()
                    );
                }

                return new TextureImage(
                        widthBuffer.get(0),
                        heightBuffer.get(0),
                        decoded
                );
            }

        } catch (IOException exception) {
            if (decoded != null) {
                STBImage.stbi_image_free(decoded);
            }

            throw new IllegalStateException(
                    "Could not read texture: " + resourcePath,
                    exception
            );
        } catch (RuntimeException exception) {
            if (decoded != null) {
                STBImage.stbi_image_free(decoded);
            }

            throw exception;
        } finally {
            if (encoded != null) {
                MemoryUtil.memFree(encoded);
            }
        }
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public ByteBuffer pixels() {
        return pixels;
    }

    @Override
    public void close() {
        STBImage.stbi_image_free(pixels);
    }
}
