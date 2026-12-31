package ca.artemis.vulkan.api.pipeline;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import ca.artemis.vulkan.api.pipeline.ShaderUtils.ShaderStageKind;
import ca.artemis.vulkan.api.pipeline.ShaderUtils.Spirv;

class ShaderUtilsTest {

    @Test
    void compilesValidGlslVertexShader() {
        Spirv spirv = ShaderUtils.compileShader("test.vert", """
            #version 450
            void main() {
                gl_Position = vec4(0.0);
            }
            """, ShaderStageKind.VERTEX_SHADER);
        try {
            assertTrue(spirv.getBytecode().remaining() > 0);
            assertTrue(spirv.getBytecode().remaining() % 4 == 0);
        } finally {
            spirv.close();
        }
    }

    @Test
    void rejectsInvalidGlslWithoutLeakingCompiler() {
        assertThrows(IllegalStateException.class, () -> ShaderUtils.compileShader("broken.vert", """
            #version 450
            void main() {
                this is not valid glsl
            }
            """, ShaderStageKind.VERTEX_SHADER));
    }
}
