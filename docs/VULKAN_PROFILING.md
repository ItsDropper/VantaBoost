# Vulkan profiling

VantaBoost's diagnostics are opt-in. Use the same world, camera position, render distance, resolution, resource packs, and scene duration for every comparison.

## Enable Vulkan counters

For a Gradle development launch:

```powershell
.gradlew runClient -PvantaboostVulkanStats=true
```

For a normal JVM launch, add:

```
-Dvantaboost.vulkan.stats=true
```

The backend periodically logs:
- Average render passes, barriers, queue submissions, and draw calls per frame.
- Average scratch/upload bytes per frame.
- Average GPU timestamp interval per frame, when timestamp queries are supported.
- Live Vulkan allocation counts and memory use, deferred destructions, ring-block counts, and renderer resource counters.

The reporting window defaults to 2,000 frames. These are aggregate averages, not per-frame percentiles. GPU timestamp queries are polled asynchronously; no blocking result read is intended. Profiling itself adds overhead, so disable it for final FPS measurements.

## Tune frames in flight

```
-Dvantaboost.vulkan.frames=1
-Dvantaboost.vulkan.frames=2
-Dvantaboost.vulkan.frames=3
-Dvantaboost.vulkan.frames=4
```

The value is clamped to 1..4 and defaults to 2. Lower values can reduce queueing latency but may expose CPU/GPU bubbles; higher values can improve throughput while increasing latency and memory use. Test each value rather than assuming the largest is fastest.

## Compare scratch-memory placement

```
-Dvantaboost.vulkan.ring=bar
```

This selects the backend's mapped host-visible ring allocation path. Without it, the scratch ring uses the normal host-preferred allocation path. The best choice depends on the GPU, memory topology, and driver. Compare upload-heavy scenes and inspect the reported scratch bytes and GPU time.

## CPU-side and OpenGL captures

The main mod's F8 frame capture measures CPU-side `Minecraft.runTick(true)` wall-clock time. OpenGL GPU timestamps can be enabled with:

```
-Dvantaboost.profileGpuTime=true
```

or `.gradlew runClient -PvantaboostGpuTime=true`.

That GPU timer is OpenGL-only. It deliberately does not claim to measure Vulkan. For Vulkan, use the backend timestamp statistics above. Do not compare OpenGL and Vulkan GPU timer values as though they were collected by the same instrumentation path.

## Interpreting bottlenecks

| Observation | Likely bottleneck | What to investigate |
|---|---|---|
| CPU frame time high, GPU time low | CPU/render-thread bound | Chunk visibility, extraction, draw submission, allocations, synchronization |
| GPU time high and CPU time low | GPU bound | Resolution, overdraw, terrain complexity, shaders, bandwidth |
| High upload bytes or many upload barriers | Upload/transfer bound | Chunk rebuild churn, buffer renames, staging copies, upload batching |
| Many tiny submissions or render passes | Submission/driver overhead | Command batching, pass merging, state changes |
| GPU time and CPU time both low, FPS still capped | Presentation / frame pacing | VSync, compositor, frame limiter, monitor refresh |
| Memory allocation count keeps growing | Possible resource leak | Compare repeated windows and inspect deferred destruction |

These are diagnostic clues, not proof by themselves. Use at least five repeated captures of the same scene. First profile to identify a suspect, then disable diagnostics and benchmark the change. Never accept an optimization based only on a profiled run.

## Hardware fallback

Mesh shaders and other optional Vulkan features must remain capability-gated. A GPU without `VK_EXT_mesh_shader` must use a conventional terrain path when its Vulkan baseline is supported. If the device cannot meet the backend's required Vulkan baseline, use the existing OpenGL/Sodium path. Diagnostics must never make mesh shaders mandatory.
