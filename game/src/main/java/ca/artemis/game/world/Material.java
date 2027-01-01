package ca.artemis.game.world;

import ca.artemis.engine.render.scene.RenderTexture;
import ca.artemis.vulkan.api.memory.VulkanImage;
import ca.artemis.vulkan.api.memory.VulkanImageView;

/** An uploaded texture plus the sampling-relevant material flags from the original xshmat data. */
public class Material implements RenderTexture {
    public String name;
    public VulkanImage image;
    public VulkanImageView view;
    // Optional original diffuse-graph inputs: detail A, color B, detail B.
    // Null views fall back to the primary view for descriptor creation.
    public VulkanImage image2;
    public VulkanImageView view2;
    public VulkanImage image3;
    public VulkanImageView view3;
    public VulkanImage image4;
    public VulkanImageView view4;
    /** colorA, detailA, colorB, detailB texture-coordinate scales. */
    public final float[] uvScales = new float[] {1f, 0f, 1f, 0f};
    /** bit 0 = vertex-alpha branch blend, bit 1 = detail A, bit 2 = detail B. */
    public int graphMode;
    public float maskRef;
    public boolean blend;
    /** Original blend mode 7 (brighten): forward additive rather than conventional alpha. */
    public boolean additive;
    /** Original shader requests hardware depth bias, usually for coplanar cloth/decal-like geometry. */
    public boolean useDepthBias;

    @Override
    public VulkanImageView getView() {
        return view;
    }

    @Override
    public VulkanImageView getView2() {
        return view2 != null ? view2 : view;
    }

    @Override
    public VulkanImageView getView3() {
        return view3 != null ? view3 : view;
    }

    @Override
    public VulkanImageView getView4() {
        return view4 != null ? view4 : view;
    }
}
