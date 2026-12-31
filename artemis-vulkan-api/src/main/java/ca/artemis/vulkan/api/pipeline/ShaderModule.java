package ca.artemis.vulkan.api.pipeline;

import java.nio.LongBuffer;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.pipeline.ShaderUtils.ShaderStageKind;
import ca.artemis.vulkan.api.pipeline.ShaderUtils.Spirv;

/**
 * Vulkan shader module created from runtime-compiled GLSL.
 * <p>
 * The shaderc compilation result is released as soon as Vulkan has copied the bytecode during module creation; it is
 * not retained for the lifetime of the module.
 */
public class ShaderModule extends NativeResource {

    private final VulkanDevice device;
    private final long handle;
    private final ShaderStageKind shaderStageKind;

    /**
     * Compiles a classpath shader resource and creates a Vulkan shader module.
     *
     * @param device logical device used for module creation
     * @param path classpath resource path of the GLSL source
     * @param shaderStageKind shader stage represented by the source
     * @throws ca.artemis.vulkan.api.error.VulkanException if Vulkan module creation fails
     * @throws IllegalStateException if compilation fails
     * @throws java.io.UncheckedIOException if the resource cannot be read
     */
    public ShaderModule(VulkanDevice device, String path, ShaderStageKind shaderStageKind) {
        this.device = Objects.requireNonNull(device, "device");
        Spirv spirv = ShaderUtils.compileShaderFile(path, shaderStageKind);
        try {
            this.handle = createHandle(device, spirv);
        } finally {
            spirv.close();
        }
        this.shaderStageKind = shaderStageKind;
    }

    /**
     * Destroys the shader module. It must not be referenced by pipelines or pipeline creation after closure.
     */
    @Override
    protected void closeResource() {
        VK11.vkDestroyShaderModule(device.getHandle(), handle, null);
    }

    private long createHandle(VulkanDevice device, Spirv spirv) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            VkShaderModuleCreateInfo pCreateInfo = VkShaderModuleCreateInfo.calloc(stack)
                .sType(VK11.VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO)
                .pCode(spirv.getBytecode());

            LongBuffer pShaderModule = stack.callocLong(1);
            int result = VK11.vkCreateShaderModule(device.getHandle(), pCreateInfo, null, pShaderModule);
            VulkanResult.check(result, "create shader module");

            return pShaderModule.get(0);
        }
    }

    public ShaderStageKind getShaderStageKind() {
        requireOpen();
        return shaderStageKind;
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }
}
