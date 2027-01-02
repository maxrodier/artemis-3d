package ca.artemis.engine;

import ca.artemis.engine.core.Keyboard;
import ca.artemis.engine.core.Mouse;
import ca.artemis.engine.core.Window;
import ca.artemis.engine.render.debug.VkDebug;
import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.vulkan.api.context.VulkanDeviceFeatureRequirement;

public class ArtemisEngine implements AutoCloseable {
    
    private static ArtemisEngine currentInstance;

    private final Window window;
    private final Keyboard keyboard;
    private final Mouse mouse;

    private final VulkanContext context;

    protected ArtemisEngine(Builder builder) {
        this.window = builder.window;
        this.keyboard = builder.keyboard;
        this.mouse = builder.mouse;

        this.context = VulkanContext.builder(window.getId())
            .applicationName("Artemis 3D")
            .engineName("Artemis 3D Engine")
            .validationEnabled(Boolean.getBoolean("artemis.vulkan.validation"))
            .requireDeviceFeature(VulkanDeviceFeatureRequirement.of(
                "sampled image array dynamic indexing",
                features -> features.shaderSampledImageArrayDynamicIndexing(),
                features -> features.shaderSampledImageArrayDynamicIndexing(true)))
            .requireDeviceFeature(VulkanDeviceFeatureRequirement.of(
                "depth clamp",
                features -> features.depthClamp(),
                features -> features.depthClamp(true)))
            .build();
        VkDebug.setEnabled(context.getInstance().isDebugUtilsEnabled());
    }

    @Override
    public void close() throws Exception {
        System.out.println("Closing Engine resources...");
        try {
            context.close();
        } finally {
            window.close();
        }
    }

    public void update() {
        keyboard.update();
        mouse.update();
        window.update();
    }

    public Window getWindow() {
        return window;
    }

    public Keyboard getKeyboard() {
        return keyboard;
    }

    public Mouse getMouse() {
        return mouse;
    }

    public VulkanContext getContext() {
        return context;
    }

    public static ArtemisEngine instance() {
        if(currentInstance == null) {
            currentInstance = new Builder().build();
        }

        return currentInstance;
    }

    protected static class Builder {

        private Window window;
        private Keyboard keyboard;
        private Mouse mouse;

        public ArtemisEngine build() {
            int w = Integer.parseInt(System.getProperty("artemis.width", "1920"));
            int h = Integer.parseInt(System.getProperty("artemis.height", "1080"));
            this.window = new Window.Builder(w, h, "Artemis").build();
            this.keyboard = new Keyboard.Builder(window).build();
            this.mouse = new Mouse.Builder(window).build(); 

            return new ArtemisEngine(this);
        }
    }
}
