package ca.artemis.vulkan.api.selector;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.lwjgl.vulkan.VK11;

import ca.artemis.vulkan.api.context.VulkanPhysicalDevice.QueueFamily;

/**
 * Result of assigning graphics, presentation, and transfer work to physical-device queue families.
 * <p>
 * Graphics and presentation may share a family when possible. A dedicated transfer family is preferred when one is
 * available; otherwise the graphics family is used because graphics queues can execute transfer commands.
 */
public final class QueueFamilySelection {

    private final int graphicsQueueFamilyIndex;
    private final int presentQueueFamilyIndex;
    private final int transferQueueFamilyIndex;

    private QueueFamilySelection(int graphicsQueueFamilyIndex, int presentQueueFamilyIndex, int transferQueueFamilyIndex) {
        this.graphicsQueueFamilyIndex = graphicsQueueFamilyIndex;
        this.presentQueueFamilyIndex = presentQueueFamilyIndex;
        this.transferQueueFamilyIndex = transferQueueFamilyIndex;
    }

    /**
     * Selects queue-family roles from queried queue-family properties.
     *
     * @param queueFamilies queue-family descriptions in physical-device order
     * @return a selection, or empty when graphics and presentation requirements cannot both be satisfied
     */
    public static Optional<QueueFamilySelection> select(List<QueueFamily> queueFamilies) {
        QueueFamily graphics = null;
        for(QueueFamily queueFamily : queueFamilies) {
            boolean graphicsCapable = queueFamily.getCount() > 0 && (queueFamily.getFlags() & VK11.VK_QUEUE_GRAPHICS_BIT) != 0;
            if(graphicsCapable && queueFamily.supportsPresentation()) {
                graphics = queueFamily;
                break;
            }
        }
        if(graphics == null) {
            for(QueueFamily queueFamily : queueFamilies) {
                if(queueFamily.getCount() > 0 && (queueFamily.getFlags() & VK11.VK_QUEUE_GRAPHICS_BIT) != 0) {
                    graphics = queueFamily;
                    break;
                }
            }
        }
        if(graphics == null) {
            return Optional.empty();
        }

        QueueFamily present = graphics.supportsPresentation() ? graphics : null;
        if(present == null) {
            for(QueueFamily queueFamily : queueFamilies) {
                if(queueFamily.getCount() > 0 && queueFamily.supportsPresentation()) {
                    present = queueFamily;
                    break;
                }
            }
        }
        if(present == null) {
            return Optional.empty();
        }

        QueueFamily transfer = null;
        for(QueueFamily queueFamily : queueFamilies) {
            int flags = queueFamily.getFlags();
            boolean transferCapable = (flags & VK11.VK_QUEUE_TRANSFER_BIT) != 0;
            boolean dedicated = (flags & (VK11.VK_QUEUE_GRAPHICS_BIT | VK11.VK_QUEUE_COMPUTE_BIT)) == 0;
            if(queueFamily.getCount() > 0 && transferCapable && dedicated) {
                transfer = queueFamily;
                break;
            }
        }
        if(transfer == null) {
            for(QueueFamily queueFamily : queueFamilies) {
                if(queueFamily.getCount() > 0 && (queueFamily.getFlags() & VK11.VK_QUEUE_TRANSFER_BIT) != 0) {
                    transfer = queueFamily;
                    break;
                }
            }
        }
        if(transfer == null) {
            transfer = graphics;
        }

        return Optional.of(new QueueFamilySelection(graphics.getIndex(), present.getIndex(), transfer.getIndex()));
    }

    public int getGraphicsQueueFamilyIndex() {
        return graphicsQueueFamilyIndex;
    }

    public int getPresentQueueFamilyIndex() {
        return presentQueueFamilyIndex;
    }

    public int getTransferQueueFamilyIndex() {
        return transferQueueFamilyIndex;
    }

    public boolean usesSameGraphicsPresentQueueFamily() {
        return graphicsQueueFamilyIndex == presentQueueFamilyIndex;
    }

    public boolean usesDedicatedTransferQueueFamily() {
        return transferQueueFamilyIndex != graphicsQueueFamilyIndex;
    }

    /**
     * Returns the unique family indices in stable graphics/present/transfer encounter order.
     *
     * @return unique queue-family indices
     */
    public List<Integer> uniqueFamilyIndices() {
        Set<Integer> indices = new LinkedHashSet<>();
        indices.add(graphicsQueueFamilyIndex);
        indices.add(presentQueueFamilyIndex);
        indices.add(transferQueueFamilyIndex);
        return List.copyOf(new ArrayList<>(indices));
    }
}
