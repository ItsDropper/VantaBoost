# VantaBoost architecture

## Product boundary

VantaBoost is an independent client-side Fabric mod. It must remain fully usable when Vanta Client is absent.

Three concerns are separated:

1. Optimization runtime: optimization behavior, lifecycle, compatibility checks, and diagnostics.
2. Standalone client UI: a small Minecraft-native configuration screen shipped in the VantaBoost JAR.
3. Optional Vanta Client integration: an adapter exposing the same settings and diagnostics through Vanta Client.

Neither UI owns optimization behavior. Both consume the same public configuration and diagnostics interfaces. Runtime code must never require Vanta Client classes to load.

## Dependency direction

    Vanta Client (optional)
             |
      Integration adapter
             |
    Public config/API ---- Optimization runtime
             |                    |
    Standalone UI            Minecraft/Fabric

The optimization runtime does not depend on either UI. The standalone UI does not depend on Vanta Client. The integration adapter is never required for initialization.

## Intended source hierarchy

    src/
      main/
        java/dev/itsdropper/vantaboost/
          api/             Public interfaces consumed by adapters
          config/          Schema, validation, migration, persistence
          compatibility/   Capability and mod compatibility detection
          diagnostics/     Low-overhead counters and snapshots
          optimization/    Optimization contracts and lifecycle
          runtime/         Bootstrap and orchestration
        resources/
          fabric.mod.json
      client/
        java/dev/itsdropper/vantaboost/
          client/          Client lifecycle wiring
          ui/              Standalone vanilla-style screens and widgets
          integration/     Optional Vanta Client adapter boundary
          mixin/           Verified client mixins grouped by subsystem

    docs/
      ARCHITECTURE.md
      BENCHMARKING.md
      PERFORMANCE_LEDGER.md
      RESEARCH.md
    .agent/
      skills/minecraft-performance-engineering/SKILL.md

This is a package plan, not a reason to create empty packages. Add a package only when it contains real code.

## Runtime lifecycle

1. Fabric loads the mod entrypoint.
2. Runtime initializes the configuration store and validates/migrates the schema.
3. Compatibility detection records relevant loaded mods and capabilities.
4. Optimization registrations are evaluated against prerequisites.
5. Optimizations initialize at the lifecycle point they require.
6. Diagnostics expose measurements without forcing GPU synchronization or expensive work into normal frames.
7. Shutdown releases owned resources and stops background work.

Each optimization must declare whether it is startup-only, reloadable, or safely toggleable at runtime. A UI must not imply that a restart-required mixin can be dynamically applied or removed.

## Configuration contract

- One versioned configuration model is authoritative.
- Both UIs read and write through the same API.
- Validate values at the boundary; never trust hand-edited config files.
- Persist changes atomically and preserve recoverable data on malformed files.
- Migrate known older schemas explicitly; never silently discard unknown settings.
- Defaults must be conservative and correctness-preserving.
- Do not add settings before a real optimization or user-facing behavior needs them.

## Optional integration

No Vanta Client dependency belongs in mod metadata or the runtime classpath. Implement the adapter only after inspecting the actual Vanta Client extension/API contract. Do not invent entrypoint names, classes, or reflection targets.

## Mixin policy

Do not create a mixin configuration just to reserve a directory. For each future mixin, record its target class, exact method descriptor, mapping namespace, injection point, expected match count, and compatibility risks in the ledger. Enable strict injection-count checks where practical.

## Conditional mixin application

`VantaBoostMixinPlugin` gates optional mixins at startup:

- Entity renderer, name-tag invoker, and entity-extraction mixins are applied by default; `vantaboost.disableEntityOcclusion=true` force-disables them. The legacy `vantaboost.enableEntityOcclusion` property remains accepted but is no longer required.
- Block-entity dispatcher and extraction mixins are also applied by default; `vantaboost.disableBlockEntityOcclusion=true` force-disables them. The legacy enable property remains accepted.
- The shared `ClientLevel` invalidation mixin is applied only when at least one occlusion feature is active.
- Particle extraction diagnostics mixins are applied only when `vantaboost.profileParticleExtraction=true`.
- The CI smoke-test mixin is applied only when `vantaboost.ciSmoke=true`.

A normal launch applies the conservative entity and block-entity culling mixins without JVM feature flags. They remain experimental and can be independently force-disabled with the properties above. Particle diagnostics and the CI-only tick probe remain opt-in and are not installed during ordinary launches. These are startup flags; changing them requires restarting Minecraft. CI exercises the normal default-on set, combined, entity-only, block-entity-only, and explicitly disabled mixin sets.

## Target toolchain

- Minecraft 1.21.11
- Fabric Loader 0.18.1
- Fabric Loom 1.14.10
- Java 21
- Official Mojang mappings

Version values live in gradle.properties and must be updated as a coordinated, tested target-version change.

## Experimental entity occlusion integration

The current prototype is client-only and does not add a Vanta Client dependency. It initializes by default without a JVM feature flag, but remains experimental until in-game visual correctness and controlled performance benchmarks pass. Force it off with `-Dvantaboost.disableEntityOcclusion=true`.

- `EntityRenderer.shouldRender(Entity, Frustum, double, double, double)Z` redirects its `Frustum.isVisible(AABB)Z` call. The redirect preserves vanilla frustum visibility and reuses the exact AABB vanilla already computed.
- ClientLevel direct, verified, and predicted block-state updates, section activation, chunk loads, and chunk unloads invalidate cached visibility.
- The occlusion test accepts only a contiguous coplanar rectangle of vanilla opaque full-block faces that covers the complete projected conservative AABB. It uses the Frustum's camera origin, and the redirect targets only ordinal 0 so vanilla leash-holder fallback checks remain untouched. Its ray uses `CollisionContext.empty()` so the candidate plane is independent of mutable target-entity collision state. The hit coordinate must match the block's outer face plane within `PLANE_EPSILON`; interior collision-shape hits fail open. A LevelRenderer MixinExtras `@WrapMethod` brackets the main entity extraction interval with `try/finally`, clearing the scope even when extraction throws. Uncertainty always renders.
- Modded entity classes and renderer classes, players and the active camera entity, entities for which the active renderer extracts a name tag, glowing/burning entities, sleeping/dying/auto-spin living entities, leash attachments, end crystals, guardians, wardens, and entities with passenger relationships are excluded. Previous-to-current position interpolation is enclosed by a bounded per-axis expansion (up to 1.5 blocks); larger movement fails open. Renderer-specific name-tag policy/submission, culling-bound/affectedByCulling/shouldRender policy, custom render-state extraction/finalization, submit, living-model scale/rotation, shadow-radius, shadow-strength, and render-offset overrides fail open, except the known vanilla LivingEntityRenderer bounds, submit, and transforms. The built-in LivingEntityRenderer bounding-box expansion is retained because its vanilla AABB is already passed to the proof. Vanilla living renderers are handled using their actual entity scale and (for mob renderers) age scale. VulkanMod is supported through a chainable MixinExtras `@WrapOperation` around the vanilla frustum test, allowing VulkanMod's own entity-culling wrapper to run as the original operation. Iris is supported when no shader pack is active; VantaBoost queries Iris's public `IrisApi` once per main entity-extraction frame and fails open while a shader pack is active (or if the API cannot be queried), because shader-driven entity deformation may exceed vanilla bounds. Canvas, Entity Culling, and Entity Model Features installations still disable this optimization.
- Vanilla shadow bounds include the floored horizontal radius footprint, the strength-dependent vertical depth, and floor-rounding margins above and below. Renderers with nonstandard `getShadowRadius` or `getShadowStrength` overrides fail open. The hot path reuses vanilla's AABB and does not allocate a second one.
- Cache entries retain exact conservative world-space bounds. A negative (visible/not-proven-occluded) result remains safe across camera and world revisions because it only causes extra rendering; a positive (occluded) result is reused only with the exact camera snapshot and unchanged world revision. This lets camera motion reuse conservative negative results without allowing stale occlusion decisions.
- The cache is client-thread-only and holds a weak reference to the active world. This remains experimental until CI build, actual launch/mixin application, visual regression checks, compatibility checks, and controlled profiling are verified.

## Experimental block-entity occlusion integration

The block-entity prototype is client-only and independent of Vanta Client.

- LevelRendererBlockEntityOcclusionMixin uses a chainable MixinExtras `@WrapMethod` around LevelRenderer.extractVisibleBlockEntities(Camera,float,LevelRenderState), closing its extraction scope in `finally` so exceptions cannot leave culling enabled for unrelated render passes.
- BlockEntityRenderDispatcherOcclusionMixin wraps BlockEntityRenderer.shouldRender inside BlockEntityRenderDispatcher.tryExtractRenderState. It first invokes the original renderer policy and only then considers occlusion. Returning false at this point prevents createRenderState and extractRenderState from running.
- The allowlist requires exact vanilla renderer and block-entity class names. Current pairs cover ChestRenderer with chest variants, BedRenderer, ShulkerBoxRenderer, DecoratedPotRenderer, BellRenderer, EnchantTableRenderer, LecternRenderer, and CopperGolemStatueBlockRenderer. Modded subclasses, unknown renderers, off-screen renderers, and globally rendered block entities fail open.
- The tested envelope is a 3×3×3 AABB around the block-entity block position. It is intentionally wider than the ordinary block bounds to cover double chests, beds, and small model protrusions. This bound still requires in-game visual verification for every allowlisted renderer; expand the allowlist only with inspected geometry and correctness tests.
- A synchronous ray from the main camera to the envelope center identifies a candidate occluder. The projected envelope must fit strictly inside a bounded rectangle of adjacent vanilla opaque full-block faces on one plane. The ray uses `CollisionContext.empty()` rather than the mutable camera entity's collision context. The hit coordinate must match the block's outer face plane within `PLANE_EPSILON`; interior collision-shape hits fail open. Every face cell is checked; partial faces, holes, modded blocks, and uncertain projections fail open.
- The per-tick query budget is 32. Results use a weak-key cache keyed by exact conservative bounds. Positive occlusion results require the exact camera snapshot and current ClientLevel block/chunk/world revision; negative (visible) results may be reused across camera movement and world revisions because they can only cause extra rendering.
- The optimization fails open with Iris shader packs active or when the Iris API cannot be queried. Canvas and Entity Culling disable it. VulkanMod's custom `WorldRenderer` bypasses vanilla `LevelRenderer.extractVisibleBlockEntities`; the extraction-scope guard therefore leaves the block-entity culler inactive on that path. This is source-level fail-open behavior, not a live compatibility test. The feature initializes by default without a JVM feature flag, but remains experimental until in-game visual correctness is verified. Force it off with -Dvantaboost.disableBlockEntityOcclusion=true. Opt-in diagnostics: -Dvantaboost.profileBlockEntityOcclusion=true.
- This remains an experimental correctness prototype. CI compilation and mixin application do not prove that renderer bounds are complete, that no visible block entity is hidden, or that performance improves. A dense-build visual regression pass and controlled before/after profile are required.

## Particle extraction diagnostics

An opt-in profiler measures the total `ParticleEngine.extract` interval, `QuadParticleGroup.extractRenderState` time, quad-particle frustum candidate counts, and the original vanilla frustum decisions. Enable with `-Dvantaboost.profileParticleExtraction=true`. The profiler returns each visibility result unchanged; it is instrumentation, not a particle-culling optimization. It adds timing calls at extraction boundaries and a counter call at the per-particle frustum expression, so disable it for final frame-time comparisons. Sodium-aware particle section culling remains a proposed optimization until particle bounds and a particle-heavy baseline are validated.

## Address-based Sodium terrain draw records

The experimental GPU mesh path now uses a fixed 64-byte std430 draw record rather than binding one region's vertex/index/chunk buffers as the shader's only geometry resources. Each record contains index count, first index, signed vertex offset, vertex/index/chunk-data device addresses, region offset, and current time. The task shader reads vertex/index data through buffer references for frustum classification; the mesh shader reads those resources and the per-draw std140 ChunkData block through buffer references while expanding vertices.

The CPU still builds the ordinary indexed indirect command list, which remains the fallback. The address-based path is enabled only when mesh/task shaders and Vulkan buffer-device-address support are available and all three Sodium resources have stable arena-backed addresses. Unsupported chunk-data layouts, missing addresses, or transient ring allocations fail back to indexed rendering.

This change does **not** yet combine multiple Sodium regions into one dispatch. The current call site still submits one mesh-task dispatch per region; the new record format removes the shader's single-region resource assumption so a later frame-local scheduler can collect compatible draws across regions. No FPS improvement is claimed. Build, shader compilation, visual correctness, and hardware profiling remain required before acceptance.

## Initialization non-goals

No speculative additional culling, caching, batching, pooling, or multithreading beyond the explicitly documented experimental entity- and block-entity-occlusion prototypes. No claimed FPS gains. No mandatory Vanta Client integration. No server-side component. No empty optimization registry or unused plugin framework.
