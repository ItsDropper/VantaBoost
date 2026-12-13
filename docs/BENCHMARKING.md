# Benchmarking protocol

Performance claims require repeatable measurements on controlled hardware. Compilation, launch success, screenshots, and source-level reasoning do not prove an FPS improvement.

## Record before each comparison

- Commit SHA and mod build.
- CPU, GPU, RAM, OS, driver, and power/thermal state.
- Minecraft, Fabric Loader, Fabric API, Java runtime, and JVM arguments.
- Complete mod list and exact versions.
- Resolution, display mode, render/simulation distance, graphics settings, VSync, FPS cap, resource packs, and shaders.
- World identifier/hash, dimension, camera position, player state, and scenario setup.
- Warm-up, capture duration, repetitions, and tool versions.

## Representative scenarios

| Scenario | Primary subsystem |
| --- | --- |
| Empty world / stable camera | Baseline client overhead |
| Dense terrain / forest | Terrain and chunk rendering |
| Village with many block entities | Block entity rendering and ticking |
| High entity count | Entity rendering and ticking |
| Particle-heavy scene | Particle rendering |
| Complex inventory / menus | GUI rendering |
| Rapid movement through new terrain | Chunk scheduling and rebuilds |
| Shader-heavy scene | GPU workload |

These scenarios do not replace profiling the suspected bottleneck.

## Metrics

Collect frame-time distributions (median, p95, p99, 1% and 0.1% lows), average FPS, CPU main/render-thread time, GPU time when available, allocation rate, GC pauses, and subsystem counters relevant to the hypothesis.

Distinguish CPU command submission from GPU execution. Do not add blocking GPU readbacks or synchronization to normal gameplay.

All VantaBoost diagnostic latency fields are reported in raw nanoseconds. This preserves sub-microsecond measurements; percentile values remain conservative histogram bucket upper bounds rather than exact sample quantiles.

## Java Flight Recorder capture

For a repeatable CPU/allocation capture on the Java 21 runtime, add this JVM argument for a fixed-duration run:

```text
-XX:StartFlightRecording=filename=VantaBoost-baseline.jfr,settings=profile,duration=120s,dumponexit=true
```

The recording is written relative to the Minecraft process working directory. Use a unique filename for every run and retain the raw `.jfr` file with the commit and environment metadata. Inspect it with the JDK tools:

```powershell
jfr summary .\VantaBoost-baseline.jfr
jfr print --events jdk.ExecutionSample,jdk.ObjectAllocationSample,jdk.GarbageCollection .\VantaBoost-baseline.jfr > .\VantaBoost-jfr-summary.txt
```

Do not enable VantaBoost's per-candidate or per-particle diagnostic instrumentation during final frame-time/JFR comparisons; those modes deliberately add timing and counter work.

## Particle extraction diagnostic mode

Start Minecraft with:

```text
-Dvantaboost.profileParticleExtraction=true
```

Every 300 calls to `ParticleEngine.extract`, the profiler reports total particle-engine extraction time, quad-particle-group extraction time, quad groups processed, and average per-call counts of quad-particle frustum candidates, accepted particles, and rejected particles. It also reports approximate p50/p95/p99 upper bounds for complete engine extraction calls and individual quad-group extraction calls. The visibility expression is returned unchanged; this is measurement instrumentation, not a culling optimization.

Use it to establish whether quad-particle extraction is a material part of the render-thread budget in a particle-heavy scene. The profiler reads `System.nanoTime()` at the particle-engine and quad-group boundaries, and increments counters at the per-particle frustum expression. This instrumentation adds overhead, so disable the property for final frame-time/JFR comparisons. The report covers the `QuadParticleGroup` path; item-pickup and elder-guardian particle groups are separate paths and are not included in its per-particle counters.

## Entity occlusion diagnostic mode

The experimental culler exposes opt-in counters. Start Minecraft with:

```text
-Dvantaboost.enableEntityOcclusion=true
-Dvantaboost.profileEntityOcclusion=true
```

It emits a summary every 300 main entity-extraction frames while the culler is enabled. The report includes candidate calls, culls, average/maximum full-culler time, cache hits, cached occlusions, query-budget skips, planned face-cell checks, occlusion-query count, occlusion results, and average full occlusion-query time. It also reports approximate p50/p95/p99 latency upper bounds for candidate handling and actual occlusion queries; the fixed logarithmic histograms use constant memory and no per-sample allocation.

Entity occlusion is disabled by default. Use the enabled diagnostic run to inspect query/cache behavior. Do not expect a diagnostic report when the feature is disabled: the default-disabled configuration omits the entity culling mixins entirely. For frame-time comparisons, run the same fixed scene once with `-Dvantaboost.enableEntityOcclusion=true` and once with the enable property omitted (or with `-Dvantaboost.disableEntityOcclusion=true`), with profiling disabled in both runs. This isolates the cost of the enabled feature; the disabled run retains only vanilla rendering.

**Important:** diagnostic mode calls `System.nanoTime()` for each candidate and therefore perturbs the hot path. Use it to understand query/cache behavior and approximate culler cost, not for final FPS or frame-time acceptance. For final performance comparisons, repeat the same runs with `vantaboost.profileEntityOcclusion` disabled and capture frame times/JFR separately.

## Block-entity occlusion diagnostic mode

Enable the experimental block-entity culler and its counters with:

```text
-Dvantaboost.enableBlockEntityOcclusion=true
-Dvantaboost.profileBlockEntityOcclusion=true
```

The report is emitted every 300 main block-entity-extraction frames. It includes candidate count, successful culls, average/maximum culler time, cache hits, cached culls, query-budget skips, planned face-cell checks, ray queries, positive query results, and average ray-query time. It also reports approximate p50/p95/p99 latency upper bounds for candidate handling and ray queries using fixed-memory logarithmic histograms.

For the disabled baseline, omit the enable property (or set `-Dvantaboost.disableBlockEntityOcclusion=true`). The Mixin config plugin omits the block-entity culling mixins entirely in that configuration, so no wrapper, culler timing counters, or diagnostic report is expected. Capture the same frame-time/JFR metrics with profiling disabled.

For final frame-time comparisons, disable profiling and capture JFR/frame-time distributions separately; per-candidate nanoTime calls perturb the hot path.

## Block-entity occlusion correctness gate

Validate every currently allowlisted renderer in a repeatable dense-build world:

- Single and double chests in every facing/orientation; open and closing lid animation must remain fully visible whenever any part is exposed.
- Beds in both orientations and both block positions.
- Shulker boxes facing all six directions, including opening/closing animation.
- Decorated pots during wobble animation.
- Bells during swing animation.
- Enchanting-table book animation.
- Lectern book state and interaction.
- Copper-golem statues in each pose/orientation.
- Each object fully behind a continuous opaque wall, partially exposed at wall edges, above/below a wall, and behind a one-block gap. Any visible portion must remain rendered.
- Remove or replace an occluding block while the block entity remains stationary; it must reappear immediately.
- Chunk unload/reload, dimension changes, and world replacement while positive cache entries exist.
- Camera movement, spectator camera, and third-person camera transitions.
- Confirm globally rendered block entities, off-screen renderers, modded renderers, and unsupported vanilla renderers are never culled.
- Repeat with Iris inactive, Iris shader pack active, Canvas, Entity Culling, and VulkanMod. Under VulkanMod, verify the entity wrapper composes with its frustum logic and the block-entity culler fails open when VulkanMod bypasses vanilla LevelRenderer extraction. Unsupported configurations must fail open or disable the optimization as documented.

The diagnostic report must show candidates, cache behavior, ray queries, and positive occlusion results in the dense scene. Then repeat identical benchmark runs with profiling disabled. Do not accept the optimization unless no visible block entity is ever hidden and frame-time improvements exceed run-to-run variance without regressions in empty-world or ordinary gameplay controls.

## Entity occlusion correctness gate

Before treating the prototype as ready for performance comparison, validate these cases in a repeatable world:

- Fully hidden eligible entities behind opaque full blocks, with the wall normal along X, Y, and Z and with diagonal camera angles.
- Entities partially exposed at wall edges, above/below the wall, or around a one-block gap; all visible portions must remain rendered.
- Entities moving behind walls, crossing the occluder plane, and teleporting; uncertainty must render rather than disappear.
- Place and remove occluding blocks while entities remain stationary; a previously occluded entity must reappear immediately after the wall is removed.
- Chunk unload/reload, dimension changes, and world replacement while the culler cache contains positive results.
- Named entities, team-visible name tags, crosshair-target names, glowing/fire effects, leashes, passengers, and the active camera entity. Repeat with Iris inactive, Iris shader pack active, and VulkanMod enabled; verify the wrapped VulkanMod frustum result is preserved.
- Entity shadows at fractional positions and near the edge of the occluder; shadows must not pop or disappear independently of the entity.

Run with profiling enabled to confirm that the scene produces candidates, cache hits, occlusion queries, and positive occlusion results. Then repeat frame-time/JFR comparisons with profiling disabled. Do not proceed to another optimization until this correctness gate passes and the culler demonstrates a repeatable benefit without frame-time regressions.

## CI performance artifacts

Every GitHub Actions build runs Gradle's built-in performance profiler alongside the clean build. The workflow uploads a `vantaboost-ci-performance-<commit>` artifact containing:

- Gradle's HTML task/configuration performance profile under `build/reports/profile/`.
- Runner metadata (commit, OS, architecture, Java/Gradle versions, CPU and memory) under `build/ci-performance/environment.txt`.

This measures build and test execution, not Minecraft FPS or Vulkan GPU execution. The standard GitHub-hosted runner uses software rendering for its client smoke tests, so its frame rate must never be treated as a hardware performance result. Actual renderer comparisons still require the same controlled GPU, world, camera route, settings and repeated F8 captures described above. The Vulkan backend's `-Dvantaboost.vulkan.stats=true` report additionally records passes, barriers, submissions, draws, scratch upload volume and asynchronous GPU frame time when run on a Vulkan-capable machine.

## Comparison procedure

1. Build and benchmark the unmodified baseline commit.
2. Save raw results and environment metadata.
3. Build the candidate commit.
4. Run the exact same scenario and settings.
5. Repeat enough times to characterize variance.
6. Compare distributions, not the single best run.
7. Check other scenarios for regressions.
8. Validate visual and gameplay correctness separately.
9. Keep the change only when the measured effect is meaningful and reproducible.

GPU-sensitive comparisons require controlled hardware. Ordinary shared CI runners are suitable for compilation and correctness checks, not authoritative FPS thresholds.

Store machine-readable raw output (CSV or JSON) with environment metadata. Summaries must identify exact commits and link raw artifacts. Never replace missing measurements with estimates.

## In-game frame capture (F8)

VantaBoost includes a low-overhead frame-loop sampler for A/B comparisons. Press **F8** once to start capture and again to stop and write the CSV. The capture is saved under the active Minecraft game directory:

- Loom `runClient`: `<repository>/run/VantaBoost/captures/`
- Normal Minecraft instance: `.minecraft/VantaBoost/captures/`

Each CSV includes the startup state of entity and block-entity occlusion, Java/OS metadata, per-frame elapsed nanoseconds and derived instantaneous FPS, plus summary values for average FPS, 1% low FPS, and p50/p95/p99 frame times. Captures are limited to 600,000 rendered frames and stop automatically at that limit.

The sampler measures wall-clock duration of rendered `Minecraft.runTick(true)` calls. It is a client frame-loop measurement, **not a GPU execution timer**. It includes the work performed inside that client frame call and any waiting that occurs there. Do not interpret it as a GPU-only metric.

### Compare occlusion off vs on

Use the same Minecraft instance, world, camera position, settings, mod list, and route for every run. Keep VSync and the FPS cap unchanged. Let the scene settle before starting each capture. Capture at least 60 seconds per run and repeat each configuration three times.

**A: occlusion off**

Launch with no VantaBoost occlusion enable properties. In particular, do not set either of these:

```text
-Dvantaboost.enableEntityOcclusion=true
-Dvantaboost.enableBlockEntityOcclusion=true
```

**B: occlusion on**

Run the same Gradle task with the dedicated switch:

```powershell
.\gradlew.bat runClient -PvantaboostEnableOcclusion=true
```

This passes both enable properties to the launched Minecraft client. You do not need to edit JVM arguments manually.

For both A and B, leave these diagnostic properties disabled:

```text
-Dvantaboost.profileEntityOcclusion=true
-Dvantaboost.profileBlockEntityOcclusion=true
-Dvantaboost.profileParticleExtraction=true
```

Those diagnostic modes add timing/counter work and would contaminate the frame-time comparison. Use them only in separate diagnostic runs to understand culler/query costs.

For a one-command diagnostic launch that enables both occlusion features and all three diagnostic profilers, run:

```powershell
.\gradlew.bat runClient -PvantaboostDiagnostics=true
```

Use this run to collect the entity, block-entity, and particle reports from the game log. Do not use its frame capture as the A/B performance result because the instrumentation deliberately adds overhead.

Compare the CSV summary values and the raw frame-time distributions across all repetitions. A single run is not enough to establish a performance gain. Preserve the CSVs and record the commit SHA and test conditions alongside them.




## F8 CPU and OpenGL GPU timestamp capture

For a development launch with non-blocking OpenGL GPU timestamps enabled:

```powershell
.\gradlew.bat runClient -PvantaboostGpuTime=true
```

For an installed instance, add this JVM argument:

```text
-Dvantaboost.profileGpuTime=true
```

Press F8 to start the combined capture and press F8 again to write the CSV under `VantaBoost/captures`. The existing `frame_time_ns` column remains the wall-clock duration of `Minecraft.runTick(true)`. The new `gpu_frame_time_ns` column contains OpenGL GPU-timeline intervals measured with timestamp queries around that same call. GPU query results are polled only after they become available; VantaBoost never waits for the GPU. The 128-slot query ring can drop samples if the GPU falls more than 128 frames behind, which is reported in `gpu_query_dropped_frames`.

This GPU timer currently supports OpenGL 3.3 timestamp queries only. It deliberately reports the backend as unsupported when Polydium or VulkanMod is installed, because their active backend cannot safely be inferred from mod presence. It does not measure Vulkan. For a Vulkan run, use a Vulkan-aware external GPU profiler until VantaBoost has an independently licensed Vulkan backend and native Vulkan timestamp-query integration.

GPU timestamp instrumentation is diagnostic and can add driver overhead. Use it to classify the bottleneck, then disable it for final FPS comparisons. Do not compare a GPU-timed run directly against an untimed run as an FPS win/loss test.
