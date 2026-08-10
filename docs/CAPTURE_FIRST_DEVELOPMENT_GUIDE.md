# Capture-First Development Guide

This is the only active development route. Every gate below is cumulative and must be verified
before the next gate is started.

## Architecture

```text
Minecraft resolved CPU geometry/material data
  -> capture at the last CPU-owned boundary
  -> bounded immutable Render IR
  -> OpenGL replay oracle (camera/transform/UV/texture/depth/geometry)
  -> public RTRendererAPI contract
  -> hardware RT / Vulkan frame lease
  -> composition into vanilla mainRenderTarget world layer
  -> vanilla HUD, menus, chat, hand, and screen effects
```

Terrain capture belongs around `SectionRenderDispatcher.CompileTask` while `MeshData` still owns
CPU bytes. `LevelRenderer.prepareChunkRenders()` is too late: it only has GPU slices, offsets, and
index counts. Capture must copy the CPU bytes before the staging slice is closed; GPU readback is
forbidden.

Dynamic features are a separate boundary. `SubmitNodeStorage` and `StagedVertexBuffer.upload()`
must be adapted by feature/phase. They are not evidence that a universal draw packet exists.

## Minimum Verification

The first executable proof is stationary opaque terrain only:

1. Vanilla continues compiling and rendering normally.
2. Capture copies resolved vertex/index bytes and draw metadata into `RtRenderIr`.
3. The IR is bounded, immutable, revisioned, and independent of Minecraft objects.
4. A concrete OpenGL replay backend produces a second frame.
5. `RtOpenGlReplayOracle` requires exact section metadata and byte equality, plus exact camera state.

The current host tests prove IR ownership, fail-closed comparison, and a real hidden OpenGL
context/FBO draw-readback using a synthetic position-only triangle. A Minecraft capture now also
supplies a paired atlas/IR/frame artifact, but image acceptance follows the human visual baseline,
not blind pixel equality: terrain structure, camera/height, material semantics, and obvious color
errors are hard requirements; sky, clouds, water, GUI, hand, screen effects, global fog/lighting
drift, and fine screenshot sampling noise are not. Any larger visible discrepancy remains a block.

## Cumulative Gates

Every later gate re-runs the complete prefix on the same candidate. A new feature is not accepted
because its isolated unit test passes. The cumulative prefix must cover correctness, ownership,
retirement, failure injection, memory, JFR, and frame-time evidence.

The active G0-G6 route is:

- G0: capture boundary, bounded immutable IR, runtime isolation, and automatic-world smoke.
- G1: stationary opaque/cutout `Capture -> IR -> OpenGL replay -> MC_IMAGE_ORACLE`.
- G2: backend-neutral persistent scene compiler: mesh identity/revision, instance stream, and
  explicit geometry destruction.
- G3: complete dynamic instance/material/texture lifecycle and neutral material enrichment.
- G4: `RtRenderIr -> RTRendererAPI` translation and public-contract validation.
- G5: Vulkan RT backend, persistent BLAS/TLAS lifecycle, and GPU completion evidence.
- G6: RT world-layer composition into vanilla `mainRenderTarget`, with HUD/UI/hand/effects still
  owned by vanilla.

- Capture: exact CPU byte ownership and stable section identity.
- IR: bounded memory, immutable buffers, camera/scene revision causality.
- Camera: admission is bound to the current extraction frame. Vanilla's initialized-but-not-yet-
  finite world-entry projection is deferred; malformed samples and `initialized=false` invalidate
  the current frame, and stale cameras are never allowed to satisfy replay readiness.
- Oracle: exact geometry/UV/texture/transform/camera/depth evidence plus bounded color regression
  checks; visual acceptance must not be reduced to pixel identity when the capture and replay have
  known sky/water/fog or screenshot-sampling differences.
- API: public API/SPI only; provider internals are not a host contract.
- RT: hardware capability probe, BLAS/TLAS update evidence, GPU completion and lease retirement.
- Presentation: RT image composes into the vanilla world layer; vanilla overlays remain authoritative.

G2 must not be promoted from host compiler tests alone. Its Minecraft smoke must show the runtime
compiler consuming the real G1 image IR under the same 5 GiB/JFR/NMT evidence contract.

### G0 profile isolation

The new route keeps `gate-stage g0` as the runtime profile for G0-G2 smoke. It is
`REFERENCE_ONLY`: the historical `RtRendererLifecycle`, Vulkan provider, submission thread, and
Streamline initialization must not start before G4. G1 image capture and G2 scene compilation are
independent opt-in properties:

```text
-Dmcvulkanrt.captureFirst.imageOracle=true
-Dmcvulkanrt.captureFirst.sceneCompiler=true
-Dmcvulkanrt.captureFirst.dynamicScene=true
```

Using the historical `gate-stage g1` for this route is invalid evidence because it opens the old
renderer owner and contaminates the capture/compiler performance baseline.

## Performance and Observability

The smoke launcher is a launcher and evidence collector, not a pass/fail oracle. Do not edit it to
make an exit code look healthy. Use the Minecraft log, JFR, NMT, live histogram, heap/working-set
samples, capture counters, revision counters, GPU completion, and presentation diagnostics.

G1 camera diagnostics must distinguish `deferred` from `rejected`. A successful sample is valid
only for its own extraction frame; a later invalid or missing sample must reset image stability
before any downstream handoff. A harness termination code after its evidence window is not a
rendering verdict.

All smoke runs use a maximum Java heap of `5G`. A performance claim is `MEASURED` only when hardware,
driver, resolution, scene, and visual target match the OpenGL baseline. Hardware RT is a capability
and architecture goal; it does not imply that RT is faster than rasterization in every workload.

The first cumulative G2 smoke (`g2-smoke-20260811-r6`) entered the managed world automatically at
2560x1440 with `-Xmx5G`. It reached 938 resident meshes/instances, 91,625,744 resident bytes,
`pendingBytes=0`, zero capture/commit/camera rejection, and a stable READY compiler. JFR active
phase measured 54 GC pauses totaling 264.193 ms (P95/maximum pause evidence must still be read from
the recording), zero visible stalls, and no MCVulkanRT entry in allocation top classes. The custom
`CaptureFirstPersistentScene` event had nine events, no JFR data loss, and all events passed with
`failureCode=NONE`. The runtime audit measured 1,847 MiB peak working set and NMT committed
1,214,862 KiB. These are G2 evidence for this declared scene, not a universal FPS claim.

The first cumulative G3 smoke (`g3-smoke-20260811-r2`) entered the same managed world automatically
with the fixed 5 GiB heap and `gate-stage g0`. The real IR produced 962 resident instances, two
neutral materials, and one block-atlas texture. Four dynamic scene publications reached READY with
`rejectedFrames=0`, no retirement debt, and no renderer/provider/RT backend startup. The atlas hook
filters `TextureAtlas.LOCATION_BLOCKS`, so item, GUI, and other atlas uploads cannot advance the
block texture revision. The first r1 smoke incorrectly counted every atlas upload (revision 13); it
was retained as evidence and fixed before r2 rather than accepted as a valid G3 result.

G3 r2 active JFR evidence measured 52 GC pauses totaling 254.267 ms, maximum 22.510 ms, zero
humongous GC, zero visible stalls, zero slow-frame candidates, and zero JFR data loss. Peak working
set was 1,761 MiB, Java heap committed 733,184 KiB, and NMT committed 1,240,354 KiB. These values
are measured for this declared scene and remain a cumulative baseline against later gates; the old
G0 retained-heap diagnostic threshold is not a rendering verdict and the smoke launcher must not be
edited to hide or manufacture it.

The JFR analyzer's automatic active boundary is specific to later RT replacement markers. For
capture-first G0-G3 runs, analysis must use the timestamp of the first real managed-world extraction
as `--active-start`; omitting that boundary is BLOCKED analysis, not a failed rendering run.

## Evidence Labels

- `VERIFIED_MC`: direct CFR/runtime source evidence.
- `VERIFIED_API`: public published API/Javadoc/artifact evidence.
- `OBSERVED_PROVIDER`: provider diagnostics or conformance trace.
- `MEASURED`: repeatable run on declared hardware and scene.
- `INFERRED_RISK`: reasoned but not yet measured.
- `BLOCKED`: missing prerequisite or evidence; never report as pass.

## Failure Policy

Invalid bounds, stale revisions, missing textures, incomplete camera state, ownership violations,
or failed replay comparison fail closed before API submission. No shader, presentation bridge,
smoke script, or diagnostic may hide malformed upstream data. The complete root cause must be fixed
at the first incorrect boundary and then re-tested through the entire accumulated prefix.
