package ca.artemis.vulkan.api.context;

import java.util.Objects;

import org.lwjgl.glfw.GLFWVulkan;
import org.lwjgl.vulkan.VK11;

import ca.artemis.vulkan.api.commands.CommandPool;
import ca.artemis.vulkan.api.debug.VulkanObjectNamer;
import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.framebuffer.SurfaceSupportDetails;
import ca.artemis.vulkan.api.builder.SingleUseBuilder;

/**
 * Aggregate root for the engine-level Vulkan objects.
 * <p>
 * The context owns the instance, window surface, physical-device description, logical device, memory allocator,
 * surface support details, and primary command pool. Construction rolls back already-created objects if a later
 * initialization step fails. Objects are destroyed in reverse dependency order by {@link #close()}.
 * <p>
 * This type is not thread-safe. External synchronization is required if it is accessed from multiple threads.
 */
public class VulkanContext extends NativeResource {

    private final VulkanInstance instance;
    private final VulkanSurface surface;
    private final DeviceManager deviceManager;
    private final DeviceSelection deviceSelection;
    private final VulkanPhysicalDevice physicalDevice;
    private final VulkanDevice device;
    private final VulkanMemoryAllocator memoryAllocator;
    private final CommandPool commandPool;
    private final VulkanObjectNamer objectNamer;
    private SurfaceSupportDetails surfaceSupportDetails;

    /**
     * Creates the complete Vulkan context for a GLFW window using default configuration.
     *
     * @param windowHandle the native GLFW window handle used to create the presentation surface
     * @throws ca.artemis.vulkan.api.error.VulkanException if any Vulkan initialization step fails
     */
    public VulkanContext(long windowHandle) {
        this(windowHandle, VulkanContextConfiguration.builder().build());
    }

    /**
     * Creates the complete Vulkan context using explicit immutable configuration.
     *
     * @param windowHandle the native GLFW window handle used to create the presentation surface
     * @param configuration device, extension, feature, validation, and application metadata configuration
     * @throws ca.artemis.vulkan.api.error.VulkanException if any Vulkan initialization step fails
     */
    public VulkanContext(long windowHandle, VulkanContextConfiguration configuration) {
        initialize();
        Objects.requireNonNull(configuration, "configuration");

        VulkanInstance newInstance = null;
        VulkanSurface newSurface = null;
        DeviceManager newDeviceManager = null;
        VulkanDevice newDevice = null;
        VulkanMemoryAllocator newMemoryAllocator = null;
        CommandPool newCommandPool = null;
        SurfaceSupportDetails newSurfaceSupportDetails = null;
        try {
            newInstance = new VulkanInstance(
                configuration.getApplicationName(),
                configuration.getEngineName(),
                configuration.isValidationEnabled()
            );
            newSurface = new VulkanSurface(newInstance, windowHandle);
            newDeviceManager = new DeviceManager(newInstance, newSurface);
            DeviceSelection selectedDevice = newDeviceManager.selectPhysicalDevice(configuration);
            VulkanPhysicalDevice selectedPhysicalDevice = selectedDevice.getPhysicalDevice();
            newDevice = new VulkanDevice(selectedDevice);
            newMemoryAllocator = new VulkanMemoryAllocator(newInstance, selectedPhysicalDevice, newDevice);
            newCommandPool = new CommandPool(
                newDevice,
                selectedDevice.getGraphicsQueueFamilyIndex(),
                VK11.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT
            );
            newSurfaceSupportDetails = new SurfaceSupportDetails(selectedPhysicalDevice, newSurface, windowHandle);

            this.instance = newInstance;
            this.surface = newSurface;
            this.deviceManager = newDeviceManager;
            this.deviceSelection = selectedDevice;
            this.physicalDevice = selectedPhysicalDevice;
            this.device = newDevice;
            this.memoryAllocator = newMemoryAllocator;
            this.commandPool = newCommandPool;
            this.objectNamer = new VulkanObjectNamer(newDevice, configuration.isValidationEnabled());
            this.objectNamer.name(newCommandPool, "Primary graphics command pool");
            this.surfaceSupportDetails = newSurfaceSupportDetails;
        } catch(RuntimeException | Error e) {
            if(newSurfaceSupportDetails != null) {
                newSurfaceSupportDetails.close();
            }
            if(newCommandPool != null) {
                newCommandPool.close();
            }
            if(newMemoryAllocator != null) {
                newMemoryAllocator.close();
            }
            if(newDevice != null) {
                newDevice.close();
            }
            if(newDeviceManager != null) {
                newDeviceManager.close();
            }
            if(newSurface != null) {
                newSurface.close();
            }
            if(newInstance != null) {
                newInstance.close();
            }
            throw e;
        }
    }

    /**
     * Creates a fluent builder for a configured Vulkan context.
     *
     * @param windowHandle native GLFW window handle
     * @return a context builder
     */
    public static Builder builder(long windowHandle) {
        return new Builder(windowHandle);
    }

    /**
     * Destroys all owned Vulkan objects in reverse dependency order.
     * <p>
     * The caller must ensure the device is idle and that no resource derived from this context is still in use.
     */
    @Override
    protected void closeResource() {
        surfaceSupportDetails.close();
        commandPool.close();
        memoryAllocator.close();
        device.close();
        deviceManager.close();
        surface.close();
        instance.close();
    }

    /**
     * Re-queries surface capabilities, formats, extent, and present mode.
     * <p>
     * This only replaces the cached query data. Existing swapchains and frame-dependent resources must be recreated
     * separately in a coordinated manner.
     *
     * @param windowHandle the GLFW window handle used when framebuffer extent is required
     */
    public void updateSurfaceSupportDetails(long windowHandle) {
        requireOpen();
        adoptSurfaceSupportDetails(querySurfaceSupportDetails(windowHandle));
    }

    /**
     * Queries current surface support without replacing the context's active snapshot.
     * <p>
     * The caller owns the returned object and must either close it or transfer ownership to this context with
     * {@link #adoptSurfaceSupportDetails(SurfaceSupportDetails)}.
     *
     * @param windowHandle the GLFW window handle used when framebuffer extent is required
     * @return a newly owned immutable surface-support snapshot
     */
    public SurfaceSupportDetails querySurfaceSupportDetails(long windowHandle) {
        requireOpen();
        return new SurfaceSupportDetails(physicalDevice, surface, windowHandle);
    }

    /**
     * Replaces the active surface-support snapshot with a caller-owned snapshot.
     * <p>
     * Ownership of {@code updated} transfers to this context. The previous snapshot is closed after the replacement
     * has been installed.
     *
     * @param updated open snapshot previously created for this context's physical device and surface
     */
    public void adoptSurfaceSupportDetails(SurfaceSupportDetails updated) {
        requireOpen();
        Objects.requireNonNull(updated, "updated");
        if(updated.isClosed()) {
            throw new IllegalArgumentException("Surface support details must not be closed");
        }
        if(updated == surfaceSupportDetails) {
            return;
        }
        SurfaceSupportDetails previous = surfaceSupportDetails;
        surfaceSupportDetails = updated;
        previous.close();
    }

    public VulkanInstance getInstance() {
        requireOpen();
        return instance;
    }

    public VulkanSurface getSurface() {
        requireOpen();
        return surface;
    }

    public VulkanPhysicalDevice getPhysicalDevice() {
        requireOpen();
        return physicalDevice;
    }

    /**
     * Returns the immutable result used to create the logical device.
     *
     * @return physical-device, queue-family, extension, and feature selection
     */
    public DeviceSelection getDeviceSelection() {
        requireOpen();
        return deviceSelection;
    }

    public VulkanDevice getDevice() {
        requireOpen();
        return device;
    }

    public VulkanMemoryAllocator getMemoryAllocator() {
        requireOpen();
        return memoryAllocator;
    }

    public SurfaceSupportDetails getSurfaceSupportDetails() {
        requireOpen();
        return surfaceSupportDetails;
    }

    public CommandPool getCommandPool() {
        requireOpen();
        return commandPool;
    }

    /**
     * Returns the debug object namer associated with this context.
     * <p>
     * The namer is always available; it is a no-op when validation/debug-utils support is disabled.
     */
    public VulkanObjectNamer getObjectNamer() {
        requireOpen();
        return objectNamer;
    }

    private void initialize() {
        if(!GLFWVulkan.glfwVulkanSupported()) {
            throw new IllegalStateException("Cannot find a compatible Vulkan installable client driver");
        }
    }

    /**
     * Fluent builder for a configured windowed Vulkan context.
     */
    public static final class Builder extends SingleUseBuilder {

        private final long windowHandle;
        private final VulkanContextConfiguration.Builder configuration = VulkanContextConfiguration.builder();

        private Builder(long windowHandle) {
            if(windowHandle == 0) {
                throw new IllegalArgumentException("Window handle must not be zero");
            }
            this.windowHandle = windowHandle;
        }

        public Builder applicationName(String applicationName) {
            validateNotConsumed();
            configuration.applicationName(applicationName);
            return this;
        }

        public Builder engineName(String engineName) {
            validateNotConsumed();
            configuration.engineName(engineName);
            return this;
        }

        public Builder validationEnabled(boolean validationEnabled) {
            validateNotConsumed();
            configuration.validationEnabled(validationEnabled);
            return this;
        }

        public Builder requireDeviceExtension(String extensionName) {
            validateNotConsumed();
            configuration.requireDeviceExtension(extensionName);
            return this;
        }

        public Builder optionalDeviceExtension(String extensionName) {
            validateNotConsumed();
            configuration.optionalDeviceExtension(extensionName);
            return this;
        }

        public Builder requireDeviceFeature(VulkanDeviceFeatureRequirement featureRequirement) {
            validateNotConsumed();
            configuration.requireDeviceFeature(featureRequirement);
            return this;
        }

        public Builder preferredDeviceType(int preferredDeviceType) {
            validateNotConsumed();
            configuration.preferredDeviceType(preferredDeviceType);
            return this;
        }

        public Builder requiredDeviceName(String requiredDeviceName) {
            validateNotConsumed();
            configuration.requiredDeviceName(requiredDeviceName);
            return this;
        }

        /**
         * Builds the immutable configuration without creating Vulkan objects.
         *
         * @return immutable context configuration
         */
        public VulkanContextConfiguration buildConfiguration() {
            consume();
            return configuration.build();
        }

        /**
         * Creates the configured Vulkan context.
         *
         * @return initialized Vulkan context
         */
        public VulkanContext build() {
            consume();
            return new VulkanContext(windowHandle, configuration.build());
        }
    }
}
