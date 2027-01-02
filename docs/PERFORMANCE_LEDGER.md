### [VB-DH-01] Route Distant Horizons 3.5.0 through Blaze3D on Minecraft 1.21.11

- Status: Implemented on the feature branch — focused Vulkan/DH world-load CI pending; target-hardware visual validation required
- Target Minecraft version: 1.21.11, Fabric, Java 21; Distant Horizons 3.5.0 and Sodium 0.8.12
- Subsystem: Vulkan renderer compatibility and Distant Horizons rendering API selection
- Relevant source paths: `VkMixinPlugin.java`, `VulkanCompatibility.java`, `DistantHorizonsConfig.java`, and `VkGpuDevice.java`
- Root cause: DH 3.5.0's selected OpenGL rendering path reaches a 1.21.11 lightmap hook which casts the active GPU texture to Minecraft's OpenGL-specific `GlTexture`. VantaBoost correctly supplies a backend-neutral `GpuTexture` implementation, `VkGpuTexture`, so the cast throws `ClassCastException`.
- Research: DH 3.0.0-b added a Blaze3D rendering backend for Minecraft 1.21.11+. Its 1.21.11 configuration option is `renderingApi = "BLAZE_3D"` in `[client.advanced.graphics.experimental]`. This is distinct from `renderingEngine`; that newer engine selector is not changed here. DH's 1.21.11 compatibility guidance also recommends switching the rendering API to Blaze3D.
- Mechanism: Before DH initializes its config, VantaBoost changes only the target `renderingApi` entry to `BLAZE_3D`. DH 3.5.0's Fabric `MixinLightTexture` unconditionally casts the same lightmap resource to `GlTexture` to call `glId()`, then separately passes it to `setLightmapGpuTexture(GpuTexture)`. VantaBoost's Mixin config runs at priority 900, before DH's default-priority config. During `shouldApplyMixin` preparation it removes only DH's GL-only `MixinLightTexture` from `MixinProcessor.pendingConfigs` before DH parses that config, then installs a replacement injection which forwards the actual backend-neutral `GpuTexture` without attempting the GL ID operation. The prior TOML value is saved separately and restored when DH/Iris/Sodium compatibility no longer permits the integration. Writes use a temporary file and atomic move where supported. Duplicate sections/keys and unknown enum values fail closed. Iris remains an explicit OpenGL-only guard.
- Hypothesis: DH's 1.21.11 Blaze3D renderer will consume the forwarded `GpuTexture` from its `MinecraftRenderWrapper` and render with VantaBoost's `VkGpuDevice`.
- Correctness constraints: Do not fabricate GL texture IDs or reinterpret Vulkan resources as `GlTexture`. Do not modify `renderingEngine`, other DH settings, or a user's explicit config beyond the one required key. Preserve the prior setting and restore it on fallback. If patching fails, keep VantaBoost's Vulkan mixins disabled.
- Validation plan: Unit-test config editing/restoration and compatibility policy; load a singleplayer world with DH 3.5.0 and Sodium 0.8.12 on Mesa lavapipe with Vulkan validation enabled; assert DH is loaded, the config selects the Blaze3D API, the active GPU backend reports Vulkan, the game test completes, and the original `GlTexture` class-cast failure does not occur. Then verify visual correctness on an RTX 3060: LOD terrain, lightmap/day-night changes, depth overlap, transparency, fog, cloud/beacon rendering, resize, resource reload, and world transitions.
- Benchmark results: None. This is a compatibility fix, not a measured performance optimization.
- Rollback condition: Restore the previous compatibility gate if the Blaze3D API path still performs OpenGL-only texture casts, the Vulkan game test fails, or target-hardware rendering shows missing/corrupt LODs, lightmaps, depth, or transparency.
- Decision: Pending CI and real-GPU validation; do not merge on compilation alone.

---

### [VB-COMPAT-01] Negotiate Vulkan 1.2 compatibility and preserve OpenGL fallback

- Status: Implemented on feature branch — CI compilation and automated validation pending; real-driver validation required
- Target Minecraft version: 1.21.11 with Fabric and LWJGL 3.3.3
- Subsystem: Vulkan loader/device capability negotiation and command dispatch
- Relevant source paths: `VkCore.java`, `VulkanApiCompatibility.java`, `VkStream.java`, `VkHiZ.java`, `VkPresenter.java`, and `VulkanBackendPreflight.java`
- Root cause: The Vulkan bootstrap and preflight requested Vulkan 1.3 unconditionally. A Vulkan 1.2 loader could therefore fail instance creation before device capabilities were considered, even when the device exposed the KHR equivalents of dynamic rendering and synchronization2.
- Mechanism: Query the loader's supported instance API version and cap the request at 1.3, with 1.2 as the current minimum. Compute the effective device API as the minimum of the requested instance and physical-device versions. On a 1.2 device, require and enable `VK_KHR_dynamic_rendering` and `VK_KHR_synchronization2`, query their feature structs, and dispatch the matching KHR command aliases. On 1.3 devices, use the promoted core feature structs and commands. Integrated GPUs are eligible when they pass the same functional checks. The probe reports the specific missing capability and leaves the OpenGL path selected when the Vulkan baseline is unavailable.
- Compatibility boundary: This is not Vulkan 1.0/1.1 support and does not guarantee every Vulkan 1.2 GPU will pass. The renderer still requires `VK_KHR_push_descriptor`, shader draw parameters, timeline semaphores, host query reset, dynamic rendering, synchronization2, and a graphics/presentation queue. Mesh shaders remain optional.
- Correctness constraints: The API selected for VMA must match the effective device API. Every 1.3-only command used by the current renderer must go through the selected core/KHR dispatch path. Do not select Vulkan after the Minecraft window has already been created with an OpenGL context; reject unsupported devices before window creation.
- Validation plan: Run backend/root Gradle tests and client smoke tests; verify the nested backend JAR; run on at least one Vulkan 1.2 device using KHR aliases and one Vulkan 1.3 device using core commands; verify OpenGL fallback on missing loader, unsupported API, missing extension, missing feature, and absent presentation support. Then validate startup, resize, resource reload, terrain, and shutdown on real hardware.
- Benchmark results: None. This is compatibility work, not an FPS optimization. No performance gain is claimed.
- Rollback condition: Revert the Vulkan 1.2 path if KHR entry points or feature-chain validation fail on a conformant 1.2 driver, or if any visible rendering/synchronization regression appears. Keep OpenGL fallback regardless.

### [VB-90-P21] Smaller per-item mesh in Sodium's item render states

- Status: Implemented — allocation measured in CI; no FPS or frame-time gain measured
- Target: Minecraft 1.21.11 and 26.1 to 26.4 with Sodium
- Subsystem: entity and item render-state extraction
- Relevant source paths: `SodiumItemMeshMixin.java`, `VantaBoostMixinPlugin.java`
- Measured baseline: a JFR profile of 400 mobs and armour stands showed `MutableMeshImpl.<init>` as by far the largest allocation site. Every item layer of every render state gets an `int[288]`, and render states are rebuilt each frame.
- Mechanism: start with room for one quad (36 ints); the existing doubling still grows it when a mod emits quads.
- Benchmark (CI, software OpenGL, 600 ticks, second window): render-thread allocation 1932 MB before, 1354 MB after (-30%). Render-thread CPU time 10263 ms before, 10681 ms after: no change beyond run-to-run noise.
- Also measured: entity occlusion culling on versus off made no CPU difference beyond noise, with or without a wall (10681 vs 11056 ms open, 11252 vs 11470 ms wall), and allocated about 100 to 200 MB more when on.
- Force off with `-Dvantaboost.disableItemMeshFix=true`.

### [VB-90-P20] Allocation-free terrain path diagnostics

- Status: Implemented — microbenchmarked; no in-game measurement
- Subsystem: Vulkan terrain renderer diagnostics
- Relevant source paths: `TerrainDiagnostics.java`
- Measured baseline cost: every Sodium terrain draw concatenated a `path:reason` string and boxed a counter; every mesh dispatch formatted a log string that was only read on device loss.
- Mechanism: count in per-path identity maps with primitive counters and format only when a report or error needs text.
- Benchmark: standalone JVM loop on OpenJDK 21, 5 rounds of 20 million calls: about 42 ns and 87 bytes allocated per draw before, about 3 ns and 0 bytes after.
- Expected effect: less render-thread garbage. The time saved per frame is tens of microseconds at most, so no visible FPS gain is claimed.

### [VB-90-P19] Repair the task/mesh terrain path and drop its unused depth pyramid

- Status: Implemented — verified on a software Vulkan driver; real-GPU validation and benchmark pending
- Target Minecraft version: 1.21.11 with Sodium 0.8.12 (ported to 26.1)
- Subsystem: Vulkan task/mesh terrain renderer
- Relevant source paths: `MeshShaderSources.java`, `VkMeshPipeline.java`, `SodiumTerrain.java`, `VkCore.java`
- Root causes: (1) mesh vertices skipped the OpenGL to Vulkan clip-depth remap, clipping near geometry and writing depths that did not match the indexed path or anything else in the scene; (2) the shaders use 64-bit integers but `shaderInt64` was never enabled; (3) the indexed fallback flushed a pending mesh batch after binding its own descriptors and push constants, which the mesh layout disturbs; (4) visible draws were compacted with atomics, so their order was not preserved.
- Also removed: a depth pyramid was built every frame with 96 or more resident regions, but no shader called the occlusion test. The pyramid, its compute pass and the unused frustum planes are gone.
- Validation evidence: a local offscreen harness drew the same 86 section draws through both paths with Sodium's real shaders on Mesa lavapipe 25.2.8. Before: depth differed on all 11,443 covered pixels (max 0.71) and 5,627 colour pixels differed. After: depth within 6e-8 on all pixels, 2 colour pixels differed, no validation errors; alpha-blended output matched to 4 pixels.
- Benchmark results: None. Software rasterizer timings say nothing about GPUs. No FPS gain is claimed, and the path stays opt-in (`gpuMeshPathQuadExpansion=true` in `config/vantaboost.properties`).
- Rollback condition: any device loss or visual difference from the indexed path on real hardware.

### [VB-90-P17] Restore indexed terrain as safe default after mesh-path hardware regression

- Status: Implemented — automated validation pending; target-GPU mesh-path diagnosis remains open
- Target Minecraft version: 1.21.11 with Sodium 0.8.12
- Subsystem: Vulkan terrain renderer selection and configuration migration
- Relevant source paths: `VantaBoostSettings.java`, `SodiumTerrain.java`, and `VkMeshPipeline.java`
- Root cause: A previous diagnostic change unconditionally forced the experimental task/mesh renderer on and persisted that choice. This overrode the indexed-renderer safety default even though the repository history records `VK_ERROR_DEVICE_LOST` on real hardware and no completed target-GPU validation.
- Mechanism: Restore indexed terrain as the default. Read the experimental opt-in from a new `gpuMeshPathExperimental` property, deliberately ignoring the legacy `gpuMeshPath` key written by the forced-enable diagnostic build. Explicit opt-in remains available through `setGpuMeshPath`.
- Correctness constraints: The normal launch must use the indexed renderer unless the experimental key is explicitly true. Old forced-enable configs must not reactivate the experimental path. Do not claim the task/mesh shader itself is fixed.
- Validation plan: Unit-test default-off, legacy-key rejection, and explicit opt-in; run Gradle and client smoke tests; then validate the mesh path separately on target hardware with Vulkan validation and terrain visibility checks.
- Benchmark results: None. This change restores the known-good rendering route; it does not claim an FPS improvement.
- Rollback condition: Reconsider the default only after mesh terrain passes target-GPU visual, stability, and frame-time validation.

### [VB-90-P15] Same-frame conservative hierarchical Z occlusion for later opaque terrain passes

- Status: Implemented — Gradle, shader-compilation, and client smoke-test validation pending; target-GPU validation required
- Target Minecraft version: 1.21.11 with Sodium 0.8.12
- Subsystem: Vulkan terrain task-shader culling and compute depth-pyramid generation
- Relevant source paths: `VkHiZ.java`, `VkMeshPipeline.java`, `SodiumTerrain.java`, and `VkGpuDevice.java`
- Design: Build a depth pyramid from the first depth-writing opaque Sodium terrain pass, immediately after that pass ends and before the next opaque pass starts. Use it only for subsequent opaque terrain passes in the same frame. This avoids previous-frame reprojection and avoids using entities or translucent objects as occluders. The first opaque pass and all translucent passes remain uncullled by Hi-Z.
- Pyramid: A compute shader copies/downsamples the D32 depth attachment into an R32_SFLOAT storage+sampled image whose base level is half resolution. Every mip stores the maximum (farthest) standard-Z depth in its covered source footprint. Odd source dimensions are fully covered by extending the final destination texel's reduction range; no edge pixels are dropped. Half-resolution base level reduces pyramid bandwidth and memory.
- Culling: The task shader projects all eight corners of the conservative section AABB with the same frame's view-projection matrix. It fails open if the bounds cross the near plane, leave the viewport, or cover too many Hi-Z texels. It samples every texel in the selected mip rectangle and rejects a section only when its nearest possible depth is farther than the maximum occluder depth plus a small bias. Clear-depth texels therefore prevent occlusion.
- Safety gates: Requires D32_SFLOAT depth, R32_SFLOAT storage+sampling support, a depth-writing LESS/LESS_EQUAL opaque pass, no shader-pack override or shadow pass, identical depth target and camera matrices, and unchanged terrain-region generation. State is invalidated at frame end and on unsupported/transparent paths. Unsupported formats or unavailable compute support retain frustum-only culling.
- Synchronization: Ends dynamic rendering before sampling the depth attachment; barriers depth writes to compute sampled reads, orders each compute mip write before the next mip read, orders the compute depth read before the next pass reuses the depth attachment, and publishes the completed pyramid to later task-shader sampling. All images remain in GENERAL, matching the backend's existing image-layout convention.
- Expected effect: Can remove later opaque terrain section work hidden behind geometry from the first opaque pass, especially for cutout layers behind solid terrain. It does not accelerate the first opaque pass and may be unprofitable in scenes with little overdraw or few later opaque draws.
- Validation plan: Compile the compute/task/mesh shaders; run Gradle tests and client mixin smoke tests; enable Vulkan synchronization validation; inspect rendered output while moving across chunk boundaries and changing render targets; measure pyramid GPU time, task-shader time, p95/p99 frame times, and the number of rejected sections on dense terrain. Compare against identical frustum-only runs.
- Adaptive activation: The same-frame pyramid is skipped when fewer than 96 terrain regions are resident. Small scenes avoid the compute dispatches and synchronization cost entirely; larger scenes retain the conservative HZB path. The threshold is a conservative heuristic, not a measured crossover, and must be tuned with GPU timestamps on target hardware.
- AABB projection: Replaced eight per-section view-projection transforms with a center transform plus a conservative clip-space radius derived from the absolute matrix columns. Screen bounds use interval division with positive-w gating; near/far-plane ambiguity and viewport crossings still fail open. This reduces task-shader ALU while preserving conservative bounds, but requires shader compilation and target-GPU visual validation.
- Benchmark results: None yet. No FPS gain is claimed.
- Rollback condition: Revert or keep disabled if Vulkan validation reports image hazards, any visible section disappears, or repeated target-hardware runs regress p95/p99 frame time.

### [VB-90-P14] Reuse sufficiently large Sodium arena allocations

- Status: Implemented — CI validation pending; runtime workload validation required
- Target Minecraft version: 1.21.11
- Subsystem: Sodium buffer storage lifecycle and device-local arena allocation
- Relevant source paths: `SodiumCommands.java`, `VkBufferArena.java`, and `VkStream.java`
- Root cause: `allocateStorage` released a buffer's current arena allocation and requested a new one even when the existing allocation already had enough capacity. Repeated same-size or smaller storage re-specifications could therefore create avoidable allocator churn and deferred releases.
- Mechanism: Keep an existing non-ring-backed allocation when its capacity is at least the requested size. Clear transfer-range tracking because the storage contents are re-specified, and count each reuse in the opt-in performance report. Ring-backed uploads and undersized allocations retain the existing replacement path.
- Expected effect: Avoids needless arena free-list operations and allocation churn for reusable mutable buffers. It does not reduce bytes uploaded when the caller actually replaces the contents, and its impact depends on Sodium's allocateStorage call pattern.
- Correctness constraints: Never reuse ring-backed transient storage; never reuse an undersized allocation; reset transfer range tracking; preserve the requested logical buffer size.
- Validation plan: Unit-test the capacity policy; run Gradle and client mixin smoke tests; inspect allocation-reuse counters during terrain rebuilds and verify buffer contents after repeated allocateStorage calls.
- Benchmark results: None yet. No FPS gain is claimed.
- Rollback condition: Revert if buffer contents or offsets become stale, Vulkan validation reports hazards, or allocation reuse does not reduce arena churn in representative workloads.

# Performance research ledger

Record every investigated optimization, including rejected experiments. Compilation or a successful launch is not acceptance.

## Status definitions

- Proposed
- Investigating
- Implemented
- Accepted
- Rejected
- Reverted

## Entry template

### [ID] Optimization name

- Status:
- Target Minecraft version:
- Subsystem:
- Relevant source paths / upstream references:
- Profile artifact and commit:
- Measured baseline cost:
- Root cause:
- Hypothesis:
- Proposed mechanism:
- Expected metrics:
- Correctness constraints:
- Compatibility risks:
- Implementation commit:
- Benchmark scenarios and repetitions:
- Before/after distributions:
- Regressions:
- Validation evidence:
- Rollback condition:
- Decision and rationale:

---

## Research state — 2026-11-24

Source-level research is documented in [RESEARCH.md](RESEARCH.md). Experimental entity and block-entity occlusion prototypes are implemented, but no VantaBoost runtime baseline has been captured and no optimization has been accepted on performance evidence.

### [VB-R24] Reject interior collision-shape hits as occluder planes

- Status: Implemented — geometric correctness hardening
- Target Minecraft version: 1.21.11
- Subsystem: Entity and block-entity opaque-face projection
- Relevant source paths: `OcclusionSampling`, `EntityOcclusionCuller`, and `BlockEntityOcclusionCuller`; Minecraft [`HitResult.getLocation()`](https://github.com/H1lkaaaGD/Minecraft_1.21.11_Source/blob/main/net/minecraft/world/phys/HitResult.java) and [`BlockState.isSolidRender()`](https://github.com/H1lkaaaGD/Minecraft_1.21.11_Source/blob/main/net/minecraft/world/level/block/state/BlockBehaviour.java)
- Profile artifact and commit: Not applicable; this narrows when a ray hit may seed the geometric proof. Implementation commit: [9ac3167](https://github.com/ItsDropper/VantaBoost/commit/9ac3167913fe5f6b18935eef76b1ac646c96df75); compile correction: [8031096](https://github.com/ItsDropper/VantaBoost/commit/80310964bf831707069c5a78ebae1140208cf1a5).
- Root cause: `BlockState.isSolidRender()` describes the block's occlusion shape, while `ClipContext.Block.COLLIDER` intersects its collision shape. These shapes are not required to be identical. A partial collision shape can report an interior face, but the cullers previously converted the block position and face direction directly into an outer block-plane coordinate.
- Hypothesis: Requiring the actual ray intersection coordinate to match the corresponding outer block face plane prevents an interior collision-shape face from being misinterpreted as a full opaque block face.
- Proposed mechanism: Add `OcclusionSampling.isHitOnBlockFace`, with the existing plane epsilon, and call it in both cullers before projecting bounds. A hit more than epsilon from the outer block face fails open. Add deterministic tests for both face directions, tolerance boundaries, interior hits, non-finite coordinates, and invalid normals.
- Expected metrics: No FPS claim. This can only reduce false candidate planes; it may miss some otherwise valid occlusion opportunities.
- Correctness constraints: Preserve the full projected-bounds and every-face-cell proof. Any uncertain hit must remain visible.
- Compatibility risks: A collision shape whose intersection is slightly inset from the block boundary will no longer seed a culling proof; this is intentionally conservative.
- Benchmark scenarios and repetitions: Not applicable; visual correctness gate remains required.
- Before/after distributions: None
- Regressions: None known.
- Validation evidence: [Run #45444946843](https://github.com/ItsDropper/VantaBoost/actions/runs/45444946843) exposed a duplicate local declaration in the block-entity face scan after introducing the shared coordinate check. The follow-up reused the already-computed coordinate; [run #45445201336](https://github.com/ItsDropper/VantaBoost/actions/runs/45445201336) passed Gradle build/tests, all four client mixin smoke configurations, and JAR upload.
- Rollback condition: Revert only if a supported vanilla full-block collider reports legitimate outer-face hits outside the epsilon on the target version.
- Decision and rationale: Keep; an interior collision-shape surface is not the outer visual occluder plane assumed by the projection proof.

### [VB-R23] Make occlusion raycasts independent of entity collision context

- Status: Implemented — correctness hardening
- Target Minecraft version: 1.21.11
- Subsystem: Entity and block-entity opaque-face raycasts
- Relevant source paths: `EntityOcclusionCuller` and `BlockEntityOcclusionCuller`; Minecraft 1.21.11 [`ClipContext`](https://github.com/H1lkaaaGD/Minecraft_1.21.11_Source/blob/main/net/minecraft/world/level/ClipContext.java) and [`EntityCollisionContext`](https://github.com/H1lkaaaGD/Minecraft_1.21.11_Source/blob/main/net/minecraft/world/phys/shapes/EntityCollisionContext.java)
- Profile artifact and commit: Not applicable; this removes mutable entity-specific collision state from the occlusion proof.
- Root cause: Entity raycasts passed the target entity as `ClipContext`'s collision context; block-entity raycasts passed the current camera entity. Minecraft 1.21.11's `EntityCollisionContext` derives collision behavior from mutable entity state including descending state, bottom Y, and held item. Positive cache entries do not include those values in their validity snapshot, so the same camera/world/bounds could reuse a proof produced under a different collision context.
- Hypothesis: Using the singleton `CollisionContext.empty()` makes candidate-plane discovery deterministic and independent of the entity being culled or the active camera entity.
- Proposed mechanism: Pass `CollisionContext.empty()` to both `ClipContext.Block.COLLIDER` raycasts and remove the now-unneeded entity-context parameters. Keep the existing vanilla-block-class and `BlockState.isSolidRender()` checks for the hit and every projected face cell; any missing/uncertain collider hit still fails open.
- Expected metrics: No FPS claim. Avoid per-query entity-context dependence and remove the block-entity path's camera-entity lookup.
- Correctness constraints: The ray only discovers a candidate plane; culling still requires every face cell in the projected coverage rectangle to be a vanilla solid-render block. A miss or invalid plane remains visible.
- Compatibility risks: A collision shape that depends on an entity context may produce a different candidate ray hit. The final proof is based on the visual solid-render property, not entity collision behavior; unsupported/partial shapes fail open.
- Benchmark scenarios and repetitions: Not applicable to this correctness fix; repeat entity/block-entity visual correctness gates after runtime validation.
- Before/after distributions: None
- Regressions: None known.
- Implementation commit: [e852e78](https://github.com/ItsDropper/VantaBoost/commit/e852e78713b4db71d8a7eeea4570854fc4fc05b3); explanatory comments and architecture updates: [59fb34b](https://github.com/ItsDropper/VantaBoost/commit/59fb34bc177a10dfb80be09edc997f4b4ea38787).
- Validation evidence: [Run #45444075928](https://github.com/ItsDropper/VantaBoost/actions/runs/45444075928) passed Gradle build/tests, full-enabled, entity-only, block-entity-only, and default-disabled client smoke tests, plus JAR upload.
- Rollback condition: Revert if a supported vanilla solid-render block's collider shape under the empty context cannot safely identify its visually opaque face.
- Decision and rationale: Keep; occlusion geometry must not depend on mutable collision semantics of an unrelated entity.

### [VB-R22] Preserve sub-microsecond diagnostic timing precision

- Status: Implemented — diagnostic reporting precision
- Target Minecraft version: 1.21.11
- Subsystem: Entity, block-entity, and particle extraction diagnostics
- Relevant source paths: `EntityOcclusionDiagnostics`, `BlockEntityOcclusionDiagnostics`, and `ParticleExtractionDiagnostics`
- Profile artifact and commit: None; this changes only opt-in diagnostic units. Implementation commit: [229bc4b](https://github.com/ItsDropper/VantaBoost/commit/229bc4b4b545ef7096c1bc661d2c007943ace59c); percentile-unit correction: [1315b6e](https://github.com/ItsDropper/VantaBoost/commit/1315b6e3a36744a4e6ad5255125bc4f135f6f926).
- Root cause: Latencies were stored in nanoseconds but integer-divided by 1,000 before logging. Any p50/p95/p99 or average below one microsecond appeared as zero, hiding measurable sub-microsecond work.
- Hypothesis: Reporting raw nanoseconds retains the full resolution of `System.nanoTime()` deltas and makes the fixed histogram's upper bounds useful for fast candidate paths.
- Proposed mechanism: Keep accumulated values and histogram bucket bounds in nanoseconds through formatting; label every latency field with `ns` and document the unit. Count fields remain unchanged.
- Expected metrics: More informative average, median, tail, and maximum values when the measured operation is below 1,000 ns. No runtime FPS gain is claimed.
- Correctness constraints: Preserve the original elapsed values and nearest-rank histogram behavior; do not add timing calls or sample allocations.
- Compatibility risks: Diagnostic log consumers must account for the unit suffix change from microseconds to nanoseconds.
- Benchmark scenarios and repetitions: Not applicable; measurement display precision only.
- Before/after distributions: None
- Regressions: None known.
- Validation evidence: [Run #45443003391](https://github.com/ItsDropper/VantaBoost/actions/runs/45443003391) passed Gradle build/tests, full-enabled, entity-only, block-entity-only, and default-disabled client smoke tests, plus JAR upload.
- Rollback condition: Revert if consumers require the prior microsecond-formatted fields or nanosecond values are misinterpreted.
- Decision and rationale: Keep; integer microsecond truncation erased the small timing differences these diagnostic histograms were added to expose.

### [VB-R21] Clear extraction scopes on exceptional exits

- Status: Implemented — correctness hardening
- Target Minecraft version: 1.21.11
- Subsystem: Entity and block-entity extraction lifecycle
- Relevant source paths: `LevelRendererEntityOcclusionMixin`, `LevelRendererBlockEntityOcclusionMixin`, `ClientSmokeTestMixin`, `EntityOcclusionCuller`, and `BlockEntityOcclusionCuller`
- Profile artifact and commit: Not applicable; this is a lifecycle/correctness fix. Implementation commit: [1343020](https://github.com/ItsDropper/VantaBoost/commit/1343020fd0ce80ecfb3db6098de8e630c15c8cc4); smoke-probe correction: [6c8055e](https://github.com/ItsDropper/VantaBoost/commit/6c8055e476d830e9754663faea64362c6a1b861c).
- Root cause: Both extraction scopes were opened at method HEAD and closed at RETURN. A thrown exception skips RETURN, leaving the static scope active until another matching extraction begins. If an upstream renderer catches the exception and continues with another pass using the same frustum/camera, the stale scope could permit culling outside the intended main extraction interval.
- Hypothesis: A chainable MixinExtras `@WrapMethod` with `try/finally` guarantees scope cleanup on normal and exceptional exits.
- Proposed mechanism: Wrap both exact 1.21.11 LevelRenderer extraction descriptors, call the original operation unchanged, and close the corresponding culler scope in `finally`. Count a diagnostic extraction frame only after the wrapped method returns normally.
- Expected metrics: No performance claim. Prevent stale extraction state from affecting later render passes and keep diagnostic frame counts limited to completed extraction calls.
- Correctness constraints: Preserve the original method arguments/return behavior, keep the scopes restricted to the exact vanilla extraction methods, and always clear state even if the original throws.
- Compatibility risks: The wrapper must compose with other MixinExtras wrappers and the pinned MixinExtras 0.5.0 dependency; exact target descriptors must remain valid.
- Benchmark scenarios and repetitions: Not applicable.
- Before/after distributions: None
- Regressions: None known.
- Validation evidence: The first wrapper commit's run [#45442209418](https://github.com/ItsDropper/VantaBoost/actions/runs/45442209418) passed build/tests but its smoke step exposed stale assertions for the old HEAD/RETURN handler names. The follow-up updated the probe to check `vantaboost$trackMainEntityExtraction` and `vantaboost$trackBlockEntityExtraction`; [run #45442318487](https://github.com/ItsDropper/VantaBoost/actions/runs/45442318487) then passed build/tests, full-enabled, entity-only, block-entity-only, default-disabled smoke tests, and JAR upload.
- Rollback condition: Revert if the wrapper cannot compose with supported renderer mixins or fails to apply on the exact 1.21.11 descriptors.
- Decision and rationale: Keep; extraction scope state must be exception-safe because it gates whether entities and block entities may be hidden.

### [VB-R20] Report median latency alongside tail percentiles

- Status: Implemented — diagnostic improvement; performance unbenchmarked
- Target Minecraft version: 1.21.11
- Subsystem: Opt-in entity, block-entity, and particle extraction diagnostics
- Relevant source paths: `EntityOcclusionDiagnostics`, `BlockEntityOcclusionDiagnostics`, `ParticleExtractionDiagnostics`, and `NanoHistogram`
- Profile artifact and commit: None; this changes only opt-in diagnostic reporting. Implementation commit: [da1cd7f](https://github.com/ItsDropper/VantaBoost/commit/da1cd7f2019e5ca606d6647e759be98d6ed9ad75).
- Root cause: Diagnostic summaries reported average, p95, p99, and maximum latency, but omitted the median. Averages can be skewed by occasional slow samples and tail percentiles alone do not describe the typical operation.
- Hypothesis: Reporting the fixed histogram's p50 upper bound gives a compact typical-latency measure alongside p95/p99 without recording individual samples or allocating per sample.
- Proposed mechanism: Query the existing 64-bucket logarithmic histograms at the 50th percentile for culler, query, particle-engine, and quad-group timings; document the additional fields.
- Expected metrics: Better characterization of typical versus tail latency. No runtime FPS improvement is claimed; extra work occurs only at the existing 300-frame/extraction report interval.
- Correctness constraints: Preserve bucket upper-bound semantics, bounded memory, allocation-free recording, and disabled-by-default instrumentation.
- Compatibility risks: Log field order changes for consumers parsing diagnostic lines; field names remain explicit and stable.
- Benchmark scenarios and repetitions: Not applicable; diagnostic output only.
- Before/after distributions: None
- Regressions: None known.
- Validation evidence: Existing `NanoHistogramTest` covers nearest-rank p50 and upper-bound behavior. [Run #45441823246](https://github.com/ItsDropper/VantaBoost/actions/runs/45441823246) passed build/tests, all four client mixin smoke configurations, and JAR upload.
- Rollback condition: Revert if reporting overhead is measurable in the opt-in path or downstream tooling depends on the old positional log format.
- Decision and rationale: Keep; median plus tail latency is more useful for diagnosing distributions while retaining constant-memory histograms.


### [VB-R01] Redundant framebuffer unbind avoidance

- Status: Investigating
- Target Minecraft version: 1.21.11
- Subsystem: OpenGL render-pass state management
- Relevant source: ImmediatelyFast 1.21.11 `MixinGlCommandEncoder`
- Profile artifact and commit: None
- Measured baseline cost: Unknown
- Root cause: Candidate redundant framebuffer unbind in `GlCommandEncoder.finishRenderPass`
- Hypothesis: Avoiding the intermediate unbind and explicitly restoring framebuffer 0 before presentation can reduce driver/state-transition overhead without changing rendered output.
- Correctness constraints: Framebuffer 0 must be bound before presentation; all third-party render passes must observe valid state.
- Compatibility risks: Shader/render mods and other mixins may rely on the unbind.
- Decision: Do not implement until exact target jar call site and baseline profile are verified.

### [VB-R02] Sodium-aware particle section culling

- Status: Proposed
- Target Minecraft version: 1.21.11
- Subsystem: Particle extraction/rendering
- Relevant source: Polydium `MixinParticleSectionCull`; Sodium `SodiumWorldRenderer.isBoxVisible`
- Profile artifact and commit: None
- Measured baseline cost: Unknown
- Hypothesis: Reusing Sodium's section visibility can skip particle extraction/render work for already-hidden sections with lower overhead than a second culler.
- Correctness constraints: Particle bounds, frustum behavior, and Particle Core compatibility.
- Compatibility risks: Sodium internals and particle mods.
- Decision: Prototype only if particle-heavy profiling supports it.

### [VB-R03] Conservative entity occlusion culling

- Status: Implemented — experimental entity-renderer mixin; not performance-accepted
- Target Minecraft version: 1.21.11
- Subsystem: Entity extraction/rendering
- Relevant source: Entity Culling `CullTask` and `OcclusionCullingInstance`
- Profile artifact and commit: None
- Measured baseline cost: Unknown
- Hypothesis: A cached single-plane face-coverage proof can skip rendering eligible entities fully hidden behind a bounded rectangle of adjacent opaque full blocks in crowded scenes.
- Correctness constraints: Fail open on uncertainty, project the complete conservative render and shadow envelope through a fully opaque rectangle of adjacent full-block faces on one plane, invalidate on camera/bounds/world changes, and preserve renderer-visible names, fire, glow, leashes, and custom renderers.
- Compatibility risks: Renderer-specific geometry beyond the reported bounds, block-state opacity semantics, world mutation invalidation, and CPU cost of ray queries.
- Decision: Keep the prototype narrow. Bounded interpolation is supported, but do not broaden to modded renderers or block entities until runtime visual checks and profiles justify it.
- Implementation: `LevelRendererEntityOcclusionMixin` marks the main `extractVisibleEntities` interval. `EntityRendererOcclusionMixin` redirects ordinal 0 of `Frustum.isVisible(AABB)Z` inside official-mapped `EntityRenderer.shouldRender(Entity, Frustum, double, double, double)Z`; later leash-holder fallback calls remain vanilla. It reuses the exact AABB vanilla already computed instead of calling `getBoundingBoxForCulling` a second time. The Frustum origin is used for the ray so captured-frustum rendering stays consistent. It only considers vanilla-package entity classes and renderers whose vanilla distance/culling predicates accepted the entity. The cache is client-thread-only, weak-keyed by entity identity, and holds only a weak reference to the active world.
- Occlusion proof: one block-collision ray from the exact Frustum camera origin to the conservative bounds center identifies a candidate face plane. The plane must lie between the camera and every AABB corner; the projected AABB must fit strictly inside a bounded rectangle of adjacent block-face cells, and every cell in that rectangle must be a vanilla full opaque block (`BlockState.isSolidRender()`). The rectangle is capped at 16 cells. Canvas, EntityCulling, and Entity Model Features installations disable this optimization. VulkanMod integration is implemented by wrapping (rather than redirecting) the vanilla `Frustum.isVisible(AABB)` invocation with MixinExtras `@WrapOperation`, so VulkanMod's own redirect can be preserved and composed. Iris integration is implemented for the no-shader-pack path; the culler queries Iris's public `IrisApi` once at the start of each main entity-extraction frame and fails open while a pack is active or if the API is unavailable. This avoids applying vanilla entity bounds to shader-deformed entity geometry. Both integrations still require runtime launch and visual-correctness verification with the respective renderer versions. The prototype is disabled by default; enable it with `-Dvantaboost.enableEntityOcclusion=true` and force it off with `-Dvantaboost.disableEntityOcclusion=true`. If any condition fails, render normally.
- Eligibility: non-player vanilla entities whose interpolated position is conservatively enclosed by expanding the vanilla culling AABB by the complete previous-to-current displacement on each axis (up to 1.5 blocks per axis; larger motion/teleports fail open). Rotation interpolation does not rotate the axis-aligned entity bounds. Scoreboard/status glowing, fire animation, sleeping/dying/auto-spin living entities, leash attachments, mounted/passenger relationships, the active camera entity, entities for which the active renderer reports that it will extract a name tag, end crystals, guardians, wardens, modded entities, and custom renderers fail open. Renderer-specific name-tag policy/submission, culling-bound, affectedByCulling, or shouldRender policy overrides, custom render-state extraction/finalization, submit overrides, custom LivingEntityRenderer scale/rotation transforms, shadow-radius overrides outside the vanilla LivingEntityRenderer/MobRenderer scaling path, and any shadow-strength or render-offset override also fail open. Vanilla living renderers use entity scale and mob age scale when expanding shadow bounds. EntityRenderDispatcher applies renderer position offsets after extraction, so arbitrary renderer-specific offsets are not covered by the vanilla culling AABB. The tested bounds include the full floored shadow footprint and strength-dependent vertical projection.
- Cache validity: exact conservative world-space bounds snapshots are part of each entry. ClientLevel direct, verified, and predicted block-state updates, section activation, chunk loads, chunk unloads, and world changes advance a world revision. Positive (occluded) entries require the same revision and exact camera snapshot. Negative (visible/not-proven-occluded) entries remain reusable across camera movement and world revisions because reusing them can only cause extra rendering, never hide newly visible geometry. This avoids clearing/scanning the entire weak cache for every block update and avoids repeating failed proofs solely because the camera moved. A rotating entity-ID window limits first-time queries to 64 per game tick.
- CI coverage: JUnit coverage includes all three face axes, both camera sides, projected bounds outside the plane, negative and out-of-range block coordinates, bounded face-cell ranges, 8,000 deterministic interior projection samples, and renderer override detection for name-tag, culling, state extraction/finalization, submission, and model-transform hooks. `verifyClientMixinConfiguration` checks metadata registration, required injection policy, and compiled client mixin classes. A headless client smoke run forces `EntityRenderer`, `LivingEntityRenderer`, `MobRenderer`, `ClientLevel`, `LevelRenderer`, and `BlockEntityRenderDispatcher` through the Mixin transformer. It verifies both living-renderer name-tag invokers and checks that the entity culling wrapper, block-entity dispatcher wrapper, both LevelRenderer extraction scopes, and all six ClientLevel block/chunk invalidation handlers were merged into their targets before exiting. GitHub Actions run [#339](https://github.com/ItsDropper/VantaBoost/actions/runs/45401790815) on commit `4fb47b7` completed successfully: `clean build` (including `:test` and `:check`), the expanded client mixin smoke run, and JAR upload all passed. This validates compilation, tests, and mixin-application smoke only; it is not a visual regression test or a performance benchmark.
- Diagnostics: enable the feature with `-Dvantaboost.enableEntityOcclusion=true` and opt-in profiling with `-Dvantaboost.profileEntityOcclusion=true`. While the feature is active, it emits 300-frame summaries for candidate calls, culls, average/maximum full-culler time, cache hits, cached occlusions, query-budget skips, planned face-cell checks, occlusion-query count, occlusion results, and average full occlusion-query time. The disabled feature path skips Iris compatibility reflection and diagnostic counters; full-culler and full occlusion-query timing are collected only when explicitly enabled.
- Limitations: this is a single-plane contiguous-face occlusion test, not a general multi-plane voxel occlusion solver. It deliberately misses many valid culling opportunities. No VantaBoost interactive visual regression test, controlled runtime baseline, or FPS measurement exists; performance acceptance is therefore pending. The headless CI client launch and mixin-application smoke test passed.

### [VB-R09] Conservative block-entity occlusion culling

- Status: Implemented — experimental pre-extraction prototype; not performance-accepted
- Target Minecraft version: 1.21.11
- Subsystem: Block-entity render-state extraction and submission
- Relevant source paths / upstream references: Minecraft LevelRenderer.extractVisibleBlockEntities(Camera,float,LevelRenderState), BlockEntityRenderDispatcher.tryExtractRenderState(BlockEntity,float,CrumblingOverlay), and BlockEntityRenderer.shouldRender; Entity Culling's BlockEntityRenderDispatcherMixin
- Profile artifact and commit: None
- Measured baseline cost: Unknown; no block-entity render-state or submission profile has been captured
- Root cause: In block-entity-dense scenes, vanilla can pass a block entity through its renderer distance check and still create a render state and submit geometry even when a full opaque wall hides the complete conservative render envelope.
- Hypothesis: Rejecting proven-occluded block entities immediately after vanilla's renderer-specific shouldRender check, but before createRenderState and extractRenderState, can reduce extraction, render submission, and GPU work in dense builds.
- Proposed mechanism: LevelRendererBlockEntityOcclusionMixin scopes checks to the main visible-block-entity extraction pass. BlockEntityRenderDispatcherOcclusionMixin wraps the renderer's existing shouldRender result and preserves it; only a vanilla-eligible object can be considered. A strict exact-class allowlist covers chest, bed, shulker box, decorated pot, bell, enchanting table, lectern, and copper-golem-statue renderer/entity pairs. The culler uses a conservative three-block AABB envelope, one center ray, and the same all-cells-on-one-coplanar-plane proof as the entity prototype. A 32-query-per-tick budget, rotating position buckets, weak-key cache, exact bounds snapshots, exact-camera reuse for positive occlusion results, and conservative reuse of negative results across camera/world changes bound the work.
- Expected metrics: Fewer block-entity render states, renderer submissions, and GPU work in occluded block-entity-heavy scenes; possible render-thread overhead from raycasts and cache checks.
- Correctness constraints: Preserve vanilla shouldRender; exclude globally rendered and off-screen renderers; exact vanilla class matches only; fail open for unknown renderers/entities, shader-pack-active Iris, missing camera/world state, budget exhaustion, raycast errors, partial/holed occluders, or any uncertain projection. The three-block envelope is intentionally broad; it must be visually validated for every allowlisted renderer, especially double chests, beds, and animated models.
- Compatibility risks: Renderer mods can alter block-entity geometry or extraction flow. Canvas and Entity Culling disable this prototype. Iris shader packs cause fail-open. VulkanMod's custom `WorldRenderer` bypasses vanilla `LevelRenderer.extractVisibleBlockEntities`; the extraction-scope guard therefore leaves the block-entity culler inactive on that path. This is source-level fail-open behavior, not a live compatibility test. Other renderer combinations still require runtime testing.
- Implementation commits: ae5abee through a75ec58 (main)
- Benchmark scenarios and repetitions: Not run. Required: identical dense village/build scene with many visible and wall-occluded block entities, plus empty-world and ordinary gameplay controls; repeat with profiling disabled for final frame-time comparison.
- Before/after distributions: None
- Regressions: Unknown
- Validation evidence: JUnit tests cover every allowlisted renderer/entity pair, reject mismatched and modded pairs, reject off-screen/global cases, and verify conservative cache reuse across camera motion. `OcclusionCachePolicyTest` separately exercises the shared cache contract: visible results remain reusable after world/camera changes, while positive occlusion results require matching world revisions and camera snapshots. GitHub Actions run [#331](https://github.com/ItsDropper/VantaBoost/actions/runs/45398307885) on commit `9b4318a` passed `clean build` (including JUnit tests and `verifyClientMixinConfiguration`), the headless client mixin-application smoke test, and JAR upload. The expanded run [#339](https://github.com/ItsDropper/VantaBoost/actions/runs/45401790815) verified that the block-entity dispatcher wrapper and both block-entity extraction-scope handlers were merged into their targets. Run [#343](https://github.com/ItsDropper/VantaBoost/actions/runs/45402612236) then verified all six ClientLevel block/chunk invalidation handlers in the same headless smoke test; build, JUnit tests, mixin smoke, and JAR upload passed. These CI checks do not verify in-game visual correctness or performance; no controlled runtime benchmark exists.
- Rollback condition: Revert/disable if any allowlisted renderer is visibly clipped, if occlusion invalidation is stale, or if the culler overhead exceeds saved extraction/submission time in representative scenes.
- Decision and rationale: Keep as an experimental implementation disabled by default. Enable manually with -Dvantaboost.enableBlockEntityOcclusion=true; force it off with -Dvantaboost.disableBlockEntityOcclusion=true. Do not claim FPS gains or mark accepted until the visual gate and controlled benchmark pass.

### [VB-R04] Deferred sky rendering

- Status: Proposed
- Target Minecraft version: 1.21.11
- Subsystem: GPU fragment/fill work
- Relevant source: Polydium `SkyFarPlane` and `MixinDeferredSky`
- Profile artifact and commit: None
- Measured baseline cost: Unknown
- Hypothesis: Drawing compatible sky geometry after opaque terrain allows depth testing to reject sky pixels hidden behind terrain.
- Correctness constraints: Exact depth, fog, sky and transparency ordering; shader/resource-pack fallback.
- Compatibility risks: Iris and custom sky/resource-pack pipelines.
- Decision: Research/visual-prototype only after confirming GPU-bound scenes.

### [VB-R05] GPU terrain occlusion culling

- Status: Proposed
- Target Minecraft version: 1.21.11
- Subsystem: Sodium terrain rendering
- Relevant source: Polydium `OcclusionCuller` and `GpuWaitMeter`; Sodium 1.21.11 `RenderSectionManager`
- Profile artifact and commit: None
- Measured baseline cost: Unknown
- Hypothesis: Depth-derived visibility can reject hidden terrain sections and reduce GPU geometry/fragment work when the GPU is saturated.
- Correctness constraints: Depth freshness, camera reprojection, animated geometry, bounds invalidation, transparency and fail-open behavior.
- Compatibility risks: Sodium internals, shaders, GPU capture overhead and resource lifetime.
- Decision: Defer; high complexity and not a first implementation.

### [VB-R06] GUI item baking, outline scissoring and text-effect merging

- Status: Proposed
- Target Minecraft version: 1.21.11
- Subsystem: GUI and post-processing
- Relevant source: Polydium `GuiItemBake`, `OutlineScissor`, `MixinTextEffectMerge`
- Profile artifact and commit: None
- Measured baseline cost: Unknown
- Hypothesis: Cache unchanged GUI item render output, bound outline post-processing to the affected screen region, and merge adjacent text decoration geometry.
- Correctness constraints: Cache invalidation, animated items, resource reloads, text style boundaries and conservative screen bounds.
- Compatibility risks: GUI/render mods and custom post-processing.
- Decision: Only pursue if GUI/outline workloads are part of the target.

### [VB-R07] Animated sprite ordering

- Status: Proposed
- Target Minecraft version: 1.21.11
- Subsystem: Texture atlas updates
- Relevant source: Polydium `AnimatedSpriteOrder`
- Profile artifact and commit: None
- Measured baseline cost: Unknown
- Hypothesis: Grouping interpolation-driven sprite states can reduce pipeline switches during animation updates.
- Correctness constraints: Preserve frame interpolation and atlas update order.
- Compatibility risks: Texture animation/resource reload interactions.
- Decision: Low priority; measure atlas update cost first.

### [VB-R08] Idle block-entity tick skipping

- Status: Proposed
- Target Minecraft version: 1.21.11
- Subsystem: Client simulation
- Relevant source: Polydium `IdleBlockEntityTicks`
- Profile artifact and commit: None
- Measured baseline cost: Unknown
- Hypothesis: Skipping provably idle chest/spawner client updates can reduce client tick cost in dense scenes.
- Correctness constraints: Never skip active animation or nearby-player spawner behavior.
- Compatibility risks: Other block-entity optimization mods and custom subclasses.
- Decision: Not a rendering priority; only investigate if client tick profiling identifies it.

---

### [VB-R10] Sodium-aware particle section culling

- Status: Proposed — source-level mechanism inspected; not implemented
- Target Minecraft version: 1.21.11
- Subsystem: Particle render-state extraction
- Relevant source: Minecraft `QuadParticleGroup.extractRenderState`; Polydium `MixinParticleSectionCull` at commit `a9ac437`; Sodium `SodiumWorldRenderer.isBoxVisible`, `RenderSectionManager.isBoxVisible`, and `SectionTree.isBoxVisible` at commit `3a99e4e`
- Profile artifact and commit: None
- Measured baseline cost: Unknown; no particle-heavy VantaBoost profile exists
- Root cause: Vanilla checks `Frustum.pointInFrustum` for each `SingleQuadParticle` before calling its extraction method, but does not additionally use Sodium's already-computed section-occlusion visibility graph for that particle position.
- Hypothesis: For particles in non-empty sections that Sodium's visibility graph currently considers hidden, a second conservative visibility predicate can reject the particle before quad extraction and downstream submission.
- Proposed mechanism: When Sodium is present, preserve the existing vanilla frustum result and consult the public `SodiumWorldRenderer.isBoxVisible` API for the particle's section position. Fail open if Sodium or its render tree is unavailable. Cache only positive section-visible results for the current tick; do not cache hidden results. Compose with the existing MixinExtras expression value so Particle Core's existing wrapper is not replaced or duplicated.
- Expected metrics: Fewer `SingleQuadParticle.extract` calls and less particle render-state/vertex submission in particle-heavy scenes behind occluded terrain; extra per-particle section-visibility work may outweigh savings at low particle counts.
- Correctness constraints: Preserve the vanilla frustum result; treat empty, unloaded, out-of-height, null-render-tree, and uncertain sections as visible. Use the actual interpolated quad size, not only the base `Particle` AABB: vanilla examples include a firework overlay reaching 7.1, explosion-sized particles, growing dragon-breath particles, scaled campfire smoke, and vibration particles whose quad size exceeds their default bounds. Cover the previous-to-current interpolated particle center segment as well. Unknown/custom extraction subclasses fail open until their render envelopes are proven.
- Compatibility risks: Sodium API/version drift; Particle Core wraps the same frustum expression; custom particle renderers and large billboard particles; stale/rebuilding Sodium visibility graphs.
- Implementation commit: None
- Benchmark scenarios and repetitions: Not run. Required: particle-heavy scene with many particles in hidden non-empty sections, ordinary gameplay control, and particles in empty/unloaded sections; compare Sodium visibility culling on/off with profiling disabled for final frame-time measurements.
- Before/after distributions: None
- Regressions: Unknown
- Validation evidence: Source inspection confirms the early extraction gate in Minecraft 1.21.11 and the section-visibility semantics in the inspected Sodium source. An opt-in baseline profiler now measures `ParticleEngine.extract` duration, `QuadParticleGroup` duration, per-extraction-call candidate counts, and vanilla frustum survivors/rejections with `-Dvantaboost.profileParticleExtraction=true`; it does not change visibility results. CI run [#45418003923](https://github.com/ItsDropper/VantaBoost/actions/runs/45418003923) passed build/tests, the headless client mixin smoke test for both profiler targets, and JAR upload. The Mixin config plugin excludes both particle diagnostics mixins entirely when the profiler property is absent, so no per-particle callback is installed in normal launches. CI enables the property to verify both profiler targets. No profiler capture or runtime benchmark has been collected yet. Detailed source analysis and implementation gate are in [RESEARCH.md](RESEARCH.md#d-sodium-aware-particle-section-culling).
- Rollback condition: Do not enable by default; disable the integration if any particle disappears while its billboard intersects a visible section or if added query overhead exceeds saved extraction work.
- Decision and rationale: Research candidate only. Do not implement until the vanilla particle subclass bounds are audited and a particle-heavy baseline demonstrates a meaningful render-thread cost.

### [VB-R11] Disabled occlusion dispatch fast path

- Status: Implemented — unbenchmarked
- Target Minecraft version: 1.21.11
- Subsystem: Entity and block-entity visibility filtering
- Relevant source paths: `EntityRendererOcclusionMixin`, `BlockEntityRenderDispatcherOcclusionMixin`, both occlusion cullers, and `VantaBoostMixinPlugin`
- Profile artifact and commit: None; implementation commits [47e3ae7](https://github.com/ItsDropper/VantaBoost/commit/47e3ae76bbb1db6a0d53852252d4a62bfd2ea5c4), [a475e5e](https://github.com/ItsDropper/VantaBoost/commit/a475e5e3bbe9a51570d237c1df0f5e812448706c), and [e23309a](https://github.com/ItsDropper/VantaBoost/commit/e23309ad2db70785ff2988b2b6d6eea9f6bc97e9)
- Measured baseline cost: Unknown; no runtime capture exists.
- Root cause: Initially, disabled culling wrappers still entered VantaBoost-specific dispatch on vanilla-visible candidates. The entity wrapper additionally evaluated renderer/name-tag eligibility before the culler rejected the disabled feature.
- Hypothesis: An early enable check avoids the policy path, while omitting culling mixins entirely when disabled removes the remaining wrapper and extraction-scope overhead.
- Proposed mechanism: Preserve defensive early returns and apply entity/block-entity mixins only when the matching startup enable flag is true and its force-disable flag is false. Apply shared ClientLevel invalidation only when either feature is active.
- Expected metrics: Lower render-thread CPU work in default-disabled entity-heavy and block-entity-heavy scenes. No numerical improvement is claimed.
- Correctness constraints: When enabled, preserve the wrapped vanilla/third-party operation exactly once and keep fail-open behavior. When disabled, relevant mixin handlers must not appear in transformed target classes.
- Compatibility risks: MixinExtras wrapper composition and mixin-config plugin name matching; validate both enabled and disabled target transformation.
- Implementation commits: [47e3ae7](https://github.com/ItsDropper/VantaBoost/commit/47e3ae76bbb1db6a0d53852252d4a62bfd2ea5c4), [a475e5e](https://github.com/ItsDropper/VantaBoost/commit/a475e5e3bbe9a51570d237c1df0f5e812448706c), and [e23309a](https://github.com/ItsDropper/VantaBoost/commit/e23309ad2db70785ff2988b2b6d6eea9f6bc97e9)
- Benchmark scenarios and repetitions: Not run. Required: identical entity-dense and village/block-entity scenes with properties omitted, comparing the original branch and current default launch using render-thread JFR and frame-time distributions; repeat with each culler enabled.
- Before/after distributions: None
- Regressions: Unknown
- Validation evidence: [Run #45424271521](https://github.com/ItsDropper/VantaBoost/actions/runs/45424271521) passed the initial disabled-path code build/smoke. [Run #45426844973](https://github.com/ItsDropper/VantaBoost/actions/runs/45426844973) passed build/tests, enabled-feature mixin smoke, default-disabled mixin smoke, and JAR upload. No runtime FPS benchmark has been collected.
- Rollback condition: Revert if enabled-mode behavior changes or if controlled measurements show no benefit and the gating introduces compatibility problems.
- Decision and rationale: Keep as a narrow default-overhead reduction. It is not performance-accepted until runtime measurement and visual correctness gates are complete.

### [VB-R12] Cache Iris shader-pack API resolution

- Status: Implemented — unbenchmarked
- Target Minecraft version: 1.21.11
- Subsystem: Entity-occlusion compatibility checks
- Relevant source path: `IrisShaderPackCompatibility`
- Profile artifact and commit: None
- Measured baseline cost: Unknown; no runtime profile isolates Iris API lookup cost.
- Root cause: The entity culler checks Iris once per main entity-extraction frame, but the compatibility helper repeated class lookup, method lookup, and singleton retrieval on every frame.
- Hypothesis: Caching the Iris API instance and method after the first successful resolution removes repeated reflection discovery from the per-frame compatibility check while preserving the same shader-pack decision.
- Proposed mechanism: Lazily resolve and cache the public Iris API on first use. Cache an unavailable sentinel on lookup/linkage/security failures and fail open; invoke the cached method on subsequent frames. Do not initialize or query Iris when the mod is absent.
- Expected metrics: Lower CPU time in the Iris-enabled entity-occlusion frame setup path. No numerical improvement is claimed.
- Correctness constraints: Active shader packs and unknown API states must continue to disable entity occlusion. No hard Iris dependency may be introduced.
- Compatibility risks: Iris API method visibility/signature changes; failures must remain fail-open.
- Implementation and test commits: [2ce93a5](https://github.com/ItsDropper/VantaBoost/commit/2ce93a5fb97fbc7d80eff74e9b6a53c0b466a546), [66f19d2](https://github.com/ItsDropper/VantaBoost/commit/66f19d2f806ab7bf5fadf29e129571012bbb7711), [bc829a4](https://github.com/ItsDropper/VantaBoost/commit/bc829a4571afecbf105076befc2e73b61d83982c), and [3016c8d](https://github.com/ItsDropper/VantaBoost/commit/3016c8d57c5b01c00bf26088ddd967c123671ea7)
- Benchmark scenarios and repetitions: Not run. Required: compare entity-extraction frame setup with Iris loaded and no shader pack, then with a shader pack active, before/after the cache; verify active-pack and API-failure paths never enable culling.
- Before/after distributions: None
- Regressions: Unknown
- Validation evidence: [Run #45425081341](https://github.com/ItsDropper/VantaBoost/actions/runs/45425081341) passed build/tests, mixin smoke, and JAR upload. [Run #45427657074](https://github.com/ItsDropper/VantaBoost/actions/runs/45427657074) passed the expanded test suite, including singleton discovery once, per-frame shader-pack state queries, and fail-open behavior when the optional Iris API throws; both enabled and default-disabled client smoke tests and JAR upload also passed.
- Rollback condition: Revert if Iris versions fail to resolve correctly, active shader packs do not reliably fail open, or profiling shows no benefit and the cache adds complexity.
- Decision and rationale: Keep as a narrow compatibility-path overhead reduction, not a performance-accepted optimization.

### [VB-R13] Remove disabled particle-profiler mixins from the hot path

- Status: Implemented — unbenchmarked
- Target Minecraft version: 1.21.11
- Subsystem: Particle render-state extraction diagnostics
- Relevant source paths: `VantaBoostMixinPlugin`, `ParticleEngineDiagnosticsMixin`, and `QuadParticleGroupDiagnosticsMixin`
- Profile artifact and commit: None; implementation commit [bdb7eb4](https://github.com/ItsDropper/VantaBoost/commit/bdb7eb4cb78f3ccec40296ab7ec41467e82d1be5)
- Measured baseline cost: Unknown; no runtime capture isolates the disabled profiler callback.
- Root cause: The frustum-expression diagnostics handler was invoked for every candidate particle even when its internal enabled flag immediately returned the original result. A branch inside the callback did not remove the callback from the per-particle path.
- Hypothesis: Excluding both profiler mixins at startup when the property is absent removes the per-particle instrumentation call entirely.
- Proposed mechanism: Apply the two particle diagnostics mixins only when `vantaboost.profileParticleExtraction=true`. The CI smoke launch explicitly enables the property to validate both targets.
- Expected metrics: No profiler callback or branch in the ordinary per-particle frustum path. No FPS gain is claimed.
- Correctness constraints: When profiling is enabled, preserve the original frustum result and counters must not alter visibility decisions.
- Compatibility risks: Mixin config plugin must match both fully qualified mixin names; CI verifies the enabled path and default-disabled smoke verifies their absence.
- Implementation commit: [bdb7eb4](https://github.com/ItsDropper/VantaBoost/commit/bdb7eb4cb78f3ccec40296ab7ec41467e82d1be5)
- Benchmark scenarios and repetitions: Not run. Required: compare default launch and profiler-enabled launch in a particle-heavy scene; use profiler-enabled runs only for diagnosis, not final frame-time comparison.
- Before/after distributions: None
- Regressions: Unknown
- Validation evidence: [Run #45425326353](https://github.com/ItsDropper/VantaBoost/actions/runs/45425326353) passed build/tests, enabled profiler-mixin smoke, and JAR upload. [Run #45426844973](https://github.com/ItsDropper/VantaBoost/actions/runs/45426844973) also passed the default-disabled mixin smoke.
- Rollback condition: Revert if opt-in profiler mixins fail to apply or their enabled output changes particle visibility.
- Decision and rationale: Keep; removing diagnostics from ordinary hot paths is preferable to relying on a per-particle disabled branch.

### [VB-R14] Conditionally apply optional culling and CI mixins

- Status: Implemented — unbenchmarked
- Target Minecraft version: 1.21.11
- Subsystem: Mixin startup and optional feature activation
- Relevant source paths: `VantaBoostMixinPlugin`, `ClientSmokeTestMixin`, and the entity/block-entity occlusion mixins
- Profile artifact and commit: None; implementation commits [a475e5e](https://github.com/ItsDropper/VantaBoost/commit/a475e5e3bbe9a51570d237c1df0f5e812448706c), [e23309a](https://github.com/ItsDropper/VantaBoost/commit/e23309ad2db70785ff2988b2b6d6eea9f6bc97e9), [913d523](https://github.com/ItsDropper/VantaBoost/commit/913d523bd1a34442dced6d900e551fd9fc4ab03e), [0378631](https://github.com/ItsDropper/VantaBoost/commit/03786315fb9d6464f0742c0cefd3f7a77f1801e9), and [03153ef](https://github.com/ItsDropper/VantaBoost/commit/03153ef682d22e4280ee9ba321d496b8dea0aaca)
- Measured baseline cost: Unknown; no runtime capture exists.
- Root cause: Experimental culling wrappers, shared invalidation hooks, and the CI-only tick probe were registered even when their features were disabled.
- Hypothesis: Applying only the mixins required by enabled startup properties removes unnecessary transformed handlers from normal launches.
- Proposed mechanism: Gate entity mixins on the entity enable/force-disable pair, block-entity mixins on the block-entity pair, shared ClientLevel invalidation on either active feature, and the smoke-test mixin on `vantaboost.ciSmoke`. Keep profiler mixins under their separate profiling property.
- Expected metrics: Fewer injected wrappers and no CI-only tick callback in normal launches. No numerical improvement is claimed.
- Correctness constraints: Preserve required mixins when enabled; omit them when disabled; do not directly load mixin classes from the smoke test. All feature properties are startup-only.
- Compatibility risks: Future mixin additions must be added to the plugin's feature sets and smoke assertions.
- Benchmark scenarios and repetitions: Not run; this is a startup/disabled-overhead reduction rather than a claimed rendering optimization.
- Before/after distributions: None
- Regressions: The first disabled-mode smoke exposed an illegal direct reference to an optional mixin interface. The probe now checks transformed interface names without loading mixin classes directly.
- Validation evidence: [Run #45428832038](https://github.com/ItsDropper/VantaBoost/actions/runs/45428832038) passed build/tests, full-enabled, entity-only, block-entity-only, and default-disabled mixin smoke tests, plus JAR upload.
- Rollback condition: Revert if any required enabled mixin is omitted or any disabled optional mixin remains applied.
- Decision and rationale: Keep; optional features should not impose injected runtime work when they are not enabled.

### [VB-R15] Cache Iris mod presence at startup

- Status: Implemented — unbenchmarked
- Target Minecraft version: 1.21.11
- Subsystem: Entity and block-entity occlusion compatibility checks
- Relevant source paths: `EntityOcclusionCuller` and `BlockEntityOcclusionCuller`
- Profile artifact and commit: None; implementation commit [810c169](https://github.com/ItsDropper/VantaBoost/commit/810c169892e8258494530a598aa8f34094edf8e8)
- Measured baseline cost: Unknown; no profile isolates FabricLoader lookup cost.
- Root cause: Both extraction-start methods queried `FabricLoader.isModLoaded("iris")` on every frame even though the loaded mod set is fixed after startup.
- Hypothesis: Caching the Iris-presence result once per culler removes a redundant loader lookup from each extraction frame.
- Proposed mechanism: Initialize a static final `IRIS_LOADED` only when that culler is enabled and no unsupported renderer has disabled it; pass the cached value to the Iris compatibility helper. This follows the same startup-cache pattern used by [Nvidium's IrisCheck](https://github.com/MCRcortex/nvidium/blob/dev/src/main/java/me/cortex/nvidium/sodiumCompat/IrisCheck.java).
- Expected metrics: Fewer FabricLoader lookups in enabled entity/block-entity extraction paths. No numerical improvement is claimed.
- Correctness constraints: Preserve the shader-pack fail-open check when Iris is loaded; skip the lookup entirely when the culler is disabled or already incompatible.
- Compatibility risks: Mod presence is assumed immutable after Fabric startup, which matches Fabric's normal lifecycle.
- Benchmark scenarios and repetitions: Not run. Required: compare extraction-frame setup with Iris installed and absent, with each culler enabled, using render-thread JFR; no runtime claim is made from source inspection alone.
- Before/after distributions: None
- Regressions: Unknown
- Validation evidence: [Run #45430122580](https://github.com/ItsDropper/VantaBoost/actions/runs/45430122580) passed build/tests, full-enabled, entity-only, block-entity-only, and default-disabled client smoke tests, plus JAR upload. This verifies the cached flag does not disturb any mixin configuration; it does not measure runtime lookup savings.
- Rollback condition: Revert if Iris is not detected correctly in supported launch configurations or if runtime profiling shows no benefit and the cached state complicates compatibility.
- Decision and rationale: Keep as a narrow immutable-state lookup reduction; not performance-accepted until runtime measurement.

### [VB-R16] Circuit-break failed Iris API invocations

- Status: Implemented — unbenchmarked
- Target Minecraft version: 1.21.11
- Subsystem: Optional Iris shader-pack compatibility
- Relevant source path: `IrisShaderPackCompatibility`
- Profile artifact: None; implementation commit [258256f](https://github.com/ItsDropper/VantaBoost/commit/258256f4aaf58f17edde5e61e7a513419492eafb).
- Measured baseline cost: Unknown; no profile isolates reflective invocation failure overhead.
- Root cause: API discovery failures are cached, but a successfully resolved Iris API whose `isShaderPackInUse` invocation later throws is invoked again on every entity/block-entity extraction frame.
- Hypothesis: Marking the optional API unavailable after the first invocation failure preserves fail-open correctness and avoids repeated failing reflection calls.
- Proposed mechanism: Replace the cached access with the existing unavailable sentinel in the invocation exception handler. Subsequent checks return active/unsafe immediately without calling Iris again.
- Expected metrics: At most one failed API invocation per process/classloader cache lifetime instead of one per extraction frame after failure. No numerical frame-time improvement is claimed.
- Correctness constraints: Any unknown Iris state must continue to disable occlusion. A transient API exception intentionally disables the optimization for the remainder of the process; restart Minecraft to retry.
- Compatibility risks: A temporary Iris API failure becomes sticky until restart. This is conservative because resuming culling without a trustworthy shader-pack state could hide rendered geometry.
- Benchmark scenarios and repetitions: Not run; the change affects only an exceptional compatibility path.
- Before/after distributions: None
- Regressions: None known.
- Validation evidence: [Run #45436559073](https://github.com/ItsDropper/VantaBoost/actions/runs/45436559073) passed build/tests, all four client mixin smoke configurations, and JAR upload. The Iris compatibility test verifies the first failed invocation fails open and later checks do not invoke the broken method again.
- Rollback condition: Revert only if supported Iris versions are observed to throw transiently and require automatic recovery during the same process.
- Decision and rationale: Keep; fail-open compatibility failures should not generate repeated reflective work on every frame.

### [VB-R17] Fail closed when renderer reflection cannot resolve signatures

- Status: Implemented — compatibility hardening
- Target Minecraft version: 1.21.11
- Subsystem: Entity renderer eligibility detection
- Relevant source path: `RendererOverridePolicy`
- Profile artifact and commit: Not applicable; this is a correctness/compatibility guard.
- Root cause: Renderer inspection catches `SecurityException` only. Java reflection can also throw linkage or runtime failures when optional types referenced by a modded renderer's method signatures cannot be resolved.
- Hypothesis: Treating every reflection inspection failure as an unsafe renderer prevents an optional/modded renderer from crashing entity extraction or being incorrectly accepted for occlusion. A class-loader-isolated test fixture with an unresolved method-signature type exercises the linkage-error path.
- Proposed mechanism: Catch `LinkageError` and `RuntimeException` around declared-method and parameter-type inspection, and return the existing fail-closed result.
- Expected metrics: No performance claim. The change only affects renderer classes whose reflection inspection fails.
- Correctness constraints: Any uncertain renderer must remain visible; do not swallow fatal VM errors outside the narrowly scoped reflection operation.
- Compatibility risks: A renderer with an unusual signature that cannot be inspected will be excluded from occlusion, reducing culling opportunities rather than correctness.
- Benchmark scenarios and repetitions: Not applicable.
- Before/after distributions: None
- Regressions: None known.
- Implementation commit: [2cea488](https://github.com/ItsDropper/VantaBoost/commit/2cea4881a53b1d5708eb1ce8f548c5ef437b0031).
- Regression test commits: [93ff07a](https://github.com/ItsDropper/VantaBoost/commit/93ff07aa6945cbb8518fe3afb9b9bd4160323287) and [db19720](https://github.com/ItsDropper/VantaBoost/commit/db197209cb037a7c5425e0b89c051bca3c86db6e).
- Validation evidence: [Run #45438687366](https://github.com/ItsDropper/VantaBoost/actions/runs/45438687366) passed build/tests, the isolated-classloader test proving unresolved method-signature types throw a linkage error, all four client mixin smoke configurations, and JAR upload.
- Rollback condition: Revert only if the broader catch masks a recoverable condition needed for supported renderer inspection; visible fallback is intentional.
- Decision and rationale: Keep; compatibility uncertainty must disable culling, not crash the render path.

### [VB-R18] Add bounded p95/p99 latency reporting to occlusion diagnostics

- Status: Implemented — diagnostic instrumentation only
- Target Minecraft version: 1.21.11
- Subsystem: Entity and block-entity occlusion diagnostics
- Relevant source paths: `NanoHistogram`, `EntityOcclusionDiagnostics`, and `BlockEntityOcclusionDiagnostics`
- Profile artifact: None; diagnostic implementation commits [ca07864](https://github.com/ItsDropper/VantaBoost/commit/ca0786441d9fe9ada39dfeb6aa2338532a250101), [7adb241](https://github.com/ItsDropper/VantaBoost/commit/7adb2411449ca49d98d556737862ad40696480ce), and [a6247e8](https://github.com/ItsDropper/VantaBoost/commit/a6247e8b1b01142eeda7676f06d71a39928422cc); histogram boundary test commit [14f5932](https://github.com/ItsDropper/VantaBoost/commit/14f59321a9abf2a092c60a04d41a2156bb7da988). This adds measurement resolution, not a performance optimization.
- Root cause: Diagnostic reports exposed average and maximum candidate/query duration only. Averages hide tail latency, while a single maximum is highly sensitive to one-off scheduling pauses.
- Hypothesis: Fixed-memory logarithmic histograms can report approximate p95/p99 upper bounds for candidate and query durations without allocating per sample.
- Proposed mechanism: Record timings in 64 power-of-two nanosecond buckets only when the corresponding opt-in profiler is enabled; report bucket upper bounds at each 300-frame interval and reset the histograms with the existing counters.
- Expected metrics: p95/p99 culler and query latency become observable alongside averages and maxima. No runtime FPS gain is claimed.
- Correctness constraints: Diagnostics must not change visibility decisions. Histograms use constant memory, and the disabled profiler path must not record samples.
- Compatibility risks: Percentiles are bucket upper bounds, not exact order statistics; the output labels and docs must make that approximation clear.
- Benchmark scenarios and repetitions: Use the existing entity-dense and village/block-entity diagnostic scenarios; repeat each 300-frame report at least five times before interpreting tails.
- Before/after distributions: None; this improves instrumentation rather than changing the culling algorithm.
- Regressions: Profiling-enabled runs perform a small fixed-array increment per timing sample. Histogram storage is allocated only when the corresponding profiler property is enabled; normal launches allocate no histogram arrays.
- Validation evidence: [Run #45437262468](https://github.com/ItsDropper/VantaBoost/actions/runs/45437262468) passed the NanoHistogram unit tests, build, all four client mixin smoke configurations, and JAR upload. [Run #45437425053](https://github.com/ItsDropper/VantaBoost/actions/runs/45437425053) repeated validation after making histogram allocation opt-in. [Run #45439156805](https://github.com/ItsDropper/VantaBoost/actions/runs/45439156805) passed again after restricting the helper to package scope, and [run #45439282671](https://github.com/ItsDropper/VantaBoost/actions/runs/45439282671) included the Long.MAX_VALUE bucket-boundary test.
- Rollback condition: Revert if profiling overhead becomes material or histogram output is mistaken for exact p95/p99 measurements.
- Decision and rationale: Keep; tail latency is required to evaluate whether experimental culling work causes frame-time spikes.

### [VB-R19] Add tail-latency reporting to particle extraction diagnostics

- Status: Implemented — diagnostic instrumentation only
- Target Minecraft version: 1.21.11
- Subsystem: Particle engine and quad-particle-group extraction
- Relevant source paths: `ParticleExtractionDiagnostics` and `NanoHistogram`
- Profile artifact: None; implementation commit [7c256c5](https://github.com/ItsDropper/VantaBoost/commit/7c256c590e6651ae66b2bac426c49c9fb5b37f52); this adds measurement resolution, not a particle optimization.
- Root cause: The particle profiler reported average and maximum engine extraction time but could not distinguish recurring slow extraction calls from one-off outliers; quad-group timing had only an average.
- Hypothesis: Fixed-memory logarithmic histograms can expose approximate p95/p99 latency for complete engine extraction calls and individual quad-group extraction calls without per-sample allocation.
- Proposed mechanism: Record elapsed values into two 64-bucket histograms only when particle profiling is enabled; report bucket upper bounds and reset with the existing 300-call counters.
- Expected metrics: p95/p99 engine extraction and quad-group extraction latency become visible alongside average and maximum values. No runtime FPS gain is claimed.
- Correctness constraints: Preserve all original frustum decisions and particle extraction behavior. Histogram storage must not be allocated when profiling is disabled.
- Compatibility risks: Percentiles are approximate bucket upper bounds, not exact order statistics; profiling-enabled measurements include instrumentation overhead.
- Benchmark scenarios and repetitions: Particle-heavy fixed scene; collect at least five 300-call reports, then repeat final frame-time/JFR runs with profiling disabled.
- Before/after distributions: None; this improves instrumentation rather than changing particle rendering.
- Regressions: Profiling-enabled runs add fixed-array increments at extraction boundaries. Normal launches do not allocate histogram arrays.
- Validation evidence: [Run #45437699146](https://github.com/ItsDropper/VantaBoost/actions/runs/45437699146) passed build/tests, all four client mixin smoke configurations, and JAR upload. The original frustum visibility result remains unchanged.
- Rollback condition: Revert if profiling overhead becomes material or the approximate percentile output is misinterpreted as exact p95/p99.
- Decision and rationale: Keep; tail latency is necessary to judge whether a future Sodium-aware particle section test is worth implementing.

## Initial state

The initial repository commit established project structure only and made no performance claims. Research entries above are hypotheses, not accepted optimizations.


### [VB-R25] Non-blocking OpenGL GPU timestamp capture

- Status: Implemented — diagnostic instrumentation only; no FPS optimization claim
- Target Minecraft version: 1.21.11
- Subsystem: Render-loop GPU timing
- Relevant source paths: `OpenGlGpuTimeCapture`, `FrameTimeCapture`, `MinecraftFrameCaptureMixin`; LWJGL 3.3 OpenGL timestamp-query API
- Profile artifact and commit: User-provided CPU-only F8 captures establish the current measurement gap; implementation commit is recorded in Git history.
- Measured baseline cost: Unknown; no GPU timestamps have been collected yet.
- Root cause: Existing F8 capture measured wall-clock `Minecraft.runTick(true)` duration only, so it could not distinguish CPU-side frame-loop cost from GPU timeline cost.
- Hypothesis: Non-blocking GL timestamp queries around the rendered runTick interval will classify OpenGL runs as CPU-limited or GPU-limited without forcing a GPU wait.
- Proposed mechanism: Use a fixed 128-slot pair-query ring. Poll `GL_QUERY_RESULT_AVAILABLE` before reading results; never request an unavailable result. Store resolved samples by CPU-frame index and report missing/dropped samples.
- Expected metrics: GPU timestamp interval per captured frame, average, p50/p95/p99, sample count, and dropped-query count. No FPS gain is expected from this diagnostics-only change.
- Correctness constraints: No synchronous GPU readback, no query polling outside the render thread, no query instrumentation unless `-Dvantaboost.profileGpuTime=true`, and no incorrect Vulkan label.
- Compatibility risks: Requires OpenGL 3.3 timer queries. Deliberately disables itself when Polydium or VulkanMod is installed because backend selection is not exposed through a neutral API here. Query timing may perturb the measured workload.
- Implementation commit: See Git history.
- Benchmark scenarios and repetitions: Capture the same scenes used for CPU timing; use the GPU data only for bottleneck classification, then disable instrumentation for FPS acceptance runs.
- Before/after distributions: None.
- Regressions: None known; runtime validation is pending.
- Validation evidence: Source-level API signatures checked against LWJGL 3.3.3 Javadocs. Gradle build and in-game query availability still need CI/runtime confirmation.
- Rollback condition: Remove or revise if query polling stalls, causes render errors, or produces unstable/non-monotonic timestamps on supported drivers.
- Decision and rationale: Keep as opt-in diagnostics because the previous capture lacked GPU-side information.

### Vulkan backend feasibility (2026-12-12)

Polydium advertises a Vulkan backport for Minecraft 1.21.11 and Sodium compatibility. Its repository is licensed under PolyForm Shield 1.0.0, whose non-compete clause creates a material licensing conflict for integrating its implementation into an independent competing performance mod. VantaBoost will not copy, derive from, bundle, or add a runtime/API dependency on Polydium without explicit permission and appropriate review.

A genuine in-tree Vulkan backend is not a small mixin optimization. It requires a coherent graphics-device, resource, pipeline, command submission, synchronization, swapchain, shader, reload, and Sodium/mod compatibility implementation. No Vulkan backend is implemented by VB-R25. See [VULKAN_BACKEND.md](VULKAN_BACKEND.md) for the independent implementation gates.


### [VB-R26] Audit an independently licensed 1.21.11 Vulkan/Sodium implementation

- Status: Investigating — source audit only; no VantaBoost renderer code changed
- Target Minecraft version: 1.21.11, Fabric, Java 21
- Subsystem: Graphics backend, swapchain, GPU resources, shader pipelines, Sodium terrain
- Relevant source paths: VantaBoost `build.gradle`, `gradle.properties`, `docs/VULKAN_BACKEND.md`; external Velo Client `vulkan/java/net/veloclient/velo/vk/` and its root `build.gradle.kts`
- External source: [velo345/velo-client](https://github.com/velo345/velo-client), [MIT license](https://github.com/velo345/velo-client/blob/main/LICENSE)
- Evidence: The external 1.21.11 source tree contains a Vulkan `GpuDevice`, command encoder, resource wrappers, pipeline compiler, submission stream, swapchain presenter, timer pool, and Sodium 0.8 terrain adapter. Its build selects LWJGL 3.3.3 and includes Vulkan, shaderc, and VMA modules for 1.21.11.
- Root cause: The previous feasibility note treated a separately licensed backend as a future prerequisite. A concrete MIT-licensed implementation for the same Minecraft target already exists.
- Porting risk: The external project couples the backend to its own client lifecycle and uses Yarn-mapped Minecraft names in several integration points. VantaBoost uses official Mojang mappings. Its renderer cannot be dropped into this repository as-is.
- Hypothesis: A careful source/mapping audit of this implementation can reduce the cost and uncertainty of an independent VantaBoost integration, provided every target is verified against the resolved 1.21.11 game jar and the license notice is retained for any reused code.
- Proposed mechanism: Audit exact 1.21.11 source revision, map call sites, isolate Velo-specific dependencies, and port the device/bootstrap/Sodium boundaries into VantaBoost-owned lifecycle code in independently verifiable stages.
- Expected metrics: No performance claim at this stage. The audit identifies implementation scope only.
- Correctness constraints: Backend selection must happen before GLFW creates an OpenGL context; OpenGL fallback must remain available; no guessed mixin targets; Sodium terrain rendering must preserve vertex formats, shader semantics, ordering, and GPU resource lifetime.
- Compatibility risks: Vulkan 1.3 feature requirements, driver variance, LWJGL native packaging, Yarn-to-official mapping differences, GL-dependent mods, shader packs, and Sodium internal API fragility.
- Implementation commit: None yet.
- Benchmark scenarios and repetitions: Not applicable until a VantaBoost Vulkan renderer exists.
- Before/after distributions: None.
- Validation evidence: External source tree and build configuration inspected; no VantaBoost code/build/runtime validation performed for Vulkan.
- Rollback condition: Do not merge a partial renderer that cannot complete a vanilla clear/present lifecycle or that breaks the OpenGL fallback.
- Decision and rationale: Continue investigation using this source as a technical reference. This entry is not an implementation or a performance acceptance.


### [VB-VK1] Initial Minecraft 1.21.11 Vulkan backend port

- Status: Experimental implementation in PR; build and runtime validation pending
- Target Minecraft version: 1.21.11
- Subsystem: Graphics backend, GPU resources, command submission, presentation, Sodium terrain adapter
- Source paths: `vulkan-backend/` and root Loom packaging configuration
- Upstream source: MIT-licensed Velo Client 1.21.11 Vulkan implementation; notice retained in `vulkan-backend/LICENSE-MIT.txt`. No Polydium source is used.
- Implementation: Separate Yarn-mapped Loom subproject, Vulkan 1.3 device and swapchain path, Minecraft GPU resource/command abstractions, shader translation, frame synchronization, presentation, opt-in bootstrap, and source-level Sodium 0.8.12 terrain adapter.
- Integration note: The main branch's Vulkan preflight and client entrypoint are retained. The nested backend remains a separate mod and must be loaded through the root project's include dependency.
- Validation evidence: No successful build, nested-jar inspection, Vulkan runtime launch, Sodium terrain test, or controlled benchmark is established by this merge-conflict resolution.
- Performance: No FPS improvement is claimed.
- Decision: Keep opt-in and experimental until build, runtime, visual, compatibility, and benchmark gates pass.


### [VB-R25] Address-based per-draw terrain records and mesh-shader resource access

- Status: Implemented — build/runtime validation pending
- Target Minecraft version: 1.21.11
- Subsystem: Sodium Vulkan terrain task/mesh shaders
- Relevant source paths: `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/SodiumTerrain.java`, `VkMeshPipeline.java`, `SodiumCommands.java`, `VkBufferArena.java`, and `VkCore.java`
- Profile artifact and commit: No runtime profile captured. Implementation commits: `c5fb6fa` through `4bbfa25`.
- Measured baseline cost: None. This is a prerequisite architecture change, not a measured optimization.
- Root cause: The previous task/mesh shader path bound one region's vertex, index, and chunk-data buffers as descriptors and supplied one region offset through push constants. That resource model cannot safely process draws from different Sodium regions in one task dispatch.
- Hypothesis: A fixed-layout per-draw record containing each draw's geometry and chunk-data device addresses plus its region transform allows task and mesh shader invocations to select resources independently. This removes the single-region resource assumption needed by the later cross-region scheduler.
- Proposed mechanism: Define a 64-byte std430 record: index count, first index, signed vertex offset, reserved word, three 64-bit device addresses, region offset, and current time. Populate one record per current Sodium draw. Convert the Sodium ChunkData std140 block into a std140 buffer-reference block and access vertex/index/chunk data through per-record buffer references. Keep the conventional indexed indirect command list for fallback.
- Expected metrics: No direct FPS gain is expected from this wave. It currently still submits one mesh-task dispatch per Sodium region. The next scheduler wave can use the records to batch compatible regions and should reduce CPU dispatch/setup overhead if profiling confirms that overhead is material.
- Correctness constraints: Preserve signed vertex offsets, index offsets, exact std140 chunk-data layout, region-specific frustum bounds, task payload indexing, and resource lifetime until the referencing submission completes. Never use a zero or transient-ring device address.
- Compatibility risks: The mesh path is now gated on Vulkan buffer-device-address support and valid arena-backed addresses. Unsupported chunk-block layouts, absent BDA, or transient storage must remain on the indexed fallback. Mesh/task shader support remains independently required.
- Implementation commit: Latest source commit at time of entry: `4bbfa259`.
- Benchmark scenarios and repetitions: Not run; no in-game hardware benchmark available during implementation.
- Before/after distributions: None.
- Regressions: Not yet assessed.
- Validation evidence: CI runs for this change are blocked during Gradle project configuration because JitPack cannot resolve the optional `vanta-api` compile-only artifact. This occurs before Java compilation and does not validate the shader changes. Shader compilation and live rendering remain unverified.
- Rollback condition: Revert the address-based path if shader compilation, validation-layer checks, or visual comparison reveals incorrect record layout, chunk-data access, culling, or geometry. Keep indexed fallback available throughout.
- Decision and rationale: Keep as an unaccepted implementation prerequisite pending successful build, shader compilation, runtime validation, and controlled benchmarking.

### [VB-R25] Batch compatible Sodium regions into one GPU mesh dispatch

- Status: Implemented — awaiting Vulkan runtime and hardware benchmark validation
- Target Minecraft version: 1.21.11
- Subsystem: Sodium terrain GPU-driven mesh/task submission
- Relevant source paths: `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/SodiumTerrain.java`, `VkMeshPipeline.java`, and `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mixin/sodium/ShaderChunkRendererMixin.java`
- Profile artifact and commit: No target-hardware profile exists yet. Implementation commits: [a26800d](https://github.com/ItsDropper/VantaBoost/commit/a26800da98a91f7da948b5e71d48eb8d9d3416e1), [be27a59](https://github.com/ItsDropper/VantaBoost/commit/be27a591f4c96435563ec384aa6622889759478e), [29a57ff](https://github.com/ItsDropper/VantaBoost/commit/29a57ff1e2e20072127b8fc2a74b25f29bca9bb1), [543a673](https://github.com/ItsDropper/VantaBoost/commit/543a67383f7d1271e0b4e99fc3181802af9c2905), [a8cd844](https://github.com/ItsDropper/VantaBoost/commit/a8cd84425ea1db22a176429494d88240a4972426), [6501645](https://github.com/ItsDropper/VantaBoost/commit/650164597423839db2a591f13ec7ec44e1af21de), [aff8304](https://github.com/ItsDropper/VantaBoost/commit/aff8304ae48b1a7c9cf7b2cc596443bc491a00dd), and [0e883e3](https://github.com/ItsDropper/VantaBoost/commit/0e883e35b828dace6a72f30916adee9670506340).
- Measured baseline cost: Not measured.
- Root cause: The mesh path previously pushed one draw-table descriptor and issued one task/mesh dispatch for each Sodium region. It also built the indexed-indirect fallback command buffer before knowing whether the mesh path would handle the draw.
- Hypothesis: Compatible region records can share one contiguous storage-buffer table because each 64-byte record already carries the region-specific vertex, index, chunk-data addresses, region offset, and current time. One pass-level dispatch should reduce mesh-path dispatch and descriptor-update count; lazy fallback construction should avoid unused per-region indirect uploads. The mesh path should also skip the conventional terrain pipeline descriptor writes, push descriptors, push constants, and vertex/index buffer binds entirely.
- Proposed mechanism: Queue compatible region table pointers and immutable draw metadata during the pass; copy them into one aggregate GPU-visible table and dispatch once at pass end. Flush on target changes, incompatible pipeline/global/texture/matrix state, storage-range limits, or indexed fallback. Construct the conventional indexed command list only when fallback is actually used. The queue now uses reusable primitive arrays and one persistent pair of matrices rather than allocating a PendingMeshDraw object and two matrices per region. Conventional descriptor/pipeline/buffer binding is deferred until the indexed fallback is selected; chunk storage residency is resolved before mesh-path selection.
- Expected metrics: Fewer task/mesh dispatches and mesh draw-table descriptor updates per terrain pass; fewer transient indirect-buffer writes on the mesh path. No FPS gain is claimed until measured.
- Correctness constraints: Preserve region record order, keep source ring allocations alive through the aggregate copy, flush before render-target transitions and fallback draws, rebind the indexed pipeline after a mesh flush, and cap the aggregate table at maxStorageBufferRange.
- Compatibility risks: Vulkan task/mesh shader runtime behavior and state transitions still require validation on supported hardware. Shader-pack and shadow paths remain excluded from this mesh batching path.
- Benchmark scenarios and repetitions: Pending target hardware. Compare identical dense-terrain/forest scenes with the GPU mesh path enabled and disabled; collect average FPS, p50/p95/p99 frame times, CPU render-thread time, dispatch counts, and GPU time over repeated warm runs.
- Before/after distributions: None.
- Regressions: None known; CI for the final commit is pending.
- Validation evidence: The batching/teardown revisions through [a8cd844](https://github.com/ItsDropper/VantaBoost/commit/a8cd84425ea1db22a176429494d88240a4972426) passed full CI, including build/tests and all configured client-mixin smoke tests. The allocation-reduction and conventional-state-skip commits [6501645](https://github.com/ItsDropper/VantaBoost/commit/650164597423839db2a591f13ec7ec44e1af21de), [aff8304](https://github.com/ItsDropper/VantaBoost/commit/aff8304ae48b1a7c9cf7b2cc596443bc491a00dd), and [0e883e3](https://github.com/ItsDropper/VantaBoost/commit/0e883e35b828dace6a72f30916adee9670506340) have CI runs in progress. This is not runtime rendering validation.
- Rollback condition: Revert the batching path if visual output differs, validation-layer errors occur, or repeated target-hardware runs show no meaningful reduction in render-thread/dispatch cost or show frame-time regressions.
- Decision and rationale: Keep as an experimental implementation pending build, runtime, and benchmark evidence.

### [VB-VK3] Single-copy staging for batched GPU terrain draw tables

- Status: Implemented — build and Vulkan runtime validation pending
- Target Minecraft version: 1.21.11
- Subsystem: Sodium Vulkan mesh/task terrain submission
- Relevant source path: `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/SodiumTerrain.java`
- Implementation commit: [023ad3c](https://github.com/ItsDropper/VantaBoost/commit/023ad3c585e47a3a2682872b66178feae7f7452c)
- Root cause: Each region previously allocated a separate GPU-visible ring slice for its draw records. At batch flush, those slices were copied again into a contiguous aggregate slice for the single mesh dispatch. This created per-region ring allocation/alignment overhead and an extra CPU copy of every draw record.
- Hypothesis: Reusable native staging memory can hold each region's records until the pass batch is flushed. One contiguous GPU-visible allocation and one copy at flush should reduce allocator churn, GPU-ring consumption, and CPU memory traffic while preserving the existing single aggregate descriptor/dispatch.
- Mechanism: Reuse a growable native scratch allocation to generate one region's 64-byte records. Append compatible region records immediately into a reusable contiguous native batch buffer. At flush, allocate one GPU-visible ring slice and copy the contiguous batch once. Flush pending data before terrain shader cleanup; release both native allocations on terrain close.
- Expected metrics: One GPU ring allocation per compatible batch instead of per region plus aggregate; one contiguous native-to-GPU-visible copy instead of per-region ring writes followed by aggregate copies. No FPS gain is claimed until measured.
- Correctness constraints: The region scratch buffer is copied into batch staging synchronously before it is reused; batch staging remains valid until flush; the GPU-visible aggregate ring allocation remains protected by the existing submission serial lifetime. Preserve draw-record order and maxStorageBufferRange checks.
- Compatibility risks: Native staging growth and cleanup must be exercised through shader reload, renderer teardown, and device shutdown. The implementation does not change shader layouts, visibility decisions, or draw ordering.
- Benchmark plan: Compare identical scenes and GPU mesh path toggles. Record CPU render-thread time, per-frame staging bytes, ring allocation count, dispatch count, average FPS, and p50/p95/p99 frame times. Repeat with instrumentation disabled for acceptance runs.
- Before/after distributions: None yet.
- Validation evidence: CI run pending. Vulkan runtime and validation-layer testing remain required.
- Rollback condition: Revert if native memory lifetime errors, teardown leaks, visual differences, validation-layer errors, or frame-time regressions appear.
- Decision: Keep experimental pending CI, runtime, and controlled benchmark evidence.



### [VB-VK4] Split per-draw commands from per-region GPU metadata

- Status: Implemented — CI and Vulkan runtime validation pending
- Target Minecraft version: 1.21.11
- Subsystem: Sodium Vulkan task/mesh terrain path
- Relevant source paths: `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/SodiumTerrain.java` and `VkMeshPipeline.java`
- Implementation commits: [87e3fa4](https://github.com/ItsDropper/VantaBoost/commit/87e3fa40db322bb48eeb63b787a4f0c782d75650), [efca770](https://github.com/ItsDropper/VantaBoost/commit/efca7700773e38f3b0defc7a60f85e54ad914dd6), [9ced2f1](https://github.com/ItsDropper/VantaBoost/commit/9ced2f17d91496f7cb8ae9198fd71c1482d455da), [bcff083](https://github.com/ItsDropper/VantaBoost/commit/bcff083d704c01cddf77b09952d240146932f279), and [000eb98](https://github.com/ItsDropper/VantaBoost/commit/000eb98ea8058044a49f0cf140c81aa70328fb9e).
- Root cause: The previous 64-byte draw record repeated three 64-bit buffer device addresses, region position, and animation time for every section draw in the same Sodium tessellation. Those fields are identical for all records emitted from one region in a batch.
- Mechanism: Split the GPU ABI into a 16-byte per-section draw record (index count, first index, vertex offset, region-table index) and a 40-byte per-region record (three device addresses, three scalar position components, and current time). The task and mesh shaders read the region record through binding 7. The existing draw records remain at binding 6. Batch staging appends one region record per queued region and patches each section record with its region-table index.
- Expected effect: Reduce draw-table bytes from 64 bytes per section to 16 bytes per section plus 40 bytes per region. For a region containing 10 section draws, this changes the table payload from 640 bytes to 200 bytes (68.75% less). This is a deterministic data-volume reduction, not a measured FPS claim. It also reduces repeated device-address loads from the draw table.
- Correctness constraints: Preserve std430 offsets exactly (draw stride 16, region stride 40); keep region indices local to each flushed batch; keep the two storage-buffer ranges within `maxStorageBufferRange`; ensure both staging allocations remain valid through the aggregate copy; preserve per-region culling bounds and animation time; bind both storage buffers for task and mesh stages.
- Validation plan: Gradle build/tests and task shader compilation in CI; verify generated mesh shader compilation on the live path; Vulkan validation-layer run; compare rendered frames for normal terrain, animated blocks, camera movement, and region rebuilds; then benchmark draw-table bytes, CPU render-thread time, GPU time, and p50/p95/p99 frame times.
- Benchmark results: None yet. Do not treat this change as accepted for performance until runtime correctness and controlled hardware measurements pass.
- Rollback condition: Revert if shader compilation fails, region index/stride validation reports errors, visuals differ, or measured frame times regress.


### [VB-VK5] Narrow render-target synchronization source stages

- Status: Implemented — CI and Vulkan runtime validation pending
- Subsystem: Vulkan command stream and dynamic rendering transitions
- Relevant source paths: `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/VkStream.java` and `vulkan-backend/src/test/java/dev/itsdropper/vantaboost/vulkan/mc/VkMeshShaderSourceTest.java`
- Implementation commits: [0da4346](https://github.com/ItsDropper/VantaBoost/commit/0da4346da9d9dfd417f870ec99a2ad47355c61be), [481ab95](https://github.com/ItsDropper/VantaBoost/commit/481ab95a356063b6d0183b47cb65f494989148ca), and [8e23889](https://github.com/ItsDropper/VantaBoost/commit/8e238890ca6d0d6201a3591951474f7e3018a108).
- Root cause: Each render-target transition used a global memory barrier with `ALL_COMMANDS` as its source stage. This unnecessarily included command classes unrelated to graphics attachment and draw consumption.
- Mechanism: The render transition now sources writes from `ALL_GRAPHICS | TRANSFER`, while retaining the existing graphics and draw-indirect destination scope. Compute dispatches already publish their writes through an explicit `COMPUTE_SHADER -> ALL_COMMANDS` barrier after dispatch, so they do not need to be re-synchronized as source writes at every later render-target switch. Transfer uploads remain covered.
- Expected effect: Reduce the source-stage dependency scope at every dynamic-rendering target switch, giving the driver more freedom to overlap unrelated work. This is a synchronization-scope optimization; no frame-time or FPS gain has been measured.
- Correctness constraints: Preserve the post-compute dependency in `VkCommandEncoderImpl.dispatch`; preserve transfer ordering in `beforeTransfer` and `transferBarrier`; validate task/mesh, indexed fallback, shader-pack compute, uploads, readbacks, and target changes.
- Validation plan: Gradle build/tests; Vulkan validation layers; inspect synchronization validation output; compare frame-time p50/p95/p99 and GPU timestamps in a fixed scene with target-switch-heavy passes.
- Benchmark results: None yet. Do not treat this as an accepted FPS improvement until runtime validation and controlled measurements pass.
- Rollback condition: Revert if synchronization validation reports hazards, rendered output changes, or p95/p99 frame times regress.

### [VB-VK6] Instrument presenter and frame-queue stalls

- Status: Instrumentation implemented — CI pending; hardware timing data required before changing queue policy
- Subsystem: Vulkan presentation, swapchain acquisition, and CPU/GPU frame queue
- Relevant source path: `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/VkPresenter.java`
- Root cause under investigation: The render thread can wait for the presentation thread to finish presenting/acquiring the next swapchain image (`idle()`), and it can wait for an older GPU timeline submission when the configured frames-in-flight limit is reached. These are different sources of frame pacing stalls and must not be conflated.
- Mechanism: When `-Dvantaboost.vulkan.stats=true` is enabled, sample endFrame CPU duration, render-thread idle wait, frame-fence wait, synchronous and presenter-thread swapchain acquisition, acquire-semaphore reuse waits, and handoff semaphore reuse waits. A fixed 32-bucket primitive histogram estimates endFrame CPU p95/p99; counters aggregate over 2,000 frames and emit averages, tail estimates, and maxima. No per-frame objects or logging are added to the hot path when stats are disabled.
- Expected effect: No direct FPS gain. The instrumentation identifies whether p95/p99 stutter is dominated by present/acquire handoff, GPU queue saturation, or CPU-side endFrame overhead, so the next scheduling change can target the actual bottleneck.
- Correctness constraints: Preserve present-thread ownership of swapchain operations, binary semaphore wait/signal ordering, frame serial limits, and acquire semaphore reuse. Do not raise the default frames-in-flight count without latency measurements.
- Benchmark plan: On the target GPU, collect repeated warm runs at frames=1, 2, and 3 with identical scenes and VSync settings. Record average FPS, 1% lows, p95/p99 frame times from an external frame-time capture, GPU timestamps, and the new wait breakdown. Repeat with stats disabled for final performance comparisons.
- Benchmark results: None yet.
- Rollback condition: Remove or gate any instrumentation that measurably changes frame pacing when disabled, or any instrumentation that introduces allocation/locking in the per-frame path.
- Decision: Keep the current queue policy unchanged until the wait breakdown identifies a bottleneck.

### [VB-VK7] Avoid duplicate timeline polling in presenter frame loop

- Status: Implemented — CI pending; hardware impact not yet measured
- Subsystem: Vulkan presenter frame-slot retirement
- Relevant source path: `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/VkPresenter.java`
- Root cause: `endFrame()` waited for a frame-slot serial with `stream.await()` and then unconditionally called `stream.collect()`. The await path already checks the timeline and, when needed, collects after the wait. This caused a second timeline-counter query and deferred-resource/ring maintenance pass in the same frame.
- Mechanism: Track whether a frame-slot wait occurred. When it did, rely on `await()`'s completed-serial check or post-wait collection; call `collect()` explicitly only on frames without a slot wait.
- Expected effect: Removes a redundant Vulkan timeline query and duplicate collection traversal on frames that wait for slot reuse. This is a small CPU-side hot-path reduction, not a GPU throughput improvement.
- Correctness constraints: `await()` returns immediately only when the target serial is already at or below the cached completed value, in which case deferred work through that serial has already been collected. Otherwise it waits and calls `collect()`. Do not change the timeline or frame-slot ownership semantics.
- Benchmark plan: Compare endFrame CPU p50/p95/p99 and CPU utilization with identical scenes, both stats-disabled and stats-enabled.
- Benchmark results: None yet.
- Rollback condition: Revert if deferred destruction or ring trimming is observably delayed beyond the intended frame cadence, or any regression appears in resource lifetime tests.

### [VB-VK8] Overlap scene submission with presenter handoff

- Status: Implemented — CI pending; runtime and target-hardware validation required
- Subsystem: Vulkan frame submission and swapchain presentation
- Relevant source path: `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/VkPresenter.java`
- Implementation commit: [d9bc8e4](https://github.com/ItsDropper/VantaBoost/commit/d9bc8e4d6d5bdb5d22b8455b0d5b54fe993eadb0)
- Code-level bottleneck: In the steady-state visible-frame path, `endFrame()` previously called `idle()` before submitting the current frame. The wait covers the presenter thread's prior `vkQueuePresentKHR` and next `vkAcquireNextImageKHR` work. The current frame's recorded scene commands therefore remained unsubmitted while the CPU waited for that unrelated present/acquire cycle. The existing presenter timing counters can quantify the duration of this wait on target hardware; no timing distribution is available yet.
- Mechanism: For a valid visible frame with a current swapchain, end the scene GPU timer and submit the scene command buffer with no swapchain semaphore dependency before waiting for the presenter. Once the previous present/acquire cycle completes, record a separate screen-blit submission that waits on the acquired-image semaphore and signals the per-image render semaphore. Same-queue submission order preserves scene-before-blit ordering. Swapchain recreation remains an exclusive path: `ensureSwapchain()` idles the presenter before submitting outstanding work, dropping an acquired image, and recreating the swapchain.
- Expected effect: Allows the GPU to begin executing the scene while the CPU is waiting for the previous present/acquire cycle, reducing avoidable GPU starvation. It does not shorten the present/acquire wait itself and may show little benefit when the GPU is already saturated or the wait is negligible.
- Correctness constraints: Preserve the present thread's swapchain ownership, queue submission ordering through `beforeSubmit`, acquired-image semaphore wait at the transfer stage, per-image render semaphore signaling, and frame serial accounting. Keep recreation and resize on the idle path. Do not remove binary semaphore reuse waits.
- Validation plan: Gradle build/tests and all client mixin smoke tests; Vulkan validation-layer run covering normal frames, resize, minimize/restore, VSync changes, out-of-date/suboptimal acquire/present, and shutdown. On target hardware, compare identical warm scenes with this change enabled/disabled, recording presenter idle-wait distributions, GPU frame time, CPU render-thread time, average FPS, and p50/p95/p99 frame times. Repeat with stats disabled for acceptance measurements.
- Benchmark results: None yet. This is a scheduling overlap change, not a measured FPS claim.
- Rollback condition: Revert if validation reports semaphore/swapchain hazards, frame output changes, resize/minimize regressions appear, or repeated measurements show worse p95/p99 frame times.



### [VB-90-P0] Separate GPU graphics and compute timing

- Status: Implemented — CI and target-hardware validation pending
- Subsystem: Vulkan timestamp profiling
- Relevant source paths: `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/VkStream.java`, `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/VkTimerPool.java`, `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/VkCommandEncoderImpl.java`, and `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/VkPresenter.java`
- Mechanism: Reuse the existing timestamp query pool to time each dynamic-rendering instance and each shader-pack compute dispatch separately. Timestamp brackets are recorded outside dynamic rendering; compute samples exclude surrounding memory barriers and descriptor setup. Results are collected asynchronously after the corresponding timeline submission completes and aggregated over 2,000 frames. The existing whole-frame GPU timer remains unchanged.
- Diagnostics: With `-Dvantaboost.vulkan.stats=true`, report average whole-frame GPU time plus graphics and compute GPU time per frame and completed sample counts. Also report CPU time spent in Sodium terrain draw submission and mesh-batch flushes, including call counts. Existing presenter wait breakdown, draw/barrier/submit counts, and upload volume remain available. Query capacity is increased to 256 pairs to reduce sample starvation when many passes are present. Profiling remains disabled when the stats property is false.
- Interpretation: Graphics and compute timings are separate accumulated GPU durations, not additive wall-clock frame time. GPU overlap and queue ordering mean their sum must not be interpreted as total frame time. The existing whole-frame timestamp is the frame-level reference.
- Validation: Gradle build/tests, client mixin smoke tests, Vulkan validation layers, then repeated target-hardware runs with stats enabled for diagnosis and disabled for acceptance measurements.
- Benchmark results: None yet. This instrumentation does not itself claim an FPS improvement.
- Rollback condition: Remove or gate instrumentation if query pressure, timestamp availability, or frame-time overhead is material when stats are enabled; stats-disabled path must issue no extra timestamp commands.

### [VB-90-P1] Persistent terrain region table and hierarchical region culling

- Status: Implemented — CI and Vulkan runtime validation pending; target-hardware measurements required
- Subsystems: Sodium terrain metadata, GPU task dispatch, mesh-shader culling
- Relevant source paths: `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/TerrainRegionRegistry.java`, `SodiumTerrain.java`, and `VkMeshPipeline.java`
- Root cause: Terrain region addresses and origins were rebuilt into a transient 40-byte region record and copied for every terrain batch. The task shader then began with section-level work for every draw record, even when all sections in a Sodium region were outside the view frustum.
- Persistent metadata: `TerrainRegionRegistry` now assigns immutable GPU record IDs. A record contains the resident vertex, index, and chunk-data addresses plus the region origin. The mapped GPU-visible storage table is written only when a region is first seen or its geometry/address/origin changes. Replacements receive a new ID; the previous ID is not reusable until `VkStream.defer` retires the submission that could still reference it. Table growth copies the existing records to a replacement buffer and defers destruction of the old buffer.
- Compact per-frame dispatch: Section draw records are 12 bytes (index count, first index, vertex offset). A 16-byte task-group record carries the stable region ID, animation time, first draw index, and draw count. One group record is generated per region chunk of at most 32 section draws. This removes per-frame copies of the 40-byte static region records and avoids padding draw tables to region boundaries.
- Hierarchical culling: Each task workgroup first tests the conservative region AABB, then performs the existing per-section frustum test only when the region intersects the view. Region bounds are derived from the section-ID encoding already used by the section culler: 8 sections wide, 4 high, 8 deep, with the existing two-block section margin. This produces a conservative 132 x 68 x 132 block bound around the 128 x 64 x 128 region.
- Expected effect: Fewer per-frame metadata bytes and copies, plus early rejection of all section-level index/vertex reads for regions outside the frustum. The actual FPS and frame-time effect is workload- and GPU-dependent; no gain is claimed before runtime measurements.
- Correctness constraints: Keep draw/group ranges within `maxStorageBufferRange`; preserve the exact 12/40/16-byte std430 ABIs; keep group draw ranges contiguous and at most 32; never recycle region IDs or destroy replaced table buffers before their last timeline serial completes; preserve the indexed fallback. Region AABBs must remain conservative at all frustum edges.
- Validation plan: Gradle build/tests including task-shader SPIR-V compilation and region-ID retirement tests; client mixin smoke tests; Vulkan validation and synchronization validation; runtime checks for region rebuild/unload, chunk-data replacement, camera rotation, frustum-edge visibility, animated blocks, shader reload, resize, and shutdown. On target hardware compare identical warm scenes with the GPU mesh path on/off, using GPU graphics timestamps, CPU terrain draw/flush time, average FPS, and p50/p95/p99 frame times. Include both dense nearby terrain and sparse distant terrain.
- Benchmark results: None yet.
- Rollback condition: Revert or gate hierarchical culling if any visible terrain disappears, validation reports hazards, region metadata becomes stale, or repeated measurements regress p95/p99 frame times. Revert the persistent table independently if host-visible random reads are slower than the previous ring-backed metadata path.

### [VB-90-P2] Persist per-region section draw records

- Status: Implemented — Gradle, shader compiler, and client smoke-test validation pending; target-hardware comparison required
- Subsystem: Sodium terrain draw metadata and GPU mesh dispatch
- Relevant source paths: `SodiumTerrain.java`, `TerrainRegionRegistry.java`, and `VkMeshPipeline.java`
- Root cause: Although region buffer addresses and origins were persistent, every draw still rebuilt each 12-byte section record in native scratch memory, copied it into a second native batch buffer, then copied the whole batch into the GPU upload ring.
- Mechanism: Each resident region owns a persistent draw-table slot sized for at most 256 section draws (8 x 4 x 8 sections). The mapped, host-coherent storage buffer is written only when the region's draw count or an index-count/first-index/base-vertex tuple changes. Each region keeps a small reusable CPU shadow array for comparisons, avoiding CPU reads from write-optimized mapped GPU memory. The task-group records reference the region's stable draw-table slot directly. Unchanged draw lists require no draw-table upload or staging copy.
- In-flight safety: A changed draw list receives a new slot rather than overwriting memory that an earlier submission may still read. The previous slot is returned to the free list through `VkStream.defer`. Region replacement/removal retires both the region ID and its draw slot together. Draw-table growth copies the old table and defers destruction of the old buffer. If a region exceeds 256 records or the device storage-buffer range cannot accommodate another slot, that region uses the indexed fallback.
- Expected effect: Removes per-frame draw-record writes to native scratch, native batch copies, and GPU ring uploads for unchanged region geometry. It does not remove the CPU scan needed to verify that Sodium's current batch still matches the cached draw list; that scan compares against the CPU shadow rather than mapped GPU memory. No FPS gain is claimed before measurement.
- Validation: Confirm draw slot reuse only after timeline retirement; region rebuild/removal; batch changes; table growth; max-storage fallback; and all descriptor ranges. Compare uploaded bytes and CPU terrain draw time before/after.
- Benchmark results: None yet.





### [VB-90-P7] Isolate whole-frame timestamps from pass profiling

- Status: Implemented — CI pending; hardware capture required
- Subsystem: Vulkan timestamp query management
- Relevant source paths: `VkTimerPool.java`, `VkGpuDevice.java`, `VkPresenter.java`, and `VkStream.java`
- Root cause: Whole-frame GPU timing and per-rendering/per-compute diagnostic samples shared one 256-pair query pool. A busy frame with many rendering instances could exhaust the pool before old profiling samples completed, causing later diagnostic samples to be dropped and potentially starving the frame timer.
- Mechanism: `VkTimerPool` now accepts an explicit pair capacity. Whole-frame timing retains its own 256-pair pool, while pass profiling uses a separate 2,048-pair pool. Both pools are destroyed after presenter shutdown and device idle.
- Expected effect: No direct FPS gain. It prevents diagnostic query pressure from corrupting whole-frame timing and reduces missing pass samples in stats-enabled captures. The larger pool consumes additional query-pool resources only while the Vulkan backend is active.
- Correctness constraints: Never reset/reuse a query slot before its submission serial completes; keep frame and profile query ownership separate; destroy pools only after device work has completed; keep stats-disabled behavior free of extra timestamp commands.
- Validation plan: Gradle build/tests and client smoke tests; on hardware compare completed sample counts against rendering/compute pass counts under stats-enabled workloads with many passes. Verify frame timer sample completion remains stable.
- Benchmark results: None yet. No FPS improvement is claimed.

### [VB-90-P6] Sodium upload and arena traffic instrumentation

- Status: Implemented — CI pending; hardware capture required
- Subsystem: Sodium buffer lifecycle and Vulkan staging/arena copies
- Relevant source paths: `SodiumCommands.java` and `VkStream.java`
- Mechanism: The stats-enabled report separates bytes submitted through Sodium upload paths, bytes copied into arena-backed buffers, and newly allocated arena storage (counts and bytes). Counters cover whole-buffer uploads, offset uploads, mapped-buffer unmaps, buffer copies, and arena allocations. The existing scratch-ring byte counter remains separate because it also includes non-Sodium metadata staging.
- Purpose: Identify whether terrain rebuild spikes are dominated by CPU upload volume, GPU buffer-copy traffic, or arena growth/reallocation. This is diagnostic only and does not change allocation policy.
- Expected effect: No direct FPS gain. Data will determine whether to pursue upload coalescing, arena growth policy, or persistent staging changes.
- Benchmark plan: Capture counters and p95/p99 frame times while repeatedly moving through new terrain, then compare against a stationary warm scene. Run final acceptance measurements with stats disabled.
- Benchmark results: None yet.

### [VB-90-P5] Terrain cache and dispatch workload counters

- Status: Implemented — CI pending; hardware capture required
- Subsystems: Terrain CPU submission, persistent draw-table cache, mesh dispatch batching
- Relevant source paths: `SodiumTerrain.java` and `VkStream.java`
- Mechanism: The stats-enabled 2,000-frame report now includes submitted terrain regions, section draw records, task groups, and persistent draw-table cache hits versus successful updates. Counts are aggregated without per-frame allocation and are not collected when `vantaboost.vulkan.stats` is disabled.
- Purpose: Distinguish CPU scanning overhead from actual metadata updates and quantify how much unchanged terrain benefits from persistent records. Task-group counts are CPU-known dispatch input counts; they are not the GPU's post-culling mesh-workgroup count.
- Expected effect: No direct FPS gain. These counters make persistent metadata and batching measurable and help decide whether the next bottleneck is CPU scanning, GPU culling, or mesh execution.
- Benchmark plan: Capture the counters alongside existing GPU graphics/compute time, terrain CPU draw/flush time, scratch upload bytes, and presenter wait distributions in identical dense-near and distant-terrain scenes. Compare stats-enabled diagnostic runs separately from stats-disabled acceptance runs.
- Benchmark results: None yet.

### [VB-90-P4] Exact compact mesh-workgroup dispatch

- Status: Implemented — Gradle and task/mesh SPIR-V validation pending; target-hardware comparison required
- Subsystem: GPU task/mesh scheduling
- Relevant source path: `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/VkMeshPipeline.java`
- Root cause: The task shader compacted visible draws but dispatched a rectangular grid sized `visibleDrawCount * maxMeshGroupsPerDraw`. When visible sections had different index counts, every draw paid for the largest draw's mesh-workgroup count, and excess mesh workgroups exited after discovering their segment was out of range.
- Mechanism: The task shader now writes each visible draw's mesh-workgroup count into shared memory, builds a 33-entry prefix-offset table for up to 32 visible draws, and emits exactly the sum of those counts. The mesh shader binary-searches the prefix table to map each dispatched workgroup to its draw and segment. The payload is bounded and contains 32 draw indices, 33 offsets, and three scalar fields.
- Expected effect: Removes empty mesh workgroups caused by uneven section sizes. The gain scales with variation in visible draw sizes; when all visible sections have equal sizes, dispatch count is unchanged apart from prefix-sum and mapping overhead.
- Correctness constraints: Zero visible draws must emit zero mesh workgroups; every visible draw must have at least one group; prefix offsets must be monotonic; the final offset must equal the emitted count; the mapped segment must stay within the draw's index range; preserve triangle order and indexed fallback.
- Validation plan: Compile task and mesh SPIR-V; run synchronization validation; test zero, one, mixed small/large, and maximum 32-draw groups; compare rendered output and GPU timestamps on dense nearby and distant terrain.
- Benchmark results: None yet. No FPS gain is claimed until target hardware confirms it.
- Rollback condition: Revert if shader compilation/runtime validation fails, any mesh segment is omitted/duplicated, or p95/p99 frame times regress.

### [VB-90-P3] Workgroup-local indexed vertex reuse

- Status: Implemented — shader compilation and Vulkan runtime validation pending; target-hardware measurements required
- Subsystem: Mesh shader vertex fetch and transform
- Relevant source path: `VkMeshPipeline.java`
- Root cause: The mesh shader previously fetched, decoded, and transformed one output vertex for every index occurrence. Repeated indices within a mesh workgroup therefore repeated vertex work even though they referenced the same source vertex.
- Mechanism: Each mesh workgroup builds a 512-entry shared-memory open-addressed hash table for at most 252 index occurrences. It inserts source vertex indices, assigns one compact output vertex ID per unique key in a separate pass, maps each index occurrence to that compact ID, then runs the existing vertex decode/transform once per unique source vertex. Triangle primitive indices are rewritten to reference the compact output vertices. The table load factor is at most 50%; all cache storage is workgroup-local.
- Expected effect: Reduces repeated source vertex reads, attribute unpacking, and vertex shader work when triangles share indices. For all-unique index ranges it adds hashing overhead without reducing vertex count, so acceptance depends on real terrain index reuse and GPU timing. No FPS gain is claimed.
- Correctness constraints: Preserve triangle order and winding; never exceed 252 output vertices or 84 primitives; initialize shared state before use; ensure the key-to-output mapping is complete before writing mesh outputs; preserve the indexed fallback.
- Validation: Compile both generated task and mesh SPIR-V; Vulkan validation on dense terrain, region edges, animated blocks, and shader reload; compare images and GPU graphics timing. Benchmark both repeated-index and low-reuse workloads; disable/revert if p95/p99 or GPU time regresses.
- Benchmark results: None yet.


### [VB-90-P8] Preserve Iris by gating Vulkan renderer redirects

- Status: Implemented — CI and runtime compatibility validation pending
- Subsystem: Optional Vulkan backend and Iris shader-pack compatibility
- Relevant source paths: `VkMixinPlugin.java`, `VulkanCompatibility.java`, and `VulkanCompatibilityTest.java`
- Root cause: The Vulkan mixin plugin applied GL/window/render-system redirections unconditionally. Iris requires Minecraft's OpenGL rendering path for its shader-pack pipeline, which the current Vulkan backend does not implement.
- Mechanism: Detect the Fabric mod ID `iris` during Mixin plugin initialization. When Iris is present, disable every Vulkan backend mixin before target transformation and leave Minecraft on OpenGL. VantaBoost's main mod and its non-renderer optimizations remain loadable. When Iris is absent, existing Vulkan backend behavior is unchanged.
- Compatibility boundary: This is an intentional OpenGL fallback, not Iris shader-pack rendering on Vulkan. VulkanMod and Iris remain mutually exclusive renderer configurations. No claim is made that every third-party Iris addon is compatible.
- Correctness constraints: Do not apply any Vulkan redirect mixin when Iris is loaded; do not add a hard Iris dependency; do not change the default OpenGL path or non-Iris Vulkan path.
- Validation plan: Unit-test the compatibility policy; run backend Gradle tests/build and client mixin smoke tests with and without Iris. On a real client, verify Iris loads, shader packs can be enabled/reloaded, and no Vulkan window/render-system redirection logs appear.
- Benchmark results: Not applicable; this is a compatibility fix, not an FPS optimization.


### [VB-90-P9] Fail-closed Sodium renderer ABI compatibility gate

- Status: Implemented — CI and runtime matrix validation pending
- Subsystem: Vulkan renderer startup and Sodium bridge
- Root cause: The Vulkan terrain bridge compiles against Sodium 0.8.12 for Minecraft 1.21.11, but startup previously enabled Vulkan whenever Iris was absent and applied Sodium mixins based only on the mod ID. Missing Sodium or an ABI-changing Sodium release could therefore leave the Vulkan renderer active without the terrain integration it requires, or apply redirects against an unvalidated Sodium ABI.
- Mechanism: Read Sodium's installed Fabric metadata version during Mixin plugin initialization. Permit Vulkan only when Iris is absent and Sodium is exactly the tested `mc1.21.11-0.8.12` release (or its plain `0.8.12` version form). Missing, unknown, and prerelease versions fail closed to the normal OpenGL renderer. Existing Sodium mixins remain conditionally applied only when Sodium is present.
- Compatibility boundary: This deliberately supports one known Sodium ABI, not a broad speculative version range. Add future versions only after compiling against their artifacts and passing client mixin smoke tests.
- Correctness constraints: Do not hard-depend on Sodium at Fabric metadata level; VantaBoost must remain usable with vanilla OpenGL when Sodium is absent or unsupported. Do not initialize Vulkan or set Vulkan-only LWJGL properties on rejected configurations.
- Validation plan: Unit-test Iris precedence, absent Sodium, supported stable version, older/newer versions, and prerelease rejection; run Gradle tests and all client mixin smoke tests. Runtime matrix still needs vanilla/no-Sodium, supported Sodium, unsupported Sodium, and Iris + Sodium.
- Benchmark results: Not applicable; this is startup and renderer compatibility hardening.

### [VB-90-P10] Assign mesh vertex-cache IDs during insertion

- Status: Implemented — shader compilation/CI validation pending; target-GPU benchmark required
- Target Minecraft version: 1.21.11
- Subsystem: Vulkan terrain mesh shader vertex reuse
- Relevant source path: `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/VkMeshPipeline.java`
- Root cause: The workgroup-local vertex cache inserted unique source indices, then performed a separate 512-slot table scan to assign compact output IDs. That scan touched the entire hash table even when a mesh segment contained relatively few unique vertices.
- Mechanism: The invocation that wins `atomicCompSwap` now assigns the unique output ID immediately with `atomicAdd`, stores the ID beside the key, and writes the unique source vertex. Duplicate invocations only observe the already-inserted key. A workgroup barrier separates insertion/publication from the later lookup pass, so no invocation reads a compact ID before the winning insertion has written it. The separate 512-slot assignment pass and its barrier are removed.
- Expected effect: Removes one full 512-slot shared-memory scan and one workgroup barrier per mesh segment. The remaining lookup still resolves each index occurrence to its compact output vertex. Actual GPU benefit depends on mesh workload, occupancy, and shared-atomic contention; no FPS gain is claimed before measurement.
- Correctness constraints: The table remains 512 slots for at most 252 index occurrences; insertion winners must write the compact ID and unique vertex before the publication barrier; duplicate keys must resolve to the same slot; output IDs must remain below 252; triangle order/winding and indexed fallback remain unchanged.
- Validation plan: Compile task/mesh SPIR-V, run CI client smoke tests and Vulkan synchronization validation, then compare identical dense-terrain and sparse-terrain scenes with the mesh path enabled. Inspect GPU graphics time and p95/p99 frame times with profiling disabled for acceptance. Include repeated-index and low-reuse meshes to detect contention or hashing regressions.
- Benchmark results: None yet.
- Rollback condition: Revert if shader compilation/runtime validation fails, duplicate indices map to different output IDs, any vertex/primitive is missing, or repeated target-hardware runs regress GPU time or p95/p99 frame time.

### [VB-90-P11] Compact per-region task dispatch metadata

- Status: Implemented — CI validation pending; target-GPU benchmark required
- Target Minecraft version: 1.21.11
- Subsystem: Vulkan terrain task dispatch and CPU-to-GPU metadata upload
- Relevant source paths: `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/SodiumTerrain.java`, `VkMeshPipeline.java`
- Original mechanism: The region-group record was reduced from 16 to 8 bytes, moving one batch-wide frame time into push constants. This assumed a shared time base across compatible regions. That assumption was later found to be incorrect for Sodium 0.8.12 because its time is relative to each region's creation time. Superseded by [VB-90-P18], which restores the per-region time in a 12-byte record and removes unnecessary per-region flushes.
- Expected effect: Halves region-group staging/upload bytes and region-group storage reads, while removing one per-group CPU metadata store. The additional four push-constant bytes are sent once per mesh batch. Actual frame-time benefit depends on region count and dispatch frequency; no FPS gain is claimed before measurement.
- Correctness constraints: First draw must remain 32-aligned; count must be 1..32; count-minus-one fits five bits; task payload currentTime must remain identical to the former per-group value; push constant range remains within Vulkan's guaranteed minimum 128-byte limit.
- Validation plan: Compile task and mesh SPIR-V, run Gradle tests and client mixin smoke tests, then run Vulkan validation on dense and sparse terrain. Confirm task dispatch counts and draw ranges match the previous 16-byte ABI.
- Benchmark results: None yet.
- Rollback condition: Revert if shader compilation/runtime validation fails, task groups address different draw ranges, animated terrain time changes, or repeated target-hardware runs regress GPU time or p95/p99 frame time.


### [VB-90-P12] Resolve mesh vertex occurrences through saved hash slots

- Status: Implemented — CI validation pending; target-GPU benchmark required
- Target Minecraft version: 1.21.11
- Subsystem: Vulkan terrain mesh shader vertex reuse
- Relevant source path: `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/VkMeshPipeline.java`
- Root cause: After inserting each source vertex index into the workgroup-local open-addressed hash table, every index occurrence performed a second hash-and-probe loop to rediscover the slot containing that vertex. This repeated the hash calculation and potentially several shared-memory probes for every index.
- Mechanism: The insertion pass now stores the resolved hash-table slot in the per-occurrence map for both insertion winners and duplicate keys. After the workgroup barrier publishes each winner's compact output ID, a second pass resolves each occurrence with one direct shared-memory lookup: `veloHashValues[veloOccurrenceMap[i]]`. The temporary source-vertex array and second hash/probe loop are removed.
- Expected effect: Preserves the first insertion probe but removes the second probe sequence for every index occurrence. The lookup pass becomes constant-time shared-memory access. Benefit depends on mesh segment size, duplicate-index distribution, shared-memory contention, and compiler scheduling; no FPS gain is claimed.
- Correctness constraints: Every occurrence must store the exact slot that contains its key; duplicate occurrences must converge on the winner's slot; the publication barrier must precede reading `veloHashValues`; the mapping barrier must precede primitive-index emission; output IDs and triangle winding remain unchanged.
- Validation plan: Compile generated mesh/task SPIR-V, run Gradle tests and client mixin smoke tests, then compare GPU terrain time and p95/p99 frame times on identical repeated-index and low-reuse terrain scenes. Inspect rendered output and Vulkan validation messages.
- Benchmark results: None yet.
- Rollback condition: Revert if shader compilation/runtime validation fails, any occurrence maps to a different output vertex, rendered geometry differs, or repeated target-hardware runs regress GPU time or p95/p99 frame time.


### [VB-90-P13] Timeline-safe pooling for oversized upload-ring allocations

- Status: Implemented — CI validation pending; target-hardware benchmark required
- Target Minecraft version: 1.21.11
- Subsystem: Vulkan CPU-visible and staging upload rings
- Relevant source path: `vulkan-backend/src/client/java/dev/itsdropper/vantaboost/vulkan/mc/VkStream.java`
- Root cause: Allocations larger than the normal 4 MiB ring block bypassed the ring and created a dedicated Vulkan buffer. Each such allocation scheduled buffer destruction after its submission completed, so repeated large chunk uploads could repeatedly create and destroy large Vulkan buffers.
- Mechanism: Oversized blocks are now retained in a size-aware FIFO pool. An allocation can reuse a block only if its capacity is sufficient and its recorded submission serial is no newer than the completed timeline value. Each allocation records the upcoming submission serial before returning the slice, preventing reuse within the same in-flight submission. The pool is bounded to four blocks and 64 MiB retained capacity per ring; individual blocks above 64 MiB retain the original deferred-destruction path instead of entering the pool. Completed excess blocks are trimmed and all retained blocks are destroyed on ring close.
- Expected effect: Avoids repeated Vulkan buffer creation/destruction for recurring oversized upload bursts, at the cost of retaining up to four completed oversized buffers and at most 64 MiB per ring until reuse or trim. Benefit applies only when allocations exceed 4 MiB and compatible bursts recur; no FPS gain is claimed.
- Correctness constraints: Never reuse a block until its timeline serial is complete; never reuse an undersized block; preserve the slice's zero offset and mapped address; retain FIFO serial ordering for trimming; destroy every retained block during close.
- Validation plan: Unit-test size and timeline eligibility; run Gradle tests and client mixin smoke tests; stress repeated oversized uploads with Vulkan validation and confirm no host/GPU lifetime errors. Compare allocation counts and CPU time with stats enabled.
- Benchmark results: None yet.
- Rollback condition: Revert if Vulkan validation reports use-after-free or memory hazards, pool growth is unbounded, allocation count does not improve for recurring large uploads, or repeated frame-time measurements regress.


### [VB-90-P16] Normal-launch activation for conservative occlusion optimizations

- Status: Implemented — CI launch validation pending; in-game visual and performance validation still required
- Target Minecraft version: 1.21.11
- Subsystem: Entity and block-entity visibility mixin registration
- Relevant source paths: `src/client/java/dev/itsdropper/vantaboost/mixin/VantaBoostMixinPlugin.java`, `src/main/java/dev/itsdropper/vantaboost/optimization/occlusion/OcclusionFeaturePolicy.java`
- Root cause: Both conservative occlusion implementations were present in the artifact but the mixin plugin left them unapplied unless users manually supplied `-Dvantaboost.enableEntityOcclusion=true` and/or `-Dvantaboost.enableBlockEntityOcclusion=true`. This made a normal launch silently omit those optimizations.
- Mechanism: The shared policy now defaults both features on and retains independent force-disable properties. Existing explicit-enable properties remain harmless for compatibility. Particle profiling and CI-only smoke instrumentation remain opt-in and are not enabled as a side effect.
- Expected effect: Normal supported launches now register the entity and block-entity culling mixins without feature-enabling JVM arguments. This changes activation, not the underlying culling algorithm; no FPS gain is claimed.
- Correctness constraints: Existing renderer/mod compatibility gates and conservative fail-open behavior remain authoritative. Force-disable properties must prevent the relevant mixins from applying. Unknown or uncertain geometry must continue to render.
- Validation plan: Unit-test default-on, explicit-enable, and force-disable policy; run client smoke tests for normal default-on, combined, entity-only, block-entity-only, and forced-off configurations. Follow with in-game visual regression testing across vanilla, Iris-without-pack, Iris-with-pack, Canvas/Entity Culling, and VulkanMod paths before treating either feature as performance-accepted.
- Benchmark results: None. This change does not establish a performance improvement.
- Rollback condition: Revert default activation if any supported renderer/mod combination hides visible entities or block entities, produces a mixin startup failure, or regresses frame-time distributions.


### [VB-90-P18] Preserve Sodium region-local fade clocks without flushing every region

- Status: Implemented — automated validation pending; target-GPU performance not yet measured
- Target: Minecraft 1.21.11 / Sodium 0.8.12
- Subsystem: GPU task/mesh region batching
- Verified source behavior: Sodium 0.8.12 `DefaultChunkRenderer.setModelMatrixUniforms` passes `System.currentTimeMillis() - region.getCreationTime()` to `setChunkData`. The time base is per render region, not global frame time.
- Previous mechanism: VantaBoost stored one `pendingCurrentTime` for an entire mesh batch and required every queued region to have the same value. Since regions are created at different times, this compatibility check commonly flushed between regions and defeated multi-region batching.
- Fix: Extend `RegionGroupCommand` from 8 to 12 bytes and store each group's own signed `currentTime`. The task shader copies the selected group's time into its task payload, preserving Sodium's fade semantics while allowing different regions to share one task dispatch. Remove the batch-wide time equality constraint and shrink task push constants from 104 to 100 bytes because the per-batch time field is no longer needed.
- Correctness constraints: Every task group must retain the current time of its owning Sodium region. Do not replace it with a global wall-clock value or a time sampled from another region.
- Validation: Unit tests assert the 12-byte record and task shader's per-group time source; Gradle CI pending. No RTX 3060 benchmark or in-game fade validation claimed yet.
- Expected impact: Fewer task/mesh dispatch flushes when many regions are visible. Actual FPS gain remains unmeasured.


## Sodium-aware particle section culling (unmeasured)

- Hypothesis: with many particles behind terrain, skipping them before quad extraction lowers
  `ParticleEngine.extract` time and particle vertex work. With no hidden particles the cost is one
  section comparison per visible particle.
- Visibility: Sodium's `SodiumWorldRenderer.isBoxVisible` over every section within one block of the
  particle, so quads reaching into a visible section are kept. Vanilla's frustum test still runs first.
- Fails open without Sodium or if the call changes. Disable with `-Dvantaboost.disableParticleCulling=true`.
- Not yet verified: in-game appearance, and any frame-time gain. Compare with
  `-Dvantaboost.profileParticleExtraction=true` in a particle-heavy scene with hidden sources.

## [VB-90-P22] GPU entity instancing (opt-in, 1.21.11)

- Hypothesis: in crowds, most model drawing time is the CPU rewriting the same cube vertices for every
  entity. Uploading each model once and sending only part matrices moves that work to the vertex shader.
- Mechanism: groups of 4 or more of one model in an opaque entity render type are drawn with one instanced
  call per 16 KiB matrix block. The game's `core/entity` vertex shader is patched at runtime, so its
  lighting and fog code is reused. Translucent, outlined, sprite-mapped and damaged models, unevenly scaled
  poses and unknown cube classes stay on the vanilla path. Off when Iris, EMF, Accelerated Rendering or
  Rentities is installed.
- Enable: `-Dvantaboost.gpuEntities=true`.
- CI evidence (400 husks, cows and armour stands; software drivers; `.github/workflows/profile.yml`):
  share of render thread Java samples in `ModelFeatureRenderer.renderBatch` fell from 17-34% to 4-11%
  across runs. On the Vulkan backend (lavapipe) total render thread CPU over 600 ticks fell about 9%.
  On OpenGL (llvmpipe) vertex shading runs on the render thread, so total CPU did not improve there.
- Appearance: on a tick-frozen scene, 6 (OpenGL) and 2 (Vulkan) of 409,920 pixels differ from vanilla by
  more than 8 levels; the rest are identical or within lighting rounding.
- Not verified: any real GPU, FPS, Fabric mods that hook model rendering beyond the ones listed.

## Sodium 0.8.13 to 0.8.15 allowed for Vulkan on 1.21.11 (2026-12-29)

- Change: compatibility only; no performance claim.
- Evidence: the backend compiled against 0.8.12 loaded a flat world on software Vulkan (lavapipe) with each of 0.8.13, 0.8.14 and 0.8.15, and terrain screenshots looked correct (sodium-compat.yml).
- Not verified: real GPUs, long sessions, non-flat terrain.
- 26.1: Sodium 0.9.x changes the interfaces the terrain adapter implements (it does not compile), so it stays blocked.
- Rollback: remove the version from `VulkanCompatibility.SUPPORTED_SODIUM_VERSIONS`.

### [VB-DH-01] Keep Distant Horizons on OpenGL on Minecraft 1.21.11

- Status: Implemented — policy tests added; CI and live Distant Horizons runtime verification pending
- Target Minecraft version: 1.21.11, Fabric, Java 21
- Subsystem: Vulkan backend compatibility selection and DH lightmap integration
- Relevant source paths: `VkMixinPlugin.java`, `VulkanCompatibility.java`, `VulkanCompatibilityTest.java`, `VkGpuTexture.java`; user-provided `2027-01-02` crash log
- Root cause: Distant Horizons 3.5.0's lightmap update handler casts the active texture to `net.minecraft.class_10868` (`GlTexture`). VantaBoost supplies `VkGpuTexture`, which extends Blaze3D's backend-neutral `GpuTexture`, not the OpenGL-only `GlTexture`. The user's log shows the resulting `ClassCastException` on the render thread after DH initializes.
- Mechanism: Detect Fabric mod ID `distanthorizons` in `VkMixinPlugin.onLoad` and reject Vulkan before Minecraft window creation. This leaves the normal OpenGL window/device path active, allowing DH's current lightmap integration to receive the expected texture type. The test-only `vantaboost.vulkan.anySodium` override cannot bypass this rejection.
- Correctness constraints: Do not fabricate an OpenGL texture ID for a Vulkan image or cast backend-specific resources. Keep DH installed and enabled on the OpenGL path. Do not describe this fallback as DH-on-Vulkan support.
- Validation plan: Run backend JUnit tests and the repository's full Gradle build/CI. Then launch Minecraft 1.21.11 with DH 3.5.0 and VantaBoost installed, verify that the startup log reports the OpenGL fallback, enter a world, confirm the prior cast no longer occurs and LODs render, and repeat without DH to verify Vulkan selection remains available.
- Benchmark results: None. This is a compatibility/correctness fallback, not a performance optimization; no FPS claim is made.
- Rollback condition: Reconsider the gate only after the DH lightmap path accepts backend-neutral GPU textures and the live DH + Vulkan combination passes startup, world rendering, resource reload, world transition, and shutdown checks.
