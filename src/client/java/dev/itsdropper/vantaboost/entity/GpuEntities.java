package dev.itsdropper.vantaboost.entity;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.ScissorState;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.itsdropper.vantaboost.mixin.RenderSetupAccessor;
import dev.itsdropper.vantaboost.mixin.RenderTypeAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4fStack;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.function.Consumer;

/**
 * Draws crowds of the same mob with one instanced call: the model stays on the graphics card and
 * only each entity's part matrices are sent per frame. Anything unusual stays on the vanilla path.
 */
public final class GpuEntities {
    private static final Logger LOGGER = LoggerFactory.getLogger("vantaboost");
    /** Below this many of one model, the extra draw setup is not worth it. */
    private static final int MIN_GROUP = 4;
    private static final int BLOCK_BYTES = EntityShaderPatch.BLOCK_VECTORS * 16;
    private static final int BLOCKS_PER_FRAME = 256;
    private static final int FRAMES = 3;
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("vantaboost", "core/entity_instanced");

    private static volatile boolean enabled = Boolean.parseBoolean(
            System.getProperty("vantaboost.gpuEntities", "false"));
    private static boolean failed;
    private static long instancesDrawn;

    private static final Map<Model<?>, ModelMesh> MESHES = new IdentityHashMap<>();
    private static final Map<Model<?>, Boolean> UNSUPPORTED = new IdentityHashMap<>();
    private static final Map<RenderPipeline, RenderPipeline> PIPELINES = new IdentityHashMap<>();
    private static final GpuBuffer[] RING = new GpuBuffer[FRAMES];
    private static int frame;
    private static int blocksUsed;
    private static final int[] BLOCK = new int[EntityShaderPatch.BLOCK_VECTORS * 4];

    private record Draw(ModelMesh mesh, GpuBufferSlice block, int instances) {
    }

    private GpuEntities() {
    }

    public static void setEnabled(boolean value) {
        enabled = value;
    }

    public static long instancesDrawn() {
        return instancesDrawn;
    }

    public static boolean failed() {
        return failed;
    }

    public static void endFrame() {
        frame = (frame + 1) % FRAMES;
        blocksUsed = 0;
    }

    /** Resource reload: models and shaders are all new. */
    public static void reload() {
        MESHES.values().forEach(ModelMesh::close);
        MESHES.clear();
        UNSUPPORTED.clear();
        PIPELINES.clear();
        failed = false;
    }

    /** Draws what it can and returns the submits still left for the game to draw. */
    public static Map<RenderType, List<SubmitNodeStorage.ModelSubmit<?>>> draw(
            Map<RenderType, List<SubmitNodeStorage.ModelSubmit<?>>> batches) {
        if (!enabled || failed) {
            return batches;
        }
        Map<RenderType, List<SubmitNodeStorage.ModelSubmit<?>>> remaining = null;
        try {
            for (Map.Entry<RenderType, List<SubmitNodeStorage.ModelSubmit<?>>> batch : batches.entrySet()) {
                if (batch.getValue().size() < MIN_GROUP) {
                    continue;
                }
                List<SubmitNodeStorage.ModelSubmit<?>> left = drawBatch(batch.getKey(), batch.getValue());
                if (left != batch.getValue()) {
                    if (remaining == null) {
                        remaining = new LinkedHashMap<>(batches);
                    }
                    remaining.put(batch.getKey(), left);
                }
            }
        } catch (RuntimeException error) {
            failed = true;
            LOGGER.error("GPU entity drawing failed; using the game's own path until resources reload", error);
        }
        return remaining == null ? batches : remaining;
    }

    private static List<SubmitNodeStorage.ModelSubmit<?>> drawBatch(
            RenderType type, List<SubmitNodeStorage.ModelSubmit<?>> submits) {
        RenderSetup setup = ((RenderTypeAccessor) type).vantaboost$setup();
        RenderSetupAccessor state = (RenderSetupAccessor) (Object) setup;
        RenderPipeline source = type.pipeline();
        if (!supports(type, source, state)) {
            return submits;
        }
        Map<Model<?>, List<SubmitNodeStorage.ModelSubmit<?>>> groups = new IdentityHashMap<>();
        for (SubmitNodeStorage.ModelSubmit<?> submit : submits) {
            if (submit.sprite() == null && submit.outlineColor() == 0 && submit.crumblingOverlay() == null) {
                groups.computeIfAbsent(submit.model(), key -> new ArrayList<>()).add(submit);
            }
        }
        groups.values().removeIf(group -> group.size() < MIN_GROUP);
        if (groups.isEmpty()) {
            return submits;
        }
        RenderPipeline pipeline = pipeline(source);
        if (pipeline == null) {
            return submits;
        }

        IdentityHashMap<SubmitNodeStorage.ModelSubmit<?>, Boolean> drawn = new IdentityHashMap<>();
        List<Draw> draws = new ArrayList<>();
        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        for (Map.Entry<Model<?>, List<SubmitNodeStorage.ModelSubmit<?>>> group : groups.entrySet()) {
            ModelMesh mesh = mesh(group.getKey());
            if (mesh != null) {
                pose(encoder, mesh, group.getValue(), draws, drawn);
            }
        }
        if (draws.isEmpty()) {
            return submits;
        }
        render(type, setup, state, pipeline, draws);

        List<SubmitNodeStorage.ModelSubmit<?>> left = new ArrayList<>(submits.size() - drawn.size());
        for (SubmitNodeStorage.ModelSubmit<?> submit : submits) {
            if (!drawn.containsKey(submit)) {
                left.add(submit);
            }
        }
        instancesDrawn += drawn.size();
        return left;
    }

    private static boolean supports(RenderType type, RenderPipeline pipeline, RenderSetupAccessor state) {
        return type.format() == DefaultVertexFormat.NEW_ENTITY
                && type.mode() == VertexFormat.Mode.QUADS
                && !type.sortOnUpload()
                && pipeline.getVertexShader().getNamespace().equals("minecraft")
                && pipeline.getVertexShader().getPath().equals("core/entity")
                && pipeline.getBlendFunction().isEmpty()
                && pipeline.isWriteDepth()
                && state.vantaboost$textureTransform() == TextureTransform.DEFAULT_TEXTURING;
    }

    private static ModelMesh mesh(Model<?> model) {
        ModelMesh mesh = MESHES.get(model);
        if (mesh == null && !UNSUPPORTED.containsKey(model)) {
            mesh = ModelMesh.build(model.root());
            if (mesh == null) {
                UNSUPPORTED.put(model, Boolean.TRUE);
            } else {
                MESHES.put(model, mesh);
            }
        }
        return mesh;
    }

    /** Animates each entity in turn and packs its part matrices into uniform blocks. */
    @SuppressWarnings("unchecked")
    private static void pose(CommandEncoder encoder, ModelMesh mesh, List<SubmitNodeStorage.ModelSubmit<?>> group,
            List<Draw> draws, Map<SubmitNodeStorage.ModelSubmit<?>, Boolean> drawn) {
        int stride = 1 + mesh.parts * 3;
        int capacity = (EntityShaderPatch.BLOCK_VECTORS - 1) / stride;
        int next = 0;
        while (next < group.size() && blocksUsed < BLOCKS_PER_FRAME) {
            int count = 0;
            BLOCK[0] = stride;
            while (next < group.size() && count < capacity) {
                SubmitNodeStorage.ModelSubmit<?> submit = group.get(next++);
                ((Model<Object>) submit.model()).setupAnim(submit.state());
                int base = (1 + count * stride) * 4;
                if (!mesh.writePose(submit.pose().pose(), BLOCK, base + 4)) {
                    continue;
                }
                BLOCK[base] = submit.lightCoords();
                BLOCK[base + 1] = submit.overlayCoords();
                BLOCK[base + 2] = submit.tintedColor();
                drawn.put(submit, Boolean.TRUE);
                count++;
            }
            if (count > 0) {
                draws.add(new Draw(mesh, upload(encoder, (1 + count * stride) * 4), count));
            }
        }
    }

    private static GpuBufferSlice upload(CommandEncoder encoder, int ints) {
        if (RING[frame] == null) {
            RING[frame] = RenderSystem.getDevice().createBuffer(() -> "VantaBoost entity instances",
                    GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, (long) BLOCK_BYTES * BLOCKS_PER_FRAME);
        }
        long offset = (long) BLOCK_BYTES * blocksUsed++;
        ByteBuffer data = MemoryUtil.memAlloc(ints * 4);
        try {
            data.asIntBuffer().put(BLOCK, 0, ints);
            encoder.writeToBuffer(RING[frame].slice(offset, ints * 4L), data);
        } finally {
            MemoryUtil.memFree(data);
        }
        return RING[frame].slice(offset, BLOCK_BYTES);
    }

    /** The same state RenderType.draw sets up, with our pipeline and one draw per model block. */
    private static void render(RenderType type, RenderSetup setup, RenderSetupAccessor state,
            RenderPipeline pipeline, List<Draw> draws) {
        Matrix4fStack view = RenderSystem.getModelViewStack();
        Consumer<Matrix4fStack> layering = state.vantaboost$layering().getModifier();
        if (layering != null) {
            view.pushMatrix();
            layering.accept(view);
        }
        try {
            GpuBufferSlice transforms = RenderSystem.getDynamicUniforms().writeTransform(
                    RenderSystem.getModelViewMatrix(), new Vector4f(1.0F, 1.0F, 1.0F, 1.0F), new Vector3f(),
                    state.vantaboost$textureTransform().getMatrix());
            Map<String, RenderSetup.TextureAndSampler> textures = setup.getTextures();
            RenderTarget target = state.vantaboost$outputTarget().getRenderTarget();
            var color = RenderSystem.outputColorTextureOverride != null
                    ? RenderSystem.outputColorTextureOverride : target.getColorTextureView();
            var depth = target.useDepth
                    ? (RenderSystem.outputDepthTextureOverride != null
                            ? RenderSystem.outputDepthTextureOverride : target.getDepthTextureView())
                    : null;
            int most = 0;
            for (Draw draw : draws) {
                most = Math.max(most, draw.mesh().indexCount);
            }
            RenderSystem.AutoStorageIndexBuffer quads =
                    RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS);
            GpuBuffer indices = quads.getBuffer(most);
            try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                    () -> "VantaBoost entities " + type, color, OptionalInt.empty(), depth, OptionalDouble.empty())) {
                pass.setPipeline(pipeline);
                ScissorState scissor = RenderSystem.getScissorStateForRenderTypeDraws();
                if (scissor.enabled()) {
                    pass.enableScissor(scissor.x(), scissor.y(), scissor.width(), scissor.height());
                }
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", transforms);
                textures.forEach((name, texture) -> pass.bindTexture(name, texture.textureView(), texture.sampler()));
                pass.setIndexBuffer(indices, quads.type());
                for (Draw draw : draws) {
                    pass.setVertexBuffer(0, draw.mesh().vertices());
                    pass.setUniform("VbInstances", draw.block());
                    pass.drawIndexed(0, 0, draw.mesh().indexCount, draw.instances());
                }
            }
        } finally {
            if (layering != null) {
                view.popMatrix();
            }
        }
    }

    /** The source pipeline with the instanced vertex shader, compiled and checked. */
    private static RenderPipeline pipeline(RenderPipeline source) {
        RenderPipeline copy = PIPELINES.computeIfAbsent(source, GpuEntities::copy);
        // Cheap after the first time; needed again whenever the game empties its pipeline cache.
        if (!RenderSystem.getDevice().precompilePipeline(copy, shaders()).isValid()) {
            failed = true;
            LOGGER.warn("The instanced entity shader did not compile; using the game's own path");
            return null;
        }
        return copy;
    }

    private static ShaderSource shaders() {
        var manager = Minecraft.getInstance().getShaderManager();
        return (id, type) -> {
            if (type == ShaderType.VERTEX && id.equals(SHADER)) {
                return EntityShaderPatch.patch(manager.getShader(
                        Identifier.withDefaultNamespace("core/entity"), ShaderType.VERTEX));
            }
            return manager.getShader(id, type);
        };
    }

    private static RenderPipeline copy(RenderPipeline source) {
        RenderPipeline.Builder builder = RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("vantaboost",
                        "pipeline/instanced/" + source.getLocation().getPath()))
                .withVertexShader(SHADER)
                .withFragmentShader(source.getFragmentShader())
                .withVertexFormat(ModelMesh.FORMAT, VertexFormat.Mode.QUADS)
                .withDepthTestFunction(source.getDepthTestFunction())
                .withPolygonMode(source.getPolygonMode())
                .withCull(source.isCull())
                .withoutBlend()
                .withColorWrite(source.isWriteColor(), source.isWriteAlpha())
                .withDepthWrite(source.isWriteDepth())
                .withColorLogic(source.getColorLogic())
                .withDepthBias(source.getDepthBiasScaleFactor(), source.getDepthBiasConstant())
                .withUniform("VbInstances", UniformType.UNIFORM_BUFFER);
        ShaderDefines defines = source.getShaderDefines();
        defines.flags().forEach(builder::withShaderDefine);
        defines.values().forEach((name, value) -> {
            if (value.matches("-?\\d+")) {
                builder.withShaderDefine(name, Integer.parseInt(value));
            } else {
                builder.withShaderDefine(name, Float.parseFloat(value));
            }
        });
        source.getSamplers().forEach(builder::withSampler);
        for (RenderPipeline.UniformDescription uniform : source.getUniforms()) {
            if (uniform.textureFormat() == null) {
                builder.withUniform(uniform.name(), uniform.type());
            } else {
                builder.withUniform(uniform.name(), uniform.type(), uniform.textureFormat());
            }
        }
        return builder.build();
    }
}
