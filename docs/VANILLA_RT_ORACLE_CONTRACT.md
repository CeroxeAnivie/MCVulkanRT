# Vanilla/RT Section Oracle Contract

This contract defines the first diagnostic boundary between the exact Minecraft
26.2 section compiler and the renderer-owned RT scene. It is intentionally
versioned and CPU-only: a diagnosis must not require a GPU readback or make a
normal frame perform disk I/O.

## Authoritative Inputs

Every cross-process image comparison starts from an
`OracleBaselineManifest`. The strict UTF-8 `key=value` file fixes and verifies:
target Jar and SHA-256, CFR directory and `SectionCompiler.java` SHA-256,
ordered resource-pack files and hashes, world seed, game time, partial tick,
weather, random seed, viewport, camera position/forward/up/FOV, camera medium,
fixed animation frame, and selected comparison fields. Hash mismatch, missing
files, invalid camera basis, or conflicting JVM properties aborts before model
loading or comparison.

The exact 26.2 reference currently used by this repository is:

```text
Minecraft Jar SHA-256: 40896EE9F1E2BEC3C934DAAC7E93D41E9E3D9C2F8AE0CA366D52FFBFD1AFA290
CFR SectionCompiler SHA-256: B5A8A21F5D76BCADC32E5BB89977649B87677EBC9019BD49635F163E978B75DA
```

| Fact | Vanilla producer | Capture boundary | RT consumer | Comparison rule |
| --- | --- | --- | --- | --- |
| Section position | `SectionRenderDispatcher.RenderSection.CompileTask` | `SectionRenderDispatcherCompileTaskMixin` | `AsyncSectionBuildPipeline` | Exact `(x, y, z)` equality |
| Quad positions and winding | `SectionCompiler`, `ModelBlockRenderer`, `FluidRenderer` | live `MeshData` before `CompileTask` closes it | `SectionMeshBuilder` before BLAS upload | Exact section-local fixed point (`1 / 1024`) equality |
| Surface normal | quad vertex winding | canonical octahedral normal from captured positions | canonical octahedral normal from RT mesh positions | Exact `normalOct16` equality; catches winding inversion even when positions match |
| Raster layer | `SectionCompiler.Results.renderedLayers` | `ChunkSectionLayer` ordinal | material/blend classification | Known RT fluid=`TRANSLUCENT` and alpha-cutout=`CUTOUT` compare exactly; unresolved non-fluid transparency remains `UNKNOWN` |
| UV0 | model/fluid vertex writer | live `MeshData` | `SectionTriangleMesh.faceUv*` | Compare only after atlas sprite coordinates are normalized to local sprite UV |
| Vertex color/tint | `ModelBlockRenderer` / Fabric final `QuadView` / `FluidRenderer` | material tint index plus final `Color` attribute | resolved texture tint index and map-color tint | MCRT v4 compares `tintIndex` before final vertex color; unavailable fluid/Fabric tint identity remains `UNKNOWN` |
| Lightmap/AO | model/fluid vertex writer | `UV2` plus uniquely reversible `QuadInstance` color multiplier | per-face packed vertex lighting | UV2 compares as `smoothBlock | (smoothSky << 16)`; v4 independently compares four `shadeFactor` bytes when both producers know them |
| Fluid height/flow/overlay | `FluidRenderer.tesselate` and `FluidState` | final positions/material sprite plus amount/type/flow inputs | `SectionFace` through `SectionTriangleMesh` | v4 compares type, amount, quantized X/Z flow, overlay selection and all four emitted vertex heights before final color |
| Cutout/translucency | `ChunkSectionLayer` and material output | compiled layer | RT material flags and texture alpha state | Compare after layer-to-blend mapping is installed |

## Correlation And Lifetime

`MeshData` is transient. The hook decodes it before vanilla closes the buffer,
then binds that trace to the immutable `SectionVoxelSnapshot` extracted from the
same `RenderSectionRegion`. The RT worker computes a fingerprint from every
render-relevant snapshot field before removing the matching vanilla trace.

This prevents a later rebuild of the same `SectionKey` from being compared with
an older compile result. The trace store is bounded by
`mcvulkanrt.oracleTrace.maxPending` (default `128`); a full store drops new
captures rather than allocating or blocking a render worker.

## Observation Mode

Enable the bridge with:

```text
-Dmcvulkanrt.oracleTrace.enabled=true
```

The in-memory trace is consumed at the RT pre-upload boundary. JFR event
`top.ceroxe.mcvulkanrt.SectionTrace` records only correlation data: section
coordinates, snapshot fingerprint, vanilla/RT quad counts, outcome and the
first divergent field. It never embeds full vertex arrays. This keeps the
observation path bounded and makes it joinable with the existing section
lifecycle, BLAS/TLAS and frame-stall JFR events.

`SectionRenderTraceCodec` is the versioned binary transport used only for a
failure artifact or a future headless IPC payload. It rejects malformed magic,
unknown source values and unbounded quad counts; the normal observation path
does not serialize traces. MCRT v3 added section-local source block index and
logical face direction. MCRT v4 adds tint index, four independent shade/AO
factors, fluid type/amount/flow/overlay, and four fluid vertex heights. The
reader upgrades v2/v3 artifacts with absent fields explicitly marked
`UNKNOWN`; it never reconstructs erased ownership or semantic facts.

To preserve a failed pair for external replay, set
`-Dmcvulkanrt.oracleTrace.failureDirectory=<outside-repository-directory>`.
The recorder writes at most one pair for each snapshot fingerprint, with
atomic `*-vanilla.mcrt`, `*-rt.mcrt`, and `*-difference.txt` publication. No
directory means no filesystem writes.

Set `-Dmcvulkanrt.oracleTrace.failureSnapshot.enabled=true` as a separate,
explicit opt-in to also atomically write `*-input.mcvs`. This is the immutable
runtime section payload, including the captured geometry and light boundary
shells. Rebuild it in the independent target-Jar Oracle and compare the result
without launching Minecraft:

```powershell
.\gradlew.bat headlessVanillaSnapshotTraceExporter --no-daemon `
  '-Dmcvulkanrt.oracleTrace.snapshotFile=D:\scratch\oracle\section-0_0_0-v12-input.mcvs' `
  '-Dmcvulkanrt.oracleTrace.outputFile=D:\scratch\oracle\section-0_0_0-vanilla-replayed.mcrt' `
  '-Dmcvulkanrt.oracleTrace.outputMode=canonical'

.\gradlew.bat sectionTraceArtifactComparator --no-daemon `
  '-Dmcvulkanrt.oracleTrace.vanillaFile=D:\scratch\oracle\section-0_0_0-vanilla-replayed.mcrt' `
  '-Dmcvulkanrt.oracleTrace.rtFile=D:\scratch\oracle\section-0_0_0-v12-rt.mcrt' `
  '-Dmcvulkanrt.oracleTrace.policy=full'
```

`outputMode=canonical` is the default. It performs a second real
`ModelBlockRenderer` / `FluidRenderer` owner replay, first requires that raw
emission to match authoritative `SectionCompiler` output, then emits
sprite-local UV, canonical ARGB vertex color, canonical UV2 light coordinates,
block owner, face direction and final chunk layer. `outputMode=raw` preserves
the authoritative atlas-space `MeshData` trace for capture diagnostics.

The original captured `*-vanilla.mcrt` remains in the artifact. It distinguishes
a source-runtime capture issue from a headless replay issue before RT geometry
is investigated.

## Dynamic Replay

`SectionOracleReplay` defines the no-GPU script event vocabulary: `LOAD`,
`WAIT_STABLE`, `DIG`, `PLACE`, `NEIGHBOR_LIGHT`, `FLUID_TICK`,
`CAMERA_ENTER_MEDIUM`, and `CAMERA_EXIT_MEDIUM`. Each update carries its source
content revision, paired traces, BLAS revision, enclosing TLAS revision and
presentation admission. The replay rejects a stale content revision, a changed
section without a new revision, a BLAS older than its source content, and the
first geometry trace mismatch.

At runtime, `SectionTrace.contentRevision` joins the existing
`SectionLifecycle` JFR `contentRevision`, including CPU work, BLAS enqueue and
TLAS bound stages. Run `tools/extract_jfr.py --mode sections` to report both
lifecycle and oracle evidence together.

Enable the bounded runtime replay recorder independently with:

```text
-Dmcvulkanrt.oracleReplay.enabled=true
```

It joins paired Vanilla/RT traces to the exact BLAS generation, the TLAS
revision that contains that section content, the scene-publication generation,
dispatch frame sequence, and final takeover admission. `maxSections` defaults
to `128` and is capped at `1024`; `maxEvents` defaults to `256` and is capped at
`4096`. Normal frames perform no serialization or file I/O. When a trace
mismatch is followed by an admitted frame, an explicitly configured external
`mcvulkanrt.oracleReplay.outputDirectory` receives one atomic `.mcor` artifact.

Replay that artifact without Minecraft or Vulkan:

```powershell
.\gradlew.bat sectionOracleReplayArtifactValidator --no-daemon `
  '-Dmcvulkanrt.oracleReplay.file=D:\scratch\oracle\runtime-oracle-session-1-frame-200.mcor'
```

The artifact preserves capture-loss counters and replay rejects any non-zero
loss as `captureIncomplete`. Section removal is explicit, so view-distance
streaming cannot leave stale content in replay state. Runtime classification is
evidence-conservative: a first observation is `LOAD`; a center-payload-only
fluid topology/amount/flow delta is `FLUID_TICK`; a center packed-light-only
delta is `NEIGHBOR_LIGHT`; and every unlabelled block, tint, material, or
boundary-shell change remains `SOURCE_MUTATION`. It never guesses `DIG` or
`PLACE` from the resulting state.

## G-buffer Contract

`RtGBufferSnapshot` is the diagnostic-only semantic image contract for one RT
frame: non-negative depth (positive infinity for a miss), octahedral normal
packed as `normalOct16`, `albedoRgba8`, `materialId`, `emissiveRgba8` and
`cameraMediumId`. `RtGBufferComparator` reports the first pixel and field that
diverge, with a caller-selected depth tolerance. It remains separate from
`RtFrameSnapshot` so normal presentation has no additional readback.
`RtGBufferSnapshotCodec` provides the equivalent versioned binary artifact for
cross-JVM comparison and rejects malformed, oversized, or truncated payloads.

### RT Diagnostic Capture

`-Dmcvulkanrt.oracleGBuffer.enabled=true` selects a distinct RT pipeline
descriptor layout with one additional storage-buffer binding. The default
pipeline remains the original nine-binding ABI. Raygen writes two `uvec4`
records per primary-ray pixel: depth/raw normal/albedo/material, then
emissive/camera-medium/reserved. On a section trace mismatch,
`SectionRenderTraceRecorder` atomically claims a one-slot diagnostic request;
the next dispatched RT frame copies that buffer to host memory and exposes an
immutable `RtGBufferSnapshot`.

There is no periodic G-buffer copy and no capture queue. The buffer is
allocated only in the opt-in pipeline variant, and the host transfer is
recorded only for a claimed mismatch or an explicit
`RtRayTracingPipeline.requestGBufferCapture()` request. If command submission
fails before GPU ownership, the request is restored for the next frame.

The material attachment is a semantic surface identity, not a descriptor or
section-table address. Terrain writes its vanilla block-state ID. Dynamic
surfaces use the disjoint high-bit namespace `0x80000000 | textureId`. This
keeps captures comparable across descriptor rebuilds and lets a headless
Vanilla rasterizer derive the same terrain identity from its source snapshot.

Set
`-Dmcvulkanrt.oracleGBuffer.outputDirectory=<outside-repository-directory>`
to atomically publish the captured `frame-<sequence>-rt-gbuffer.mcgb` and a
text manifest. The manifest records the causal failure, frame and dynamic/TLAS
revisions, plus a sorted `SectionKey -> contentRevision` table. This is the
join boundary from a mismatched pixel/material ID back to the exact semantic
section evidence used by that GPU frame. Without an output directory, the
snapshot remains in memory and no file is written.

This proves the RT-side semantic attachments and their failure-only readback.

The Headless Vanilla semantic source replays an external `.mcvs` through the
target Jar's real model baking, `SectionCompiler`, `ModelBlockRenderer`, and
`FluidRenderer`. A second per-block emission captures ownership before
`MeshData` erases it, and must fully match the authoritative SectionCompiler
trace before rasterization. The deterministic CPU raster emits depth,
block-state material ID, canonical normal, real fixed-frame sprite albedo,
block/quad emissive, and camera-medium attachments. It applies Vanilla's 0.5
cutout and 0.1 translucent alpha thresholds. This is a semantic frame, not a
claim that Vanilla has a deferred G-buffer: CFR confirms its forward main
target exposes only RGBA8 color and D32 depth.

The owned Headless replay retains two trace views. `enriched` preserves raw
atlas UVs and must match the authoritative `SectionCompiler` output before any
canonicalization. `canonical` uses the proven per-quad sprite owner to convert
those coordinates into clamped sprite-local `uv16`, the same coordinate domain
stored by RT `faceUv*`. Runtime texture-slot integers are deliberately not
treated as cross-JVM material identity; a stable sprite resource identity is
still required before material-identity comparison becomes a release gate.

RT trace lightmaps are canonical Vanilla UV2 coordinates:
`smoothBlock | (smoothSky << 16)`. The RT-only AO/cardinal-shade byte is
deliberately excluded from that field because Vanilla applies it through
`QuadInstance` vertex color rather than UV2. MCRT v4 stores tint identity and
the four shade factors separately. A shade factor is emitted only when the
known tint and final color have one exact quantized inverse; ambiguous dark
tints remain `UNKNOWN`. Final canonical color can therefore remain a separate
end-result check without hiding which upstream tint/AO component diverged.

Run the two artifact tools with the same baseline manifest:

```powershell
.\gradlew.bat headlessVanillaSnapshotGBufferExporter --no-daemon `
  '-Dmcvulkanrt.oracleGBuffer.baselineManifest=D:\scratch\oracle\baseline.properties' `
  '-Dmcvulkanrt.oracleGBuffer.snapshotFile=D:\scratch\oracle\failed-input.mcvs' `
  '-Dmcvulkanrt.oracleGBuffer.outputFile=D:\scratch\oracle\vanilla.mcgb'

.\gradlew.bat gBufferArtifactComparator --no-daemon `
  '-Dmcvulkanrt.oracleGBuffer.baselineManifest=D:\scratch\oracle\baseline.properties' `
  '-Dmcvulkanrt.oracleGBuffer.vanillaFile=D:\scratch\oracle\vanilla.mcgb' `
  '-Dmcvulkanrt.oracleGBuffer.rtFile=D:\scratch\oracle\frame-42-rt-gbuffer.mcgb' `
  '-Dmcvulkanrt.oracleGBuffer.differenceDirectory=D:\scratch\oracle\difference'
```

`comparisonFields=geometry` compares depth/material/normal while texture and
lighting canonicalization is being diagnosed; `all` additionally asserts
albedo, emissive, and camera medium. A failure writes a bounded text report and
transparent/red PNG heatmap only when an external difference directory is
configured.

## Headless Oracle Boundary

The 26.2 CFR reference establishes that `Minecraft(GameConfig)` is not a
headless bootstrap point: its constructor unconditionally creates a GLFW
`Window`, a GPU device/surface, mouse and keyboard handlers, and a sound
manager. `java.awt.headless=true` is already set by the vanilla main class and
does not remove those dependencies.

The independent Oracle JVM must therefore bypass `Minecraft` construction. Its
allowed bootstrap is: vanilla/common bootstrap, client registry bootstrap,
resource and model baking, a controlled `RenderSectionRegion`, and direct
`SectionCompiler.compile`. Window, GPU surface, input, sound, multiplayer and
integrated-server startup are explicitly outside that host. The host exchanges
only `SectionRenderTraceCodec` payloads with the RT test process.

### Current Headless Host

The in-repository test host executes classes from the target Minecraft Jar; it
does not compile CFR output or reproduce the mesher. It uses
`VanillaPackResourcesBuilder.pushJarResources()` for the target resources,
`BlockStateModelLoader`, `ModelDiscovery`, `ModelBakery`,
`FluidStateModelSet`, and finally `SectionCompiler`. The only separated client
boundaries are atlas GPU upload and reading `Minecraft.options` for atlas
configuration. `AtlasConfiguration` supplies the maximum texture size, mip
level, and anisotropy bit explicitly, and atlas sprite coordinates remain on
the CPU.

`RenderSectionRegion` has a `ClientLevel`-only constructor even though the
compiler reads it exclusively through virtual world-query methods. The
headless fixture bypasses that constructor and overrides block/fluid state,
light, cardinal shade, tint, height, and block-entity queries. This is limited
to test code; it does not replace any vanilla mesh or lighting algorithm.

Run the focused gates with PowerShell:

```powershell
.\gradlew.bat headlessVanillaOracleBootstrap --no-daemon
.\gradlew.bat headlessVanillaModelOracleSelfTest --no-daemon
.\gradlew.bat headlessVanillaSectionCompilerSelfTest --no-daemon
```

For a replayable batch of real compiled section traces, provide an absolute
output directory outside the repository. The exporter atomically writes one
`.mcrt` file per controlled scenario and immediately reads each payload back
through `SectionRenderTraceCodec` before reporting success.

```powershell
.\gradlew.bat headlessVanillaOracleTraceExporter --no-daemon `
  '-Dmcvulkanrt.oracleTrace.outputDirectory=D:\scratch\mcvulkanrt-oracle'
```

The first batch covers solid geometry, adjacent-face culling, cutout leaves,
still water, flowing water, lava, and an emissive torch. It uses explicit constant sky/block light
and neutral tint, so it proves compiler, material, fluid and trace transport
semantics but is not yet a substitute for a captured real-world biome/light
snapshot. The next host input must carry the actual boundary, light and tint
facts from the runtime capture before AO and color parity can be asserted.

### Bounded Batch Host

`HeadlessVanillaOracleHost` amortizes Vanilla bootstrap and model baking across
one bounded batch of captured `.mcvs` inputs. The request is a strict UTF-8
`key=value` file: duplicate or empty keys are rejected, backslashes are literal
Windows path characters, case names are unique safe file stems, and the batch
contains between 1 and 256 cases. The request, baseline, snapshots and optional
lightmaps must be absolute files. `outputDirectory` must be absolute and resolve
outside the repository.

```text
formatVersion=1
baselineManifest=D:\scratch\oracle\baseline.properties
outputDirectory=D:\scratch\oracle\batch-17
cases=stone,water
case.stone.snapshot=D:\scratch\oracle\stone.mcvs
case.stone.frameSequence=10
case.stone.shadingMode=vanilla
case.stone.lightmapFile=D:\scratch\oracle\daylight.mclm
case.stone.chunkVisibility=1.0
case.stone.fogRed=0.5
case.stone.fogGreen=0.6
case.stone.fogBlue=0.7
case.stone.fogAlpha=0.0
case.stone.environmentalStart=100.0
case.stone.environmentalEnd=101.0
case.stone.renderDistanceStart=100.0
case.stone.renderDistanceEnd=101.0
case.water.snapshot=D:\scratch\oracle\water.mcvs
case.water.frameSequence=11
case.water.cameraMediumId=1
case.water.cameraPosition=17.5,1.4,4.0
```

Run the batch in one target-Jar JVM:

```powershell
.\gradlew.bat headlessVanillaOracleHost --no-daemon `
  '-Dmcvulkanrt.oracleHost.requestFile=D:\scratch\oracle\request.properties'
```

Every case may override `cameraPosition`, `cameraForward`, `cameraUp`,
`cameraMediumId`, `ambientOcclusion`, `clearRgba8`, and `frameSequence`.
Unspecified camera values and camera medium come from the verified baseline;
ambient occlusion defaults to `true`, clear color to `0xff000000`, and sequence
to the zero-based case index. `shadingMode=raw` is the default and bypasses
lightmap/fog multiplication. `shadingMode=vanilla` requires all ten fields shown
for the stone case: `lightmapFile`, `chunkVisibility`, RGBA fog, environmental
start/end, and render-distance start/end. Every numeric shading value must be
finite.

`.mclm` version 1 is the exact 16 by 16 Vanilla lightmap for one frame. Its
big-endian binary payload is the `MCLM` magic, a 32-bit version, then exactly
256 packed RGBA8 32-bit entries in Vanilla lightmap lookup order. The decoder
rejects another magic/version or a truncated payload; the result manifest binds
the accepted file by SHA-256 whenever Vanilla shading is selected.

For each case the host atomically writes `<name>.mcrt`, `<name>.mcgb`, and
`<name>.mcfc`, then decodes and fully compares each published artifact in the
same process. Only after every case succeeds does it atomically publish
`oracle-host-result.properties`. That success manifest records the exact request
and baseline paths and SHA-256 hashes, case count, section key, quad count,
frame sequence, shading mode, optional lightmap path/hash, and every artifact
path/hash. The host deletes an old result manifest before work begins, so a
missing manifest always means the current batch did not complete; leftover
per-case files must never be interpreted as batch success.

Compare an exported vanilla artifact with an RT artifact in a separate JVM:

```powershell
.\gradlew.bat sectionTraceArtifactComparator --no-daemon `
  '-Dmcvulkanrt.oracleTrace.vanillaFile=D:\scratch\oracle\solid.mcrt' `
  '-Dmcvulkanrt.oracleTrace.rtFile=D:\scratch\rt\solid.mcrt' `
  '-Dmcvulkanrt.oracleTrace.policy=geometry'
```

`geometry` compares positions and canonical normals; `full` additionally
compares all fields whose source and target values are known. Owner-aware
v3/v4 traces align by block and face before geometry. A mismatch exits non-zero with
the first field, block coordinate, face direction, vertex index, sorted quad
index, expected value, and actual value, so a batch runner does not need to
parse an unbounded log.

## Current Comparison Scope

Owner-aware Headless artifacts support full comparison for positions, winding,
normal, sprite-local UV, tint index, independently known shade/AO factors,
canonical final vertex color, canonical UV2 light coordinates, fluid
type/amount/flow/overlay/heights, block state and known final `SOLID` / `CUTOUT`
/ `TRANSLUCENT` layer. Runtime texture-slot integers remain process-local and
are not treated as stable sprite identity.

The live in-process hook now retains block owner identity on both rendering
paths. The vanilla path wraps `BlockQuadOutput`; the Fabric Renderer API path
runs after Fabric's default-priority `SectionCompiler` mixin, wraps the final
consumer passed to `Renderer.quadEmitter(Consumer)`, and binds the owner only
around `AltModelBlockRenderer.tesselateBlock`. The consumer sees each
`MutableQuadView` after Fabric transforms and before the original consumer
writes it to the layer builder. Position, atlas UV, final vertex color,
lightmap, layer and geometric light face are captured and must fully match the
subsequent `MeshData`; owner identity is then attached to that authoritative
compiled trace.

The automatic runtime comparison intentionally remains geometry-only. This is
a release-policy choice, not a capture limitation: cross-process sprite
identity and canonical material semantics still come from replaying the
captured `.mcvs` through the default Headless exporter. Observation is bounded
by the configured pending/quad capacities and performs no per-frame I/O. When
both `mcvulkanrt.oracleTrace.enabled` and `mcvulkanrt.oracleReplay.enabled` are
false, the mixin configuration plugin omits the per-block SectionCompiler
observer and fluid accessor entirely.

`fabricRendererOracleBoundarySelfTest` audits the exact deployed
`fabric-api-0.154.0+26.2.jar` without launching Minecraft. It verifies the
nested Renderer API 14.1.1 / Indigo 9.1.1 public descriptors, Fabric-before-
MCVulkanRT mixin priority, the unique final-consumer and AltModel call sites,
Indigo's single consumer invocation, and this project's matching optional
injectors. A deployment hash change is a hard failure requiring a new ABI
audit.

## Forward Color Contract

`ForwardColorSnapshot` is the renderer-neutral final-color image ABI. Pixels
use little-endian packed RGBA8 and `.mcfc` is the versioned cross-JVM transport.
`ForwardColorComparator` reports the first pixel and channel outside an
explicit per-channel tolerance. `ForwardColorSnapshot.fromRtFrame` is the only
RT byte-layout conversion, preventing CLI comparison and failure artifacts
from silently disagreeing about channel order.

The Headless Vanilla terrain path reuses the semantic rasterizer's near-plane
clipping and perspective interpolation, plus a top-left fill rule so a quad's
shared diagonal is never blended twice. Solid and cutout fragments establish
depth first. Translucent fragments behind that depth are rejected; the rest
are sorted far-to-near and composed with CFR's
`BlendFunction.TRANSLUCENT` factors. Target-Jar stone, leaves, torch, still
water, flowing water, and lava exercise this path.

One RT diagnostic request captures both the semantic `.mcgb` and final-color
`.mcfc` for the same failure frame. The request implies one frame readback;
ordinary dispatches remain GPU-only. `RtGBufferArtifactWriter` rejects bundles
whose sequence or extent differs and atomically publishes both payloads beside
the section-revision manifest.

```powershell
.\gradlew.bat headlessVanillaSnapshotForwardColorExporter --no-daemon `
  '-Dmcvulkanrt.oracleForwardColor.baselineManifest=D:\scratch\oracle\baseline.properties' `
  '-Dmcvulkanrt.oracleForwardColor.snapshotFile=D:\scratch\oracle\failed-input.mcvs' `
  '-Dmcvulkanrt.oracleForwardColor.outputFile=D:\scratch\oracle\vanilla.mcfc'

.\gradlew.bat forwardColorArtifactComparator --no-daemon `
  '-Dmcvulkanrt.oracleForwardColor.baselineManifest=D:\scratch\oracle\baseline.properties' `
  '-Dmcvulkanrt.oracleForwardColor.vanillaFile=D:\scratch\oracle\vanilla.mcfc' `
  '-Dmcvulkanrt.oracleForwardColor.rtFile=D:\scratch\oracle\frame-42-rt-gbuffer.mcfc' `
  '-Dmcvulkanrt.oracleForwardColor.channelTolerance=2'
```

The current MCFC proves real texture, final quad vertex color, terrain alpha
cutoff, and terrain blend ordering. Complete terrain-shader lightmap and fog
parity remains an explicit unfinished gate and must not be inferred from a
current MCFC match. Run `.\gradlew.bat vanillaRtOracleCheck --no-daemon` on a
machine containing the pinned Jar and preserved CFR tree; ordinary `check`
intentionally remains independent of those machine-local references.
