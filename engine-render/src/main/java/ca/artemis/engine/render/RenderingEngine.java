package ca.artemis.engine.render;

public abstract class RenderingEngine implements AutoCloseable {
    
    public static final int MAX_FRAMES_IN_FLIGHT = ca.artemis.engine.vulkan.api.context.VulkanContext.MAX_FRAMES_IN_FLIGHT;
}
