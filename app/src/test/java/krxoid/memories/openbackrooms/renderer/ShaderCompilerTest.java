package krxoid.memories.openbackrooms.renderer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

import static org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_closesthit_shader;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_fragment_shader;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_miss_shader;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_raygen_shader;

class ShaderCompilerTest {

    private static void assertCompiles(String resource, int kind) {
        byte[] bytecode = assertDoesNotThrow(
                () -> ShaderCompiler.compileResource(resource, kind)
        );

        assertNotNull(bytecode);
        assertTrue(bytecode.length > 0);
        assertEquals(0, bytecode.length % Integer.BYTES);
    }

    @Test
    void closestHitShaderCompilesToValidSpirv() {
        assertCompiles(
                "/shaders/closesthit.rchit",
                shaderc_glsl_closesthit_shader
        );
    }

    @Test
    void rayGenerationShaderCompilesToValidSpirv() {
        assertCompiles(
                "/shaders/raygen.rgen",
                shaderc_glsl_raygen_shader
        );
    }

    @Test
    void missShaderCompilesToValidSpirv() {
        assertCompiles(
                "/shaders/miss.rmiss",
                shaderc_glsl_miss_shader
        );
    }

    @Test
    void shadowMissShaderCompilesToValidSpirv() {
        assertCompiles(
                "/shaders/shadow_miss.rmiss",
                shaderc_glsl_miss_shader
        );
    }

    @Test
    void presentationShaderCompilesToValidSpirv() {
        assertCompiles(
                "/shaders/fullscreen.frag",
                shaderc_glsl_fragment_shader
        );
    }
}
