# MCVulkanRT

MCVulkanRT is an experimental Fabric mod for Minecraft Java 26.2. Its goal is
to replace the legacy OpenGL world rendering path with a renderer-owned scene
database and a hardware Vulkan Ray Tracing backend.

The long-term target is not a small visual tweak. The project aims for:

- Sodium-class chunk extraction, visibility, rebuild scheduling, upload pacing,
  frame pacing, and compatibility behavior.
- Iris-class shader-pack lifecycle, rendering phases, material semantics,
  uniforms, composite/final-pass behavior, and mod compatibility.
- A GLSL/Iris shader-pack compatibility and translation layer that can map
  existing shader-pack semantics onto an RTX-oriented renderer.
- Hardware RT execution on correctly configured NVIDIA RTX 30-series or newer
  Windows systems, with RTX 5080/5090-class hardware used as the high-end
  optimization target while preserving diagnostics for lower RTX tiers.
- Industrial-scale architecture changes are allowed when they serve the clear
  0.1.0 direction: RTCore-native replacement rendering, GPU-to-GPU output,
  Minecraft material/fluid/model parity, UE5-style resource lifetime discipline,
  and high-pressure external gates. Do not preserve weak local structure just
  because a correct fix crosses module boundaries.

## Current Development Gate

The active 0.1.0 route is renderer closure before more Minecraft smoke.
When a visible RT failure is found, the required order is:

1. Audit the relevant UE5 renderer/RHI/RDG/ray tracing implementation from the
   local source tree `D:\UnrealEngine-ue5-main`.
2. Cross-check the matching Minecraft 26.2 behavior from local decompiled
   sources and vanilla assets, especially baked quad order, sprite UVs,
   render layers, cutout/transparent materials, fluids, entities, drops,
   hand/tool composition, resource reload, and section dirty propagation.
3. Build or extend an MC-outside hardware Vulkan RT stress test that reproduces
   the Minecraft-visible failure under sustained high pressure. Lightweight toy
   scenes are not enough for acceptance in this phase.
4. Fix the RT-native path, rerun the heavy external gate, and only then consider
   a Minecraft smoke run after user approval.

Hard rule for core code changes: every patch that touches renderer-core,
Vulkan RT, resource lifetime, synchronization, SBT, descriptors, BLAS/TLAS,
presentation, materials, lighting, dynamic scene extraction, or frame pacing
must begin with a UE5 comparison checkpoint. Ask whether UE5 solves the same
class of problem this way, inspect the matching local UE5 source when the
answer matters, record the MC-compatible tradeoff, and state why any deliberate
deviation is necessary for Minecraft. Do not copy UE5 source code; use it as
an engineering contract reference.

Do not use vanilla/OpenGL fallback as a success path for the replacement
renderer. CPU readback is diagnostic only; the primary direction is
GPU-to-GPU presentation with persistent frame resources and explicit lifetime
ownership.

Current architecture baseline: RT frame output uses a bounded frame-slot ring
with per-slot descriptor/output/readback ownership, and the Vulkan command path
uses reusable command buffer / fence pools. Further FPS work should build on
this baseline instead of returning to per-frame native allocation or CPU
readback-shaped presentation.

## Current Capabilities

- Fabric Loader-only entrypoint for Minecraft Java 26.2.
- Runtime audit of critical 26.2 hook signatures.
- Renderer-owned scene database that does not keep Minecraft object references.
- Chunk/section dirty, packet replacement, and unload observation.
- Immutable section voxel snapshots with palette/RLE material encoding.
- Section-local face proxy generation and triangle CPU staging meshes.
- Background section build pipeline with generation validation on merge.
- Cache budget diagnostics for section payloads.
- Renderer-owned dynamic scene handoff for non-terrain streams. Entities,
  dropped items, particles, beams, celestial quads, and scene lights now have a
  separate immutable RTCore input contract instead of being hidden inside chunk
  section meshes.
- Renderer-owned dynamic scene collector for future Minecraft extraction hooks.
  The collector accepts MC-free dynamic facts, coalesces repeated stable ids,
  owns positive-revision clear semantics, clips to the GPU fast-path SSBO
  capacity, and keeps complete `DynamicRenderScene` submissions from replaying
  stale fact-stream content.
- Renderer-owned vanilla lightmap and quad-lighting path. Chunk extraction now
  captures packed sky/block light, block emission, vanilla shade brightness,
  AO translucency, and collision/full-block facts. Section meshing bakes
  Minecraft-style four-vertex light/AO values, and the RT material table carries
  those values through to closest-hit interpolation instead of shading each face
  as a flat block.
- GPU-visible dynamic scene SSBO in the RT pipeline. Each frame slot owns its
  own dynamic scene buffer, so sky/celestial/light updates can be uploaded
  without racing pending RT frames or terrain material descriptor refreshes.
- Split dynamic primitive path modeled after UE5's separate dynamic instance
  and frame-stream handling. `MODEL` primitives are converted to temporary
  triangle geometry, built into a dynamic BLAS, merged into the world TLAS, and
  freshness-gated so stale dynamic TLAS revisions cannot be dispatched after
  update or clear.
- Bounded SSBO dynamic fast path for particle-like streams:
  `IMPOSTOR`, `BILLBOARD`, and `CROSS_PLANE` primitives, billboard particles,
  beams, sky/celestial sampling, and local lights use the per-frame-slot dynamic
  scene buffer. This keeps high-frequency object/particle motion from forcing
  world TLAS rebuilds while real model geometry is built out.
- Delayed Vulkan RT capability gate.
- Production RTCore path that creates an independent Vulkan instance, logical
  device, queue, VMA allocator, command pool, device-address buffers,
  bootstrap BLAS/TLAS, section BLAS cache, world TLAS cache, minimal ray tracing
  pipeline, shader binding table, bounded frame-slot output images, runtime
  frame snapshots, and an opt-in OpenGL/Vulkan GPU-to-GPU presentation path.
- Diagnostic overlay and smoke-test hooks for FPS, RT state, presentation gate
  state, memory/process observation, and bounded unattended Minecraft runs.

The project now treats RT frame generation and visible world replacement as two
separate contracts. RTCore may run hardware Vulkan RT and produce diagnostics,
but the main Minecraft world view is not replaced by default until the visual
scene is complete enough to satisfy the presentation gate. Experimental visual
replacement is guarded by:

```text
-Dmcvulkanrt.visualOutput.experimental.enabled=true
```

## Compatibility Target

Primary target:

- Windows
- Java 25
- Minecraft Java 26.2
- Fabric Loader 0.19.x
- Correctly installed NVIDIA driver
- NVIDIA RTX 30-series or newer GPU

When the required driver and hardware capability are present, MCVulkanRT should
pass the hardware RT capability gate and initialize the Vulkan RT backend. When
the environment is not suitable, it must report a precise diagnostic instead of
silently pretending that RT is active.

## Architecture

```text
Minecraft 26.2 world hooks
  -> RenderObservationHooks
  -> renderer-owned SceneDatabase
  -> SectionVoxelSnapshot
  -> AsyncSectionBuildPipeline
  -> SectionEncodedSnapshot
  -> SectionGeometryCache
  -> SectionMeshCache
  -> RendererFrameUpdate
  -> GuardedRtCore / RtCore
  -> VulkanRtDeviceContext
  -> Section BLAS cache
  -> World TLAS cache
  -> Ray tracing pipeline / SBT
  -> RT frame snapshot or shared GPU image
  -> Visual output gate
  -> final composite / present
```

Long-term compatibility route:

```text
Sodium + Iris source audit
  -> feature parity matrix
  -> section visibility / rebuild / upload model
  -> Iris shader-pack phase and material model
  -> GLSL compatibility and translation layer
  -> RTX material, lighting, temporal, and denoise pipeline
  -> final composite / present
```

## Build

Use the repository Gradle Wrapper with Java 25:

```powershell
$OutputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false)
$env:JAVA_HOME = 'C:\Program Files\Java\graalvm-jdk-25.0.3+9.1'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\gradlew.bat check remapJar --no-daemon --console=plain
```

Run the hardware-backed MC-outside gate before any visual Minecraft smoke:

```powershell
$OutputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false)
$env:JAVA_HOME = 'C:\Program Files\Java\graalvm-jdk-25.0.3+9.1'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$env:GRADLE_OPTS = '-Dfile.encoding=UTF-8'
.\gradlew.bat rtNativeExternalGate --no-daemon --offline --console=plain
```

`check` also runs the MC-free dynamic scene collector pressure test and the
read-only hook signature audit. `rtCoreSelfTest` includes 1000+ FPS gates for
material-table streaming, vanilla lightmap parity, vanilla quad lighting/AO
parity, and closest-hit vanilla lighting. `rtNativeExternalGate` currently runs
the micro dynamic scene, dynamic sky / celestial scene, analytic
primitive/particle/beam scene, dynamic MODEL BLAS/TLAS replacement-and-clear
stress scene, GPU-only throughput scene, general stress scene,
masked/cutout material stress scene, vanilla dynamic lighting / per-vertex
lighting gradient scene, and fluid surface/drain stress scene without launching
Minecraft. The GPU-only throughput gate is the normal way to verify 1000+
RTCore dispatch capacity without CPU diagnostic readback distorting FPS.

Deploy the remapped jar to the local HMCL test version:

```powershell
Copy-Item -LiteralPath '<local-root>\code\MCVulkanRT\build\libs\MCVulkanRT-0.1.0.jar' -Destination 'D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\mods\MCVulkanRT-0.1.0.jar' -Force
```

Bounded unattended smoke test:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\graalvm-jdk-25.0.3+9.1'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
python .\tools\run_mc_smoke.py --version-dir 'D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST' --java 'C:\Program Files\Java\graalvm-jdk-25.0.3+9.1\bin\java.exe' --timeout 120 --max-heap 2G --enable-gpu-shared-presentation --require-gpu-shared-presentation --require-runtime-dispatch --enable-presentation --require-gated-presentation
```

The smoke gate rejects a run when `first present`, `first complete RT frame`,
or `RT ACTIVE` occurs after Minecraft hides its loading screen. It also requires
an 8-frame post-ACTIVE window above 10 FPS and matching MC/bridge frame
sequences. This is an acceptance contract, not a request to keep loading
visible while RT initializes.

For world-dependent smoke assertions, the harness reuses the managed save
`mcvulkanrt-smoke-reuse` after the first run. Use `--fresh-smoke-world` when a
new disposable world is required.

For manual acceptance, keep the same expected-marker requirements and add
`--hold-after-markers` with a longer `--timeout`. The harness keeps Minecraft
alive after the RT markers are observed, then still terminates it at the timeout.

The smoke harness must only terminate the Java process it starts.

GPU-to-GPU presentation experiments are opt-in and should be run only after the
scene gate is understood:

```text
-Dmcvulkanrt.presentation.gpuShared.enabled=true
```

This path requires both Vulkan external memory and external semaphore probes to
pass. CPU readback remains available for diagnostics and fallback, but it is not
the intended long-term present path.

## Documentation

- `docs/ARCHITECTURE.md`: ownership rules, renderer boundaries, event flow.
- `docs/REFERENCE_PROJECTS.md`: how VulkanMod, Sodium, and Iris are used as
  reference material.
- `docs/DEVELOPMENT_GUIDE.md`: development rules, debugging tips, unattended
  testing requirements, and presentation safety gates.
- `docs/DEVELOPMENT_LOG.md`: local facts, smoke-test records, current stage.
- `docs/AUDIT-26.2.md`: read-only Minecraft 26.2 audit notes.
- `docs/TORNADOVM.md`: TornadoVM feasibility evaluation.
