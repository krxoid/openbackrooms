
package krxoid.memories.openbackrooms.renderer;

import org.lwjgl.util.shaderc.Shaderc;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public final class ShaderCompiler {

    private static final int CACHE_FORMAT_VERSION = 1;

    private static final int TARGET_ENVIRONMENT =
            Shaderc.shaderc_target_env_vulkan;

    private static final int TARGET_ENVIRONMENT_VERSION =
            Shaderc.shaderc_env_version_vulkan_1_2;

    private static final int TARGET_SPIRV_VERSION =
            Shaderc.shaderc_spirv_version_1_5;

    private static final String COMPILER_VERSION = "LWJGL-3.4.3";

    private static final Path CACHE_DIRECTORY = Path.of(
            System.getProperty("user.home"),
            ".openbackrooms",
            "cache",
            "shaders"
    );

    private ShaderCompiler() {
    }

    public static byte[] compileResource(
            String resourcePath,
            int shaderKind
    ) {
        if (resourcePath == null || resourcePath.isBlank()) {
            throw new IllegalArgumentException(
                    "Shader resource path is required"
            );
        }

        String source = loadSource(resourcePath);

        String cacheKey = createCacheKey(
                source,
                shaderKind,
                resourcePath
        );

        Path cacheFile = CACHE_DIRECTORY.resolve(cacheKey + ".spv");

        byte[] cached = readCache(cacheFile);

        if (cached != null) {
            return cached;
        }

        byte[] compiled = compile(
                source,
                shaderKind,
                resourcePath
        );

        writeCache(cacheFile, compiled);

        return compiled;
    }

    private static String loadSource(String resourcePath) {
        try (InputStream stream =
                     ShaderCompiler.class.getResourceAsStream(resourcePath)) {

            if (stream == null) {
                throw new IllegalStateException(
                        "Shader source not found: " + resourcePath
                );
            }

            return new String(
                    stream.readAllBytes(),
                    StandardCharsets.UTF_8
            );

        } catch (IOException exception) {
            throw new IllegalStateException(
                    "Failed to read shader: " + resourcePath,
                    exception
            );
        }
    }

    private static byte[] compile(
            String source,
            int shaderKind,
            String resourcePath
    ) {
        long compiler = Shaderc.shaderc_compiler_initialize();

        if (compiler == 0) {
            throw new IllegalStateException(
                    "Failed to initialize Shaderc compiler"
            );
        }

        long options = 0;
        long result = 0;

        try {
            options = Shaderc.shaderc_compile_options_initialize();

            if (options == 0) {
                throw new IllegalStateException(
                        "Failed to initialize Shaderc options"
                );
            }

            Shaderc.shaderc_compile_options_set_target_env(
                    options,
                    TARGET_ENVIRONMENT,
                    TARGET_ENVIRONMENT_VERSION
            );

            Shaderc.shaderc_compile_options_set_target_spirv(
                    options,
                    TARGET_SPIRV_VERSION
            );

            result = Shaderc.shaderc_compile_into_spv(
                    compiler,
                    source,
                    shaderKind,
                    resourcePath,
                    "main",
                    options
            );

            if (result == 0) {
                throw new IllegalStateException(
                        "Shaderc compilation returned no result"
                );
            }

            int status =
                    Shaderc.shaderc_result_get_compilation_status(result);

            if (status != Shaderc.shaderc_compilation_status_success) {
                String error = Shaderc.shaderc_result_get_error_message(
                        result
                );

                throw new IllegalStateException(
                        "Shader compilation failed for "
                                + resourcePath
                                + ":\n"
                                + error
                );
            }

            ByteBuffer bytecode =
                    Shaderc.shaderc_result_get_bytes(result);

            byte[] compiled = new byte[bytecode.remaining()];
            bytecode.get(compiled);

            validateSpirv(compiled, resourcePath);

            return compiled;

        } finally {
            if (result != 0) {
                Shaderc.shaderc_result_release(result);
            }

            if (options != 0) {
                Shaderc.shaderc_compile_options_release(options);
            }

            Shaderc.shaderc_compiler_release(compiler);
        }
    }

    private static String createCacheKey(
            String source,
            int shaderKind,
            String resourcePath
    ) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");

            String configuration =
                    CACHE_FORMAT_VERSION + "|"
                            + COMPILER_VERSION + "|"
                            + TARGET_ENVIRONMENT + "|"
                            + TARGET_ENVIRONMENT_VERSION + "|"
                            + TARGET_SPIRV_VERSION + "|"
                            + shaderKind + "|"
                            + resourcePath + "|main";

            digest.update(configuration.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(source.getBytes(StandardCharsets.UTF_8));

            byte[] hash = digest.digest();

            StringBuilder hex = new StringBuilder(hash.length * 2);

            for (byte value : hash) {
                hex.append(String.format("%02x", value & 0xff));
            }

            return hex.toString();

        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(
                    "SHA-256 is unavailable",
                    exception
            );
        }
    }

    private static byte[] readCache(Path cacheFile) {
        if (!Files.isRegularFile(cacheFile)) {
            return null;
        }

        try {
            byte[] bytes = Files.readAllBytes(cacheFile);
            validateSpirv(bytes, cacheFile.toString());
            return bytes;

        } catch (IOException | IllegalStateException exception) {
            try {
                Files.deleteIfExists(cacheFile);
            } catch (IOException ignored) {
                // A failed cache deletion must not prevent recompilation.
            }

            return null;
        }
    }

    private static void writeCache(
            Path cacheFile,
            byte[] bytecode
    ) {
        try {
            Files.createDirectories(CACHE_DIRECTORY);

            Path temporaryFile = Files.createTempFile(
                    CACHE_DIRECTORY,
                    "shader-",
                    ".tmp"
            );

            try {
                Files.write(temporaryFile, bytecode);

                try {
                    Files.move(
                            temporaryFile,
                            cacheFile,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING
                    );
                } catch (AtomicMoveNotSupportedException exception) {
                    Files.move(
                            temporaryFile,
                            cacheFile,
                            StandardCopyOption.REPLACE_EXISTING
                    );
                }

            } finally {
                Files.deleteIfExists(temporaryFile);
            }

        } catch (IOException exception) {
            // Compilation succeeded. A cache failure should not stop rendering.
            System.err.println(
                    "Could not write shader cache: " + exception.getMessage()
            );
        }
    }

    private static void validateSpirv(
            byte[] bytecode,
            String source
    ) {
        if (bytecode == null ||
                bytecode.length < Integer.BYTES ||
                bytecode.length % Integer.BYTES != 0) {
            throw new IllegalStateException(
                    "Invalid SPIR-V bytecode: " + source
            );
        }

        int magic = ByteBuffer.wrap(bytecode)
                .order(ByteOrder.LITTLE_ENDIAN)
                .getInt();

        if (magic != 0x07230203) {
            throw new IllegalStateException(
                    "Invalid SPIR-V magic number: " + source
            );
        }
    }
}
