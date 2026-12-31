package ca.artemis.vulkan.api.context;

import ca.artemis.vulkan.api.selector.QueueFamilySelection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK11;

import ca.artemis.vulkan.api.context.VulkanPhysicalDevice.QueueFamily;

class QueueFamilySelectionTest {

    @Test
    void prefersOneFamilyWhenItSupportsGraphicsAndPresentation() {
        QueueFamily combined = new QueueFamily(0, 1,
            VK11.VK_QUEUE_GRAPHICS_BIT | VK11.VK_QUEUE_TRANSFER_BIT, true);

        QueueFamilySelection selection = QueueFamilySelection.select(List.of(combined)).orElseThrow();

        assertEquals(0, selection.getGraphicsQueueFamilyIndex());
        assertEquals(0, selection.getPresentQueueFamilyIndex());
        assertEquals(0, selection.getTransferQueueFamilyIndex());
        assertTrue(selection.usesSameGraphicsPresentQueueFamily());
    }

    @Test
    void supportsDistinctGraphicsAndPresentFamilies() {
        QueueFamily graphics = new QueueFamily(0, 1, VK11.VK_QUEUE_GRAPHICS_BIT | VK11.VK_QUEUE_TRANSFER_BIT, false);
        QueueFamily present = new QueueFamily(1, 1, VK11.VK_QUEUE_TRANSFER_BIT, true);

        QueueFamilySelection selection = QueueFamilySelection.select(List.of(graphics, present)).orElseThrow();

        assertEquals(0, selection.getGraphicsQueueFamilyIndex());
        assertEquals(1, selection.getPresentQueueFamilyIndex());
    }


    @Test
    void prefersLaterGraphicsFamilyWhenItAlsoSupportsPresentation() {
        QueueFamily graphicsOnly = new QueueFamily(0, 1, VK11.VK_QUEUE_GRAPHICS_BIT | VK11.VK_QUEUE_TRANSFER_BIT, false);
        QueueFamily presentOnly = new QueueFamily(1, 1, VK11.VK_QUEUE_TRANSFER_BIT, true);
        QueueFamily combined = new QueueFamily(2, 1, VK11.VK_QUEUE_GRAPHICS_BIT | VK11.VK_QUEUE_TRANSFER_BIT, true);

        QueueFamilySelection selection = QueueFamilySelection.select(List.of(graphicsOnly, presentOnly, combined)).orElseThrow();

        assertEquals(2, selection.getGraphicsQueueFamilyIndex());
        assertEquals(2, selection.getPresentQueueFamilyIndex());
    }

    @Test
    void prefersDedicatedTransferFamily() {
        QueueFamily graphics = new QueueFamily(0, 1, VK11.VK_QUEUE_GRAPHICS_BIT | VK11.VK_QUEUE_TRANSFER_BIT, true);
        QueueFamily dedicatedTransfer = new QueueFamily(1, 1, VK11.VK_QUEUE_TRANSFER_BIT, false);

        QueueFamilySelection selection = QueueFamilySelection.select(List.of(graphics, dedicatedTransfer)).orElseThrow();

        assertEquals(1, selection.getTransferQueueFamilyIndex());
        assertTrue(selection.usesDedicatedTransferQueueFamily());
        assertEquals(List.of(0, 1), selection.uniqueFamilyIndices());
    }

    @Test
    void rejectsMissingGraphicsOrPresentationSupport() {
        QueueFamily transferOnly = new QueueFamily(0, 1, VK11.VK_QUEUE_TRANSFER_BIT, true);
        QueueFamily graphicsNoPresent = new QueueFamily(1, 1, VK11.VK_QUEUE_GRAPHICS_BIT, false);

        assertTrue(QueueFamilySelection.select(List.of(transferOnly)).isEmpty());
        assertTrue(QueueFamilySelection.select(List.of(graphicsNoPresent, transferOnly)).isPresent());
        assertTrue(QueueFamilySelection.select(List.of(new QueueFamily(2, 1, VK11.VK_QUEUE_TRANSFER_BIT, false))).isEmpty());
    }

    @Test
    void returnsEmptyWhenNoGraphicsFamilyExists() {
        Optional<QueueFamilySelection> selection = QueueFamilySelection.select(List.of(
            new QueueFamily(0, 1, VK11.VK_QUEUE_COMPUTE_BIT, true)
        ));

        assertTrue(selection.isEmpty());
    }
}
