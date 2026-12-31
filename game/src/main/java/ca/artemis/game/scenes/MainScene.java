package ca.artemis.game.scenes;

import org.lwjgl.system.MemoryStack;

import ca.artemis.engine.render.entity.EntityRenderData;
import ca.artemis.engine.render.swapchain.SwapchainRenderData;
import ca.artemis.engine.render.post.PostRenderData;
import ca.artemis.engine.ArtemisEngine;
import ca.artemis.engine.scenes.Scene;
import ca.artemis.engine.vulkan.api.context.VulkanContext;
import ca.artemis.engine.render.scene.RenderWorld;
import ca.artemis.game.world.GpuWorld;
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
        boolean originalAssets = Boolean.parseBoolean(System.getProperty("artemis.originalAssets", "false"));
        RenderWorld world = originalAssets
            ? OriginalWorld.load(context.getDevice(), context.getMemoryAllocator(),
                context.getDevice().getGraphicsQueue(), context.getPhysicalDevice())
            : GpuWorld.load(context.getDevice(), context.getMemoryAllocator(),
                context.getDevice().getGraphicsQueue(), context.getPhysicalDevice());
        this.entityRenderData = new EntityRenderData(world, new Weather(), Zones.DATA, GpuWorld.COOKED_DIR,
            context, renderingEngine.getEntityRenderer(), engine.getKeyboard(), engine.getMouse(), engine.getWindow().getId());

        // hero control: WASD drives the character, camera follows behind (V toggles free-fly)
        if (world instanceof GpuWorld && !((GpuWorld) world).characters.entities.isEmpty() && !"false".equals(System.getProperty("artemis.heroControl", "true"))) {
            ca.artemis.game.world.SkinnedEntity heroEntity = ((GpuWorld) world).characters.entities.get(0);
            if (heroEntity.hero != null) {
                ((GpuWorld) world).characters.heroKeyboard = engine.getKeyboard();
                ((GpuWorld) world).characters.heroCamYaw = () -> entityRenderData.getCamera().yaw;
                entityRenderData.followX = () -> heroEntity.hero.posX;
                entityRenderData.followY = () -> heroEntity.hero.posY;
                entityRenderData.followZ = () -> heroEntity.hero.posZ;
                entityRenderData.followMode = true;
                entityRenderData.getCamera().suppressMovement = true;
                // sensible third-person starting angles (spawn camera looks steeply down otherwise)
                entityRenderData.getCamera().yaw = 0f;
                entityRenderData.getCamera().pitch = (float) Math.toRadians(-12.0);
            }
        }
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
