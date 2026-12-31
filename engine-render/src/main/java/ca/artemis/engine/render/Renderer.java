package ca.artemis.engine.render;

import java.util.List;

import org.lwjgl.system.MemoryStack;

import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.vulkan.api.framebuffer.RenderPass;
import ca.artemis.vulkan.api.synchronization.VulkanFence;
import ca.artemis.vulkan.api.synchronization.VulkanSemaphore;
import ca.artemis.engine.render.vulkan.ShaderProgram;

public abstract class Renderer<T extends RenderData, F extends ca.artemis.vulkan.api.lifecycle.NativeResource, P extends ShaderProgram> implements AutoCloseable {
    
    protected final VulkanContext context;
    protected T renderData;

    protected RenderPass renderPass;
    protected F framebufferObject;
    protected P shaderProgram;

    protected List<VulkanSemaphore> waitSemaphores;
    protected List<VulkanSemaphore> signalSemaphores;
    protected List<VulkanFence> inFlightFences;

    protected Renderer(VulkanContext context, List<VulkanSemaphore> waitSemaphores) {
        this.context = context;
        this.renderPass = createRenderPass();
        this.framebufferObject = createFramebufferObject();
        this.shaderProgram = createShaderProgram();

        this.waitSemaphores = waitSemaphores;
        createSynchronizationObjects();
    }

    @Override
    public void close() throws Exception {
        for(VulkanFence inFlightFence : inFlightFences) {
            inFlightFence.close();
        }

        for(VulkanSemaphore signalSemaphore : signalSemaphores) {
            signalSemaphore.close();
        }

        shaderProgram.close();
        framebufferObject.close();
        renderPass.close();
    }

    protected abstract RenderPass createRenderPass();
    protected abstract P createShaderProgram();
    protected abstract F createFramebufferObject();
    protected abstract void createSynchronizationObjects();

    public abstract void render(MemoryStack stack, VulkanContext context);

    public void regenerate() {
        framebufferObject.close();
        renderPass.close();

        this.renderPass = createRenderPass();
        this.framebufferObject = createFramebufferObject();

        this.shaderProgram.regenerateGraphicsPipeline(context.getDevice(), renderPass);
    }

    public T getRenderData() {
        return renderData;
    }

    public void setRenderData(T renderData) { //TODO: do we want to set render data?
        this.renderData = renderData;
    }

    public RenderPass getRenderPass() {
        return renderPass;
    }

    public P getShaderProgram() {
        return shaderProgram;
    }

    public F getFramebufferObject() {
        return framebufferObject;
    }

    public List<VulkanSemaphore> getSignalSemaphores() {
        return signalSemaphores;
    }

    public List<VulkanFence> getinFlightFences() {
        return inFlightFences;
    }
}
