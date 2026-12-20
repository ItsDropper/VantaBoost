package dev.itsdropper.vantaboost.vulkan.mc;

import java.nio.ByteBuffer;

import java.nio.LongBuffer;

import dev.itsdropper.vantaboost.vulkan.core.ShaderCompiler;
import dev.itsdropper.vantaboost.vulkan.core.VkCore;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static dev.itsdropper.vantaboost.vulkan.core.VkCore.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.EXTMeshShader.*;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static org.lwjgl.vulkan.VK11.*;
import static org.lwjgl.vulkan.VK13.*;

/**
 * Conservative hierarchical depth for the Sodium terrain path.
 *
 * The source is captured after an opaque terrain pass has finished. The pyramid is built outside rendering and is
 * consumed only by later opaque terrain passes using the same depth target and exact camera matrices.
 */
final class VkHiZ implements AutoCloseable {
    private static final int FORMAT = VK_FORMAT_R32_SFLOAT;
    private static final int IMAGE_USAGE = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;

    private static final String COMPUTE_SOURCE = """
            #version 460
            layout(local_size_x = 8, local_size_y = 8) in;
            layout(set = 0, binding = 0) uniform sampler2D sourceDepth;
            layout(set = 0, binding = 1, r32f) uniform writeonly image2D destinationDepth;

            void main() {
                ivec2 dst = ivec2(gl_GlobalInvocationID.xy);
                ivec2 dstSize = imageSize(destinationDepth);
                if (any(greaterThanEqual(dst, dstSize))) return;

                ivec2 srcSize = textureSize(sourceDepth, 0);
                float farthest = 0.0;
                if (all(equal(srcSize, dstSize))) {
                    farthest = texelFetch(sourceDepth, dst, 0).r;
                } else {
                    ivec2 begin = dst * 2;
                    ivec2 end = ivec2(
                        dst.x == dstSize.x - 1 ? srcSize.x : min(begin.x + 2, srcSize.x),
                        dst.y == dstSize.y - 1 ? srcSize.y : min(begin.y + 2, srcSize.y));
                    for (int y = begin.y; y < end.y; y++) {
                        for (int x = begin.x; x < end.x; x++) {
                            farthest = max(farthest, texelFetch(sourceDepth, ivec2(x, y), 0).r);
                        }
                    }
                }
                imageStore(destinationDepth, dst, vec4(farthest, 0.0, 0.0, 1.0));
            }
            """;

    private final VkCore core;
    private final VkStream stream;
    private final boolean available;
    private final long descriptorLayout;
    private final long pipelineLayout;
    private final long pipeline;
    private final long sampler;

    private VkCore.Image image;
    private long fullView;
    private long[] mipViews = new long[0];
    private int width;
    private int height;
    private int imageWidth;
    private int imageHeight;
    private int mipCount;

    private final Matrix4f projection = new Matrix4f();
    private final Matrix4f modelView = new Matrix4f();
    private VkGpuTexture sourceTexture;
    private int sourceBaseMip;
    private long regionGeneration;
    private boolean valid;

    VkHiZ(VkCore core, VkStream stream) {
        this.core = core;
        this.stream = stream;

        try (MemoryStack stack = stackPush()) {
            VkFormatProperties properties = VkFormatProperties.calloc(stack);
            vkGetPhysicalDeviceFormatProperties(core.physicalDevice, FORMAT, properties);
            int required = VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
            available = (properties.optimalTilingFeatures() & required) == required;
        }
        if (!available) {
            descriptorLayout = pipelineLayout = pipeline = sampler = 0;
            return;
        }

        long set = 0;
        long layout = 0;
        long compute = 0;
        long createdPipeline = 0;
        long createdSampler = 0;
        try (ShaderCompiler compiler = new ShaderCompiler()) {
            ByteBuffer code = compiler.compileCompute(COMPUTE_SOURCE, "vantaboost-hiz-build");
            try (MemoryStack stack = stackPush()) {
                LongBuffer handle = stack.mallocLong(1);
                check(vkCreateShaderModule(core.device,
                        VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(code), null, handle),
                        "Hi-Z compute shader");
                compute = handle.get(0);

                VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(2, stack);
                bindings.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
                bindings.get(1).binding(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                        .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
                VkDescriptorSetLayoutCreateInfo setInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                        .flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR).pBindings(bindings);
                check(vkCreateDescriptorSetLayout(core.device, setInfo, null, handle), "Hi-Z descriptor layout");
                set = handle.get(0);

                VkPipelineLayoutCreateInfo layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                        .pSetLayouts(stack.longs(set));
                check(vkCreatePipelineLayout(core.device, layoutInfo, null, handle), "Hi-Z pipeline layout");
                layout = handle.get(0);

                VkPipelineShaderStageCreateInfo stage = VkPipelineShaderStageCreateInfo.calloc(stack).sType$Default()
                        .stage(VK_SHADER_STAGE_COMPUTE_BIT).module(compute).pName(stack.UTF8("main"));
                VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack);
                info.get(0).sType$Default().stage(stage).layout(layout);
                check(vkCreateComputePipelines(core.device, 0, info, null, handle), "Hi-Z compute pipeline");
                createdPipeline = handle.get(0);

                VkSamplerCreateInfo samplerInfo = VkSamplerCreateInfo.calloc(stack).sType$Default()
                        .magFilter(VK_FILTER_NEAREST).minFilter(VK_FILTER_NEAREST)
                        .mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST)
                        .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                        .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                        .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                        .minLod(0f).maxLod(32f);
                check(vkCreateSampler(core.device, samplerInfo, null, handle), "Hi-Z sampler");
                createdSampler = handle.get(0);
            }
        } catch (RuntimeException e) {
            if (createdSampler != 0) vkDestroySampler(core.device, createdSampler, null);
            if (createdPipeline != 0) vkDestroyPipeline(core.device, createdPipeline, null);
            if (layout != 0) vkDestroyPipelineLayout(core.device, layout, null);
            if (set != 0) vkDestroyDescriptorSetLayout(core.device, set, null);
            throw e;
        } finally {
            if (compute != 0) vkDestroyShaderModule(core.device, compute, null);
        }
        descriptorLayout = set;
        pipelineLayout = layout;
        pipeline = createdPipeline;
        sampler = createdSampler;
    }

    static String computeShaderSource() {
        return COMPUTE_SOURCE;
    }

    /** Avoid building a depth pyramid when the resident terrain set is too small to amortize it. */
    static final int MIN_REGIONS_FOR_CAPTURE = 96;

    static boolean shouldCapture(int residentRegions) {
        return residentRegions >= MIN_REGIONS_FOR_CAPTURE;
    }

    static int mipCountFor(int width, int height) {
        if (width <= 0 || height <= 0) return 0;
        return 32 - Integer.numberOfLeadingZeros(Math.max(width, height));
    }

    static int downsampleEnd(int destinationCoordinate, int destinationSize, int sourceSize) {
        int begin = destinationCoordinate * 2;
        return destinationCoordinate == destinationSize - 1 ? sourceSize : Math.min(begin + 2, sourceSize);
    }

    boolean available() {
        return available;
    }

    boolean capture(VkGpuTextureView depth, Matrix4fc projection, Matrix4fc modelView, long regionGeneration) {
        invalidate();
        if (!available || depth == null || depth.isClosed()
                || depth.texture().image.format() != VK_FORMAT_D32_SFLOAT) {
            return false;
        }
        int sourceWidth = depth.getWidth(0);
        int sourceHeight = depth.getHeight(0);
        if (sourceWidth <= 0 || sourceHeight <= 0) return false;

        stream.endRendering();
        ensureImage(sourceWidth, sourceHeight);
        VkCommandBuffer commands = stream.cmd();

        imageBarrier(commands, depth.texture().image.handle(), depth.texture().aspect,
                depth.baseMipLevel(), 1,
                VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT,
                VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT,
                VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);

        imageBarrier(commands, image.handle(), VK_IMAGE_ASPECT_COLOR_BIT, 0, mipCount,
                VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, VK_ACCESS_2_SHADER_SAMPLED_READ_BIT,
                VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT);

        vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
        for (int mip = 0; mip < mipCount; mip++) {
            long sourceView = mip == 0 ? depth.sampled : mipViews[mip - 1];
            long destinationView = mipViews[mip];
            try (MemoryStack stack = stackPush()) {
                VkDescriptorImageInfo.Buffer source = VkDescriptorImageInfo.calloc(1, stack);
                source.get(0).sampler(sampler).imageView(sourceView).imageLayout(VK_IMAGE_LAYOUT_GENERAL);
                VkDescriptorImageInfo.Buffer destination = VkDescriptorImageInfo.calloc(1, stack);
                destination.get(0).imageView(destinationView).imageLayout(VK_IMAGE_LAYOUT_GENERAL);
                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(2, stack);
                writes.get(0).sType$Default().dstBinding(0).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .descriptorCount(1).pImageInfo(source);
                writes.get(1).sType$Default().dstBinding(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                        .descriptorCount(1).pImageInfo(destination);
                vkCmdPushDescriptorSetKHR(commands, VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout, 0, writes);
            }
            int mipWidth = Math.max(1, imageWidth >> mip);
            int mipHeight = Math.max(1, imageHeight >> mip);
            vkCmdDispatch(commands, (mipWidth + 7) / 8, (mipHeight + 7) / 8, 1);

            if (mip + 1 < mipCount) {
                imageBarrier(commands, image.handle(), VK_IMAGE_ASPECT_COLOR_BIT, mip, 1,
                        VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT,
                        VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);
            }
        }

        // The next opaque pass reuses the same depth attachment. Order its depth reads/writes after this compute read.
        imageBarrier(commands, depth.texture().image.handle(), depth.texture().aspect,
                depth.baseMipLevel(), 1,
                VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_SAMPLED_READ_BIT,
                VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT,
                VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);

        imageBarrier(commands, image.handle(), VK_IMAGE_ASPECT_COLOR_BIT, 0, mipCount,
                VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT,
                VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);

        this.sourceTexture = depth.texture();
        this.sourceBaseMip = depth.baseMipLevel();
        this.projection.set(projection);
        this.modelView.set(modelView);
        this.regionGeneration = regionGeneration;
        this.valid = true;
        return true;
    }

    private void ensureImage(int requestedWidth, int requestedHeight) {
        if (image != null && width == requestedWidth && height == requestedHeight) return;

        VkCore.Image oldImage = image;
        long oldFullView = fullView;
        long[] oldMipViews = mipViews;
        imageWidth = Math.max(1, requestedWidth >> 1);
        imageHeight = Math.max(1, requestedHeight >> 1);
        image = core.createImage(imageWidth, imageHeight, FORMAT, IMAGE_USAGE,
                mipCountFor(imageWidth, imageHeight), 1, false);
        width = requestedWidth;
        height = requestedHeight;
        mipCount = image.mipLevels();
        mipViews = new long[mipCount];
        fullView = core.createView(image, VK_IMAGE_ASPECT_COLOR_BIT, 0, mipCount, false);
        for (int mip = 0; mip < mipCount; mip++) {
            mipViews[mip] = core.createView(image, VK_IMAGE_ASPECT_COLOR_BIT, mip, 1, false);
        }
        VkCore.layoutBarrier(core, stream.cmd(), image.handle(), VK_IMAGE_ASPECT_COLOR_BIT,
                VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL, mipCount, 1);

        if (oldImage != null) {
            stream.defer(() -> destroyImage(oldImage, oldFullView, oldMipViews));
        }
    }

    private void destroyImage(VkCore.Image oldImage, long oldFullView, long[] oldMipViews) {
        if (oldFullView != 0) vkDestroyImageView(core.device, oldFullView, null);
        for (long view : oldMipViews) {
            if (view != 0) vkDestroyImageView(core.device, view, null);
        }
        core.destroy(oldImage);
    }

    private void imageBarrier(VkCommandBuffer commands, long image, int aspect, int baseMip, int levelCount,
            long srcStage, long srcAccess, long dstStage, long dstAccess) {
        try (MemoryStack stack = stackPush()) {
            VkImageMemoryBarrier2.Buffer barrier = VkImageMemoryBarrier2.calloc(1, stack);
            barrier.get(0).sType$Default().srcStageMask(srcStage).srcAccessMask(srcAccess)
                    .dstStageMask(dstStage).dstAccessMask(dstAccess)
                    .oldLayout(VK_IMAGE_LAYOUT_GENERAL).newLayout(VK_IMAGE_LAYOUT_GENERAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image);
            barrier.get(0).subresourceRange().set(aspect, baseMip, levelCount, 0, 1);
            core.cmdPipelineBarrier2(commands, VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(barrier));
        }
    }

    boolean isValid(VkGpuTextureView depth, Matrix4fc currentProjection, Matrix4fc currentModelView, long generation) {
        return valid && depth != null && !depth.isClosed()
                && depth.texture() == sourceTexture && depth.baseMipLevel() == sourceBaseMip
                && depth.getWidth(0) == width && depth.getHeight(0) == height
                && regionGeneration == generation
                && projection.equals(currentProjection) && modelView.equals(currentModelView);
    }

    long view() {
        return fullView;
    }

    long sampler() {
        return sampler;
    }

    int mipCount() {
        return mipCount;
    }

    int width() {
        return width;
    }

    int height() {
        return height;
    }

    void invalidate() {
        valid = false;
        sourceTexture = null;
    }

    @Override
    public void close() {
        invalidate();
        if (image != null) {
            destroyImage(image, fullView, mipViews);
            image = null;
            fullView = 0;
            mipViews = new long[0];
        }
        if (sampler != 0) vkDestroySampler(core.device, sampler, null);
        if (pipeline != 0) vkDestroyPipeline(core.device, pipeline, null);
        if (pipelineLayout != 0) vkDestroyPipelineLayout(core.device, pipelineLayout, null);
        if (descriptorLayout != 0) vkDestroyDescriptorSetLayout(core.device, descriptorLayout, null);
    }
}
