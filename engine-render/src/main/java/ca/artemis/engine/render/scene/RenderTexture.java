package ca.artemis.engine.render.scene;

import ca.artemis.engine.vulkan.api.memory.VulkanImageView;

/** Texture image exposed to renderer descriptor creation. */
public interface RenderTexture {

    VulkanImageView getView();

    default VulkanImageView getView2() { return getView(); }
    default VulkanImageView getView3() { return getView(); }
    default VulkanImageView getView4() { return getView(); }
}
