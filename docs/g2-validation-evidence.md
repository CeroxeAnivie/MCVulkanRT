# G2 Validation Evidence

This record covers the frozen G2 capture and semantic-reduction contract. It does not
claim that the G3 renderer/API projection is complete.

## Performance A/B

- Resolution: `2560x1440`.
- Metric: PresentMon presented-frame median, measured in normal smoke mode.
- Baseline median: `202.15 FPS`.
- Capture run A median: `174.31 FPS`; degradation: `13.77%`.
- Capture run B median: `169.43 FPS`; degradation: `16.19%`.
- Acceptance limit: presented median degradation `<=20%`.
- FullObservation runs are excluded from this performance comparison because JFR,
  semantic tracing, and per-state verification intentionally add measurement overhead.

## Capture and Semantic Invariants

The two accepted normal runs reported the following hard invariants:

- `captureRejected=0`
- `captureCopied=0`
- `captureCow=0`
- `captureDeferred=0`
- `captureBackground=0`
- `semanticHistory=0`
- `semanticDeferred=0`
- `semanticTransientLive=0`
- replay fingerprint was non-zero and dynamic replay work was not pending

## FullObservation Correctness Run

After the smoke scheduler fix that separates the startup deadline from the post-world
observation deadline, the FullObservation run completed with:

- `CAPTURE_SMOKE=PASS`
- `worldObservationCompleted=True`
- `captureStateChecks=1127710`
- semantic trace: `314` submissions, `3007667` commands, `314` presentations,
  non-zero fingerprint, verifier exit `0`
- terminal capture: `256` submissions, `330230` draws, `0` rejected/copied/COW/
  deferred/background operations
- semantic stream: `256` submissions, `619458` render-target writes,
  `history=0`, `deferred=0`, `transientLive=0`, replay dynamic pending `false`

The FullObservation FPS values are intentionally not used as an A/B performance result.

## G2-to-G3 Code Contract Closure

The package boundary now has an explicit, cached independent-oracle gate. `SemanticFramePackage.complete()`
requires both the bounded structural check and a valid independent oracle result. Capture-thread
telemetry that cannot pay the oracle scan uses the separately named `structurallyComplete()` check;
publication and execution cannot use that weaker result. This prevents a structurally complete but
parameter-invalid package from reaching projection or execution.

The projection boundary is fail-closed for resource identity. A buffer descriptor must
be present in the G2 package; binding ranges may not be used to infer or expand a missing
descriptor. Consumers therefore never guess resource facts.

`SemanticPackagePublication` provides a versioned G2 publication attestation containing
schema, package identity, event/digest metadata, ownership accounting, and oracle result.
A clean consumer can compare the attestation against the received immutable package before
projection. Publication is restricted to complete, oracle-verified packages.

The publication artifact now also carries the complete bounded event stream and every structured
reference needed to rebuild it, including owned payload bytes. `readPackage()` reconstructs a fresh
immutable package and rejects any manifest/event mismatch. Lease ownership identities are preserved
across the round-trip so ownership accounting remains stable rather than becoming a diagnostic-only
summary.

Render-pass facts now include explicit per-color resolve target IDs and attachment mip/layer
subresource coordinates. A resolve flag must agree with the presence of resolve targets; unknown
or contradictory values are rejected before projection.

The remaining raster and lifetime gaps are now closed in code: pipeline facts carry front-face,
stencil, multisample and provenance fields; the projection maps those captured values and rejects
unknown state. The 26.2 OpenGL host has no configurable fields for these states, so its physical
defaults are recorded at capture (rather than reintroduced as projection defaults). Resolve is
marked known only for single-sample attachments; multisample passes reject until a host resolve
descriptor is available. Package strings use bounded explicit UTF-8 bytes with strict decoding,
and RendererAPI resource retirement now requires an exact generation consumer acknowledgement.
`SemanticResourceRetirement` provides the bounded, independently tested lifetime ledger.

## High-Observation Regression

The first 2026-08-31 high-observation run exposed a real cross-package aliasing defect:
the oracle did not know that a retained texture view ID mapped to its canonical texture ID,
so attachment checkpoint generations were compared against the view's stale generation. The
capture path now emits an explicit `RESOURCE_CONTENT_WITNESS` carrying that canonical ID; the
oracle installs the alias before validating LOAD dependencies and checkpoints.

Regression result after the fix: `CAPTURE_SMOKE=PASS`, `semanticHistoryGate=True`,
`semanticAuditValid=True`, `semanticAggregateAuditFailures=0`, `semanticAggregateWorkerFailures=0`,
`semanticAggregateDropped=0`, `reportFileGate=True`, `captureRejected=0`. The run used JDK
25.0.4 and Central-only RendererAPI 3.1.14.
