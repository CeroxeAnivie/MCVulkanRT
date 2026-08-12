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

The active G5/G6 runtime does not install the historical authority registry, snapshot factory,
entity/block-entity callbacks, particle callbacks, actor owner, or transient semantic owner. The
capture-first frame environment is published by a bounded two-slot owner directly from the
`LevelExtractor.setLevel` and completed extraction boundaries. This is an intentional ownership
boundary: final prepared triangles are the source of truth, and no legacy semantic observer is
allowed to reconstruct or gate them.

### Route correction from runtime evidence

The durable rule is narrower than rebuilding a Minecraft scene: copy the final CPU-owned vanilla
draw bytes and metadata once, translate only the changed closure, and hand the resulting public
API transaction to the Provider. Terrain is translated in full only when its scene revision or
resource generation changes. Prepared entity, particle, item, block-model, fire, shadow, leash,
outline, name-tag, moving-block, breaking-decal, text, and debug geometry must never cause a
world-wide terrain scan. The Provider window is bounded, but it never holds the Minecraft
extraction thread hostage.

Sky, cloud, weather, and world-border renderers in Minecraft 26.2 currently own GPU-only buffers
at their draw boundary. Until a public CPU-owned adapter exists for those buffers, the capture
ledger records them as explicit `unsupported` sources. They are not counted as captured, and a
smoke run cannot claim complete world coverage while any required source remains in that state.

Terrain capture belongs around `SectionRenderDispatcher.CompileTask` while `MeshData` still owns
CPU bytes. `LevelRenderer.prepareChunkRenders()` is too late: it only has GPU slices, offsets, and
index counts. Capture must copy the CPU bytes before the staging slice is closed; GPU readback is
forbidden.

Final world features use the same capture-first boundary. `FeatureRenderDispatcher` and
`StagedVertexBuffer.upload()` are adapted only to associate render-type/material facts and copy
the CPU-owned final vertex/index bytes before vanilla releases its slices. They are not a second
semantic scene owner and must not be converted into actor/particle/transient registries.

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

### Runtime evidence matrix

Every cumulative smoke must export one correlated sample for each layer below. The sample is valid
only when its frame/scene revision and world epoch agree:

| Layer | Required evidence | Performance guard |
| --- | --- | --- |
| CPU capture | terrain/prepared bytes, source counts, unknown/unassociated counts | bounded frame bytes/draws; no per-draw logging |
| Prepared compiler | accepted, unchanged, retries, blocked, resource generation | latest-wins queue; no growing pending debt |
| API translation | full/prepared-only translations, terrain upserts, decoded bytes | prepared-only has zero terrain decode/upserts |
| Provider handoff | admission, completion, retry, P50/P95/max completion latency | P95 and max below the 100 ms interaction budget |
| GPU/presentation | GPU-shared path, submissions, completed leases, target transitions/mismatch | no readback, no target mismatch, zero shutdown debt |
| Process | JFR GC/stalls, NMT, peak working set, Java heap | smoke heap limit 5 GiB; no new allocation funnel |

The logger and optional JFR event are aggregate, rate-limited evidence. They are diagnostic
outputs, never scheduling inputs, so observability cannot create the performance regression it is
measuring.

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
- G5: Vulkan RT backend, persistent BLAS/TLAS lifecycle, and GPU completion evidence. The
  Provider lane uses only direct capture-first hooks and the bounded frame-environment owner.
- G6: RT world-layer composition into vanilla `mainRenderTarget`, with HUD/UI/hand/effects still
  owned by vanilla. G6 must not reacquire any retired authority, actor, transient, or semantic
  mixin.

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
  Minecraft may recreate its main target during initial window/swapchain convergence. A Provider
  lease for the immediately previous target is retired before GPU use and counted as
  `targetTransitions`; `targetMismatch` is reserved for disagreement after the target is stable and
  must remain zero.

G2 must not be promoted from host compiler tests alone. Its Minecraft smoke must show the runtime
compiler consuming the real G1 image IR under the same 5 GiB/JFR/NMT evidence contract.

### Runtime profile isolation

The new route has one capture-only runtime surface for G0-G4, one Provider surface for G5, and
one world-composition surface for G6. Changing the smoke label from `g0` through `g4` never
installs a historical authority, registry, snapshot, actor, or transient owner:

```text
g0/g1/g2/g3/g4 -> CAPTURE_ONLY
g5             -> PROVIDER_ONLY
g6             -> WORLD_COMPOSITION
```

The capture-only profile must not start the `RtRendererLifecycle`, Vulkan Provider, submission
thread, or Streamline initialization. Capture-first G1-G4 stages are independent opt-in properties:

```text
-Dmcvulkanrt.captureFirst.imageOracle=true
-Dmcvulkanrt.captureFirst.sceneCompiler=true
-Dmcvulkanrt.captureFirst.dynamicScene=true
-Dmcvulkanrt.captureFirst.apiTranslation=true
```

The old stage-specific runtime profiles are deleted from the production entry point. A smoke
label is evidence scope only; it is never permission to revive a retired owner.

The old authority/snapshot/actor/transient route is retired from the G5/G6 production profiles.
Its source may remain temporarily for isolated historical mechanical tests, but no production
profile, mixin gate, Provider handoff, or smoke evidence may depend on it. A new capture-first
owner must be added instead of reviving one of those classes.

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

The cumulative G4 smoke candidate `5751c3ad578e26401c8718e70b44d0f2e3350a9a5b58190d256b8a09b377d62d`
used RTRendererAPI 1.0.2 and translated the real managed-world closure without opening a Provider.
Three transactions covered 943 initial meshes/instances, 46 incremental meshes/instances, and 570
later incremental meshes/instances; every custom `CaptureFirstApiTranslation` event passed on the
single `mcvulkanrt-capture-api-translation` worker. There were no empty transactions, `BLOCKED`
states, capture/camera rejections, slow-frame candidates, visible stalls, humongous GC events, or
JFR data loss. The bounded runtime reported `pendingCapacity=1` and skipped 3,376 camera/frame-only
publications by immutable content generation identity.

G4 must not translate on the Render thread. The Render thread may publish only the newest immutable
snapshot reference; one daemon consumer may execute one request while retaining at most one pending
request. Camera/frame sequence changes are frame-request state, not scene-resource state, and must
not manufacture empty `SceneTransaction`s. The G3 runtime therefore reuses its publication when the
source scene revision, immutable section publication, and atlas revision are unchanged; G4 compares
the shared immutable resource-map publications and resolved atlas object before queueing. A real
mesh, instance, material, or texture generation still changes one of those identities and cannot be
coalesced.

Minecraft `long` identities may be negative while RTRendererAPI IDs are non-negative. Translation
uses one transaction-local primitive occupancy ledger per API namespace. It preserves the existing
`sourceId & Long.MAX_VALUE` mapping and collision probing, but builds occupancy once per atomic
translation instead of allocating and scanning a boxed `HashSet<Long>` for every source ID. The
ledger is discarded on failure; accepted entry caches retain the chosen IDs for replacement and
retirement. JFR after this change contained no `allocateApiId`, `ApiIdAllocator`, or boxed-`Long`
allocation/execution hotspot. World reset is serialized on the same worker as translation and must
clear all translator caches and restart the API revision epoch before another world can publish.

For this G4 run, the active phase had 44 GC pauses totaling 193.935 ms, maximum 23.672 ms, zero
visible stalls, and zero humongous GC. Peak working set was 2,113 MiB with the mandatory 5 GiB heap;
Java heap committed was 745,472 KiB and NMT committed was 1,551,549 KiB while the captured terrain
held 164,840,392 bytes. These are measured values for this scene, not universal performance claims.

The G5/G6 handoff has two distinct update classes. Persistent terrain and immutable resource
generations remain scene transactions. Final prepared draws are also scene transactions when they
carry newly resolved vertex bytes. `FramePrimitiveBatch` is not a generic escape hatch for those
bytes: it is appropriate only for high-frequency instances or transforms that reference reusable,
Provider-resident meshes. Treating newly generated final triangles as frame primitives would hide
mesh ownership and retirement rather than remove their cost.

Scene application and RT frame submission must be causally paced. A stream of accepted scene
revisions can otherwise keep the Provider busy applying BLAS/TLAS updates and prevent any revision
from reaching a completed frame. In world-composition mode, the next scene revision is admitted
only after the current accepted revision has produced a completed lease and no frame work remains.
That completion requests exactly one new prepared-geometry capture permit. The permit is atomic,
coalescing, and permanently closed at shutdown; a late Provider callback cannot reopen it. This
keeps expensive final-vertex copies proportional to completed RT frames rather than vanilla FPS.

When persistent terrain publications and the resolved atlas object are unchanged, G4 uses a
prepared-only translation path. It does not copy the terrain maps or rebuild the terrain API-ID
occupancy ledger. It still plans prepared removals/upserts atomically and checks every prepared
mesh, instance, and material ID against the accepted terrain IDs. A reset, changed base
publication, collision, malformed input, or revision conflict returns to the full fail-closed path.

The cumulative G6 smoke candidate with JAR SHA-256 prefix `564a8590abd0aeb1` entered the managed
world automatically at 2560x1440 with `-Xmx5G`. Its final world-composition ledger reported
`accepted=5075`, `submitted=3024`, `closed=5075`, `presented=6272`, `compositions=6272`,
`repeated=3248`, `fps=125`, `targetMismatch=0`, and `failure=NONE`. The Provider frame ledger
closed with 5,097 scheduled frames, 5,075 completed leases, zero scheduled debt, maximum debt four,
and `gateFailed=false`. The Provider scene handoff closed at 1,443 admitted and 1,443 completed
transactions with no retry, not-ready, or queue-full rejection. G6 frame-environment ownership
closed at 6,310 captures and publications with zero rejection.

The matching JFR active window began at `2026-08-11T18:40:50Z`. It contained 16 GC pauses totaling
175.273 ms. One 103.544 ms `Heap Inspection Initiated GC` was caused by the explicit memory audit;
the remaining 15 G1 evacuation pauses totaled 71.729 ms and had a 25.505 ms maximum. There were no
active humongous GCs, slow-frame candidates, visible stalls, or JFR data loss. The matching audit
measured a 2,693 MiB peak working set, 1,003,520 KiB committed Java heap, and 1,797,062 KiB NMT
committed memory. The active allocation/execution hotspots after the prepared-only change were
primarily Minecraft rendering and Provider Vulkan residency/TLAS work; the former repeated full
terrain translation and API-ID allocation sites were absent. Provider-internal allocation remains
an observed optimization boundary, not a host-side fix or a universal FPS claim.

The same run may still make the smoke launcher return nonzero with
`captureFirstProviderCompletionMissing`. That is a stale harness verdict, not permission to ignore
the run and not evidence of a rendering failure: the Minecraft process returned zero and the final
Provider frame and scene ledgers above explicitly closed without debt or gate failure. The launcher
must remain an evidence collector; acceptance is determined from the mutually consistent runtime,
JFR, memory, and ownership ledgers rather than by editing the harness to manufacture a green exit.

The JFR analyzer's automatic active boundary is specific to later RT replacement markers. For
capture-first G0-G4 runs, analysis must use the timestamp of the first real managed-world extraction
as `--active-start`; omitting that boundary is BLOCKED analysis, not a failed rendering run.

## Final Submitted Candidate: G4-G6 Cumulative Smoke

The following evidence belongs to the submitted revision `31db9134e291` (commit
`31db9134`), not to a pre-commit build. All three runs used the same deployed JAR
(`MCVulkanRT-0.1.0.jar`, SHA-256
`562f901389e7e5c744efe75817e24af4c52c40632452037ef8483181fe0f213e`), automatic
managed-world entry, 2560x1440, `-Xmx5G`, JFR, NMT, and the memory audit.

- G4 (`mcvulkanrt-smoke-1786474719.jfr`, peak working set 1,958 MiB, NMT committed
  1,436,504 KiB): G0 reference `PASS` with revision `31db9134e291`; persistent and
  dynamic compilers reached `READY`; API translation produced 74 READY events; final
  capture had 1,201 resident meshes/instances, `pendingBytes=0`, and zero capture,
  commit, camera, or IR rejection. The active JFR window had 53 GC pauses totaling
  253.008 ms, maximum 20.422 ms, with zero humongous GC, slow-frame candidate,
  visible stall, or JFR data loss. No Provider owner is installed in G4.
- G5 (`mcvulkanrt-smoke-1786474928.jfr`, peak working set 2,649 MiB, NMT committed
  1,723,354 KiB): Provider diagnostics stayed `READY` with 1,188 resident meshes and
  instances. The handoff admitted 11 transactions and completed 6 after five bounded
  retries; `notReady=0`, `queueFull=0`, and shutdown closed with `scheduledDebt=0` and
  `gateFailed=false`. The provider-active JFR boundary (after world/provider warm-up)
  had 15 G1 pauses totaling 73.151 ms, maximum 16.386 ms, zero humongous GC,
  slow-frame candidate, visible stall, or JFR data loss. The single 95.591 ms
  `Heap Inspection Initiated GC` is caused by the explicit memory audit and is not a
  runtime pause claim. The early `environmentNotReady` input refusals occur before
  Provider readiness; they are bounded warm-up observations and never occur after the
  Provider reports `READY`.
- G6 (`mcvulkanrt-smoke-1786475198.jfr`, peak working set 2,732 MiB, NMT committed
  1,783,471 KiB): world-composition final ledger closed with
  `accepted=5746`, `closed=5746`, `presented=5833`, `compositions=5833`,
  `postWorldReplays=5833`, `fps=113`, `targetMismatch=0`, and `failure=NONE`.
  Provider shutdown closed with `scheduledDebt=0`, `gateFailed=false`; frame-environment
  audit closed with 5,877 captures/publications and zero rejection. The active JFR
  window had 10 G1 pauses totaling 62.364 ms, maximum 15.218 ms, plus one explicit
  87.076 ms heap-inspection pause; humongous GC, slow-frame candidate, visible stall,
  and JFR data loss were all zero.

`blitMisses` in the G6 ledger are startup misses before the first history image exists;
they are guarded by `historyReady` and do not increment `targetMismatch`. Stable samples
after history initialization report `targetMismatch=0`, `failure=NONE`, and continuous
world-layer composition. The working-set/NMT increase from G4 to G5/G6 is the expected
Provider/Vulkan residency boundary; each run is internally stable, remains below the 5 GiB
heap ceiling, and shows no active leak or unbounded host-side translator growth. These are
measured bounds for this smoke world and hardware, not universal FPS or memory guarantees.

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
