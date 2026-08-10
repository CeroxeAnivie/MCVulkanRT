# G1 Capture / Replay Progress

This document records the active capture-first G1 boundary and its evidence.

## Scope

G1 accepts only the following prefix:

```text
Minecraft CPU-owned resolved terrain bytes
  -> bounded immutable RtRenderIr
  -> replay decoder/backend
  -> bounded opaque/cutout image oracle
```

RTRendererAPI, Vulkan RT, BLAS/TLAS, and presentation remain outside this gate.

## Verified

- `captureFirstCheck` passes: capture ownership, fail-closed oracle, mixin profile, stable terrain
  identity/revision, reuse, replacement, removal, and bounded residency.
- `test` and `remapJar` pass on the same source candidate.
- Host OpenGL replay passes for a non-blank hidden FBO (`pixels=1152`,
  `fingerprint=0x1b05ef5263b3b325`).
- The old `g1-image-20260810-r4` artifact is retired as current-candidate evidence: its JAR
  fingerprint predates the current source candidate. It remains useful only as a historical
  comparison and must not be used to promote G1.
- `RtMinecraftImageOracle` provides bounded PNG comparison with dimension, missing-file, decode,
  and oversized-input fail-closed handling. `compareCovered` estimates the vanilla sky from the
  top border and excludes sky/cloud/atmospheric pixels; a water-like pixel is excluded from the
  terrain denominator only when replay leaves it transparent. If replay submits that pixel, it is
  intentionally compared as a claimed material. Replay alpha remains the terrain ownership mask,
  so GUI, hand, and screen effects are outside this prefix. It then applies a fixed
  channel tolerance of 16 plus independent hard gates for terrain coverage (at least 90%),
  material chroma (at most 8% large errors), luminance structure (correlation at least 0.40),
  bounded affine luminance residual (`p95 <= 96`, `p99 <= 128`), and strong local edge direction
  (at most 30% disagreement). A bounded unexpected-coverage gate (at most 12.5% of the
  expected terrain signal) prevents gross extra geometry in the excluded background while allowing
  the known far-fog mask ambiguity. These finite bounds admit the accepted fog/exposure/screenshot
  sampling drift but still reject missing geometry and obvious material/UV errors. The host
  contract self-test covers exact equality, bounded fog, sky/water exclusion, major material
  rejection, shifted structure, extra background geometry, and missing terrain coverage; it does
  not manufacture a vanilla/replay pair.
- IR byte ownership preserves the producer byte order. Minecraft's `BufferBuilder` writes native
  endian values; the IR freeze and read-only views now preserve that order.
- `RtRenderIrCodec` provides a versioned, bounded binary handoff. Round-trip oracle coverage keeps
  metadata, raw bytes, byte order, camera state, and negative section identities intact; corrupt
  magic/streams fail closed.
- Camera admission is frame-scoped. An incomplete world-entry camera (for example, vanilla's
  initialized state before a finite FOV projection exists) is recorded as `deferred` and never
  repaired with a guessed matrix. A finite sample is bound to the current extraction frame;
  `initialized=false`, non-finite input, and construction failures invalidate that frame so a
  previously valid camera cannot become a stale replay input. Diagnostics expose attempts,
  accepted samples, deferred/rejected reasons, first issue detail, and current-frame validity.
- Terrain capture accepts only the CFR-confirmed block layout:
  `Position RGB32_FLOAT`, `Color RGBA8_UNORM`, `UV0 RG32_FLOAT`, `UV2 RG16_SINT`.
  Unknown producer formats fail closed and increment the existing metadata rejection counter.
- The current candidate was rebuilt and deployed with identical source/deployed SHA-256:
  `CAAD666FFCB32C5EE8445DFF944E9C2215BD6B65ECCCBAEA60E51A4F4168B3E5`.
- Its independent 40-second cumulative G1 smoke entered the managed world and reported
  `smoke_harness_result=PASS` under the correct `g1` gate profile. The process return code is the
  harness termination policy after success, not the evidence verdict. The runtime reached
  `sceneRevision=977`, `resident=977`, `residentBytes=89,873,840`, with zero terrain and camera
  rejections. Across the active window, `cameraAttempts=14,520`, `cameraAccepted=14,520`,
  `cameraDeferred=0`, `cameraRejected=0`, and `imageGate=stable:8/required:8/ready:true`.
- The G1 smoke memory audit reports peak working set `2,250 MiB`, Java heap committed
  `737,280 KiB`, NMT committed `1,278,005 KiB`, and MCVulkanRT class-histogram retained bytes
  `99,864`, below the G1 `256 KiB` bound. The immutable section objects account for the bounded
  retained capture state; no G2 scene compiler instance is retained when its property is disabled.

## Performance Evidence

The smoke launcher was not modified. It is evidence collection only.

- Final candidate active JFR window: 44 G1 pauses, `242.430 ms` total, `23.867 ms` longest.
- Active JFR reported no visible stalls or slow-frame candidates; MCVulkanRT was absent from the
  active top allocation/execution tables. Minecraft-owned Vulkan descriptors and
  `LevelRenderer.prepareChunkRenders` remained dominant; capture-first code did not appear as a
  top allocation source.
- The JFR/NMT evidence is a measured boundary for this scene and hardware. It does not claim that
  future provider upload or RT work is already performant.
- The one-shot IR encoder now runs on `mcvulkanrt-capture-ir-dump`, not the render thread. The
  immutable IR cache also prevents repeated 80-130 MiB handoff allocations after the image gate.

These are measured observations for this candidate and environment, not a universal performance
claim. The current smoke proves capture/runtime ownership and the performance boundary. The
separate host OpenGL replay plus MC_IMAGE_ORACLE proves the current captured-frame image contract;
the smoke itself does not manufacture a visual-equivalence result.

## G1 Boundary Result

The G1 image prerequisite is now mechanically `PASS` for the current candidate under the bounded
human-visual contract. The replay FBO explicitly clears alpha to zero and writes alpha one only for
surviving opaque/cutout terrain fragments. Sky, clouds, weather, GUI, hand, and screen effects are
therefore outside the covered mask; water is also outside this terrain-only prefix. The frame
supplies:

1. the captured atlas/texture binding and actual section layout,
2. the exact vanilla camera/transform/depth state for that frame, and
3. a replay output compared against the corresponding vanilla image. The bounded oracle remains a
   regression tripwire for gross geometry/material errors, but it must not treat sky, water, global
   fog/lighting drift, or screenshot sampling noise as a failure. The acceptance baseline is the
   user's human visual criterion: camera/height, terrain structure, material semantics, and obvious
   color errors must agree; fine pixel noise is acceptable, but larger visible discrepancies are
   not. The current candidate reports `coverage=1.000`, `chromaMajor=30,650`,
   `luminanceCorrelation=0.437`, `p95=61`, `p99=73`, and
   `edgeDisagreements=60,501/347,777`, and `unexpectedCoverage=0.092` on the terrain mask. Two
   independent OpenGL runs produced fingerprint `0x56776b86974a573e` and identical PNG SHA-256
   `B91D6F9441AA26289DD5B28A623273F5C59A9E8D02EFFE00E01587C069FBC335`.

The next cumulative gate is G2 only after this current-candidate visual decision is resolved. It
must rerun G0-G1 and add only the backend-neutral persistent scene compiler. The G2 host compiler
and failure-injection gate pass; its real Minecraft smoke remains a separate required evidence
item.

The synthetic host triangle is retained as a lower-level regression test and is not promoted to
the Minecraft proof. G1 is complete for the current candidate; the next permitted work is G2,
which must rerun the complete G0-G1 prefix and add only the backend-neutral persistent scene
compiler with its own Minecraft smoke evidence.
