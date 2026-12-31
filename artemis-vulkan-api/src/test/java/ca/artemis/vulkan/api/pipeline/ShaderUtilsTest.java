package ca.artemis.vulkan.api.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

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

    @Test
    void expandsNestedRelativeIncludesBeforeCompilation() {
        Map<String, String> resources = Map.of(
            "shaders/common.glsl", "vec4 common() { return vec4(1.0); }\n",
            "shaders/detail/more.glsl", "vec4 more() { return common(); }\n"
        );
        String expanded = ShaderUtils.preprocessIncludes("shaders/main.frag", """
            #version 450
            #include "common.glsl"
            #include "detail/more.glsl"
            void main() {}
            """, path -> Optional.ofNullable(resources.get(path)));

        assertTrue(expanded.contains("vec4 common()"));
        assertTrue(expanded.contains("vec4 more()"));
        assertTrue(expanded.indexOf("vec4 common()") < expanded.indexOf("void main()"));
    }

    @Test
    void resolvesParentDirectoryIncludesInsideClasspath() {
        String expanded = ShaderUtils.preprocessIncludes("shaders/detail/main.frag",
            "#include \"../common.glsl\"\n",
            path -> Optional.of("vec4 common() { return vec4(1.0); }\n"));

        assertEquals("vec4 common() { return vec4(1.0); }\n", expanded);
    }

    @Test
    void rejectsMissingAndCyclicIncludes() {
        assertThrows(IllegalStateException.class, () -> ShaderUtils.preprocessIncludes("main.frag",
            "#include \"missing.glsl\"\n", path -> Optional.empty()));
        assertThrows(IllegalStateException.class, () -> ShaderUtils.preprocessIncludes("a.glsl",
            "#include \"a.glsl\"\n", path -> Optional.of("#include \"a.glsl\"\n")));
    }
}
