package dev.itsdropper.vantaboost.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.vulkan.Destroyable;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkBufferViewCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.nio.LongBuffer;
import java.util.HashMap;
import java.util.Map;

/**
 * Vanilla creates a VkBufferView for every texel-buffer descriptor push and queues it for
 * destruction. Within one render pass the same (buffer, offset, range, format) can be pushed
 * repeatedly, so reuse the view created earlier in that pass. The first view is still queued
 * for deferred destruction once, so no view outlives the GPU work that uses it.
 */
@Mixin(VulkanRenderPass.class)
public abstract class VulkanRenderPassBufferViewMixin {
    @Unique
    private record ViewKey(long buffer, long offset, long range, int format) {
    }

    @Unique
    private final Map<ViewKey, Long> vantaboost$views = new HashMap<>();
    @Unique
    private boolean vantaboost$viewReused;

    @WrapOperation(
            method = "pushDescriptors",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/vulkan/VK12;vkCreateBufferView(Lorg/lwjgl/vulkan/VkDevice;Lorg/lwjgl/vulkan/VkBufferViewCreateInfo;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)I"
            )
    )
    private int vantaboost$reuseBufferView(
            VkDevice device,
            VkBufferViewCreateInfo info,
            VkAllocationCallbacks allocator,
            LongBuffer view,
            Operation<Integer> original
    ) {
        ViewKey key = new ViewKey(info.buffer(), info.offset(), info.range(), info.format());
        Long cached = vantaboost$views.get(key);
        if (cached != null) {
            view.put(0, cached);
            vantaboost$viewReused = true;
            return VK10.VK_SUCCESS;
        }
        vantaboost$viewReused = false;
        int result = original.call(device, info, allocator, view);
        if (result == VK10.VK_SUCCESS) {
            vantaboost$views.put(key, view.get(0));
        }
        return result;
    }

    @WrapOperation(
            method = "pushDescriptors",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanCommandEncoder;queueForDestroy(Lcom/mojang/renderpearl/backend/vulkan/Destroyable;)V"
            )
    )
    private void vantaboost$queueViewOnce(
            VulkanCommandEncoder encoder, Destroyable destroyable, Operation<Void> original
    ) {
        if (vantaboost$viewReused) {
            vantaboost$viewReused = false;
            return;
        }
        original.call(encoder, destroyable);
    }
}
