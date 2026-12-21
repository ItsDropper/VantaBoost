package dev.itsdropper.vantaboost.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import dev.itsdropper.vantaboost.optimization.vulkan.VulkanPipelineCache;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.nio.LongBuffer;

/** Vanilla passes VK_NULL_HANDLE as the pipeline cache; give the driver a persistent one. */
@Mixin(VulkanRenderPipeline.class)
public abstract class VulkanRenderPipelineCacheMixin {
    @WrapOperation(
            method = "compile",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/vulkan/VK12;vkCreateGraphicsPipelines(Lorg/lwjgl/vulkan/VkDevice;JLorg/lwjgl/vulkan/VkGraphicsPipelineCreateInfo$Buffer;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)I"
            )
    )
    private static int vantaboost$usePipelineCache(
            VkDevice device,
            long pipelineCache,
            VkGraphicsPipelineCreateInfo.Buffer createInfos,
            VkAllocationCallbacks allocator,
            LongBuffer pipelines,
            Operation<Integer> original
    ) {
        long cache = pipelineCache != 0L ? pipelineCache : VulkanPipelineCache.handleFor(device);
        return original.call(device, cache, createInfos, allocator, pipelines);
    }
}
