package ca.artemis.vulkan.api.context;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;

import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;

/**
 * Named Vulkan device-feature requirement.
 * <p>
 * Requirements can target core Vulkan 1.0 features or the chained Vulkan 1.1/1.2 feature structures. Support is
 * evaluated against each physical device's queried feature chain, and only explicitly required fields are enabled in
 * the writable feature chain used for logical-device creation.
 */
public final class VulkanDeviceFeatureRequirement {

    private final String name;
    private final Predicate<VulkanDeviceFeatures> supportCheck;
    private final Consumer<VulkanDeviceFeatures> enableAction;

    private VulkanDeviceFeatureRequirement(String name, Predicate<VulkanDeviceFeatures> supportCheck, Consumer<VulkanDeviceFeatures> enableAction) {
        if(name == null || name.isBlank()) {
            throw new IllegalArgumentException("Feature requirement name must not be blank");
        }
        this.name = name;
        this.supportCheck = Objects.requireNonNull(supportCheck, "supportCheck");
        this.enableAction = Objects.requireNonNull(enableAction, "enableAction");
    }

    /**
     * Creates a core Vulkan 1.0 feature requirement.
     *
     * @param name human-readable feature name used in diagnostics
     * @param supportCheck predicate testing whether a physical device supports the feature
     * @param enableAction action enabling the feature on a zero-initialized feature struct
     * @return the feature requirement
     */
    public static VulkanDeviceFeatureRequirement of(String name, Predicate<VkPhysicalDeviceFeatures> supportCheck, Consumer<VkPhysicalDeviceFeatures> enableAction) {
        Objects.requireNonNull(supportCheck, "supportCheck");
        Objects.requireNonNull(enableAction, "enableAction");
        return new VulkanDeviceFeatureRequirement(
            name,
            features -> supportCheck.test(features.getCoreFeatures()),
            features -> enableAction.accept(features.getCoreFeatures())
        );
    }

    /**
     * Creates a Vulkan 1.1 feature requirement.
     */
    public static VulkanDeviceFeatureRequirement vulkan11(String name, Predicate<VkPhysicalDeviceVulkan11Features> supportCheck, Consumer<VkPhysicalDeviceVulkan11Features> enableAction) {
        Objects.requireNonNull(supportCheck, "supportCheck");
        Objects.requireNonNull(enableAction, "enableAction");
        return new VulkanDeviceFeatureRequirement(
            name,
            features -> supportCheck.test(features.getVulkan11Features()),
            features -> enableAction.accept(features.getVulkan11Features())
        );
    }

    /**
     * Creates a Vulkan 1.2 feature requirement.
     */
    public static VulkanDeviceFeatureRequirement vulkan12(String name, Predicate<VkPhysicalDeviceVulkan12Features> supportCheck, Consumer<VkPhysicalDeviceVulkan12Features> enableAction) {
        Objects.requireNonNull(supportCheck, "supportCheck");
        Objects.requireNonNull(enableAction, "enableAction");
        return new VulkanDeviceFeatureRequirement(
            name,
            features -> supportCheck.test(features.getVulkan12Features()),
            features -> enableAction.accept(features.getVulkan12Features())
        );
    }

    public String getName() {
        return name;
    }

    public boolean isSupported(VulkanDeviceFeatures features) {
        return supportCheck.test(features);
    }

    public void enable(VulkanDeviceFeatures features) {
        enableAction.accept(features);
    }
}
