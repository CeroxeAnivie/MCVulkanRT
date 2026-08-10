# G3 Dynamic Scene Progress

G3 is complete only as the cumulative G0-G3 foundation. It does not start an API provider, Vulkan
device, RT submission, or presentation owner.

## Contract

```text
frozen RtRenderIr
  -> lossless neutral dynamic adapter
  -> atomic immutable instance/material/texture registry
  -> low-rate log + CaptureFirstDynamicScene JFR evidence
```

The adapter carries the complete section instance stream, preserves mesh/material identity and
revisions, and closes every material reference over a texture revision. It has no Minecraft object,
GPU handle, provider SPI, or filesystem ownership. The registry is single-writer and validates all
staged maps before publication. A failed frame cannot alter the active snapshot, retirement
tombstones, counters, or ABA revision floors.

## Mechanical Evidence

`captureFirstG3Check` passed after the G0-G2 prefix, plus the full `test` and `remapJar` tasks. The
host gate exercises immutable snapshots, idempotent reuse, stale frame/revision rejection, duplicate
identity rejection, missing material/texture closure, removal, bounded tombstones, failed revival,
unreferenced resource updates, and 2,000 steady-state frames at approximately 80k applies/s.

## Minecraft Smoke

Artifact: `artifacts/g3-smoke-20260811-r2`

- automatic managed-world entry, 2560x1440 launch profile, fixed `-Xmx5G`, `gate-stage g0`;
- real IR: 962 resident instances, 2 materials, 1 block-atlas texture;
- four READY dynamic publications, zero rejected frames, zero retirement debt;
- G0-G2 capture/commit/camera rejection counters stayed zero; the initial non-finite world-entry
  camera was deferred and did not satisfy readiness;
- OpenGL replay of the fresh IR: `MC_IMAGE_ORACLE status=PASS`, coverage 0.999, sky/cloud/water
  excluded by the declared G1 visual boundary;
- active JFR: 52 GC pauses, 254.267 ms total, 22.510 ms maximum, no visible stall/slow-frame/
  humongous-GC candidate, no data loss; both persistent and dynamic custom events had 8 passed
  events;
- peak working set 1,761 MiB, Java heap committed 733,184 KiB, NMT committed 1,240,354 KiB.

The launcher returned non-zero only because its historical retained-heap diagnostic (`379032 >
65536`) is still stricter than the capture-first profile. The launcher is intentionally unchanged;
logs, JFR, NMT, and Oracle are the acceptance evidence.

## Known Boundary

The texture fingerprint at G3 is the observed atlas-generation identity. Actual texture byte
translation and public RTRendererAPI admission belong to G4; no missing G4-G6 GPU evidence is implied
by this gate.
