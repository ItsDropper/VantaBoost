# Vulkan backend

**Target:** Minecraft 1.21.11, Fabric, Java 21  
**Status:** Initial backend port in review. Not yet build- or runtime-validated.

## Architecture

VantaBoost's main project uses official Mojang mappings. The backend source uses Yarn names for Minecraft 1.21.11, so it lives in the separate `vulkan-backend` Loom subproject with Yarn `1.21.11+build.6`. The backend is packaged as a nested Fabric mod; the main project's mappings and source tree remain unchanged.

The port currently includes:

- Vulkan 1.3 instance/device selection and surface/swapchain setup.
- VMA-backed GPU allocation.
- Minecraft `GpuDevice`, buffers, textures, samplers, fences, queries, command encoder and render passes.
- Vulkan pipeline compilation and shader translation.
- Command stream, frame synchronization and presentation.
- Startup interception for Minecraft's window and graphics-device creation, plus a limited set of OpenGL calls that mods may still issue.

The OpenGL renderer remains the default. Vulkan is explicitly selected with `-Dvantaboost.vulkan=true`. The capability probe runs before the window is created. If the loader or required device capabilities are unavailable, startup stays on OpenGL. If Vulkan device creation fails after a no-API window has been created, startup aborts with an actionable error because switching to OpenGL at that point is not safe.

## Source and license

The initial 1.21.11 renderer implementation is ported from the MIT-licensed Velo Client Vulkan backend:

- [Velo Client source](https://github.com/velo345/velo-client)
- [Velo Client MIT license](https://github.com/velo345/velo-client/blob/main/LICENSE)

The original MIT notice is preserved in `vulkan-backend/LICENSE-MIT.txt`. This port does not copy, depend on, or derive from Polydium.

## Current limitations

This is not a finished replacement for Sodium or a drop-in compatible renderer for every mod.

- **Sodium terrain integration is not included yet.** The first slice removes Velo's Sodium adapter rather than assuming it matches VantaBoost's installed Sodium build.
- Iris/shader-pack support is not integrated.
- Mods that issue OpenGL calls outside the currently redirected call sites may fail under Vulkan.
- The backend requires Vulkan 1.3, swapchain support, `VK_KHR_push_descriptor`, and the required dynamic-rendering features.
- The current upstream device-selection policy prefers discrete GPUs. The backend bundles shaderc and VMA natives for Windows and Linux; macOS is not included.
- No FPS improvement is claimed. There are no controlled Vulkan-versus-OpenGL benchmark results yet.

## Validation gates

1. Build both Loom projects and verify the backend is nested in the final VantaBoost JAR.
2. Run the existing OpenGL path with the backend present and Vulkan disabled.
3. Launch vanilla rendering with Vulkan enabled on a supported device.
4. Verify resize, fullscreen changes, resource reload, world transitions, frame pacing and shutdown.
5. Integrate Sodium against one exact supported 1.21.11 Sodium artifact. Verify chunk uploads, terrain draws and resource lifetime before enabling it.
6. Add other renderer/mod compatibility only after their actual GL call paths are audited.
7. Compare identical scenes and settings using CPU frame time, GPU time, p50/p95/p99, 1% lows, utilization and frame pacing. Keep Vulkan opt-in unless results show a repeatable improvement without correctness regressions.

Compilation alone does not establish correct rendering, and correct rendering alone does not establish an FPS gain.
