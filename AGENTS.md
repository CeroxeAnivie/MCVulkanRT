# MCVulkanRT Agent Development Rules

This repository is a Minecraft Java 26.2 Vulkan RT replacement renderer. Do not
treat it as a small visual mod.

## Non-Negotiable References

- The runtime Minecraft reference jar is:
  `D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\26.2-RT-TEST.jar`
- The preserved full CFR decompile for that exact jar is:
  `<local-root>\scratch\mcvulkanrt-mc-26.2-RT-TEST-cfr`
  Keep this directory intact. Do not delete, overwrite, vendor, or regenerate it
  unless the user explicitly asks for a refresh.
- When vanilla behavior is unclear, decompile that jar into a temporary
  non-repository directory and inspect the complete original render path before
  changing RT code.
- The UE5 source reference is:
  `D:\UnrealEngine-ue5-main`
- Renderer architecture work must compare against UE5's GPUScene, RDG/RHI
  lifetime rules, ray tracing resource ownership, material upload discipline,
  and SingleLayerWater-style separation of surface/depth/medium effects.
- Do not copy UE5 source. Translate the engineering pattern into this project's
  Minecraft-specific RT design.

## Hard Rendering Rules

- Vanilla/OpenGL fallback is not a valid success path for RT replacement.
- Fix root causes in the renderer-owned data chain. Do not hide bad data later
  in the shader, presentation bridge, smoke script, or diagnostics.
- Fluids are a class of dynamic materials, not water/lava special cases.
  Preserve vanilla fluid state, still/flowing material choice, tint, flow
  vector, model height, animation, camera medium, and under-fluid visibility
  semantics through the RT data path.
- Fire, fluids, cutouts, translucent materials, lightmap, AO, and block updates
  must be tested as dynamic Minecraft-like workloads, not static toy faces.
- Block digging, packet refresh, and neighbor lighting must update geometry,
  material, light, BLAS/TLAS, and presentation readiness without full-chain
  stalls or black/gray transient artifacts.

## Performance And Test Gate

- Heavy MC-like Vulkan RT stress tests are mandatory before Minecraft smoke
  acceptance.
- The active smoke target is 1000+ FPS average throughput with a 500 FPS
  completed-frame low-window floor at the requested real viewport size, with
  no 0 FPS stalls, no frame readbacks, fast RT warmup, real runtime
  dispatch, world TLAS dispatch, GPU-shared presentation, and gated RT visual
  replacement.
- If a heavy test does not model the user's observed Minecraft failure, extend
  the test until it does. Do not declare success from an unrelated micro-scene.
- Every FPS/stall fix must preserve the UE5-style principle: stable persistent
  slots, dirty-range or scatter-style incremental uploads, bounded frame
  resources, and no avoidable full material/world re-upload.

## Workflow

- Use PowerShell with UTF-8 output/input configured for commands.
- Use `rg.exe --no-heading --line-number --column --color=never -e ...` for
  repository searches.
- Keep decompiled Minecraft output, downloaded decompilers, and scratch data
  outside the repository unless the user explicitly asks to vendor something.
- Do not revert unrelated user/agent changes. Work with the current tree.
- When context is tight, make small correct code changes immediately after
  enough facts are known, then continue reading and testing.
