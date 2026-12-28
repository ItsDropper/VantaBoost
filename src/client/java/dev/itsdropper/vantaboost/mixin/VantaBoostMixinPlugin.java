package dev.itsdropper.vantaboost.mixin;

import dev.itsdropper.vantaboost.optimization.occlusion.OcclusionFeaturePolicy;
import net.fabricmc.loader.api.FabricLoader;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Set;

/**
 * Applies default-on conservative optimizations and opt-in diagnostics at startup.
 * Force-disabled features add no wrappers to normal rendering and tick paths.
 */
public final class VantaBoostMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("vantaboost");
    private boolean entityOcclusionEnabled;
    private boolean blockEntityOcclusionEnabled;
    private static final String PARTICLE_PROFILER_PROPERTY =
            "vantaboost.profileParticleExtraction";
    private static final String CI_SMOKE_PROPERTY = "vantaboost.ciSmoke";
    private static final String CLIENT_SMOKE_TEST_MIXIN =
            "dev.itsdropper.vantaboost.mixin.ClientSmokeTestMixin";
    private static final String PARTICLE_ENGINE_MIXIN =
            "dev.itsdropper.vantaboost.mixin.ParticleEngineDiagnosticsMixin";
    private static final String QUAD_PARTICLE_GROUP_MIXIN =
            "dev.itsdropper.vantaboost.mixin.QuadParticleGroupDiagnosticsMixin";
    private static final String ITEM_MESH_MIXIN =
            "dev.itsdropper.vantaboost.mixin.SodiumItemMeshMixin";
    private static final String PARTICLE_CULLING_MIXIN =
            "dev.itsdropper.vantaboost.mixin.QuadParticleGroupCullingMixin";
    private static final String DISABLE_PARTICLE_CULLING_PROPERTY =
            "vantaboost.disableParticleCulling";
    private static final String ENTITY_OCCLUSION_PROPERTY =
            "vantaboost.enableEntityOcclusion";
    private static final String BLOCK_ENTITY_OCCLUSION_PROPERTY =
            "vantaboost.enableBlockEntityOcclusion";
    private static final String DISABLE_ENTITY_OCCLUSION_PROPERTY =
            "vantaboost.disableEntityOcclusion";
    private static final String DISABLE_BLOCK_ENTITY_OCCLUSION_PROPERTY =
            "vantaboost.disableBlockEntityOcclusion";
    private static final Set<String> ENTITY_OCCLUSION_MIXINS = Set.of(
            "dev.itsdropper.vantaboost.mixin.EntityRendererOcclusionMixin",
            "dev.itsdropper.vantaboost.mixin.LivingEntityRendererNameTagInvoker",
            "dev.itsdropper.vantaboost.mixin.MobRendererNameTagInvoker",
            "dev.itsdropper.vantaboost.mixin.LevelRendererEntityOcclusionMixin"
    );
    private static final Set<String> BLOCK_ENTITY_OCCLUSION_MIXINS = Set.of(
            "dev.itsdropper.vantaboost.mixin.LevelRendererBlockEntityOcclusionMixin",
            "dev.itsdropper.vantaboost.mixin.BlockEntityRenderDispatcherOcclusionMixin"
    );
    private static final Set<String> INSTANCING_MIXINS = Set.of(
            "dev.itsdropper.vantaboost.mixin.ModelInstancingMixin",
            "dev.itsdropper.vantaboost.mixin.InstancingFrameMixin",
            "dev.itsdropper.vantaboost.mixin.InstancingReloadMixin"
    );
    /** These change how entity models are drawn, so GPU entity drawing stays out of their way. */
    private static final List<String> OTHER_MODEL_RENDERERS = List.of(
            "iris", "entity_model_features", "acceleratedrendering", "rentities");
    private static final String CLIENT_LEVEL_OCCLUSION_MIXIN =
            "dev.itsdropper.vantaboost.mixin.ClientLevelOcclusionMixin";

    @Override
    public void onLoad(String mixinPackage) {
        entityOcclusionEnabled = isEnabled(ENTITY_OCCLUSION_PROPERTY, DISABLE_ENTITY_OCCLUSION_PROPERTY);
        blockEntityOcclusionEnabled = isEnabled(BLOCK_ENTITY_OCCLUSION_PROPERTY, DISABLE_BLOCK_ENTITY_OCCLUSION_PROPERTY);
        LOGGER.info("Startup optimization mixins: entity occlusion={}, block-entity occlusion={}, particle diagnostics={}",
                entityOcclusionEnabled ? "enabled" : "disabled",
                blockEntityOcclusionEnabled ? "enabled" : "disabled",
                Boolean.getBoolean(PARTICLE_PROFILER_PROPERTY) ? "enabled" : "disabled");
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (CLIENT_SMOKE_TEST_MIXIN.equals(mixinClassName)) {
            return Boolean.getBoolean(CI_SMOKE_PROPERTY);
        }
        if (PARTICLE_ENGINE_MIXIN.equals(mixinClassName)
                || QUAD_PARTICLE_GROUP_MIXIN.equals(mixinClassName)) {
            return Boolean.getBoolean(PARTICLE_PROFILER_PROPERTY);
        }
        if (PARTICLE_CULLING_MIXIN.equals(mixinClassName)) {
            // It reuses Sodium's visibility. The CI smoke run applies it anyway to check the injection.
            return !Boolean.getBoolean(DISABLE_PARTICLE_CULLING_PROPERTY)
                    && (Boolean.getBoolean(CI_SMOKE_PROPERTY)
                    || FabricLoader.getInstance().isModLoaded("sodium"));
        }
        if (ITEM_MESH_MIXIN.equals(mixinClassName)) {
            return !Boolean.getBoolean("vantaboost.disableItemMeshFix")
                    && FabricLoader.getInstance().isModLoaded("sodium");
        }
        if (INSTANCING_MIXINS.contains(mixinClassName)) {
            return instancingCompatible();
        }
        if (ENTITY_OCCLUSION_MIXINS.contains(mixinClassName)) {
            return entityOcclusionEnabled;
        }
        if (BLOCK_ENTITY_OCCLUSION_MIXINS.contains(mixinClassName)) {
            return blockEntityOcclusionEnabled;
        }
        if (CLIENT_LEVEL_OCCLUSION_MIXIN.equals(mixinClassName)) {
            return entityOcclusionEnabled || blockEntityOcclusionEnabled;
        }
        return true;
    }

    private static boolean instancingCompatible() {
        return OTHER_MODEL_RENDERERS.stream().noneMatch(FabricLoader.getInstance()::isModLoaded);
    }

    private static boolean isEnabled(String enabledProperty, String disabledProperty) {
        return OcclusionFeaturePolicy.isEnabled(
                true,
                Boolean.getBoolean(enabledProperty),
                Boolean.getBoolean(disabledProperty));
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(
            String targetClassName, ClassNode targetClass,
            String mixinClassName, IMixinInfo mixinInfo
    ) {
    }

    @Override
    public void postApply(
            String targetClassName, ClassNode targetClass,
            String mixinClassName, IMixinInfo mixinInfo
    ) {
    }
}
