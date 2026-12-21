# VantaBoost

<p align="center"><img src="assets/vantaboost-mark.svg" width="160" alt="VantaBoost logo"></p>

<p align="center"><strong>Push Minecraft further.</strong></p>

An independent Minecraft performance mod built around rendering efficiency, low overhead, and correctness. VantaBoost explores the parts of the client that matter when the world gets busy: visibility, terrain submission, GPU work, memory traffic, and the cost of getting each frame onto the screen.

The goal is not to win a benchmark screenshot by breaking the game. It is to make high frame rates feel normal while keeping the world rendering correctly and the client usable.

VantaBoost is designed to run without Vanta Client. It will ship with a lightweight Minecraft-native configuration screen; Vanta Client may optionally integrate with the same configuration and diagnostics APIs.

## Real-world performance

<badge color="success">1,000+ FPS reported at 16-chunk render distance</badge>

On the current test system, the VantaBoost + Vanta Client setup has been observed sustaining **1,000+ FPS at 16 chunks of render distance**, with some scenes reaching **2,000 FPS**. These are real in-game results, not a theoretical estimate.

### Test system

| Component | Configuration |
| --- | --- |
| CPU | AMD Ryzen 5 5600X |
| GPU | NVIDIA GeForce RTX 3060 12 GB |
| Memory | 16 GB DDR4-3600 |
| Operating system | Windows 11 |
| Java | Eclipse Temurin 21.0.11 |
| Minecraft target | 1.21.11 |
| Mod loader | Fabric Loader 0.18.1 |
| Vulkan runtime | 1.4.351 available |

**How to read these numbers:** the reported gameplay results are from the combined VantaBoost + Vanta Client setup. They demonstrate what the current configuration can achieve on this machine, but they are not a controlled VantaBoost-only A/B benchmark. Results vary with world, camera direction, scene complexity, graphics settings, and background load. Empty-sky views and dense terrain are very different workloads. We are keeping that distinction explicit rather than assigning the entire result to one component without an isolated comparison.

These results are a strong real-world milestone, not a universal FPS guarantee. The project still uses repeatable frame-time distributions, correctness checks, and controlled comparisons to decide whether individual optimizations are accepted.

## Initial target

- Minecraft: 1.21.11
- Mod loader: Fabric
- Java: 21
- Fabric Loom: 1.14.10
- Fabric Loader: 0.18.1

## Engineering standard

VantaBoost does not ship speculative optimizations. Every optimization must have a documented hypothesis, evidence, correctness constraints, and repeatable validation. See [the performance engineering skill](.agent/skills/minecraft-performance-engineering/SKILL.md) and [the architecture guide](docs/ARCHITECTURE.md).

## Project status

Two experimental occlusion prototypes are implemented. Entity culling runs during entity visibility filtering. Block-entity culling runs after vanilla's renderer-specific distance check but before render-state creation and extraction, so a successful cull avoids the rest of that block entity's render preparation and submission. Both use a conservative single-plane opaque-face proof, bounded synchronous ray queries, weak caches, and world-change invalidation. The block-entity path currently allows only exact vanilla renderer/entity pairs for chests, beds, shulker boxes, decorated pots, bells, enchanting tables, lecterns, and copper-golem statues. These individual prototypes remain experimental and are not independently performance-accepted: the recent high-FPS gameplay result is from the combined VantaBoost + Vanta Client setup, not an isolated culling benchmark. Their performance contribution has not yet been separated through controlled A/B testing. The CI pipeline runs the Gradle test/build, then launches five headless clients: the normal default-on configuration, both occlusion features explicitly enabled, entity-only, block-entity-only, and both features explicitly disabled. It verifies that each configuration receives exactly its required mixins and no unrelated handlers. All four paths passed again after the extraction-scope wrappers were changed to exception-safe `@WrapMethod` handlers in [GitHub Actions run #45442318487](https://github.com/ItsDropper/VantaBoost/actions/runs/45442318487). This still does not verify in-game rendering correctness or isolate performance. The profiler's conditional mixin application was also validated in [run #45425326353](https://github.com/ItsDropper/VantaBoost/actions/runs/45425326353). The optional Vulkan backend automatically disables its renderer redirects when Iris is installed, preserving Iris's OpenGL shader-pack pipeline; VantaBoost then stays on OpenGL rather than claiming unsupported Iris-on-Vulkan rendering. It also keeps Vulkan disabled unless the tested Sodium 0.8.12 ABI for Minecraft 1.21.11 is installed; missing, unknown, and prerelease Sodium versions safely remain on OpenGL.

**Important:** the current prototype is not yet a competitor to Entity Culling. It currently skips conservative vanilla entities fully hidden behind a contiguous coplanar rectangle of vanilla opaque full-block faces, using a synchronous raycast. Moving entities are eligible when their previous-to-current interpolation fits inside a bounded expanded AABB; teleports and larger movements fail open. Renderer-visible name tags fail open after checking the active renderer's actual name-tag visibility rules; eligibility therefore depends on renderer type, team visibility, and client settings. Entity Culling has broader multi-voxel sampling, asynchronous processing, and broader renderer coverage. VantaBoost's block-entity prototype is intentionally narrower than Entity Culling's block-entity implementation. See [the source comparison and required roadmap](docs/RESEARCH.md#a-entity-and-block-entity-occlusion-culling).

The entity and block-entity raycasts use `CollisionContext.empty()` so candidate-plane discovery is independent of mutable target/camera entity collision state. Each ray hit must also lie on the actual outer block-face plane within the geometric epsilon; interior collision-shape hits fail open. The prototype fails open for uncertain cases. Its VulkanMod integration uses a chainable MixinExtras wrapper so VulkanMod's own entity-frustum redirect is preserved. VulkanMod's custom block-entity traversal bypasses the vanilla LevelRenderer extraction scope, so the block-entity culler fails open on that path. Its Iris integration runs only when no shader pack is active; culling automatically fails open while a shader pack is active or when Iris's public API cannot be queried. Canvas and Entity Culling disable both prototypes; Entity Model Features disables the entity prototype. The block-entity prototype fails open while an Iris shader pack is active. These are source-level compatibility integrations, not yet runtime-verified mod combinations. VulkanMod's renderer is itself incompatible with Sodium and Iris, so treat VulkanMod and Iris as separate renderer configurations—not a stack that VantaBoost can make coexist. Both conservative prototypes now initialize by default on a normal launch, without feature-enabling JVM arguments. They still remain experimental and are not performance-accepted until in-game visual-correctness gates and controlled, feature-isolated benchmarks are completed. Compatibility checks fail open where required; either feature can be force-disabled with `-Dvantaboost.disableEntityOcclusion=true` or `-Dvantaboost.disableBlockEntityOcclusion=true`. The `-Dvantaboost.enable...` properties remain accepted for compatibility with existing launch profiles but are no longer required. To profile entity or block-entity culling, enable the matching culler and set its corresponding `-Dvantaboost.profileEntityOcclusion=true` or `-Dvantaboost.profileBlockEntityOcclusion=true` property; profiling flags do not enable culling by themselves. Their reports include approximate p50/p95/p99 latency upper bounds in nanoseconds for candidate handling and occlusion queries. See [the benchmarking protocol](docs/BENCHMARKING.md).

An opt-in particle extraction profiler is also available with `-Dvantaboost.profileParticleExtraction=true`; it reports `ParticleEngine.extract` and quad-particle extraction costs without changing visibility decisions. Its report includes approximate p50/p95/p99 extraction latency upper bounds in nanoseconds. Its mixins are not applied unless this property is set, avoiding a per-particle instrumentation callback in ordinary launches. Use it to establish a particle-heavy baseline before considering Sodium-aware particle section culling. See the [benchmarking protocol](docs/BENCHMARKING.md) and [particle-culling research](docs/RESEARCH.md#d-sodium-aware-particle-section-culling).

## Bottleneck profiling

Vulkan diagnostics can be enabled in development with `./gradlew runClient -PvantaboostVulkanStats=true`, or on a normal launch with `-Dvantaboost.vulkan.stats=true`. The periodic report includes GPU timestamp averages, render-pass/barrier/submission/draw counts, scratch upload volume, and Vulkan memory/resource statistics. Additional controls cover frames in flight and scratch-ring memory placement. The OpenGL F8 CPU/GPU captures are separate and do not measure Vulkan GPU time. See [Vulkan profiling](docs/VULKAN_PROFILING.md) for launch flags, interpretation, and a repeatable comparison procedure.

See the [performance ledger](docs/PERFORMANCE_LEDGER.md) for implementation details and validation status.

F8 frame captures can optionally include non-blocking OpenGL GPU timestamp queries with `-Dvantaboost.profileGpuTime=true` (or `runClient -PvantaboostGpuTime=true`). These are OpenGL-only diagnostics and deliberately do not claim to measure Vulkan. See [the benchmarking protocol](docs/BENCHMARKING.md) and [Vulkan backend feasibility](docs/VULKAN_BACKEND.md).

## Vulkan on 26.2 and newer

Minecraft 26.2 ships its own Vulkan backend (Options → Graphics Backend). The `26.2`+ branches therefore do not bundle VantaBoost's experimental Vulkan backend; it is only built on the 26.1 branch, where vanilla is OpenGL-only.
