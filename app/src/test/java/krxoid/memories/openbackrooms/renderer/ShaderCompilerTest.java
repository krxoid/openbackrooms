
package krxoid.memories.openbackrooms.renderer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.util.shaderc.Shaderc.*;

class ShaderCompilerTest {

    @Test
    void compilesRayTracingShaders() {
        byte[] raygen = ShaderCompiler.compileResource(
                "/shaders/raygen.rgen",
                shaderc_glsl_raygen_shader
        );

        byte[] miss = ShaderCompiler.compileResource(
                "/shaders/miss.rmiss",
                shaderc_glsl_miss_shader
        );

        byte[] closestHit = ShaderCompiler.compileResource(
                "/shaders/closesthit.rchit",
                shaderc_glsl_closesthit_shader
        );

        assertTrue(raygen.length > 0);
        assertTrue(miss.length > 0);
        assertTrue(closestHit.length > 0);
    }
}
