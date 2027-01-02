package ca.artemis.game.scenes;

import org.lwjgl.system.MemoryStack;

import ca.artemis.engine.render.entity.EntityRenderData;
import ca.artemis.engine.render.swapchain.SwapchainRenderData;
import ca.artemis.engine.render.post.PostRenderData;
import ca.artemis.engine.ArtemisEngine;
import ca.artemis.engine.scenes.Scene;
import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.engine.render.scene.RenderWorld;
import ca.artemis.game.world.OriginalWorld;
import ca.artemis.game.world.Weather;
import ca.artemis.game.world.Zones;
import ca.artemis.engine.render.ArtemisRenderingEngine;

public class MainScene extends Scene {

    private final ArtemisRenderingEngine lowPolyRenderingEngine;

    private final EntityRenderData entityRenderData;
    private final PostRenderData postRenderData;
    private final SwapchainRenderData swapchainRenderData;

    public MainScene(ArtemisEngine engine, ArtemisRenderingEngine renderingEngine) {
        this.lowPolyRenderingEngine = renderingEngine;

        VulkanContext context = engine.getContext();
        RenderWorld world = OriginalWorld.load(context.getDevice(), context.getMemoryAllocator(),
            context.getDevice().getGraphicsQueue(), context.getPhysicalDevice());
        this.entityRenderData = new EntityRenderData(world, new Weather(), Zones.DATA,
            context, renderingEngine.getEntityRenderer(), engine.getKeyboard(), engine.getMouse(), engine.getWindow().getId());

        this.postRenderData = new PostRenderData(context, renderingEngine.getEntityRenderer(), renderingEngine.getPostRenderer());
        this.swapchainRenderData = new SwapchainRenderData(context, renderingEngine.getSwapchainRenderer());
    }

    public void init() {
        lowPolyRenderingEngine.getEntityRenderer().setRenderData(entityRenderData);
        lowPolyRenderingEngine.getPostRenderer().setRenderData(postRenderData);
        lowPolyRenderingEngine.getSwapchainRenderer().setRenderData(swapchainRenderData);
    }

    @Override
    public void update(MemoryStack stack, float delta) {
        entityRenderData.setFrameSeconds(delta);
        entityRenderData.update(stack);
        postRenderData.update(stack);
        swapchainRenderData.update(stack);
    }

    @Override
    public void close() throws Exception {
        swapchainRenderData.close();
        postRenderData.close();
        entityRenderData.close();
    }
}
