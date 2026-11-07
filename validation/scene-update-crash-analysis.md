# Scene update crash and historical comparison

## Stable geometry repair: current evidence

Hidden run `lean-native-memory-20261107-210401` used the formal lean runtime but failed with native `IllegalStateException: bad allocation`. RT disabled; 2,423 fallback frames invalidate the overall 119.67 FPS as an RT score. Its 2,480 completed native frames performed 2,480 SceneFullRefresh and 2,480 TlasAllocate operations. Both Gradle JVMs had already retired under the new launcher.

Code cause: position-only entity mesh changes replaced MeshInfo/leaves despite unchanged indices, groups, materials, layouts and capacity. This dirtied the entire graph. The earlier generic workload exercised poses but missed continuous geometry deformation. The bridge now retains identities, uses the original immutable-buffer uploader and NVRHI BLAS build, then the original bounds/table/TLAS update. Real topology/material/coverage changes retain the full path; pooled/compacted or asynchronously unsafe predecessors retire behind both queues. No upstream source was modified.

| Same-class workload work | Old | New | Difference | Change |
| --- | ---: | ---: | ---: | ---: |
| Stationary full refresh / TLAS allocation | 30 / 30 | 0 / 0 | -30 / -30 | -100% / -100% |
| Moving full refresh / TLAS allocation | 180 / 180 | 8 / 8 | -172 / -172 | -95.56% / -95.56% |
| Required BLAS builds, stationary / moving | 30 / 363 | 30 / 363 | 0 / 0 | 0% / 0% |
| Lost / failed native events | 0 / 0 | 0 / 0 | 0 / 0 | — |

API evidence: `build/reports/scene-update-fix/stable-geometry-comparison/runs.json`; identical class bytes, 3,662 meshes, 45,000 sources, 210 continuous deformations, 466/466 fresh frames on both runtimes. GPU initially exceeded 10%; timing/throughput gains are not claimed. Four directed contract frames confirm hit-away-hit, retained second BLAS address, distinct vertex buffer and a full refresh on true index change. Formal publication and real-client validation remain pending.

Memory: VMMap untracked PrivateData grew 4,697,460,736 to 4,866,142,208 bytes, including +159,035,392 bytes WRITECOMBINE. WC committed 2.898 GB but private working set was only 88.22 MB; these are different measures. All three VMMap captures have zero allocation stacks; NMT malloc code addresses are not allocation addresses. Native allocator ownership remains unproven.

Administrator VirtualAllocation was stopped on user request and saved successfully: `build/renderer-audit/native-allocation-root/native-allocations.etl`, 219,152,384 bytes, UTC 13:28:40.805–13:31:12.642. The recording process exited. This interval does not cover the earlier failed run. Windows denied closing the remaining elevated PowerShell shell; it is no longer recording.

## Failed run

- Source: baaffda63e95df98402e8855553e9da542d3225c; formal Maven Local 8.0.0, renderer-rtxpt SHA256 5a9c379e7b41ee6a1b87e265c6de75a8f636688c020d3e7c033dc181c39195b9.
- Evidence: build/renderer-audit/manual-visible-20261107-195808/diagnostics; build/manual-launch/manual-visible-20261107-195808/memory.csv; run-client/manual-inspection/hs_err_pid39328.log.
- Initial GPU peak 3%; SUMMARY stride 16, manually controlled movement and resize from 1600x1000 to 2560x1494. This is not a controlled static/movement benchmark.
- JVM exited after 57.47 seconds: G1 could not commit a further 120 MiB. The process-tree job had reached approximately 9.496e9 bytes against its 9.5e9-byte limit; final recorded peak 9,596,911,616 bytes. Host private commit was 8.590 GB, working set 3.865 GB; heap used 1.025 GiB, committed 1.586 GiB. Physical memory and system pagefile still had headroom. This establishes the immediate failure, not yet the native allocation owner.

## Measured hotspots

| Boundary | Count | Mean self ms | P95 self ms |
| --- | ---: | ---: | ---: |
| Native Frame | 455 | 26.008 | 102.420 |
| SceneFullRefresh | 263 | 13.661 | 44.854 |
| Materials | 57 | 17.757 | 20.904 |
| BlasBuild | 5304 | 0.331 | 0.673 |
| ResourcePlan | 301 | 1.980 | 6.644 |

Scopes overlap. ResourcePlan inclusive mean 25.859 ms is not its self cost. These are CPU boundary wall times, not GPU busy times.

| Native frame group | Frames | Mean ms | P95 ms |
| --- | ---: | ---: | ---: |
| With full scene refresh | 262 | 42.523 | 123.580 |
| Without full scene refresh | 193 | 3.589 | 7.502 |
| With material reload | 57 | 90.969 | 160.292 |
| Without material reload | 398 | 16.705 | 51.172 |

These groups establish association within this run, not a measured optimization speedup. MC API_JOIN mean 31.109 ms, P95 157.700 ms, 71.3% of measured self time. Owner queue mean only 0.041 ms. API initialization 16,685.476 ms is separate from steady frames.

304 accepted deltas had one reset, 5,321 mesh upserts and 27,921 instance upserts. 4,313 missing-material warnings had only 124 unique material names. API resources currently call native scene.Refresh for topology/material changes; material-set changes invoke SceneReloaded/CreateRenderPassesAndLoadMaterials. Existing BLAS are skipped, so the evidence does not support saying every BLAS is rebuilt every frame.

## V3/V4 comparison

V3 99a34509 / v0.3.1 recorded 286.35 movement FPS, 4284 frames, 4280 traced and one reused. V4 is 493820d4. Old V3 had approximately 700-895 meshes at distance 12; current failed run had approximately 2634 terrain meshes plus 398 feature parts at distance 16, and captures the whole committed ViewArea, including offscreen contributors. FPS cannot be compared as equal workloads. Preserve the newer required semantics while repairing repeated global preparation.

## Fix and validation status

### Why V3/V4 were faster

V3 (99a34509) and V4 (493820d4) both pin API 5.0.0 (API source 5c649d25), not an older RTXPT backend. V4 TerrainRenderer.java:52 supplies ShadowShaders.program(), then the dedicated Vulkan ray-generation pass writes the compact RGBA8 result. API 5 VulkanSceneResidency.java:365-390 distinguishes position/index changes from shading attributes; VulkanSceneAcceleration.java:167-178 and 392-404 skip unchanged AS and enqueue only dirty meshes. No Donut Scene::Refresh or MaterialsBaker exists on that route.

The 8.0 native-lighting adapter instead enters AdvancedPathTracer::Render for nonempty scenes and replaces only SampleRenderCode. The native Sample frame still prepares its scene/material state and runs the beauty-oriented post-processing/presentation tail, although compact lighting signals are separate outputs. This is an integration-cost difference, not evidence that all of the 26.008 ms is a ray-tracing kernel cost.

MC TerrainRenderer.java:266 joins the LightingOwner future; the owner body at 192-200 includes source application, attributes and submitCurrent. API_JOIN is therefore a wait for the whole producer operation, not pure GPU wait (GPU_WAIT is separately measured). The main fix must reduce actual producer work.

The current whole-ViewArea scene also has offscreen contributors, translucent geometry, entities and full shading attributes absent from the V4 main-view SOLID/CUTOUT capture. Keep these proven correctness fixes. Do not recover speed by dropping required contributors, reducing quality, reusing old frames or restoring the archived Vulkan backend.

### Progressive-load check before the lean frame change

Evidence: API build/reports/scene-update-fix/progressive-work-comparison/runs.json. Both old official 8.0.0 and the command-reuse/pose candidate accepted 466/466 fresh frames: 256 admission batches, 30 stationary frames, 180 movement frames; 3,662 meshes and 45,000 sources. GPU was externally busy: no FPS or timing speedup is claimed.

| Actual work | Old | Candidate | Difference | Change |
| --- | ---: | ---: | ---: | ---: |
| Bootstrap full refresh (first native frame not monitored) | 255 | 255 | 0 | 0% |
| Bootstrap TLAS allocation | 255 | 255 | 0 | 0% |
| Bootstrap BLAS builds | 3,647 | 3,647 | 0 | 0% |
| Bootstrap BufferUpload scope events | 716 | 828 | +112 | +15.64% |
| Movement full refresh | 3 | 3 | 0 | 0% |
| Movement BLAS builds | 183 | 183 | 0 | 0% |
| Lost / failed native events | 0 / 0 | 0 / 0 | 0 | — |

The upload event count is a diagnostic scope count, not bytes or driver allocation count. Its regression is retained without an unsupported cause. The candidate lifetime command counters show one resource list and one structure list, reused 435 and 257 times respectively. During 30 stationary pose transactions it created/reopened neither list, while updating 240 poses. Old runtime lacks this new counter API; old creation counts must not be invented as measurements. This check did not remove the main full-refresh cost.

### Startup memory repair

The failed job included two build Java processes with 694,886,400 and 223,948,800 bytes private commit (918,835,200 bytes total). They waited for the game through Gradle Exec and were not required for rendering. The new prepareRunRtxptClient/prepareRunRtxptClientGameTest tasks export the exact public Loom launch values and verified packaged host; Invoke-RendererChecks waits for Gradle to exit, then launches that host directly inside the same bounded job. No classpath overlay, dependency override, larger budget, smaller game heap or rendering-semantic change is used. Inherited environment is not dumped into the descriptor.

Preparation/configuration checks passed in 6 seconds without starting a client. Two earlier preparation attempts failed because the local default C: cache had insufficient disk space; the existing D: cache was selected using a session-only JVM property, with no machine-specific project change. Actual game memory and FPS remain to be measured.

### Complete V3/V4 pattern audit

The read-only audit covered the whole old resource-to-present route, rather than selecting isolated historical patches. API source is 5c649d25; current API source references below are the candidate. This is a mechanism-coverage audit, not a claim that native full-refresh cost disappeared or the 180 FPS target was met.

| Pattern | Current coverage | Evidence / limit |
| --- | --- | --- |
| Stable mesh identity and no-op publication | Same mechanism | MinecraftScene delta/sameContent; SparseLightingPublisher skips unchanged snapshots |
| Captured contributors | Correctness expansion retained | CompiledTerrainStream/TerrainCommitJournal retain whole committed ViewArea, offscreen, entity and translucent semantics |
| Geometry versus shading dirty domains | Same mechanism | resources.h SameGeometry/attribute-only route keeps BLAS for unchanged positions/indices |
| Dirty BLAS and resident pose | Native equivalent | Original NVRHI build; existing BLAS skipped; poses keep original frame transform refresh |
| Topology indexing/packing/upload | Native interface limitation | Original Scene.Refresh still runs for topology/material changes; 255 monitored calls for 256 admission batches |
| Atlas generations and exact texture changes | Same mechanism | AtlasReader compares real pixels/epochs; unchanged generation not reset/reuploaded |
| Material identity and texture rebinding | Native equivalent | Original material objects and native rebinding; material-set reduction avoids reimport |
| New/changed material registration | Native interface limitation | Original full bake remains; no public single-material registration hook |
| Static/dynamic source publication | Same mechanism | BlockLightIndex section cache, DynamicLightBuffer and independent sparse snapshots |
| Source query implementation | Correctness expansion retained | Generic external tree/regions and dirty upload spans preserve centre/endpoint/L1/channel-max/brightness semantics; not falsely described as the old 27-section algorithm |
| Direct frame lifecycle | Native equivalent | Exposed native scene/material/AS calls; 465 lean frames, one initialization fallback in the 466-frame pair |
| Compact gain and clear native base | Same mechanism | DIRECT_GAIN, GI0, RR NONE, UNORM8 and depth-guided four-neighbour composition remain |
| GPU handoff | Native equivalent | Shared handles, ready/completion semaphores and GPU copy; no CPU pixel readback |
| Diagnostic switch and output | Correctness expansion retained | OFF early returns and bounded asynchronous output remain; complete mode-overhead comparison is not yet established |
| Identical-frame reuse / minimal opaque-only attributes | Deliberately not copied | Required fresh frames and richer native material/coverage/entity semantics; old movement had only one reused frame, so reuse is not its main speed explanation |

The lean candidate passes all 46 native contract frames, including real sampler/opacity pixels, dense removal/reindex, attributes, independent diagnostics, OFF, retained leases, previous/current poses and unique-material removal/re-registration. Four prior 8.0.0 PFM outputs are byte-identical. Both same-class progressive runtimes return 466/466 fresh outputs with zero lost/failed native events. Candidate stationary 30/30 and movement 180/180 use lean frames with zero full-frame fallbacks. Upstream audit remains 4,426 unchanged files. GPU is busy, so neither the pair's FPS nor latency differences are promoted as measured benefits. Real-client validation is still pending formal dependency publication.

Root-directed bridge fixes are in progress; no post-fix FPS or memory success is claimed. Use the same generic streaming load for baseline/candidate, then a hidden actual-client movement run. Keep 10 GiB process-tree protection. All future tests stay hidden unless the user requests a visible window.

The visible firewall dialog was an inbound network authorization prompt, not a shader compiler dialog. Windows refused the attempted application-specific block-rule creation; external network blocking is not yet established. Public component configuration must be checked without changing vendor source.

## Actual crash allocation stacks, 2026-11-07

The administrator capture native-crash-capture-20261107-215057 starts before PID 40068 and includes its native-allocation failure and exit. TraceEvent reports 3,041,122 events, zero lost events, 32,538 allocations, 28,910 frees, and zero commit events without stacks. The retained committed-interval peak is 9,064,181,760 bytes; this is not cumulative allocation, working set or VRAM. The JVM fails a 76,120-byte native malloc (Chunk::new), while Java heap used is 1,639,232 KiB out of 2,478,080 KiB committed. It is not Java heap exhaustion.

The process monitor independently records maximum working set 4,383,256,576 bytes and private bytes 9,266,843,648. Task-manager memory means working set; private/ETW commit is a separate budget. Do not describe the latter as a failure of the already accepted five-GB working-set target. Recorded process-tree peak is 9,500,762,112 bytes.

Matching DLL 5cdb86fe1854a976f874c17cfbc5b7cd40a7b95f394f86ef71e423aa48a7182e and PDB are retained with the trace. DbgHelp resolves 585 local addresses. Complete resolved groups and exact nonoverlapping category sums are in allocation-attribution-resolved.json in that trace directory.

| Peak committed allocation source | Bytes | Code / disposition |
| --- | ---: | --- |
| Tracy queues, rpmalloc and tracing | 643,829,760 | Official TRACY_ENABLE=OFF; HUD/CSV/DEEP are independent |
| Direct attribute buffers | 527,630,336 | EnsureAttributeBuffer, nine retained ranges; not all nine proven unnecessary |
| Complete beauty render targets | 655,949,824 | RenderTargets::Init, including unused denoising layers and surface data |
| Environment baking | 403,832,832 | EnvMapBaker::InitBuffers through complete Sample::Render |
| Light baking | 291,246,080 | LightsBaker::CreateRenderPasses |
| Shader debug | 123,482,112 | ShaderDebug allocation/copy resources |

Two actual bridge lifetime defects are confirmed: PollRetired previously ran only when another Retire occurred, leaving the final replaced resources resident on stable frames; inactive DEEP/history/encoding/RR binding caches retain strong NVRHI resource references. The fix polls without waiting in every Prepare and transfers only caches referencing retired resources to the existing fenced reclaimer. An actual-NVRHI-type CPU lifetime fixture passes; in-flight copies and submitted bindings keep their required ownership. Do not attribute the whole attribute-buffer category to these defects.

The direct-only bridge now bootstraps/rebuilds through original Sample::RecreateAccelStructs and uses the original scene/material/AS methods without requiring complete beauty render targets, global beauty binding sets, PT baker or ShaderDebug. Output dimensions, direct/GI shader evaluation, captured contributors and consumer lighting semantics are unchanged. Beauty/postprocess requests retain the complete route. This is bridge source, not an upstream rendering patch. Whole-runtime correctness and memory/FPS results are pending the new native build and hidden actual-client run.

User authorization now permits exactly two independently audited upstream exceptions: the previous noninteractive progress-window guard and network-only changes. Neither authorizes shading, sampling, quality or rendering-algorithm modifications. Official-source audit remains 4,426 original files unchanged. The first new build exposed a network-copy source-selection configuration error; no new runtime was produced by that failed attempt. Keep that failure in the build log and repair it before claiming post-fix data.

## Second-wave published runtime and complete-chain reconciliation

The repaired runtime was pushed as API source 7c26bc79fa54437a36478c95874cafe395ebcec0, then published over Maven Local 8.0.0. The actual hidden client completed normal-terrain creative fast flight and shutdown: stationary 176.02 FPS, movement 15.72 FPS over 709 blocks, with zero fallback or reused frames. This is not clean performance evidence: VMMap/jcmd overlapped movement for 3.079 seconds. The original measurements are retained without removing slow frames.

Host working-set peak is 6,004,461,568 bytes, private commit 8,678,465,536 bytes and process-tree commit 9,047,617,536 bytes. Working set exceeds the user's five-GB goal; movement 180 FPS remains unmet. One completed run is not long-term crash-free validation. Exact movement diagnostics show 349 full scene refreshes, 35 full material imports and 349 TLAS allocations. The initial GPU baseline was five percent; it does not cancel profiling interference.

The full three-table report, code-path comparison against V3/V4, current implementation gaps and assigned complete-chain changes are in [renderer-chain-reconciliation.md](renderer-chain-reconciliation.md). This replaces the earlier pending-real-consumer status for the memory candidate, while preserving all failed-run attribution and historical measurements above. Three agents now implement the resource/AS, consumer capture/synchronization and transaction/attribute paths together; no partial completion or unmeasured speedup is asserted.
