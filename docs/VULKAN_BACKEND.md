# Vulkan backend port

**Target:** Minecraft 1.21.11, Fabric, Java 21  
**Status:** Optional Vulkan backend and capability negotiation are implemented; end-to-end rendering and hardware compatibility validation remain pending.

## Correct target

The target is not to backport Minecraft 26.2's Vulkan backend API wholesale. Minecraft 1.21.11 already exposes Blaze3D's `GpuDevice` abstraction, but its normal backend is OpenGL and Sodium 0.8.x still owns an OpenGL-oriented terrain renderer. A 1.21.11 Vulkan implementation therefore needs both:

1. A Vulkan implementation of the 1.21.11 `GpuDevice` / `CommandEncoder` contracts, plus window creation, swapchain, synchronization, resource lifetime, shader compilation, and presentation.
2. A Sodium 0.8.12 adapter that routes Sodium's buffers, pipelines, and terrain draws through that device rather than its GL device.

Sodium's experimental Vulkan support in the 26.2-era 0.9.x line is a separate integration path: it moved rendering onto Mojang's newer Blaze3D API. That does not make Sodium 0.8.12 on 1.21.11 Vulkan-capable by itself.

## Existing 1.21.11 implementation found

A separately licensed implementation exists in [Velo Client](https://github.com/velo345/velo-client), under its [MIT License](https://github.com/velo345/velo-client/blob/main/LICENSE). Its 1.21.11 backend is in `vulkan/java/` (the repository separately keeps 26.1 sources in `vulkan/java261/`).

Relevant 1.21.11 source units include:

- `VkCore`: Vulkan instance, physical/logical device, queues, memory allocator, and swapchain setup.
- `VkGpuDevice`: implementation of Minecraft's `GpuDevice`.
- `VkCommandEncoderImpl`, `VkRenderPassImpl`, `VkGpuBuffer`, `VkGpuTexture`, and `VkGpuSampler`: command/resource implementation.
- `VkStream`, `VkPresenter`, and `VkTimerPool`: submission, presentation, and GPU timing.
- `VkPipelines`: shader/pipeline compilation and cache.
- `SodiumDevice`, `SodiumCommands`, and `SodiumTerrain`: Sodium 0.8 integration.
- `VkBoot` and `VkMixinPlugin`: early window/backend selection and redirection of GL-specific call sites.

Its 1.21.11 build configuration pins LWJGL 3.3.3 and adds `lwjgl-vulkan`, `lwjgl-shaderc`, and `lwjgl-vma`. The source is a real reference implementation, not proof that the same source can be dropped into VantaBoost unchanged.

### Porting constraints

- VantaBoost uses official Mojang mappings. Velo's 1.21.11 source uses Yarn-named Minecraft client classes in several integration points. These must be mapped and verified against VantaBoost's resolved 1.21.11 game jar; guessed renames or mixin descriptors are not acceptable.
- Velo's renderer is coupled to Velo-specific startup, fallback, compatibility, and client utilities. Those dependencies must be replaced with VantaBoost-owned lifecycle and compatibility code, not copied as unresolved references.
- The backend intercepts window creation before an OpenGL context is created. A late switch after Minecraft has created its GL context cannot produce a correct Vulkan swapchain.
- Sodium's exact 0.8.12 Fabric artifact and internal call sites must be pinned. Vulkan terrain rendering must preserve shader, vertex-format, draw-order, and resource-lifetime semantics.
- The MIT license permits reuse subject to its notice conditions. Any future reuse of source code must retain the required copyright and permission notice in the distributed source/binary notices. This document does not copy or vendor that source.
- The Velo implementation requests Vulkan 1.3-era functionality in its core. Device capability checks and a safe OpenGL fallback are mandatory; support cannot be inferred merely from the presence of a Vulkan loader.

## VantaBoost implementation boundary

VantaBoost must own the backend selection and lifecycle. The intended integration is:

```text
Minecraft 1.21.11 window bootstrap
              |
      VantaBoost backend choice
         /             \
    OpenGL             Vulkan
      |                  |
  GlBackend        Vulkan GpuDevice
      |                  |
  vanilla render   Vanta render device
                         |
                  Sodium 0.8 adapter
```

OpenGL remains the fallback. No backend switch may happen after the window/context is created. Do not apply Vulkan mixins when the capability/compatibility gate rejects the backend.

## Work sequence and acceptance gates

1. **Source/mapping audit:** pin the exact Velo source revision and Sodium 0.8.12 artifact; map every referenced Minecraft class and inspect the target game bytecode for early window creation and device construction. Record the exact descriptors and injection counts.
2. **Backend extraction:** implement or adapt the Vulkan core, allocator, swapchain, frame contexts, submission, resource wrappers, pipeline compiler, and device lifecycle behind VantaBoost-owned classes. Preserve the MIT notices if any upstream code is reused.
3. **Vanilla smoke path:** render a deterministic clear/present scene through Vulkan, including resize, minimize/restore, repeated startup/shutdown, and device-loss fallback.
4. **Sodium path:** route the pinned Sodium terrain path through the Vulkan device. Validate opaque, cutout, translucent, animated textures, fog, lighting, chunk rebuilds, and resource reloads.
5. **Compatibility:** test entity/block-entity rendering, particles, GUI, Iris/shader-pack policy, and common GL-dependent mods. Unsupported paths must fail closed to OpenGL before window creation, not crash mid-render.
6. **Performance:** compare identical scenes and settings on the same machine. Record CPU submission time, Vulkan GPU timestamp time, p50/p95/p99, 1% lows, utilization, and present pacing. Keep the backend only if it produces repeatable wins without correctness regressions.

## Current state

- The PR adds an isolated Yarn-mapped Vulkan backend subproject for Minecraft 1.21.11, with a VantaBoost-owned opt-in bootstrap and nested Fabric-mod packaging.
- The backend source includes the Vulkan device/resource/command/pipeline/presentation implementation and a Sodium 0.8.12 terrain adapter. The adapter is present in source, but it has not yet been validated against a live Sodium runtime.
- The default OpenGL path remains available; Vulkan is opt-in via `-Dvantaboost.vulkan=true`.
- The compatibility gate negotiates the highest loader API up to Vulkan 1.3 and supports a Vulkan 1.2 route through `VK_KHR_dynamic_rendering` and `VK_KHR_synchronization2`. Vulkan 1.3 devices use the promoted core commands. Integrated GPUs are eligible when they satisfy the same feature, extension, and presentation checks.
- Devices below Vulkan 1.2, or devices missing the required push-descriptor, dynamic-rendering, synchronization2, timeline-semaphore, host-query-reset, or shader-draw-parameters capabilities, remain on OpenGL.
- The preflight validates a temporary instance, physical-device features/extensions, and queue presentation support. It does not create the logical device or swapchain, so it is not proof of successful rendering.
- Build, nested-jar loading, Vulkan launch, rendering correctness, lifecycle behavior, and hardware compatibility remain unverified. No FPS improvement is claimed.

## Validation gates

1. Build both Loom projects and verify the backend is nested in the final VantaBoost JAR.
2. Run the existing OpenGL path with the backend present and Vulkan disabled.
3. Launch vanilla rendering with Vulkan enabled on a supported device.
4. Verify resize, fullscreen changes, resource reload, world transitions, frame pacing and shutdown.
5. Verify the Sodium 0.8.12 adapter against the exact runtime artifact, including chunk uploads, terrain draws and resource lifetime.
6. Audit unsupported OpenGL call paths before claiming compatibility with other rendering mods.
7. Compare identical scenes and settings using CPU frame time, GPU time, p50/p95/p99, 1% lows, utilization and frame pacing.

Compilation alone does not establish correct rendering, and correct rendering alone does not establish an FPS gain.


## Sodium 0.8.11 OpenGL fence callbacks

Sodium 0.8.11's `MinecraftMixin` injects two callbacks into `Minecraft.runTick`: `preRender` at `HEAD` and `postRender` at `RETURN`. Both are OpenGL-only. `preRender` calls `glClientWaitSync` and `glDeleteSync` when its fence queue exceeds the configured render-ahead limit; `postRender` calls `glFenceSync` and queues a GL sync object. A Vulkan-only window has no current OpenGL context, so either callback can abort the JVM.

A cancellation injection at `runTick`'s `RETURN` is too late: the native crash stack shows Sodium's generated `postRender` handler executes before that cancellation callback. VantaBoost's priority-2000 marker mixin applies after Sodium's default-priority mixin. Its config plugin then rewrites the three GL sync invocations inside Sodium's generated handlers to `SodiumSyncCompat`, without removing either handler or suppressing unrelated `runTick` callbacks. The patch requires exactly one `glFenceSync`, one `glClientWaitSync`, and one `glDeleteSync`; it fails startup with a diagnostic if the pinned Sodium bytecode shape changes.

At runtime, `SodiumSyncCompat` delegates to the original LWJGL OpenGL calls when `VkBoot.device()` is null, preserving the OpenGL fallback. With Vulkan active, it supplies a bounded sentinel fence queue and treats dequeued sentinels as already signalled. The Vulkan backend's `VkStream` timeline semaphore tracks actual command-buffer submissions and upload-ring lifetime, while `MappedStagingBufferMixin` disables Sodium's persistent-mapped OpenGL staging path. This avoids invoking GL sync APIs against the Vulkan-only window while retaining Sodium's other `MinecraftMixin` behavior. Runtime validation is still required under sustained chunk uploads, world changes, and real hardware.
