package dev.itsdropper.vantaboost.mixin;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vulkan.VulkanRenderPass;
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
 * Vanilla records every bind it is asked for: an unchanged uniform or texture marks the
 * descriptors dirty (they are written and pushed again on the next draw), and unchanged vertex
 * or index buffers are bound again. Skip binds that would not change anything. All state here
 * lives and dies with the render pass.
 */
@Mixin(VulkanRenderPass.class)
public abstract class VulkanRenderPassStateCacheMixin {
    @Shadow
    @Final
    protected HashMap<String, GpuBufferSlice> uniforms;

    @Unique
    private record TextureBinding(GpuTextureView view, GpuSampler sampler) {
    }

    @Unique
    private final Map<String, TextureBinding> vantaboost$textures = new HashMap<>();
    @Unique
    private final Map<Integer, GpuBufferSlice> vantaboost$vertexBuffers = new HashMap<>();
    @Unique
    private GpuBuffer vantaboost$indexBuffer;
    @Unique
    private IndexType vantaboost$indexType;

    @Inject(method = "setUniform(Ljava/lang/String;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;)V",
            at = @At("HEAD"), cancellable = true)
    private void vantaboost$skipSameUniform(String name, GpuBufferSlice value, CallbackInfo ci) {
        if (value != null && value.equals(uniforms.get(name))) {
            ci.cancel();
        }
    }

    @Inject(method = "bindTexture", at = @At("HEAD"), cancellable = true)
    private void vantaboost$skipSameTexture(String name, GpuTextureView view, GpuSampler sampler, CallbackInfo ci) {
        if (view == null || sampler == null) {
            vantaboost$textures.remove(name);
            return;
        }
        TextureBinding next = new TextureBinding(view, sampler);
        if (next.equals(vantaboost$textures.put(name, next))) {
            ci.cancel();
        }
    }

    @Inject(method = "setVertexBuffer", at = @At("HEAD"), cancellable = true)
    private void vantaboost$skipSameVertexBuffer(int slot, GpuBufferSlice slice, CallbackInfo ci) {
        if (slice != null && slice.equals(vantaboost$vertexBuffers.put(slot, slice))) {
            ci.cancel();
        } else if (slice == null) {
            vantaboost$vertexBuffers.remove(slot);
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
