package dev.itsdropper.vantaboost.vulkan.mc;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class VkBufferArenaPolicyTest {
	@Test
	void keepsOneSpareEmptyPage() {
		assertFalse(VkBufferArena.shouldReleasePage(true, 0));
		assertTrue(VkBufferArena.shouldReleasePage(true, 1));
	}

	@Test
	void neverReleasesPageInUse() {
		assertFalse(VkBufferArena.shouldReleasePage(false, 3));
	}
}
