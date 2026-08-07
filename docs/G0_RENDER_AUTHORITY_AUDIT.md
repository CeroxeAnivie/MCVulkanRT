# G0 Reference, Artifact, and Public API/SPI Gate

Audit date: 2026-08-07
Repository: `<local-root>\code\MCVulkanRT`
Active scope: G0 only; G1-G12 are not current acceptance evidence.

## Verdict

`PASS (G0 reference/artifact/public-contract/runtime-isolation scope)`

This verdict proves all of the following on one final candidate:

- the Minecraft runtime identity and CFR source set are the expected 26.2 inputs;
- the packaged RTRenderer 0.5.2 runtime closure is exact and publicly linkable;
- all 27 audited capabilities are closed as `SUPPORTED` or `UNSUPPORTED`;
- one API-major-compatible public backend Provider is discoverable without reading Provider internals;
- a 40-second, `-Xmx5G` Minecraft smoke automatically enters a managed singleplayer world;
- the G0 process does not install G1-G11 lifecycle, Mixin, authority, asset, frame, or presentation owners;
- JFR, NMT, live class histogram, memory samples, and the exact candidate hash are retained.

It does not prove G1 lifecycle behavior, any Minecraft authority hook, scene submission, GPU work,
presentation, RT replacement, or final RT FPS. The next admissible Gate is G1.

## Source Identity

| Input | Verified value |
|---|---|
| Minecraft runtime JAR | `D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\26.2-RT-TEST.jar` |
| Minecraft SHA-256 | `40896EE9F1E2BEC3C934DAAC7E93D41E9E3D9C2F8AE0CA366D52FFBFD1AFA290` |
| CFR root | `<local-root>\scratch\mcvulkanrt-mc-26.2-RT-TEST-cfr` |
| CFR Java files | `7055` |
| RTRenderer version | `0.5.2` |
| Final candidate SHA-256 | `F66EA49D985A7D67BF0F6237C1AD82AB0304D525A5AF2A975E80FB95BF0AB134` |
| Loaded build revision | `ede6864c62b6` |
| Loaded build epoch | `1786111271000` |

The source and deployed candidate hashes are identical. Build metadata, the runtime marker, and the
deployed outer JAR all report the same version/revision/API identity.

## Published Runtime Closure

`verifyG0RuntimeClosure` resolved and embedded exactly:

| Module | SHA-256 |
|---|---|
| `renderer-api-0.5.2.jar` | `1A835B3308C549012DF3713139A70EC07569306BF7D373805D00A56947F29EE4` |
| `renderer-core-0.5.2.jar` | `AF89C5F2CF897A209A6736A11D6BA0C68A5BA5A5AD52909ACB63F92BB5B529DD` |
| `renderer-nvidia-0.5.2.jar` | `9388DDEA6D36374E226217A46F93145DC572497200A43EA61D2BD8AD18DAD6A8` |

The public `ServiceLoader<RayTracingBackendProvider>` inventory was:

```text
discovered=1
apiMajorCompatible=1
duplicateIds=0
invalidDescriptors=0
fingerprint=d6f7acdeff6d14a0
```

G0 uses only public API/SPI types, `descriptor()`, and ServiceLoader discovery. Provider algorithms,
internal acceleration structures, and private performance mechanisms are outside this Gate.

## Capability Closure

Runtime result:

```text
known=27 supported=22 unsupported=5 unknown=0
supportedMask=0x41fffff unsupportedMask=0x3e00000
apiProbe=PASSED
```

Supported public-contract capabilities:

```text
TEXTURE_ASSET
MATERIAL_ASSET
MATERIAL_BLEND_MODES
MATERIAL_EMISSIVE
MATERIAL_TRANSMISSION_IOR
MESH_GEOMETRY
MESH_VERTEX_ATTRIBUTES
MESH_TRIANGLE_MATERIALS
SCENE_INSTANCE
INSTANCE_PACKED_LIGHT
SCENE_LIGHT
FRAME_LIGHTMAP
FRAME_FOG
FRAME_ENVIRONMENT
CAMERA_MEDIUM
FRAME_PRIMITIVE_BATCH
INSTANCE_RENDER_STATE
SURFACE_OVERLAY_DEPTH
SURFACE_OVERLAY_MULTIPLY
INSTANCE_DIRECTIONAL_DIFFUSE_LIGHTING
VULKAN_FRAME_INTEROP_EXTENSION
TRANSIENT_BATCH
```

Explicitly unsupported in the audited 0.5.2 contract:

```text
INSTANCE_DOMINANT_AXIS_LIGHTING
TEXTURE_SUBRESOURCE_PATCH
SPRITE_ANIMATION_INDIRECTION
INSTANCE_CUSTOM_PAYLOAD
SKINNING_BUFFER
```

`UNKNOWN` is a distinct state. Any unclassified bit, linkage failure, metadata mismatch, missing
Provider, duplicate Provider ID, or invalid descriptor fails G0.

## Runtime Isolation

The smoke stage is a process runtime profile, not merely a marker filter:

- absent `mcvulkanrt.smoke.gateStage` selects the unchanged production path;
- explicit `g0` runs only the G0 reference reporter;
- any other explicit value fails closed;
- the same profile disables every MCVulkanRT Mixin before target transformation;
- the G0 smoke rejects any `MCVulkanRT G1+` marker;
- the final histogram rejects downstream owner types and caps retained MCVulkanRT heap at 64 KiB.

This boundary was required because `ClientModInitializer` and Mixin/resource reload are independent
startup paths. Gating only the client entrypoint still allowed a G11 resource catalog to initialize,
which made earlier G0 JFR/NMT evidence invalid. The final candidate closes both paths.

## Mechanical and Fault Evidence

Passed commands:

```text
python -m py_compile tools/run_mc_smoke.py tools/test_run_mc_smoke.py
python -m unittest tools.test_run_mc_smoke          # 62 passed
gradlew.bat test g0Check remapJar --no-daemon       # passed
```

Fault coverage includes missing/invalid build identity, API mismatch, missing Provider, open
capability classification, invalid/unknown smoke stage, downstream startup invocation, G1+ marker
leakage, premature process exit, missing world login/join, wrong candidate hash, duplicate deployed
mod, absent nested runtime artifact, failed histogram/NMT, forbidden retained owner, and retained-heap
growth beyond the G0 bound.

## Final Minecraft Smoke

Contract:

```text
gate=g0 timeout=40s maxHeap=5G renderDistance=10
autoWorld=mcvulkanrt-smoke-reuse
JFR=start-at-JVM-launch NMT=summary classHistogram=required
```

World-entry evidence:

```text
Starting integrated minecraft server version 26.2
CodexSmoke[...] logged in with entity id 4
CodexSmoke joined the game
```

G0 runtime evidence:

```text
verdict=PASS apiVersion=0.5.2 apiProbe=PASSED
known=27 supported=22 unsupported=5 unknown=0
providers=1 apiMajorCompatible=1 duplicateIds=0 invalidDescriptors=0
profile=REFERENCE_ONLY downstreamOwnersInstalled=false
G1+ runtime markers=0
```

Artifacts:

- JFR: `<user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1786111550.jfr`
- NMT/histogram: `<user-home>\AppData\Local\Temp\mcvulkanrt-memory-audit-12220.txt`
- Minecraft log: `D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\logs\latest.log`

The offline account's Mojang profile/Realms HTTP 401 messages are expected external authentication
failures. They neither prevented the integrated server login nor indicate an MCVulkanRT failure.

## Performance and Memory Evidence

| Metric | Final G0 sample |
|---|---:|
| JFR duration | 41 s |
| GC pauses | 68 |
| GC total pause | 368 ms |
| GC median / P95 / maximum | 3.82 / 14.9 / 25.2 ms |
| Peak working set | 1,674 MiB |
| Java heap committed / max observed used | 753,664 / 676,875 KiB |
| NMT total committed | 1,172,657 KiB |
| Retained MCVulkanRT objects | 100 instances / 3,200 B |
| Retained RTRenderer API objects | 68 instances / 1,848 B |
| Forbidden downstream retained types | 0 |
| Late client FPS samples | 466-495 FPS |

MCVulkanRT is absent from JFR top allocation and top execution views. This proves that the sampled
G0 process shows no visible MCVulkanRT hot path; it is not a mathematical zero-cost claim and the FPS
is only a vanilla-host G0 baseline, not RT performance.

## Gate Boundary

G0 is now the only current accepted Gate. Historical G1-G12 code and reports remain in the working
tree for later audit, but none is accepted by this result. G1 must add only lifecycle/single-writer
ownership, then re-run the complete G0+G1 prefix on one new final candidate before G2 is considered.
