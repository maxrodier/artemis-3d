package ca.artemis.engine.render.post;

import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.vulkan.api.framebuffer.FramebufferObject;

/** Single-pass FXAA. */
class FxaaAntiAliasing extends SpatialAntiAliasing {

    FxaaAntiAliasing(VulkanContext context) {
        super(context);
    }

    @Override
    protected void createPasses(FramebufferObject input, FramebufferObject output) {
        addPass(outputRenderPass, output, "shaders/aa/fullscreen.vert", "shaders/aa/fxaa.frag", input::getImageView);
    }
}
