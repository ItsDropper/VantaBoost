package dev.itsdropper.vantaboost.vulkan.mc;

import java.nio.LongBuffer;
import java.util.ArrayDeque;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import static dev.itsdropper.vantaboost.vulkan.core.VkCore.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK13.*;

/** Pairs of timestamp queries. */
final class VkTimerPool {

	private final int slots;

	final VkStream stream;
	final long handle;
	private final ArrayDeque<Integer> free = new ArrayDeque<>();

	VkTimerPool(VkStream stream) {
		this(stream, 256);
	}

	VkTimerPool(VkStream stream, int slots) {
		if (slots <= 0) throw new IllegalArgumentException("Timestamp query capacity must be positive");
		this.stream = stream;
		this.slots = slots;
		try (MemoryStack stack = stackPush()) {
			LongBuffer p = stack.mallocLong(1);
			check(vkCreateQueryPool(stream.core.device, VkQueryPoolCreateInfo.calloc(stack).sType$Default()
					.queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(slots * 2), null, p), "query pool");
			handle = p.get(0);
		}
		for (int i = 0; i < slots; i++) {
			free.add(i);
		}
	}

	VkGpuQueryImpl begin() {
		return begin(VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
	}

	VkGpuQueryImpl begin(int stage) {
		Integer slot = free.pollFirst();
		if (slot == null) {
			return new VkGpuQueryImpl(this, -1); // never gets a result
		}
		vkResetQueryPool(stream.core.device, handle, slot * 2, 2);
		vkCmdWriteTimestamp(stream.cmd(), stage, handle, slot * 2);
		return new VkGpuQueryImpl(this, slot);
	}

	void end(VkGpuQueryImpl query) {
		end(query, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
	}

	void end(VkGpuQueryImpl query, int stage) {
		if (query.slot >= 0) {
			vkCmdWriteTimestamp(stream.cmd(), stage, handle, query.slot * 2 + 1);
			query.target = stream.serial();
		}
	}

	/** Reusable once the submission that wrote it is finished. */
	void release(int slot) {
		if (slot >= 0) {
			stream.defer(() -> free.addLast(slot));
		}
	}

	void close() {
		vkDestroyQueryPool(stream.core.device, handle, null);
	}
}
