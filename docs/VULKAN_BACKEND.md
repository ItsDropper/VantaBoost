# Vulkan backend feasibility

**Target:** Minecraft 1.21.11, Fabric, Java 21  
**Status:** Research and measurement stage. VantaBoost does not contain a Vulkan renderer.

## Why this is not a renderer toggle

VantaBoost currently runs inside Minecraft's existing client renderer. Replacing OpenGL with Vulkan requires ownership of the complete graphics path, not a few mixins around draw calls. A viable implementation must cover:

- Device and swapchain creation, recreation, and loss handling.
- GPU resource allocation and lifetime for buffers, images, samplers, and pipelines.
- Command recording and submission, frame contexts, fences, semaphores, and presentation.
- Shader and render-pipeline translation or reuse.
- Resource reloads, window resize, world transitions, and shutdown.
- Sodium terrain rendering and the compatibility contract used by other rendering mods.

A partial backend that only handles terrain or only redirects selected GL calls is not a correct replacement. It risks broken third-party rendering and hidden synchronization costs.

## Existing implementation considered

Polydium's public project description advertises a Vulkan backport for Minecraft 1.21.11 and compatibility with Sodium. Its source repository is licensed under **PolyForm Shield 1.0.0**, which includes a non-compete clause.

VantaBoost is an independent Minecraft performance mod. Integrating, bundling, deriving from, or adding a runtime/API dependency on Polydium without explicit permission could create a licensing conflict. Therefore this repository does not copy Polydium source, depend on its classes, or treat its backend as VantaBoost's implementation. This is an engineering precaution, not legal advice. Any future direct integration requires written permission and appropriate review.

References:
- [Polydium repository](https://github.com/Polyfrost/Polydium)
- [Polydium license](https://github.com/Polyfrost/Polydium/blob/main/LICENSE.md)
- [PolyForm Shield 1.0.0](https://polyformproject.org/licenses/shield/1.0.0/)

## Current measurement prerequisite

VB-R25 adds optional OpenGL 3.3 timestamp queries to the existing F8 frame capture. It measures the GPU timeline interval around rendered `Minecraft.runTick(true)` calls and polls query results without waiting for the GPU.

It deliberately refuses to label the result as OpenGL GPU timing when Polydium or VulkanMod is installed. It does not measure Vulkan. Use a Vulkan-aware external profiler for Vulkan runs until VantaBoost has an independently implemented backend and Vulkan timestamp-query support.

## Independent implementation gates

1. **Prove the need.** Collect CPU frame-loop time, OpenGL GPU timestamp intervals, GPU utilization, and present/frame pacing across identical scenes. If the current renderer is CPU-bound, a Vulkan backend may not improve the limiting path.
2. **Choose a lawful implementation source.** Obtain a separately licensed backend suitable for integration, secure written permission from the relevant rights holder, or build an independent implementation without deriving from restricted code.
3. **Prove the integration boundary.** Inspect the exact 1.21.11 Minecraft renderer and Sodium source. Identify every GL-owned resource and command path that would need a Vulkan equivalent. No guessed mixin targets.
4. **Build a standalone renderer spike.** Validate device creation, swapchain lifecycle, frame submission, synchronization, resize, and device-loss handling before connecting world rendering.
5. **Integrate rendering incrementally.** Start with a controlled vanilla scene, then Sodium terrain, entities, block entities, particles, GUI, shaders, and third-party renderers. Every stage must preserve output and resource lifetime.
6. **Benchmark against the same OpenGL build.** Compare GPU time, CPU submission time, p50/p95/p99 frame times, 1% lows, utilization, and frame pacing over repeated runs. Accept only measured wins without visual or compatibility regressions.

## Explicit non-goals

- No claim that Vulkan is automatically faster.
- No Vulkan implementation hidden behind a system property.
- No copying or bundling Polydium.
- No second chunk-visibility system that duplicates Sodium.
- No FPS claim from compilation or source inspection.
