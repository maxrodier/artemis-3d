package ca.artemis.vulkan.api.context;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.lwjgl.vulkan.KHRSwapchain;
import ca.artemis.vulkan.api.builder.SingleUseBuilder;

/**
 * Immutable configuration used to create a windowed Vulkan context.
 * <p>
 * The swapchain extension is required by default because this context always creates a window surface. Additional
 * required extensions disqualify devices that do not support them; optional extensions are enabled only when present.
 * Feature requirements are validated during device selection and explicitly enabled during logical-device creation.
 */
public final class VulkanContextConfiguration {

    private static final String DEFAULT_APPLICATION_NAME = "Artemis 2D";
    private static final String DEFAULT_ENGINE_NAME = "Artemis 2D Engine";

    private final String applicationName;
    private final String engineName;
    private final boolean validationEnabled;
    private final Set<String> requiredDeviceExtensions;
    private final Set<String> optionalDeviceExtensions;
    private final List<VulkanDeviceFeatureRequirement> featureRequirements;
    private final Integer preferredDeviceType;
    private final String requiredDeviceName;

    private VulkanContextConfiguration(Builder builder) {
        this.applicationName = builder.applicationName;
        this.engineName = builder.engineName;
        this.validationEnabled = builder.validationEnabled;
        this.requiredDeviceExtensions = Set.copyOf(builder.requiredDeviceExtensions);
        this.optionalDeviceExtensions = Set.copyOf(builder.optionalDeviceExtensions);
        this.featureRequirements = List.copyOf(builder.featureRequirements);
        this.preferredDeviceType = builder.preferredDeviceType;
        this.requiredDeviceName = builder.requiredDeviceName;
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getApplicationName() {
        return applicationName;
    }

    public String getEngineName() {
        return engineName;
    }

    public boolean isValidationEnabled() {
        return validationEnabled;
    }

    public Set<String> getRequiredDeviceExtensions() {
        return requiredDeviceExtensions;
    }

    public Set<String> getOptionalDeviceExtensions() {
        return optionalDeviceExtensions;
    }

    public List<VulkanDeviceFeatureRequirement> getFeatureRequirements() {
        return featureRequirements;
    }

    public Integer getPreferredDeviceType() {
        return preferredDeviceType;
    }

    public String getRequiredDeviceName() {
        return requiredDeviceName;
    }

    /**
     * Builder for immutable Vulkan context configuration.
     */
    public static final class Builder extends SingleUseBuilder {

        private String applicationName = DEFAULT_APPLICATION_NAME;
        private String engineName = DEFAULT_ENGINE_NAME;
        private boolean validationEnabled;
        private final Set<String> requiredDeviceExtensions = new LinkedHashSet<>();
        private final Set<String> optionalDeviceExtensions = new LinkedHashSet<>();
        private final List<VulkanDeviceFeatureRequirement> featureRequirements = new ArrayList<>();
        private Integer preferredDeviceType;
        private String requiredDeviceName;

        private Builder() {
            requiredDeviceExtensions.add(KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME);
        }

        public Builder applicationName(String applicationName) {
            validateNotConsumed();
            if(applicationName == null || applicationName.isBlank()) {
                throw new IllegalArgumentException("Application name must not be blank");
            }
            this.applicationName = applicationName;
            return this;
        }

        public Builder engineName(String engineName) {
            validateNotConsumed();
            if(engineName == null || engineName.isBlank()) {
                throw new IllegalArgumentException("Engine name must not be blank");
            }
            this.engineName = engineName;
            return this;
        }

        public Builder validationEnabled(boolean validationEnabled) {
            validateNotConsumed();
            this.validationEnabled = validationEnabled;
            return this;
        }

        public Builder requireDeviceExtension(String extensionName) {
            validateNotConsumed();
            this.requiredDeviceExtensions.add(validExtensionName(extensionName));
            return this;
        }

        public Builder optionalDeviceExtension(String extensionName) {
            validateNotConsumed();
            this.optionalDeviceExtensions.add(validExtensionName(extensionName));
            return this;
        }

        public Builder requireDeviceFeature(VulkanDeviceFeatureRequirement featureRequirement) {
            validateNotConsumed();
            this.featureRequirements.add(Objects.requireNonNull(featureRequirement, "featureRequirement"));
            return this;
        }

        /**
         * Sets a preferred Vulkan physical-device type. The preference affects scoring but does not disqualify other types.
         *
         * @param preferredDeviceType Vulkan physical-device type constant
         * @return this builder
         */
        public Builder preferredDeviceType(int preferredDeviceType) {
            validateNotConsumed();
            if(preferredDeviceType < 0) {
                throw new IllegalArgumentException("Preferred device type must not be negative");
            }
            this.preferredDeviceType = preferredDeviceType;
            return this;
        }

        /**
         * Restricts selection to a device with exactly this Vulkan-reported name.
         * <p>
         * This is primarily a debugging override for systems with multiple GPUs.
         *
         * @param requiredDeviceName exact physical-device name
         * @return this builder
         */
        public Builder requiredDeviceName(String requiredDeviceName) {
            validateNotConsumed();
            if(requiredDeviceName == null || requiredDeviceName.isBlank()) {
                throw new IllegalArgumentException("Required device name must not be blank");
            }
            this.requiredDeviceName = requiredDeviceName;
            return this;
        }

        public VulkanContextConfiguration build() {
            consume();
            return new VulkanContextConfiguration(this);
        }

        private static String validExtensionName(String extensionName) {
            if(extensionName == null || extensionName.isBlank()) {
                throw new IllegalArgumentException("Device extension name must not be blank");
            }
            return extensionName;
        }
    }
}
