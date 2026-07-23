# Minecraft Bridge Redesign

## Authority

The bridge derives behavior from the exact Minecraft `26.2-RT-TEST` CFR tree. Historical bridge
code is evidence of failures, not an architecture reference. Renderer Core remains the sole owner
of renderer state and receives only immutable, renderer-neutral publications.

## Event order proven by CFR

`Minecraft.runTick` processes packets and scheduled work before `GameRenderer.extract`, executes
pending GPU work, calls `GameRenderer.render`, presents, submits, and finally calls
`LevelRenderer.endFrame`. `LevelExtractor` consumes `ClientChunkCache`'s double-buffered membership
deltas and `SectionUpdateTracker` dirty state before it extracts entity, block-entity, weather, sky,
particle, and environment render state. `LevelRenderer.render` consumes that extracted state, then
schedules section compilation and uploads completed terrain buffers. Section compilation may finish
on worker threads and may be cancelled or superseded.

This order means a frame is not the owner of world truth. Mutations and asynchronous completions can
cross any number of frame boundaries.

## Replacement architecture

1. Stateless Mixin hooks report CFR facts. They never own queues, epochs, or renderer state.
2. One client-thread-confined `McWorldLedger` serializes lightweight facts and creates atomic change
   sets. Heavy extraction and compilation do not run inside the reducer.
3. Section identity is `worldEpoch + sectionKey + incarnation + local revision vector`. Source,
   material, and lighting revisions are independent. `resourceEpoch` invalidates material-dependent
   work without blocking source-only work.
4. Worker completion enters through a bounded mailbox and is admitted only when its compile ticket
   still matches the current identity, dependency revisions, and compile lane.
5. Terrain, material, lighting, dynamic-scene, and environment components are projections of the
   accepted change set. They cannot independently advance world truth.
6. A frame envelope snapshots one coherent publication. Failed publication is retried without
   acknowledging its facts; facts arriving during publication form a successor batch.
7. Oracle is an independent Vanilla/JVM evidence control plane. It returns an explicit verdict and
   correction plan with reproducible evidence; it does not mutate hidden bridge state or hide errors
   in shaders/presentation.

## Required diagnostics

Every accepted or rejected asynchronous result reports world epoch, section identity, dependency
vector, compile lane, dirty reasons, request/completion timestamps, and a typed outcome. JFR remains
opt-in and allocation-free when disabled. Overflow is never silent: it requests a bounded resync and
records the exact lost optimization, while authoritative Minecraft state remains the recovery source.

## Acceptance direction

The replacement must prove complete 32-chunk membership convergence, simultaneous enter/retire
during camera movement, retirement through source/mesh/material/BLAS/TLAS, bounded interactive
latency under streaming pressure, server-update separation from interactive priority, visible
placement/dig/rollback within a bounded publication delay, no stale visual hold or zero-FPS stall,
stable memory under travel, and Vanilla pixel facts that bypass no unverified proxy material path.
