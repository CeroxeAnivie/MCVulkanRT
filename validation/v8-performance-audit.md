# V8 audit: V4 / API 5.1.1 onward

Status: investigation in progress. This is evidence and scope, not V8 acceptance.
The frame-time target remains RT <= 2x the same scene with RT disabled.

## 2026-10-27 no-medium diagnostic and rewrite checkpoint

The user requested holding the API at local 6.0.4 and disabling every RT medium
path without deleting source. `-PdisableMedia` selects a separately compiled
program with no optical transport, medium path stack, or scattering code. CPU
volume admission is bypassed and the atmosphere is vacuum. Native water/glass
artwork, native distance fog, direct shadows, light sources, GI, quality settings
and all four output panels remain present. This is a diagnostic, not a V8 quality
preset or an accepted optimization.

On the same amplified seed 20261025 valley, 1920x1080 output, 960x540 RT samples,
distance 12 and 637 loaded chunks, the completed 8.037-second window reports:

- 297.01 FPS, 3.367 ms mean, 12.481 ms p99, 16.857 ms maximum.
- 2,387 frames, 403 freshly traced, 1,985 exact-input reuses; zero fallback,
  waiting or unexpected frames. The traced/reused counters include a boundary
  snapshot and need not sum exactly to the sampled interval count.
- `mediaDisabled=true`, `mediumVolumes=0`, 1,015 meshes / 725,964 triangles.
- GPU timestamp cumulative mean near the end: 4.252 ms, maximum 6.489 ms.
  This is distinct from the amortized 1.311 ms RT admission/delivery figure and
  from game FPS; every game frame was not freshly traced.
- All three resolved API module SHA256 hashes match the preceding 6.0.4 run.
- Log: `C:/Temp/mc-v8-no-media-client.log`.
- JFR: `build/v8-no-media-client.jfr`.

The historical full-medium run was about 2 FPS / 443 ms. These runs were not
interleaved under an invariant external GPU workload, so their quotient is not
a controlled optimization speedup. They do identify the medium chain as the
dominant current investigation target. The native baseline was not rerun.

The additional boundary-only gate matched V7 images but regressed the actual
complex scene to 0.92 FPS; it was removed. Subsequent medium shadow and paired
light-loop candidates compiled, but their native run was interrupted when the
user redirected work to the no-medium diagnostic. They are unaccepted candidate
code in this checkpoint, not a completed performance fix.

The user subsequently authorized replacing the complete MC medium implementation
from a fresh design. V7 remains preserved at `b0c9634e`; this diagnostic state is
saved before that rewrite. The API repository/artifacts are unchanged.

## Historical boundaries

- MC V4: `493820d4`; accepted recovered V7: `b0c9634e`.
- API 5.1.1: `fa809d5`; committed API 6.0.3: `f400d6f`.
- MC consumes the locally staged 6.0.4 API/core/NVIDIA artifacts. The API working
  tree has additional unpublished 6.0.4 source; it must be included in the audit.
- V4 -> V7 changes 98 files including tests; API 5.1.1 -> 6.0.3 changes 54 main
  source/resource files including precompiled shader binaries. Generated binary
  changes are traced to their GLSL sources, not treated as independent features.

## Confirmed separate costs

1. **Runtime shaderc.** V7 opens its custom GLSL program at runtime. The completed
   V7 run takes 51,664 ms; JFR samples the initialization thread predominantly in
   shaderc. The build-time SPIR-V checkpoint removes this CPU compilation step.
2. **First native driver compilation.** Newly changed full optical shaders still
   take minutes in `vkCreateRayTracingPipelinesKHR` with no world loaded. One
   candidate completed at 132,229 ms. The 555-1,059 ms startup numbers in
   `v8-startup.md` do not prove first-ever native compilation is fixed.
3. **Offscreen-medium activation.** A public-API probe uses the actual MC shader,
   one unchanged receiver, identical lights/camera and 960x540 lighting samples.
   It excludes Minecraft world loading, raster drawing and feature capture.
   Merely adding a water boundary outside the camera view activates expensive
   optical work for unrelated pixels. Restoring air restores the original cost.

| Probe lane | GPU frame time |
| --- | ---: |
| Air | 0.608 ms |
| Offscreen water, full balanced settings | 13.304 ms |
| Offscreen water, diagnostic GI disabled | 11.196 ms |
| Offscreen water, diagnostic optics disabled, GI retained | 0.699 ms |
| Offscreen water, both disabled diagnostically | 0.568 ms |
| Visible water, full balanced settings | 64.127 ms |
| Global rain medium | 4.935 ms |
| Air restored | 0.676 ms |

The diagnostic switches identify cost; they are not production quality changes.
Optics uses four output panels; the no-optics diagnostic uses three, preserving
the same active receiver sample extent. Total launch/allocation extents differ.
GPU times include the API GPU frame, not just the trace instruction.

`terrainOpticalPath` shades ordinary surfaces even when no interface was crossed;
`terrainOptics` then discards that contribution because participation is false.
A candidate early return preserved all seven V7 comparison phases and reduced
the offscreen-water case to 3.932 ms. Visible water remained 56.354 ms and new
driver compilation still took 132 seconds. It is not sufficient for delivery.

## Other audited interactions and open attribution

- API shared `GsMediumPath` carries 32 slots; get/set use 32-way scalar switches.
  The MC continuation stack retains eight paths, and shaderc inlining repeats
  medium/shadow/lighting call chains. Source growth is established; the exact
  share of GPU time/native compilation requires controlled replacements.
- API 6.0.4's proven surface pipeline applies to built-in programs. MC supplies
  custom stages and therefore retains its own full program. A dependency change
  alone cannot remove MC's optical work.
- MC medium admission scans native block/fluid states, merges closed cells and
  preserves waterlogged voids. Broad neighbour invalidation, on-render-thread
  rescans, API camera containment over retained volumes and dynamic feature
  uploads are separate CPU/long-frame suspects. They cannot explain the empty-
  scene pipeline compilation or be assumed to explain the measured GPU wait.
- First-person hand rendering can repeat scene/frame preparation; its visibility
  mask and projection differ deliberately. Optimization must preserve this pairing.
- Four lighting panels enlarge the dispatch/output/interop image. The air probe
  is still under 1 ms, so panel count alone does not explain the medium multiplier.
- Native lightmap/animation revisions invalidate exact-frame reuse. Removing
  those invalidations would change accepted visual behaviour.
- API medium topology validation is lazy and cached per immutable mesh. CPU
  admission, instance ABI growth, cache persistence, shaderc caching and custom
  stage selection are reviewed separately from GPU medium traversal.

## Rejected candidates

Direct dynamic indexing, per-invocation indexed path pools, unoptimized monolithic
SPIR-V and `DontInline` hints did not make first native compilation acceptable.
A single miss shader combining all lighting services produced a large stage and
high compiler memory use; it was removed from the working source. Its source is
archived in `C:/Temp/mc-v8-staged-lighting-rejected.zip` for diagnostic review.
No such candidate is included in the pushed startup checkpoint `17e61104`.

Raw logs are in `C:/Temp/mc-v8-medium-feature-isolation.log`,
`mc-v8-optical-admission-regression.log`, `mc-v8-staged-lighting-regression.log`,
`mc-v8-staged-graph-regression.log`, and `mc-v8-vector-path-diagnostic.log`.
Temporary classpath/include overrides are diagnostic candidates, not published
API artifacts. They must not be confused with the normal module resolution.
