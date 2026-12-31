package ca.artemis.vulkan.api.pipeline;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VK11;

import ca.artemis.vulkan.api.lifecycle.NativeResource;

/**
 * Runtime GLSL-to-SPIR-V compilation helpers backed by shaderc.
 * <p>
 * Compilation uses the shader's entry point {@code main}. Compiler and result resources are released on both success
 * and failure paths according to their ownership rules.
 */
public class ShaderUtils {

    /**
     * Loads a UTF-8 classpath shader resource and compiles it to SPIR-V.
     *
     * @param path classpath resource path
     * @param shaderStageKind shader stage represented by the source
     * @return compiled SPIR-V result owning the shaderc result handle
     * @throws java.io.UncheckedIOException if the resource cannot be read
     * @throws IllegalStateException if compilation fails
     */
    public static Spirv compileShaderFile(String path, ShaderStageKind shaderStageKind) {
        try(InputStream inputStream = ClassLoader.getSystemResourceAsStream(path)) {
            if(inputStream == null) {
                throw new IOException("Shader resource not found: " + path);
            }
            String source = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
            return compileShader(path, source, shaderStageKind);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read shader resource: " + path, e);
        }
    }

    /**
     * Compiles GLSL source text to SPIR-V.
     *
     * @param path logical source path used in compiler diagnostics
     * @param source GLSL source text
     * @param shaderStageKind shader stage represented by the source
     * @return compiled SPIR-V result owning the shaderc result handle
     * @throws IllegalStateException if compiler creation or compilation fails
     */
    public static Spirv compileShader(String path, String source, ShaderStageKind shaderStageKind) {
        long compiler = Shaderc.shaderc_compiler_initialize();
        if(compiler == MemoryUtil.NULL) {
            throw new IllegalStateException("Failed to create shader compiler");
        }

        try {
            long result = Shaderc.shaderc_compile_into_spv(compiler, source, shaderStageKind.getKind(), path, "main", MemoryUtil.NULL);
            if(result == MemoryUtil.NULL) {
                throw new IllegalStateException("Failed to compile shader " + path + " into SPIR-V");
            }

            boolean success = false;
            try {
                int status = Shaderc.shaderc_result_get_compilation_status(result);
                if(status != Shaderc.shaderc_compilation_status_success) {
                    throw new IllegalStateException("Failed to compile shader " + path + " into SPIR-V:\n" + Shaderc.shaderc_result_get_error_message(result));
                }

                Spirv spirv = new Spirv(result, Shaderc.shaderc_result_get_bytes(result), shaderStageKind);
                success = true;
                return spirv;
            } finally {
                if(!success) {
                    Shaderc.shaderc_result_release(result);
                }
            }
        } finally {
            Shaderc.shaderc_compiler_release(compiler);
        }
    }

    /**
     * Supported shader stages and their Vulkan/shaderc constants.
     */
    public enum ShaderStageKind {

        VERTEX_SHADER(VK11.VK_SHADER_STAGE_VERTEX_BIT, Shaderc.shaderc_glsl_vertex_shader),
        GEOMETRY_SHADER(VK11.VK_SHADER_STAGE_GEOMETRY_BIT, Shaderc.shaderc_glsl_geometry_shader),
        FRAGMENT_SHADER(VK11.VK_SHADER_STAGE_FRAGMENT_BIT, Shaderc.shaderc_glsl_fragment_shader);

        private final int stage;
        private final int kind;

        ShaderStageKind(int stage, int kind) {
            this.stage = stage;
            this.kind = kind;
        }

        public int getStage() {
            return stage;
        }

        public int getKind() {
            return kind;
        }
    }

    /**
     * Compiled SPIR-V bytecode and its shaderc result ownership handle.
     * <p>
     * Close the result when it is no longer needed. Shader-module creation releases the
     * result after Vulkan copies the bytecode.
     */
    public static final class Spirv extends NativeResource {

        private final long handle;
        private final ByteBuffer bytecode;
        private final ShaderStageKind shaderStageKind;

        public Spirv(long handle, ByteBuffer bytecode, ShaderStageKind shaderStageKind) {
            this.handle = handle;
            this.bytecode = bytecode;
            this.shaderStageKind = shaderStageKind;
        }

        public ByteBuffer getBytecode() {
            requireOpen();
            return bytecode;
        }

        public ShaderStageKind getShaderStageKind() {
            requireOpen();
            return shaderStageKind;
        }

        /**
         * Releases the shaderc compilation result. The bytecode must not be used after closure.
         */
        @Override
        protected void closeResource() {
            Shaderc.shaderc_result_release(handle);
        }
    }
}
