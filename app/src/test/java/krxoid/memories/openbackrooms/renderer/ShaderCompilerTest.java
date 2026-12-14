package krxoid.memories.openbackrooms.renderer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

import static org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_closesthit_shader;

class ShaderCompilerTest {

    @Test
    void closestHitShaderCompilesToValidSpirv() {
        byte[] bytecode = assertDoesNotThrow(
                () -> ShaderCompiler.compileResource(
                        "/shaders/closesthit.rchit",
                        shaderc_glsl_closesthit_shader
                )
        );

        assertNotNull(bytecode);
        assertTrue(bytecode.length > 0);
        assertEquals(0, bytecode.length % Integer.BYTES);
    }
}
