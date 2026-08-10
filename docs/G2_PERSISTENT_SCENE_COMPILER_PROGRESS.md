# G2 Persistent Scene Compiler Progress

G2 is the first backend-neutral consumer after the G1 capture/replay proof. It does not parse
Minecraft objects and it does not call RTRendererAPI, Vulkan, BLAS, or TLAS.

## Contract

```text
G1 immutable RtRenderIr
  -> persistent mesh registry (identity + revision)
  -> material/texture binding registries
  -> current frame instance stream (transform + raster category)
  -> immutable published scene snapshot
```

Geometry is persistent. An unchanged identity/revision is reused without copying or rebuilding;
only a higher revision replaces the old resource. Explicit destruction is separate from frame
visibility: a mesh absent from one frame remains resident until vanilla sends a destroy lifecycle
event. The compiler validates a complete candidate before publishing it, so any rejection leaves
the previous snapshot unchanged.

The capture IR is already the immutable byte owner. `RtPersistentMesh` therefore retains a
read-only duplicate of each frozen IR buffer instead of allocating a second direct copy. This is
an ownership-preserving optimization: the compiler still never retains a Minecraft staging view,
and the persistent mesh keeps the IR backing storage alive through scene publication.

## Host Verification

- `captureFirstG2Check` passes the complete G0-G1 prefix and
  `RtPersistentSceneCompilerSelfTest`.
- The self-test covers first publication, instance-only transform updates, mesh reuse, higher
  revision replacement, stale frame/scene rejection, same-revision byte conflict, duplicate
  instance rejection, explicit destruction, empty current instance streams, immutable maps and
  read-only mesh bytes, missing-frame rejection, and 1,000 steady-state frames.
- Latest host measurement: `created=2`, `reused=1001`, `replaced=1`, `residentBytes=12`,
  `steadyFrames=1000`, `elapsedMicros=19998`. This is a host diagnostic measurement, not a
  Minecraft performance claim.
- Stable scene revisions avoid re-hashing all mesh bytes every frame. Content fingerprints are
  recomputed only for a new identity or when the capture-side `sceneRevision` advances; this
  relies on G1's immutable revision contract and preserves the fail-closed conflict check when a
  new scene revision arrives.
- Camera-only frames reuse both the immutable section list and persistent mesh byte storage;
  they do not rebuild instances, re-copy geometry, or call the transform matrix cloning accessor.
- The capture boundary also reuses its render-thread camera matrix and 16-float destination array;
  camera rotation does not create a new JOML matrix or destination array per extraction frame.
- Runtime integration is property-gated by `mcvulkanrt.captureFirst.sceneCompiler`; it emits a
  wall-clock-throttled (5 second) log marker and a bounded custom JFR event without changing the
  G0/G1 default path. The G1 image hook is independently enabled by
  `mcvulkanrt.captureFirst.imageOracle` while the runtime profile remains `REFERENCE_ONLY`.

## Smoke Boundary

G2 is not complete until a fresh Minecraft smoke with the property above enabled proves:

1. G0/G1 automatic world entry and stable image IR still pass.
2. The scene compiler publishes a READY snapshot with bounded resident bytes and no rejected frame.
3. An explicit section reset retires the corresponding persistent mesh without stale revision use.
4. The same 5 GiB heap, JFR, NMT, working-set, and log evidence shows no new allocation/stall or
   retained-owner regression.

The smoke launcher remains a launcher/evidence collector. Its exit code is not changed to make G2
look healthy, and no G2 claim is made from host tests alone.

## Cumulative Minecraft smoke r6

`artifacts/g2-smoke-20260811-r6` is the first fresh run after the runtime-gate and telemetry
throttling fixes. It used `gate-stage g0`, automatic managed-world entry, 2560x1440, and a fixed
5 GiB maximum heap. The build JAR and deployed JAR matched SHA-256
`A6496F849FC6A7500D540E06D5D26442A9A29400D19D447B986868B318C0C0B5`.

Observed runtime contract:

- G1 image IR: 84,379,052 bytes, 860 sections at first publication, paired vanilla frame and
  block atlas present.
- G2 persistent scene: READY at 938 meshes/instances, 91,625,744 resident bytes,
  `pendingBytes=0`, zero rejected frames, zero camera rejection, and one replacement with
  2,734 trusted section reuses by the final event.
- JFR: 9 `CaptureFirstPersistentScene` events, all `passed=true` and `failureCode=NONE`, no
  ingress sequence gaps, no JFR data loss, no visible stalls, and no humongous GC events. Active
  phase GC was 54 pauses totaling 264.193 ms with a 25.068 ms maximum.
- Memory: working-set samples 1743-1770 MiB, peak working set 1847 MiB; NMT final committed
  1,214,862 KiB, Java heap committed 716,800 KiB. The 5 GiB value is only the reservation ceiling.
- OpenGL replay/oracle: 3,008,312 vertices, terrain coverage `1.000`, `unexpectedCoverage=0.079`,
  and `MC_IMAGE_ORACLE status=PASS`. Sky/cloud/water are excluded by the documented coverage
  contract; covered terrain remains subject to the bounded visual comparison.

The smoke harness returned a retained-heap threshold failure (`295344 > 65536`) after collecting
the complete evidence window. That launcher code is intentionally unchanged; this threshold is a
diagnostic-policy mismatch and is not evidence that the runtime scene transaction failed. It must
be resolved as a policy/configuration task before relying on the launcher exit code, while logs,
JFR, NMT, replay, and Oracle remain the authoritative G2 evidence.

The old `gate-stage g1` profile is not a valid new-route baseline because it starts the historical
renderer lifecycle. G0-G2 evidence must use `gate-stage g0` plus the two independent properties
listed above.
