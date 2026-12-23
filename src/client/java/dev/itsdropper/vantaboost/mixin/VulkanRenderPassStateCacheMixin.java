package dev.itsdropper.vantaboost.mixin;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import it.unimi.dsi.fastutil.objects.ReferenceList;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.HashMap;
import java.util.Map;

/**
 * Vanilla records every bind it is asked for: an unchanged uniform marks the descriptors dirty
 * (a new set is allocated, written and bound on the next draw), and unchanged pipelines and
 * vertex or index buffers are bound again. Skip binds that would not change anything. All state
 * here lives and dies with the render pass, which owns its command buffer state.
 */
@Mixin(VulkanRenderPass.class)
public abstract class VulkanRenderPassStateCacheMixin {
    @Shadow
    protected VulkanRenderPipeline pipeline;
    @Shadow
    @Final
    protected ReferenceList<Object> uniforms;

    @Unique
    private final Map<Integer, GpuBufferSlice> vantaboost$vertexBuffers = new HashMap<>();
    @Unique
    private GpuBuffer vantaboost$indexBuffer;
    @Unique
    private IndexType vantaboost$indexType;

    @Inject(method = "setPipeline", at = @At("HEAD"), cancellable = true)
    private void vantaboost$skipSamePipeline(BackendRenderPipeline next, CallbackInfo ci) {
        if ((Object) pipeline == next) {
            ci.cancel();
        }
    }

    @Inject(method = "setUniform", at = @At("HEAD"), cancellable = true)
    private void vantaboost$skipSameUniform(int binding, Object value, CallbackInfo ci) {
        if (value != null && binding >= 0 && binding < uniforms.size() && value.equals(uniforms.get(binding))) {
            ci.cancel();
        }
    }

    @Inject(method = "setVertexBuffer", at = @At("HEAD"), cancellable = true)
    private void vantaboost$skipSameVertexBuffer(int slot, GpuBufferSlice slice, CallbackInfo ci) {
        if (slice != null && slice.equals(vantaboost$vertexBuffers.put(slot, slice))) {
            ci.cancel();
        }
    }

    @Inject(method = "setIndexBuffer", at = @At("HEAD"), cancellable = true)
    private void vantaboost$skipSameIndexBuffer(GpuBuffer buffer, IndexType type, CallbackInfo ci) {
        if (buffer == vantaboost$indexBuffer && type == vantaboost$indexType) {
            ci.cancel();
            return;
        }
        vantaboost$indexBuffer = buffer;
        vantaboost$indexType = type;
    }
}
