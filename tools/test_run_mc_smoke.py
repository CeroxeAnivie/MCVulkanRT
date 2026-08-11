from __future__ import annotations

import argparse
import hashlib
import io
import json
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))

import run_mc_smoke


class SmokeGateMarkerContractTest(unittest.TestCase):
    def test_default_smoke_restarts_at_isolated_g0(self) -> None:
        self.assertEqual(run_mc_smoke.DEFAULT_GATE_STAGE, "g0")
        self.assertEqual(run_mc_smoke.DEFAULT_EXPECTED_MARKERS, run_mc_smoke.G0_EXPECTED_MARKERS)
        self.assertEqual(
            run_mc_smoke.expected_markers_for_stage("g0"),
            run_mc_smoke.CAPTURE_FIRST_G0_EXPECTED_MARKERS,
        )
        self.assertIn(run_mc_smoke.CAPTURE_FIRST_FRAME_MARKER,
                      run_mc_smoke.CAPTURE_FIRST_G0_EXPECTED_MARKERS)
        self.assertFalse(run_mc_smoke.requires_takeover_evidence("g0"))
        self.assertFalse(run_mc_smoke.requires_nvidia_device_evidence("g0", None))
        for marker in (
            run_mc_smoke.G2_AUTHORITY_MARKER,
            run_mc_smoke.G10_VULKAN_PRESENTATION_MARKER,
            run_mc_smoke.BOOTSTRAP_BLAS_MARKER,
            run_mc_smoke.RT_RENDER_REPLACEMENT_MARKER,
        ):
            self.assertNotIn(marker, run_mc_smoke.G0_EXPECTED_MARKERS)

    def test_g10_remains_cumulative_from_g0(self) -> None:
        self.assertIn(run_mc_smoke.G0_REFERENCE_MARKER, run_mc_smoke.G10_EXPECTED_MARKERS)
        for marker in (
            run_mc_smoke.G2_AUTHORITY_MARKER,
            run_mc_smoke.G3_REGISTRY_MARKER,
            run_mc_smoke.G4_DEPENDENCY_MARKER,
            run_mc_smoke.G5_SNAPSHOT_MARKER,
            run_mc_smoke.G6_SEMANTIC_EXPRESSIBILITY_MARKER,
            run_mc_smoke.G7_HOST_ASSET_COMPILATION_MARKER,
            run_mc_smoke.G8_SCENE_TRANSACTION_MARKER,
            run_mc_smoke.G9_FRAME_ADMISSION_MARKER,
            run_mc_smoke.G10_VULKAN_PRESENTATION_MARKER,
            run_mc_smoke.G10_VULKAN_PRESENTATION_SAMPLE_MARKER,
        ):
            self.assertIn(marker, run_mc_smoke.G10_EXPECTED_MARKERS)

    def test_capture_first_g3_is_cumulative_through_dynamic_scene_without_legacy_owners(self) -> None:
        self.assertEqual(
            run_mc_smoke.expected_markers_for_stage("g3"),
            run_mc_smoke.CAPTURE_FIRST_G3_EXPECTED_MARKERS,
        )
        for marker in (
            run_mc_smoke.CAPTURE_FIRST_FRAME_MARKER,
            run_mc_smoke.CAPTURE_FIRST_IMAGE_MARKER,
            run_mc_smoke.CAPTURE_FIRST_SCENE_READY_MARKER,
            run_mc_smoke.CAPTURE_FIRST_DYNAMIC_READY_MARKER,
        ):
            self.assertIn(marker, run_mc_smoke.CAPTURE_FIRST_G3_EXPECTED_MARKERS)
        self.assertNotIn(run_mc_smoke.G2_AUTHORITY_MARKER,
                         run_mc_smoke.CAPTURE_FIRST_G3_EXPECTED_MARKERS)
        self.assertEqual(run_mc_smoke.capture_first_runtime_gate_stage("g3"), "g0")

    def test_capture_first_g4_is_cumulative_through_public_api_without_legacy_owners(self) -> None:
        self.assertEqual(
            run_mc_smoke.expected_markers_for_stage("g4"),
            run_mc_smoke.CAPTURE_FIRST_G4_EXPECTED_MARKERS,
        )
        for marker in (
            run_mc_smoke.G0_REFERENCE_MARKER,
            run_mc_smoke.G0_RUNTIME_ISOLATION_MARKER,
            run_mc_smoke.CAPTURE_FIRST_FRAME_MARKER,
            run_mc_smoke.CAPTURE_FIRST_SCENE_READY_MARKER,
            run_mc_smoke.CAPTURE_FIRST_DYNAMIC_READY_MARKER,
            run_mc_smoke.CAPTURE_FIRST_API_READY_MARKER,
        ):
            self.assertIn(marker, run_mc_smoke.CAPTURE_FIRST_G4_EXPECTED_MARKERS)
        self.assertEqual(run_mc_smoke.capture_first_runtime_gate_stage("g4"), "g0")
        self.assertIn("-Dmcvulkanrt.captureFirst.apiTranslation=true",
                      run_mc_smoke.capture_first_jvm_properties("g4"))

    def test_g4_tracker_parser_requires_terminal_zero_debt(self) -> None:
        line = (
            "MCVulkanRT G4 content dependency tracker periodic: verdict=PASS, "
            "lastRevision=12, resourceEpochs=1/1/1, assetResourceGeneration=1, "
            "events=12, packets=1/superseded:0, fullTickets=staged:1/committed:1, "
            "incrementalTickets=queued:0/committed:0, staleTickets=0, "
            "invalid=0/missingFrontier:0/invalidPacketTicket:0, "
            "mutations=block:1/be:0/biome:0, lightBoundaries=1, "
            "fanout=geometry:1/shading:1/light:1/max:1, "
            "readyAdmission=offered:1/notReadyFiltered:0/neverNonEmptyFiltered:0, "
            "stamps=captured:1/rejected:0/validated:1/stale:0, "
            "membershipRelease=checks:1/frontiers:0/tickets:0/sectionLights:0/failures:0, "
            "pendingTotal=0/peak:2, contentQueue=0/peak:2, stagedSectionLights=0/peak:1, "
            "frontiers=0/peak:1/perChunkPeak:1, tickets=0/peak:1"
        )
        self.assertEqual(run_mc_smoke.g4_content_dependency_smoke_reason(line), "")
        self.assertIn("contentDependencyTerminalInvariantMissing",
                      run_mc_smoke.g4_content_dependency_smoke_reason(
                          line.replace("tickets=0/peak:1", "tickets=1/peak:1")))

    def test_capture_first_g5_is_cumulative_and_requires_provider_completion(self) -> None:
        self.assertEqual(
            run_mc_smoke.expected_markers_for_stage("g5"),
            run_mc_smoke.CAPTURE_FIRST_G5_EXPECTED_MARKERS,
        )
        for marker in (
            run_mc_smoke.G0_REFERENCE_MARKER,
            run_mc_smoke.CAPTURE_FIRST_FRAME_MARKER,
            run_mc_smoke.CAPTURE_FIRST_IMAGE_MARKER,
            run_mc_smoke.CAPTURE_FIRST_SCENE_READY_MARKER,
            run_mc_smoke.CAPTURE_FIRST_DYNAMIC_READY_MARKER,
            run_mc_smoke.CAPTURE_FIRST_API_READY_MARKER,
            run_mc_smoke.G5_RUNTIME_ISOLATION_MARKER,
            run_mc_smoke.CAPTURE_FIRST_PROVIDER_HANDOFF_MARKER,
            run_mc_smoke.CAPTURE_FIRST_PROVIDER_DIAGNOSTICS_MARKER,
        ):
            self.assertIn(marker, run_mc_smoke.CAPTURE_FIRST_G5_EXPECTED_MARKERS)
        self.assertNotIn(
            run_mc_smoke.G9_FRAME_ADMISSION_MARKER,
            run_mc_smoke.CAPTURE_FIRST_G5_EXPECTED_MARKERS,
        )
        self.assertNotIn(
            run_mc_smoke.G0_RUNTIME_ISOLATION_MARKER,
            run_mc_smoke.CAPTURE_FIRST_G5_EXPECTED_MARKERS,
        )
        self.assertEqual(
            run_mc_smoke.g5_runtime_isolation_reason(
                run_mc_smoke.G5_RUNTIME_ISOLATION_MARKER
            ),
            "",
        )
        for marker in run_mc_smoke.G5_FORBIDDEN_DOWNSTREAM_MARKERS:
            self.assertTrue(run_mc_smoke.g5_runtime_isolation_reason(
                run_mc_smoke.G5_RUNTIME_ISOLATION_MARKER + "\n" + marker
            ).startswith("g5ForbiddenDownstreamMarker:"))
        self.assertEqual(run_mc_smoke.capture_first_runtime_gate_stage("g5"), "g5")
        self.assertEqual(
            run_mc_smoke.capture_first_jvm_properties("g5"),
            (
                "-Dmcvulkanrt.captureFirst.imageOracle=true",
                "-Dmcvulkanrt.captureFirst.sceneCompiler=true",
                "-Dmcvulkanrt.captureFirst.dynamicScene=true",
                "-Dmcvulkanrt.captureFirst.apiTranslation=true",
                "-Dmcvulkanrt.captureFirst.provider=true",
            ),
        )
        self.assertFalse(run_mc_smoke.requires_takeover_evidence("g5"))
        self.assertFalse(run_mc_smoke.requires_nvidia_device_evidence("g5", None))

    def test_g5_snapshot_parser_requires_capture_and_release_conservation(self) -> None:
        factory = (
            "MCVulkanRT G5 immutable snapshot factory target-reached: verdict=PASS, closed=false, "
            "attempts=64, captured=64, notReady=0, backpressure=0, stale=0, "
            "invalidSource=0, sourceFailures=0, wrongThread=0, closedAttempts=0, "
            "releases=64, releaseFailures=0, leases=0/peak:1, latencySamples=64, "
            "p95UpperBoundNanos=250000, maxNanos=700000, secondMaxNanos=600000, "
            "poolBytes=6751488, traceBytes=4325376, totalPayloadBytes=11076864, "
            "trace=128/capacity:65536/overwritten:0"
        )
        audit = (
            "MCVulkanRT G5 live snapshot audit target-reached: verdict=PASS, target=64/64, "
            "readyHints=64/duplicates:0, preflight=empty:0/notReady:0/blocked:0, "
            "capture=attempts:64/captured:64/notReady:0/backpressure:0/stale:0, "
            "failures=invalid:0/source:0/wrongThread:0/closed:0, "
            "leases=active:0/released:64/releaseFailures:0, "
            "factoryLatency=samples:64/p95UpperBoundNanos:250000/"
            "maxNanos:700000/secondMaxNanos:600000, checksum=1, "
            "factoryClosed=false, closedCleanly=true"
        )
        log = factory + "\n" + audit
        self.assertEqual(run_mc_smoke.g5_snapshot_smoke_reason(log), "")
        self.assertEqual(
            run_mc_smoke.g5_snapshot_smoke_reason(
                log + "\n" + factory.replace("target-reached", "client-stopping")
            ),
            "",
        )
        self.assertEqual(
            run_mc_smoke.g5_snapshot_smoke_reason(log.replace("released:64", "released:0")),
            "liveSnapshotAuditInvariantMissing:leases=active:0/released:([1-9][0-9]*)/releaseFailures:0",
        )
        self.assertEqual(
            run_mc_smoke.g5_snapshot_smoke_reason(log.replace("target=64/64", "target=63/64")),
            "liveSnapshotAuditTargetNotReached",
        )
        self.assertEqual(
            run_mc_smoke.g5_snapshot_smoke_reason(
                log.replace("factory target-reached", "factory first-capture")
            ),
            "snapshotFactoryTargetEvidenceMissing",
        )
        self.assertEqual(
            run_mc_smoke.g5_snapshot_smoke_reason(
                log.replace("factoryLatency=samples:64", "factoryLatency=samples:63")
            ),
            "snapshotFactoryFinalConservationFailed",
        )
        self.assertEqual(
            run_mc_smoke.g5_snapshot_smoke_reason(
                log.replace("attempts=64, captured=64", "attempts=65, captured=64")
            ),
            "snapshotFactoryFinalConservationFailed",
        )
        self.assertEqual(
            run_mc_smoke.g5_snapshot_smoke_reason(
                log.replace(
                    "captured:64/notReady:0/backpressure:0/stale:0",
                    "captured:64/notReady:1/backpressure:0/stale:0",
                )
            ),
            "liveSnapshotAuditCaptureConservationFailed",
        )

    def test_g6_is_cumulative_and_excludes_g7_plus_owners(self) -> None:
        self.assertEqual(
            run_mc_smoke.expected_markers_for_stage("g6"),
            run_mc_smoke.G6_EXPECTED_MARKERS,
        )
        for marker in (
            run_mc_smoke.G0_REFERENCE_MARKER,
            run_mc_smoke.G6_RUNTIME_ISOLATION_MARKER,
            run_mc_smoke.G6_WORLD_COMPOSITION_MARKER,
        ):
            self.assertIn(marker, run_mc_smoke.G6_EXPECTED_MARKERS)
        for retired in (
            run_mc_smoke.G2_AUTHORITY_MARKER,
            run_mc_smoke.G3_REGISTRY_MARKER,
            run_mc_smoke.G4_DEPENDENCY_MARKER,
            run_mc_smoke.G5_SNAPSHOT_MARKER,
            run_mc_smoke.G5_LIVE_CAPTURE_AUDIT_MARKER,
            run_mc_smoke.G6_SEMANTIC_EXPRESSIBILITY_MARKER,
        ):
            self.assertNotIn(retired, run_mc_smoke.G6_EXPECTED_MARKERS)
        self.assertEqual(
            run_mc_smoke.g6_runtime_isolation_reason(
                run_mc_smoke.G6_RUNTIME_ISOLATION_MARKER
            ),
            "",
        )
        for marker in run_mc_smoke.G6_FORBIDDEN_DOWNSTREAM_MARKERS:
            self.assertTrue(run_mc_smoke.g6_runtime_isolation_reason(
                run_mc_smoke.G6_RUNTIME_ISOLATION_MARKER + "\n" + marker
            ).startswith("g6ForbiddenDownstreamMarker:"))
        self.assertFalse(run_mc_smoke.requires_takeover_evidence("g6"))
        self.assertFalse(run_mc_smoke.requires_nvidia_device_evidence("g6", None))
        self.assertEqual(run_mc_smoke.render_distance_for_stage("g6"),
                         run_mc_smoke.G0_RENDER_DISTANCE_CHUNKS)

    def test_g6_composition_parser_requires_real_world_layer_and_replay(self) -> None:
        log = (
            "MCVULKANRT_G6_WORLD_COMPOSITION installed\n"
            "MCVULKANRT_G6_WORLD_COMPOSITION sample accepted=2 readinessRejected=0 "
            "superseded=0 queuedRetired=0 imports=2/0 submitted=2 releaseExternal=0 "
            "releaseCpu=2 closed=2 presented=2 retired=0 queued=false awaitingSurface=false "
            "inFlight=0 pendingCpu=0 fps=60 gpuShared=true readback=false "
            "compositions=2 repeated=0 postWorldReplays=2 historyReady=true "
            "blitMisses=0 readinessSkips=0 targetTransitions=1 targetMismatch=0 historyTextures=1 "
            "waitCount=1 waitMaxNs=100 failure=NONE"
        )
        self.assertEqual(run_mc_smoke.g6_world_composition_smoke_reason(log), "")
        self.assertTrue(run_mc_smoke.g6_world_composition_smoke_reason(
            log.replace("postWorldReplays=2", "postWorldReplays=1")
        ).startswith("g6VanillaPostWorldReplayMismatch"))
        self.assertEqual(
            run_mc_smoke.g6_world_composition_smoke_reason(
                log.replace("releaseCpu=2 closed=2", "releaseCpu=1 closed=2")
            ),
            "g6WorldCompositionReleaseConservationFailed",
        )
        self.assertIn(
            "targetMismatch=0",
            run_mc_smoke.g6_world_composition_smoke_reason(
                log.replace("targetMismatch=0", "targetMismatch=1")
            ),
        )

    def test_g6_capture_first_parser_accepts_bounded_provider_completion(self) -> None:
        log = "\n".join((
            "MCVulkanRT capture-first frame=10 pendingBytes=0 rejected=0 cameraRejected=0 "
            "imageGate=stable:8/required:8/sections:1/solid:true/cutout:true/ready:true",
            "MCVulkanRT vanilla world frame written:",
            "MCVulkanRT capture-first scene compiler: state=READY",
            "MCVulkanRT capture-first dynamic scene: state=READY",
            "MCVulkanRT capture-first API translation: state=READY",
            "MCVulkanRT capture-first Provider handoff: state=READY",
            "MCVulkanRT G5 Provider diagnostics: status=READY submittedFrameSequence=10 "
            "completedFrameSequence=9 residentMeshes=1 residentInstances=1 "
            "gpuTiming=enabled:true/samples:9/dropped:0/failed:0",
            "MCVulkanRT capture-first Provider frame: state=READY framesScheduled=10 "
            "completedLeases=9 scheduledDebt=1 maximumScheduledDebt=3 "
            "lastCompletedSequence=9",
            "MCVulkanRT capture-first prepared geometry: state=UNCHANGED blocked=0 "
            "captureRejected=0 failure=none",
        ))
        self.assertEqual(run_mc_smoke.capture_first_smoke_reason(log, "g6"), "")
        self.assertEqual(
            run_mc_smoke.capture_first_smoke_reason(
                log.replace("maximumScheduledDebt=3", "maximumScheduledDebt=4"), "g6"
            ),
            "captureFirstLeaseDebtUnbounded",
        )
        self.assertEqual(
            run_mc_smoke.capture_first_smoke_reason(
                log.replace("captureRejected=0", "captureRejected=1"), "g6"
            ),
            "captureFirstPreparedGeometryRejected",
        )

    def test_g0_capture_first_parser_does_not_require_image_oracle(self) -> None:
        log = (
            "MCVulkanRT capture-first frame=10 pendingBytes=0 rejected=0 cameraRejected=0 "
            "imageGate=stable:0/required:8/sections:1340/solid:true/cutout:true/ready:false"
        )
        self.assertEqual(run_mc_smoke.capture_first_smoke_reason(log, "g0"), "")
        self.assertEqual(
            run_mc_smoke.capture_first_smoke_reason(log, "g1"),
            "captureFirstImageGateNotReady",
        )

    def test_g6_capture_first_parser_allows_incremental_image_churn_after_bootstrap(self) -> None:
        stable = (
            "MCVulkanRT capture-first frame=10 pendingBytes=0 rejected=0 cameraRejected=0 "
            "imageGate=stable:8/required:8/sections:1/solid:true/cutout:true/ready:true"
        )
        latest = (
            "MCVulkanRT capture-first frame=20 pendingBytes=0 rejected=0 cameraRejected=0 "
            "imageGate=stable:1/required:8/sections:2/solid:true/cutout:true/ready:false"
        )
        base = "\n".join((
            stable,
            latest,
            "MCVulkanRT vanilla world frame written:",
            "MCVulkanRT capture-first scene compiler: state=READY",
            "MCVulkanRT capture-first dynamic scene: state=READY",
            "MCVulkanRT capture-first API translation: state=READY",
            "MCVulkanRT capture-first Provider handoff: state=READY",
            "MCVulkanRT G5 Provider diagnostics: status=READY submittedFrameSequence=10 "
            "completedFrameSequence=10 residentMeshes=1 residentInstances=1 "
            "gpuTiming=enabled:true/samples:10/dropped:0/failed:0",
            "MCVulkanRT capture-first Provider frame: state=READY framesScheduled=10 "
            "completedLeases=10 scheduledDebt=0 maximumScheduledDebt=3 lastCompletedSequence=10",
            "MCVulkanRT capture-first prepared geometry: state=UNCHANGED blocked=0 "
            "captureRejected=0 failure=none",
        ))
        self.assertEqual(run_mc_smoke.capture_first_smoke_reason(base, "g6"), "")

    def test_g6_dynamic_parser_requires_real_model_and_transient_payload(self) -> None:
        actor = (
            "MCVulkanRT G6 actor state audit client-stopping: verdict=PASS, frames=40/40, "
            "updates=tick:80/entityVisible:40/beVisible:0, membership=active:1/0/activate:1/"
            "retire:0/pending:0/stale:0, visibleFrame=1/0, "
            "model=frame:1/6/total:40/240/aborted:0/0/assets:6/assetBytes:1024/"
            "payloadBytes:4096/generation:1/1/materials=generation:1/renderTypes:1/"
            "hostIdentities:1/canonical:1/sprites:1/bytes:1024/handoff:40/0/pages:1/1, "
            "rejects=invalid:0/wrongThread:0/reentrant:0/aborted:0/capacity:0/0/0, "
            "transition=1/1, levelEpoch=1, levelActive=true, frameSequence=40, "
            "stateRevision=80, offscreen=entity:x/be:y, firstFailure=NONE/, "
            "frameOpen=false, closed=true"
        )
        transient = (
            "MCVulkanRT G6 transient state audit client-stopping: verdict=PASS, "
            "semanticCoverage=captured:0xfff/transactionMapped:0x1f7/presentation:0xe08/"
            "framePrimitive:0x31, frames=40/40/aborted:0, "
            "skips=transitionPending:0/inactive:0, recorded=40, overflow=0, "
            "observedKindMask=0x20, payloadKindMask=0x20, "
            "payloadBytes=current:256/total:10240, wrongThread=0, transition=1/1, "
            "levelEpoch=1, levelActive=true, frameSequence=40, "
            "firstFailure=NONE/NONE, frameOpen=false, closed=true"
        )
        log = actor + "\n" + transient
        self.assertEqual(run_mc_smoke.g6_dynamic_content_smoke_reason(log), "")
        self.assertEqual(
            run_mc_smoke.g6_dynamic_content_smoke_reason(
                log.replace("entityVisible:40", "entityVisible:0")
            ),
            "g6VisibleEntityWorkloadMissing",
        )
        self.assertEqual(
            run_mc_smoke.g6_dynamic_content_smoke_reason(
                log.replace("payloadKindMask=0x20", "payloadKindMask=0x0")
            ),
            "g6TransientPayloadKindMissing",
        )

    def test_g7_is_cumulative_and_excludes_scene_and_later_owners(self) -> None:
        self.assertEqual(
            run_mc_smoke.expected_markers_for_stage("g7"),
            run_mc_smoke.G7_EXPECTED_MARKERS,
        )
        self.assertEqual(
            run_mc_smoke.g7_runtime_isolation_reason(
                run_mc_smoke.G7_RUNTIME_ISOLATION_MARKER
            ),
            "",
        )
        for marker in run_mc_smoke.G7_FORBIDDEN_DOWNSTREAM_MARKERS:
            self.assertTrue(run_mc_smoke.g7_runtime_isolation_reason(
                run_mc_smoke.G7_RUNTIME_ISOLATION_MARKER + "\n" + marker
            ).startswith("g7ForbiddenDownstreamMarker:"))
        self.assertFalse(run_mc_smoke.requires_takeover_evidence("g7"))
        self.assertFalse(run_mc_smoke.requires_nvidia_device_evidence("g7", None))
        self.assertEqual(
            run_mc_smoke.render_distance_for_stage("g7"),
            run_mc_smoke.REQUIRED_RT_RENDER_DISTANCE_CHUNKS,
        )

    def test_g7_asset_parser_requires_real_work_and_zero_terminal_debt(self) -> None:
        installed = (
            "MCVulkanRT G7 host asset compilation installed: taskCapacity=256, "
            "workers=2, resultByteCapacity=1, perResultByteCapacity=1, stableIdCapacity=1"
        )
        sample = (
            "MCVulkanRT G7 host asset compilation client-stopping: verdict=PASS, "
            "captures=attempts:4/captured:4/notReady:0/backpressure:0/failures:0, "
            "submissions=accepted:4/coalesced:0/backpressure:0, completionBackpressure=0, "
            "completions=4, resultsClosed=4, readyDebt=0/peak:4/backpressure:0, "
            "deferredDebt=0/peak:0/offers:0/coalesced:0/polled:0/cancelled:0/backpressure:0/primitiveBytes:0/maxDeferrals:0/shutdownDiscarded:0, "
            "awaitingAuthorityDebt=0/peak:0/offers:0/coalesced:0/polled:0/backpressure:0/primitiveBytes:0, "
            "blockedDebt=0/peak:0/offers:0/coalesced:0/wakeups:0/suppressed:0/retired:0/retirementScans:0/backpressure:0/primitiveBytes:0, "
            "compiler=started:4/built:4/empty:0/stale:0/blocked:0/backpressure:0/failures:0, "
            "taskDebt=pending:0/building:0/completed:0, resultDebt=leases:0/peak:1/bytes:0/peakBytes:1/capacity:1"
        )
        self.assertEqual(run_mc_smoke.g7_asset_compilation_smoke_reason(installed + "\n" + sample), "")
        self.assertEqual(
            run_mc_smoke.g7_asset_compilation_smoke_reason(
                installed + "\n" + sample.replace("verdict=PASS", "verdict=DRAINING")
            ),
            "assetCompilationVerdictNotPass",
        )

    def test_g6_semantic_parser_requires_closed_and_conserved_ledgers(self) -> None:
        report = (
            "MCVulkanRT G6 semantic expressibility installed: scopeVerdict=PASS, "
            "replacementReady=false, apiVersion=1.0.2, apiProbe=PASSED, "
            "apiCapabilities=supported:0x7fffff/unsupported:0x1f00000/unknown:0x0, "
            "snapshotCapabilityMask=7fff, features=68, classified=68, supported=68, "
            "blocked=0, unknown=0, missing=0, duplicate=0, "
            "blockedBy=api:0/input:0/owner:0, highCostFeatures=39, debtFeatures=55, "
            "debtOccurrences=148, fingerprint=e0ebac8336879a97"
        )
        debts = (
            "MCVulkanRT G6 semantic expressibility performanceDebt: "
            "debt=FULL_TEXTURE_UPLOAD, features=100\n"
            "MCVulkanRT G6 semantic expressibility performanceDebt: "
            "debt=FULL_SCENE_APPLY, features=48"
        )
        log = report + "\n" + debts
        self.assertEqual(run_mc_smoke.g6_semantic_smoke_reason(log), "")
        self.assertTrue(run_mc_smoke.g6_semantic_smoke_reason(
            log.replace("fingerprint=e0ebac8336879a97", "fingerprint=1")
        ).startswith("semanticFingerprintMismatch:"))
        self.assertTrue(run_mc_smoke.g6_semantic_smoke_reason(
            log + "\nMCVulkanRT G6 semantic expressibility blocker: "
            "reason=INPUT_ANIMATION_CLOCK, features=1"
        ).startswith("semanticBlockerAggregateMismatch:"))
        self.assertTrue(run_mc_smoke.g6_semantic_smoke_reason(
            log.replace("features=48", "features=47", 1)
        ).startswith("semanticDebtAggregateMismatch:"))
        self.assertEqual(
            run_mc_smoke.g6_semantic_smoke_reason(
                log.replace("blockedBy=api:0/input:0/owner:0", "blockedBy=api:1/input:0/owner:0")
            ),
            "semanticBlockerAttributionInvalid",
        )

    def test_g6_retained_heap_allows_classifier_but_rejects_g7_owner(self) -> None:
        allowed = " 1: 10 1024 top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticClassification"
        self.assertEqual(run_mc_smoke.g6_retained_heap_reason(allowed), "")
        forbidden = allowed + "\n 2: 1 128 top.ceroxe.mcvulkanrt.integration.asset.RtAssetCompilationPipeline"
        self.assertTrue(run_mc_smoke.g6_retained_heap_reason(forbidden).startswith(
            "g6ForbiddenRetainedType:"
        ))

    def test_g3_registry_parser_requires_terminal_zero_debt(self) -> None:
        line = (
            "MCVulkanRT G3 authority registry client-stopping: verdict=PASS, "
            "levelEpoch=2, levelActive=false, lastSequence=12, lastGeneration=9, "
            "membershipEvents=12, stale=0, invalid=0, wrongThread=0, capacityRejected=0, "
            "reconcileFailures=0, pending=0/0/0, peakPending=1/1/1/1, "
            "beOwnerWait=attempts:2/recovered:1/expired:0/maxDeferrals:2, reconcilePasses=3, "
            "reconcileWork=12, maxReconcileWork=8, maxReconcileNanos=120, "
            "secondMaxReconcileNanos=80, p95ReconcileNanos=100, chunks=0/0, sections=0/0, "
            "entities=0/0, blockEntities=0/0, retiring=0, tombstones=0, "
            "retirementAck=2/stale:0, reclamation=tokens:2/records:2/debt:0/peak:2, "
            "chunkRefreshes=0, chunkReplacements=0, coalescedChunkPackets=0, "
            "entityReplacements=0, entityMoves=0, blockEntityReplacements=0, firstFailure=NONE"
        )
        self.assertEqual(run_mc_smoke.g3_registry_smoke_reason(line), "")
        self.assertEqual(
            run_mc_smoke.g3_registry_smoke_reason(line.replace("debt:0", "debt:1")),
            "registryTerminalInvariantMissing:reclamation=tokens:[0-9]+/records:[0-9]+/debt:0/peak:[0-9]+",
        )

    def test_g0_runtime_reference_parser_is_exact_and_candidate_bound(self) -> None:
        expected = run_mc_smoke.G0CandidateEvidence(
            path=Path("candidate.jar"),
            sha256="a" * 64,
            mod_version="0.1.0",
            revision="0123456789ab",
            epoch_millis="123",
            renderer_api_version="1.0.2",
            backend_service_registrations=1,
        )
        line = (
            "MCVulkanRT G0 reference audit installed: verdict=PASS, "
            "build=version:0.1.0/revision:0123456789ab/epochMillis:123, "
            "apiVersion=1.0.2, apiProbe=PASSED, "
            "capabilities=known:27/supported:22/unsupported:5/unknown:0/"
            "supportedMask:0x7fffff/unsupportedMask:0x7800000, "
            "providerSpi=discovered:2/apiMajorCompatible:1/duplicateIds:0/"
            "invalidDescriptors:0/fingerprint:1234, "
            "providerBoundary=PUBLIC_API_SPI_ONLY, failure=NONE"
        )
        self.assertEqual(run_mc_smoke.g0_runtime_reference_reason(line, expected), "")
        self.assertEqual(
            run_mc_smoke.g0_runtime_reference_reason(line.replace("unknown:0", "unknown:1"), expected),
            "capabilityClassificationOpen:22+5+1/27",
        )
        self.assertEqual(
            run_mc_smoke.g0_runtime_reference_reason(
                line.replace("revision:0123456789ab", "revision:fedcba987654"), expected
            ),
            "loadedBuildIdentityMismatch",
        )

    def test_g10_stage_excludes_g12_native_and_replacement_markers(self) -> None:
        markers = run_mc_smoke.expected_markers_for_stage("g10")
        for marker in (
            run_mc_smoke.HOOK_AUDIT_MARKER,
            run_mc_smoke.BOOTSTRAP_BLAS_MARKER,
            run_mc_smoke.BOOTSTRAP_TLAS_MARKER,
            run_mc_smoke.WORLD_TLAS_CACHE_MARKER,
            run_mc_smoke.RAY_TRACING_RUNTIME_DISPATCH_MARKER,
            run_mc_smoke.RT_RENDER_REPLACEMENT_MARKER,
        ):
            self.assertNotIn(marker, markers)

    def test_g11_environment_requires_world_publication_without_g12_takeover(self) -> None:
        markers = run_mc_smoke.expected_markers_for_stage("g11-environment")
        self.assertEqual(markers[:-1], run_mc_smoke.G10_EXPECTED_MARKERS)
        self.assertEqual(markers[-1], run_mc_smoke.G11_FRAME_ENVIRONMENT_MARKER)
        self.assertFalse(run_mc_smoke.requires_takeover_evidence("g11-environment"))
        self.assertFalse(run_mc_smoke.requires_nvidia_device_evidence("g11-environment", None))
        for marker in (
            run_mc_smoke.BOOTSTRAP_BLAS_MARKER,
            run_mc_smoke.WORLD_TLAS_CACHE_MARKER,
            run_mc_smoke.RT_RENDER_REPLACEMENT_MARKER,
        ):
            self.assertNotIn(marker, markers)

    def test_g11_environment_infers_managed_world_entry(self) -> None:
        args = argparse.Namespace(
            auto_create_smoke_world=None, quick_play_singleplayer="",
            gate_stage="g11-environment", smoke_dynamic_view=False,
            smoke_residency_traverse=False, smoke_block_mutation=False,
            require_world_tlas_dispatch=False, require_presentation=False,
            require_gated_presentation=False, enable_gpu_shared_presentation=False,
            require_gpu_shared_presentation=False, require_smoke_screenshot=False,
            enable_render_replacement=False, require_render_replacement=False,
        )
        self.assertTrue(run_mc_smoke.should_auto_create_smoke_world(args))

    def test_g0_requires_managed_world_entry(self) -> None:
        args = argparse.Namespace(
            timeout=40, max_heap="5G", runtime_audit_enabled=True, memory_audit=True,
            candidate_jar=Path("candidate.jar"), candidate_sha256="a" * 64,
            auto_create_smoke_world=None, quick_play_singleplayer="", observation_only=False,
            manual_acceptance=False, detach_after_markers=False, fresh_smoke_world=False,
            smoke_block_mutation=False, smoke_dynamic_view=False, smoke_residency_traverse=False,
            smoke_third_person=False, require_world_tlas_dispatch=False,
            require_presentation=False, require_gated_presentation=False,
            enable_gpu_shared_presentation=False, require_gpu_shared_presentation=False,
            require_smoke_screenshot=False, enable_render_replacement=False,
            require_render_replacement=False, enable_visual_output_experiment=False,
            require_fast_rt_warmup=False, smoke_camera_pitch=None, smoke_camera_yaw=None,
            require_sustained_visual_stability=False,
        )
        with self.assertRaisesRegex(SystemExit, "--auto-create-smoke-world"):
            run_mc_smoke.validate_g0_smoke_contract(args)
        args.auto_create_smoke_world = True
        run_mc_smoke.validate_g0_smoke_contract(args)

    def test_capture_first_g6_allows_its_world_composition_evidence(self) -> None:
        args = argparse.Namespace(
            gate_stage="g6", timeout=40, max_heap="5G", runtime_audit_enabled=True,
            memory_audit=True, candidate_jar=Path("candidate.jar"),
            candidate_sha256="a" * 64, auto_create_smoke_world=True,
            quick_play_singleplayer="", observation_only=False, manual_acceptance=False,
            detach_after_markers=False, fresh_smoke_world=False, smoke_block_mutation=False,
            smoke_dynamic_view=False, smoke_residency_traverse=False,
            smoke_third_person=False, require_world_tlas_dispatch=False,
            require_presentation=True, require_gated_presentation=False,
            enable_gpu_shared_presentation=True, require_gpu_shared_presentation=False,
            require_smoke_screenshot=True, enable_render_replacement=False,
            require_render_replacement=False, enable_visual_output_experiment=True,
            require_fast_rt_warmup=False, require_sustained_visual_stability=False,
        )
        run_mc_smoke.validate_g6_smoke_contract(args)
        args.gate_stage = "g5"
        with self.assertRaisesRegex(SystemExit, r"G3 smoke forbids G4\+ workload"):
            run_mc_smoke.validate_g5_smoke_contract(args)

    def test_world_entry_requires_a_completed_world_render(self) -> None:
        self.assertEqual(
            "noIntegratedServerStart",
            run_mc_smoke.world_entry_smoke_reason("CodexSmoke joined the game", "CodexSmoke"),
        )
        self.assertEqual(
            "noManagedPlayerLogin",
            run_mc_smoke.world_entry_smoke_reason("Starting integrated minecraft server", "CodexSmoke"),
        )
        self.assertEqual(
            "noManagedPlayerJoin",
            run_mc_smoke.world_entry_smoke_reason(
                "Starting integrated minecraft server\n"
                "CodexSmoke[local:E:abc] logged in with entity id 4 at (0, 80, 0)",
                "CodexSmoke",
            ),
        )
        self.assertEqual(
            "",
            run_mc_smoke.world_entry_smoke_reason(
                "Starting integrated minecraft server\n"
                "CodexSmoke[local:E:abc] logged in with entity id 4 at (0, 80, 0)\n"
                "CodexSmoke joined the game",
                "CodexSmoke",
            ),
        )

    def test_isolated_gate_duration_starts_at_managed_world_entry(self) -> None:
        for stage in ("g0", "g3", "g4", "g5"):
            self.assertTrue(run_mc_smoke.uses_isolated_world_smoke_window(stage, True))
            self.assertEqual(
                run_mc_smoke.initial_smoke_deadline(100.0, 40.0, stage, True),
                100.0 + run_mc_smoke.ISOLATED_WORLD_STARTUP_TIMEOUT_SECONDS,
            )
        self.assertFalse(run_mc_smoke.uses_isolated_world_smoke_window("production", True))
        self.assertEqual(
            run_mc_smoke.initial_smoke_deadline(100.0, 40.0, "production", True),
            140.0,
        )

    def test_g0_runtime_isolation_rejects_every_downstream_gate_marker(self) -> None:
        self.assertEqual(
            run_mc_smoke.g0_runtime_isolation_reason(
                run_mc_smoke.G0_RUNTIME_ISOLATION_MARKER
            ),
            "",
        )
        self.assertEqual(
            run_mc_smoke.g0_runtime_isolation_reason(""),
            "runtimeIsolationMarkerCountInvalid",
        )
        for marker in run_mc_smoke.G0_FORBIDDEN_DOWNSTREAM_MARKERS:
            reason = run_mc_smoke.g0_runtime_isolation_reason(
                run_mc_smoke.G0_RUNTIME_ISOLATION_MARKER + "\n" + marker
            )
            self.assertTrue(reason.startswith("downstreamRuntimeInitialized:"), marker)

    def test_g0_uses_a_lightweight_reproducible_world_distance(self) -> None:
        self.assertEqual(
            run_mc_smoke.render_distance_for_stage("g0"),
            run_mc_smoke.G0_RENDER_DISTANCE_CHUNKS,
        )
        for stage in ("g1", "g2", "g3", "g4", "g5"):
            self.assertEqual(
                run_mc_smoke.render_distance_for_stage(stage),
                run_mc_smoke.G0_RENDER_DISTANCE_CHUNKS,
            )
        self.assertLess(
            run_mc_smoke.G0_RENDER_DISTANCE_CHUNKS,
            run_mc_smoke.render_distance_for_stage("g10"),
        )

    def test_g0_retained_heap_gate_rejects_downstream_owners_and_growth(self) -> None:
        safe = " 1: 100 3200 top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability"
        self.assertEqual(run_mc_smoke.g0_retained_heap_reason(safe), "")
        forbidden = " 1: 1 16 top.ceroxe.mcvulkanrt.integration.lifecycle.RtRendererLifecycle"
        self.assertEqual(
            run_mc_smoke.g0_retained_heap_reason(forbidden),
            "downstreamRetainedType:RtRendererLifecycle",
        )
        oversized = (
            " 1: 1 " + str(run_mc_smoke.G0_MAX_RETAINED_HEAP_BYTES + 1)
            + " top.ceroxe.mcvulkanrt.integration.semantic.UnexpectedRetention"
        )
        self.assertIn("mcvulkanrtRetainedHeapBytes", run_mc_smoke.g0_retained_heap_reason(oversized))

    def test_capture_first_reference_retained_heap_allows_bounded_ir_only(self) -> None:
        safe = (
            " 1: 938 82544 top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrSection\n"
            " 2: 938 15008 top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrTransform"
        )
        self.assertEqual(run_mc_smoke.capture_first_reference_retained_heap_reason(safe), "")
        forbidden = safe + "\n 3: 1 16 top.ceroxe.mcvulkanrt.integration.lifecycle.RtRendererLifecycle"
        self.assertEqual(
            run_mc_smoke.capture_first_reference_retained_heap_reason(forbidden),
            "downstreamRetainedType:RtRendererLifecycle",
        )
        oversized = (
            " 1: 1 " + str(run_mc_smoke.CAPTURE_FIRST_REFERENCE_MAX_RETAINED_HEAP_BYTES + 1)
            + " top.ceroxe.mcvulkanrt.integration.capture.UnexpectedRetention"
        )
        self.assertIn("captureFirstRetainedHeapBytes",
                      run_mc_smoke.capture_first_reference_retained_heap_reason(oversized))
        scene_compiler_owned = (
            " 1: 941 82808 top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrSection\n"
            " 2: 941 75280 top.ceroxe.mcvulkanrt.integration.scene.RtPersistentMesh\n"
            " 3: 941 52696 top.ceroxe.mcvulkanrt.integration.scene.RtSceneInstance\n"
            " 4: 941 15056 top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrTransform"
        )
        self.assertEqual(
            run_mc_smoke.capture_first_reference_retained_heap_reason(
                scene_compiler_owned, run_mc_smoke.G2_MAX_RETAINED_HEAP_BYTES
            ),
            "",
        )
        self.assertIn(
            "captureFirstRetainedHeapBytes",
            run_mc_smoke.capture_first_reference_retained_heap_reason(
                scene_compiler_owned + "\n 5: 1 1 top.ceroxe.mcvulkanrt.integration.scene.UnexpectedRetention",
                1,
            ),
        )

    def test_production_stage_preserves_the_native_runtime_contract(self) -> None:
        markers = run_mc_smoke.expected_markers_for_stage("production")
        self.assertIn(run_mc_smoke.HOOK_AUDIT_MARKER, markers)
        self.assertIn(run_mc_smoke.BOOTSTRAP_BLAS_MARKER, markers)
        self.assertIn(run_mc_smoke.WORLD_TLAS_CACHE_MARKER, markers)

    def test_g10_stage_accepts_fail_closed_without_g12_takeover_telemetry(self) -> None:
        self.assertNotIn(
            run_mc_smoke.G7_ASSET_COMPLETION_MARKER,
            run_mc_smoke.expected_markers_for_stage("g10"),
        )
        self.assertFalse(run_mc_smoke.requires_takeover_evidence("g10"))
        self.assertTrue(run_mc_smoke.requires_takeover_evidence("production"))
        self.assertFalse(run_mc_smoke.requires_nvidia_device_evidence("g10", None))
        self.assertTrue(run_mc_smoke.requires_nvidia_device_evidence("production", None))
        self.assertTrue(run_mc_smoke.requires_nvidia_device_evidence("g10", True))
        self.assertFalse(run_mc_smoke.requires_nvidia_device_evidence("production", False))

    def test_g10_accounting_accepts_semantic_fail_closed_and_real_presentation(self) -> None:
        blocked = (
            "MCVULKANRT_G10_VULKAN_PRESENTATION sample accepted=0 readinessRejected=7924 superseded=0 queuedRetired=0 "
            "imports=0/0 submitted=0 releaseExternal=0 releaseCpu=0 closed=0 presented=0 retired=0 "
            "queued=false awaitingSurface=false inFlight=0 pendingCpu=0 fps=0 gpuShared=false readback=false "
            "compositions=0 repeated=0 postWorldReplays=0 historyReady=false blitMisses=0 "
            "readinessSkips=8056 waitCount=0 waitMaxNs=0 failure=NONE"
        )
        presented = (
            "MCVULKANRT_G10_VULKAN_PRESENTATION sample accepted=13129 readinessRejected=0 superseded=0 queuedRetired=0 "
            "imports=1/1 submitted=13129 releaseExternal=0 releaseCpu=13128 closed=13128 presented=13128 "
            "retired=0 queued=false awaitingSurface=true inFlight=1 pendingCpu=1 fps=1100 gpuShared=true readback=false "
            "compositions=13129 repeated=0 postWorldReplays=13129 historyReady=true blitMisses=0 "
            "readinessSkips=1 waitCount=13128 waitMaxNs=33900000 failure=NONE"
        )
        self.assertEqual(run_mc_smoke.g10_stage_smoke_reason(blocked), "")
        self.assertEqual(run_mc_smoke.g10_stage_smoke_reason(presented), "")
        missing_replay = presented.replace("postWorldReplays=13129", "postWorldReplays=13128")
        self.assertEqual(
            run_mc_smoke.g10_stage_smoke_reason(missing_replay),
            "postWorldPresentationReplayMismatch",
        )

    def test_g10_accounting_rejects_readback_and_lost_lease_ownership(self) -> None:
        readback = (
            "MCVULKANRT_G10_VULKAN_PRESENTATION sample accepted=1 readinessRejected=0 superseded=0 queuedRetired=0 "
            "submitted=1 releaseExternal=0 releaseCpu=0 closed=0 presented=0 retired=0 queued=false "
            "awaitingSurface=true inFlight=1 pendingCpu=1 readback=true "
            "compositions=1 repeated=0 postWorldReplays=1 historyReady=true readinessSkips=1 failure=NONE"
        )
        lost = (
            "MCVULKANRT_G10_VULKAN_PRESENTATION sample accepted=2 readinessRejected=0 superseded=0 queuedRetired=0 "
            "submitted=2 releaseExternal=0 releaseCpu=0 closed=0 presented=0 retired=0 queued=false "
            "awaitingSurface=true inFlight=1 pendingCpu=1 readback=false "
            "compositions=2 repeated=0 postWorldReplays=2 historyReady=true readinessSkips=1 failure=NONE"
        )
        self.assertEqual(run_mc_smoke.g10_stage_smoke_reason(readback), "cpuReadbackEnabled:true")
        self.assertEqual(run_mc_smoke.g10_stage_smoke_reason(lost), "submittedCompletionDebtMismatch")

    def test_g10_accounting_handles_external_completion_supersession_and_present_retire(self) -> None:
        external = (
            "MCVULKANRT_G10_VULKAN_PRESENTATION sample accepted=4 readinessRejected=0 superseded=1 queuedRetired=1 "
            "imports=1/3 submitted=3 releaseExternal=3 releaseCpu=0 closed=4 presented=2 retired=0 "
            "queued=false awaitingSurface=true inFlight=3 pendingCpu=0 fps=1200 gpuShared=true readback=false "
            "compositions=3 repeated=0 postWorldReplays=3 historyReady=true blitMisses=0 readinessSkips=1 "
            "waitCount=0 waitMaxNs=0 failure=NONE"
        )
        retired = (
            "MCVULKANRT_G10_VULKAN_PRESENTATION sample accepted=2 readinessRejected=0 superseded=0 queuedRetired=0 "
            "imports=1/1 submitted=2 releaseExternal=2 releaseCpu=0 closed=2 presented=1 retired=1 "
            "queued=false awaitingSurface=false inFlight=2 pendingCpu=0 fps=900 gpuShared=true readback=false "
            "compositions=2 repeated=0 postWorldReplays=2 historyReady=true blitMisses=0 readinessSkips=1 "
            "waitCount=0 waitMaxNs=0 failure=NONE"
        )
        readiness_only = (
            "MCVULKANRT_G10_VULKAN_PRESENTATION sample accepted=0 readinessRejected=0 superseded=0 queuedRetired=0 "
            "imports=0/0 submitted=0 releaseExternal=0 releaseCpu=0 closed=0 presented=0 retired=0 "
            "queued=false awaitingSurface=false inFlight=0 pendingCpu=0 fps=0 gpuShared=false readback=false "
            "compositions=0 repeated=0 postWorldReplays=0 historyReady=false blitMisses=0 readinessSkips=100 "
            "waitCount=0 waitMaxNs=0 failure=NONE"
        )
        self.assertEqual(run_mc_smoke.g10_stage_smoke_reason(external), "")
        self.assertEqual(run_mc_smoke.g10_stage_smoke_reason(retired), "")
        self.assertEqual(run_mc_smoke.g10_stage_smoke_reason(readiness_only), "")

    def test_g10_accounting_uses_compositions_for_surface_outcomes(self) -> None:
        repeated = (
            "MCVULKANRT_G10_VULKAN_PRESENTATION sample accepted=1 readinessRejected=0 superseded=0 queuedRetired=0 "
            "imports=1/1 submitted=1 releaseExternal=0 releaseCpu=1 closed=1 presented=3 retired=0 "
            "queued=false awaitingSurface=false inFlight=0 pendingCpu=0 fps=90 gpuShared=true readback=false "
            "compositions=3 repeated=2 postWorldReplays=3 historyReady=true blitMisses=0 "
            "readinessSkips=1 waitCount=0 waitMaxNs=0 failure=NONE"
        )
        self.assertEqual(run_mc_smoke.g10_stage_smoke_reason(repeated), "")

        mismatched = repeated.replace("presented=3", "presented=2")
        self.assertEqual(
            run_mc_smoke.g10_stage_smoke_reason(mismatched),
            "compositionSurfaceOutcomeMismatch",
        )

    def test_g11_residency_accepts_bounded_exact_lifecycle(self) -> None:
        log = "\n".join((
            "MCVulkanRT G7 host asset compilation installed: residencySoftMeshes=6784, "
            "residencyHardMeshes=8192, residencySoftBytes=1006632960, "
            "residencyHardBytes=1073741824, residencyConcurrentEvictions=256, "
            "residencyRetirementPollsPerMaintenance=64",
            "MCVulkanRT G7 host asset compilation periodic: residency=count:6784/peak:6784/"
            "bytes:900000000/peakBytes:900000000/evictions:128/completed:120/capacity:0/"
            "distance:128/admissions:6784/10/120/heldAdmitted:120/deferred:400/held:128/"
            "staleHeld:0/resetCancelled:0/0/closeDiscarded:0/0/cameraChanges:96/"
            "readyRequeues:0/cameraPriority=selected:100/inFlightSuppressed:20/emptyAccepted:5/"
            "emptyInvalidated:2/emptyDebt:3/permits:general:0/held:0/pendingDebt:8/heldDebt:8/"
            "cameraReady:true/cameraRegion=ready:29/required:29/resident:26/acceptedEmpty:3/"
            "missing:0/stale:0/firstStale:-9223372036854775808/saturated:true/pending:true/"
            "candidateHeld:true/gateFailed:false",
            "MCVulkanRT G8 scene transaction audit periodic: "
            "sectionMeshResidency=count:6784/peak:6784/bytes:900000000/"
            "peakBytes:900000000/upserts:7000/replacements:100/removals:216/"
            "misses:0/resets:1",
        ))
        self.assertEqual(run_mc_smoke.g11_section_residency_smoke_reason(log), "")

    def test_g11_residency_rejects_unbounded_bytes_and_unconserved_debt(self) -> None:
        prefix = (
            "MCVulkanRT G7 host asset compilation installed: residencySoftMeshes=6784, "
            "residencyHardMeshes=8192, residencySoftBytes=1006632960, "
            "residencyHardBytes=1073741824, residencyConcurrentEvictions=256, "
            "residencyRetirementPollsPerMaintenance=64\n"
        )
        suffix = (
            "\nMCVulkanRT G8 scene transaction audit periodic: "
            "sectionMeshResidency=count:1/peak:1/bytes:1/peakBytes:1"
        )
        unbounded = (
            "MCVulkanRT G7 host asset compilation periodic: residency=count:1/peak:1/"
            "bytes:1073741825/peakBytes:1073741825/evictions:0/completed:0/capacity:0/"
            "distance:0/admissions:1/0/0/heldAdmitted:0/deferred:0/held:0/staleHeld:0/"
            "resetCancelled:0/0/closeDiscarded:0/0/cameraChanges:1/readyRequeues:0/"
            "permits:general:0/held:0/pendingDebt:0/heldDebt:0/cameraReady:true/saturated:true/"
            "pending:false/candidateHeld:false/gateFailed:false"
        )
        self.assertIn(
            "residentByteBoundExceeded",
            run_mc_smoke.g11_section_residency_smoke_reason(prefix + unbounded + suffix),
        )
        lost = unbounded.replace(
            "bytes:1073741825/peakBytes:1073741825/evictions:0/completed:0",
            "bytes:1/peakBytes:1/evictions:2/completed:0",
        ).replace("distance:0", "distance:2")
        self.assertEqual(
            run_mc_smoke.g11_section_residency_smoke_reason(prefix + lost + suffix),
            "residencyEvictionDebtMismatch",
        )


class G0CandidateAndMemoryEvidenceTest(unittest.TestCase):
    def test_candidate_inspection_binds_hash_identity_closure_and_public_spi(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            mods = Path(temporary) / "mods"
            mods.mkdir()
            candidate = mods / "candidate.jar"
            nested: dict[str, bytes] = {}
            for module in run_mc_smoke.RENDERER_RUNTIME_MODULES:
                buffer = io.BytesIO()
                with zipfile.ZipFile(buffer, "w") as archive:
                    if module == "renderer-core":
                        archive.writestr(
                            run_mc_smoke.PUBLIC_BACKEND_SERVICE,
                            "example.PublicBackendProvider\n",
                        )
                nested[module] = buffer.getvalue()
            with zipfile.ZipFile(candidate, "w") as archive:
                archive.writestr("fabric.mod.json", json.dumps({"id": "mcvulkanrt", "version": "0.1.0"}))
                archive.writestr(
                    "mcvulkanrt-build.properties",
                    "version=0.1.0\nrevision=0123456789ab\nepochMillis=123\n"
                    "rendererApiVersion=1.0.2\n",
                )
                for module, payload in nested.items():
                    archive.writestr(f"META-INF/jars/{module}-1.0.2.jar", payload)
            digest = hashlib.sha256(candidate.read_bytes()).hexdigest()
            evidence = run_mc_smoke.inspect_g0_candidate_jar(candidate, digest, mods)
            self.assertEqual(evidence.sha256, digest)
            self.assertEqual(evidence.renderer_api_version, "1.0.2")
            self.assertEqual(evidence.backend_service_registrations, 1)

            duplicate = mods / "duplicate.jar"
            with zipfile.ZipFile(duplicate, "w") as archive:
                archive.writestr("fabric.mod.json", json.dumps({"id": "mcvulkanrt"}))
            with self.assertRaisesRegex(SystemExit, "exactly one deployed mcvulkanrt"):
                run_mc_smoke.inspect_g0_candidate_jar(candidate, digest, mods)

    def test_nmt_and_histogram_are_hard_evidence(self) -> None:
        audit = run_mc_smoke.RuntimeAudit(
            pid=1,
            command=["java"],
            java_exe=Path("java.exe"),
            game_dir=Path("."),
            interval_seconds=5.0,
            enabled=False,
            memory_audit=True,
            heap_dump_path=None,
        )
        audit.enabled = True
        audit._final_memory_commands = (
            subprocess.CompletedProcess(
                [], 0, stdout="num #instances #bytes class name\n1: 1 16 example.Type\n", stderr=""
            ),
            subprocess.CompletedProcess(
                [], 0, stdout="Native Memory Tracking:\nTotal: reserved=1KB, committed=1KB\n", stderr=""
            ),
        )
        self.assertEqual(audit.memory_evidence_reason(), "")
        audit._final_memory_commands = (
            subprocess.CompletedProcess(
                [], 0, stdout="num #instances #bytes class name\n1: 1 16 example.Type\n", stderr=""
            ),
            subprocess.CompletedProcess([], 1, stdout="", stderr="NMT unavailable"),
        )
        self.assertEqual(audit.memory_evidence_reason(), "nativeMemorySummaryFailed:1")


class _FakeProcess:
    def __init__(self, returncode: int | None = None) -> None:
        self.returncode = returncode
        self.terminate_calls = 0
        self.kill_calls = 0

    def poll(self) -> int | None:
        return self.returncode

    def terminate(self) -> None:
        self.terminate_calls += 1
        self.returncode = 0

    def kill(self) -> None:
        self.kill_calls += 1
        self.returncode = -9

    def wait(self, timeout: float) -> int:
        del timeout
        assert self.returncode is not None
        return self.returncode


class _DeadlineSmokeAudit:
    def __init__(self, *args, **kwargs) -> None:
        del args, kwargs

    def sample(self, force: bool = False) -> None:
        del force

    def sample_if_due(self) -> None:
        pass

    def write_memory_audit(self, output_path):
        del output_path
        return None

    def final_memory_report(self) -> None:
        pass

    def summary_lines(self) -> list[str]:
        return []


class SmokeHarnessResultTest(unittest.TestCase):
    def test_deadline_success_ignores_child_termination_code(self) -> None:
        # A bounded smoke deliberately terminates the client after collecting evidence.  The
        # child's exit code is therefore not the Gate verdict; the evidence path must still
        # return success when every required marker and invariant is present.
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            jfr_path = root / "smoke.jfr"
            jfr_path.write_bytes(b"jfr")
            process = _FakeProcess(returncode=1)
            process.pid = 1234
            with mock.patch.object(run_mc_smoke, "RuntimeAudit", _DeadlineSmokeAudit), \
                 mock.patch.object(run_mc_smoke, "read_fresh_log", return_value=""), \
                 mock.patch.object(run_mc_smoke, "dump_jfr_recording"), \
                 mock.patch.object(run_mc_smoke, "requires_takeover_evidence", return_value=False), \
                 mock.patch.object(run_mc_smoke, "finish_launched_process", return_value=(1, True)):
                result = run_mc_smoke.watch_process(
                    process=process,
                    command=[],
                    java_exe=root / "java.exe",
                    log_path=root / "logs" / "latest.log",
                    start_time=0.0,
                    timeout_seconds=1.0,
                    expected_markers=(),
                    output_path=root / "launcher.log",
                    keep_natives=True,
                    natives_dir=root / "natives",
                    detach_after_markers=False,
                    observation_only=False,
                    terminate_launched_client=True,
                    runtime_audit_enabled=False,
                    runtime_audit_interval=1.0,
                    memory_audit=False,
                    memory_audit_output=None,
                    memory_audit_heap_dump=None,
                    smoke_screenshot_path=None,
                    expected_screenshot_width=0,
                    expected_screenshot_height=0,
                    smoke_world_dir=None,
                    cleanup_smoke_world=False,
                    require_sustained_visual_stability=False,
                    sustained_min_current_fps=0.0,
                    sustained_min_low_fps=0.0,
                    sustained_min_presentation_fps=0.0,
                    sustained_max_current_frame_millis=0.0,
                    sustained_max_observed_frame_millis=0.0,
                    sustained_max_frame_readbacks=0,
                    require_fast_rt_warmup=False,
                    warmup_max_seconds=0.0,
                    warmup_min_current_fps=0.0,
                    warmup_max_current_frame_millis=0.0,
                    warmup_frame_time_min_world_frames=0,
                    gate_stage="other",
                    g0_candidate_evidence=None,
                    require_world_entry=False,
                    world_username="",
                    jfr_name="SmokeHarnessResultTest",
                    jfr_path=jfr_path,
                )
            self.assertEqual(result, 0)


class SmokeProcessLifecycleTest(unittest.TestCase):
    def test_locked_launcher_output_never_masks_primary_smoke_result(self) -> None:
        path = Path("C:/Temp/mcvulkanrt-locked-output.log")
        with mock.patch.object(Path, "unlink", side_effect=PermissionError("locked")):
            self.assertFalse(run_mc_smoke.remove_launcher_output_if_released(path))

    def test_smoke_heap_is_mechanically_capped_at_five_gibibytes(self) -> None:
        for value in ("1", "2G", "5G", "5g", "5120M", "5242880K", "5368709120"):
            run_mc_smoke.validate_smoke_max_heap(value)
        for value in ("0", "-1G", "5.1G", "6G", "5121M", "5T", "unbounded"):
            with self.assertRaises(SystemExit, msg=value):
                run_mc_smoke.validate_smoke_max_heap(value)

    def test_smoke_timeout_is_bounded_to_twenty_through_one_hundred_twenty_seconds(self) -> None:
        run_mc_smoke.validate_smoke_timeout(20.0, False)
        run_mc_smoke.validate_smoke_timeout(120.0, False)
        with self.assertRaisesRegex(SystemExit, "within 20..120"):
            run_mc_smoke.validate_smoke_timeout(19.999, False)
        with self.assertRaisesRegex(SystemExit, "within 20..120"):
            run_mc_smoke.validate_smoke_timeout(120.001, False)
        run_mc_smoke.validate_smoke_timeout(120.0, True)

    def test_explicit_leave_running_policy_never_signals_the_launched_client(self) -> None:
        process = _FakeProcess()
        return_code, terminated = run_mc_smoke.finish_launched_process(process, False)
        self.assertIsNone(return_code)
        self.assertFalse(terminated)
        self.assertEqual(process.terminate_calls, 0)
        self.assertEqual(process.kill_calls, 0)

    def test_explicit_policy_terminates_only_the_owned_process(self) -> None:
        process = _FakeProcess()
        return_code, terminated = run_mc_smoke.finish_launched_process(process, True)
        self.assertEqual(return_code, 0)
        self.assertTrue(terminated)
        self.assertEqual(process.terminate_calls, 1)
        self.assertEqual(process.kill_calls, 0)

    def test_deadline_cleanup_is_default_and_leave_running_is_opt_in(self) -> None:
        parser = run_mc_smoke.parse_args
        original_argv = sys.argv
        try:
            sys.argv = ["run_mc_smoke.py", "--version-dir", "C:/test-version"]
            self.assertTrue(parser().terminate_launched_client)
            sys.argv = [
                "run_mc_smoke.py",
                "--version-dir",
                "C:/test-version",
                "--leave-launched-client-running",
            ]
            self.assertFalse(parser().terminate_launched_client)
        finally:
            sys.argv = original_argv

    def test_existing_client_audit_matches_only_the_same_game_directory(self) -> None:
        game_dir = Path("C:/Minecraft/26.2-RT-TEST")
        output = "\n".join(
            [
                "111 org.gradle.launcher.daemon.bootstrap.GradleDaemon 9.5",
                "222 net.minecraft.client.main.Main --gameDir C:\\Minecraft\\other",
                "333 net.minecraft.client.main.Main --gameDir C:\\Minecraft\\26.2-RT-TEST",
                "333 net.minecraft.client.main.Main --gameDir C:/Minecraft/26.2-RT-TEST",
            ]
        )
        self.assertEqual(run_mc_smoke.minecraft_process_ids_from_jcmd(output, game_dir), (333,))

    def test_exceptional_exit_cleanup_matches_explicit_lifecycle_modes(self) -> None:
        self.assertTrue(run_mc_smoke.should_cleanup_owned_process(
            terminate_launched_client=True,
            observation_only=False,
            detach_after_markers=False,
        ))
        self.assertFalse(run_mc_smoke.should_cleanup_owned_process(
            terminate_launched_client=False,
            observation_only=False,
            detach_after_markers=False,
        ))
        self.assertFalse(run_mc_smoke.should_cleanup_owned_process(
            terminate_launched_client=True,
            observation_only=True,
            detach_after_markers=False,
        ))
        self.assertFalse(run_mc_smoke.should_cleanup_owned_process(
            terminate_launched_client=True,
            observation_only=False,
            detach_after_markers=True,
        ))


class SmokeCausalityLaunchTest(unittest.TestCase):
    def test_causality_switch_is_opt_in(self) -> None:
        parser = run_mc_smoke.parse_args
        original_argv = sys.argv
        try:
            sys.argv = ["run_mc_smoke.py", "--version-dir", "C:/test-version"]
            self.assertFalse(parser().enable_smoke_causality)
            sys.argv = ["run_mc_smoke.py", "--version-dir", "C:/test-version", "--enable-smoke-causality"]
            self.assertTrue(parser().enable_smoke_causality)
        finally:
            sys.argv = original_argv

    def test_async_vulkan_present_switch_is_explicit(self) -> None:
        original_argv = sys.argv
        try:
            sys.argv = ["run_mc_smoke.py", "--version-dir", "C:/test-version"]
            self.assertFalse(run_mc_smoke.parse_args().enable_async_vulkan_present)
            sys.argv = [
                "run_mc_smoke.py",
                "--version-dir",
                "C:/test-version",
                "--enable-async-vulkan-present",
            ]
            self.assertTrue(run_mc_smoke.parse_args().enable_async_vulkan_present)
        finally:
            sys.argv = original_argv


class SharedPresentationRequirementTest(unittest.TestCase):
    def test_shared_presentation_requirement_closes_runtime_evidence_dependencies(self) -> None:
        bare = argparse.Namespace(
            require_runtime_dispatch=False,
            require_world_tlas_dispatch=False,
            require_gpu_shared_presentation=False,
            require_opengl_external_interop=False,
        )
        shared = argparse.Namespace(
            require_runtime_dispatch=False,
            require_world_tlas_dispatch=False,
            require_gpu_shared_presentation=True,
            require_opengl_external_interop=False,
        )

        self.assertFalse(run_mc_smoke.requires_runtime_dispatch_evidence(bare))
        self.assertFalse(run_mc_smoke.requires_opengl_external_interop_evidence(bare))
        self.assertTrue(run_mc_smoke.requires_runtime_dispatch_evidence(shared))
        self.assertFalse(run_mc_smoke.requires_opengl_external_interop_evidence(shared))

    def test_documented_two_switch_command_enables_the_full_production_gate(self) -> None:
        args = argparse.Namespace(
            require_gpu_shared_presentation=True,
            require_gated_presentation=True,
            require_sustained_visual_stability=False,
            sustained_min_current_fps=90.0,
            sustained_min_low_fps=10.01,
            sustained_min_presentation_fps=90.0,
            enable_async_vulkan_present=False,
        )

        run_mc_smoke.apply_production_smoke_contract(args)

        self.assertTrue(args.require_sustained_visual_stability)
        self.assertEqual(args.sustained_min_current_fps, 500.0)
        self.assertEqual(args.sustained_min_low_fps, 500.0)
        self.assertEqual(args.sustained_min_presentation_fps, 500.0)
        self.assertFalse(args.enable_async_vulkan_present)
        self.assertEqual(run_mc_smoke.required_high_fps_smoke_limit(True, 500.0), 600)

    def test_same_device_vulkan_presentation_satisfies_the_production_presentation_fps_metric(self) -> None:
        log_text = "\n".join(
            (
                "rt render replacement frame accepted:",
                "geometryCachedSections=0, heapMiB=100/500/1000",
                "rtRuntimeActivity{frameDispatches=1, frameReadbacks=0}",
                "frameRate{currentFps=1200.0, currentFrameMillis=0.8, maxFrameMillis=0.8}",
                "rt smoke aggregate: aggregate=minecraftSameDevicePresentation, windowMs=1000, copies=1200, fps=1200.0",
            )
        )

        self.assertEqual(
            "",
            run_mc_smoke.sustained_visual_smoke_reason(
                log_text,
                min_current_fps=500.0,
                min_low_fps=500.0,
                min_presentation_fps=500.0,
                max_current_frame_millis=1.0,
                max_observed_frame_millis=2.0,
                max_frame_readbacks=0,
            ),
        )


class VulkanBackendLaunchContractTest(unittest.TestCase):
    def test_forces_one_authoritative_vulkan_backend_option(self) -> None:
        original = ["--username", "CodexSmoke", "--graphicsBackend", "opengl", "--demo"]

        normalized = run_mc_smoke.force_graphics_backend(original, "vulkan")

        self.assertEqual(
            ["--username", "CodexSmoke", "--demo", "--graphicsBackend", "vulkan"],
            normalized,
        )
        self.assertEqual(
            ["--username", "CodexSmoke", "--graphicsBackend", "opengl", "--demo"],
            original,
        )

    def test_rejects_missing_existing_backend_value(self) -> None:
        with self.assertRaisesRegex(ValueError, "missing its value"):
            run_mc_smoke.force_graphics_backend(["--graphicsBackend"], "vulkan")

    def test_rejects_non_vulkan_smoke_backend(self) -> None:
        with self.assertRaisesRegex(ValueError, "unsupported MCVulkanRT smoke graphics backend"):
            run_mc_smoke.force_graphics_backend([], "opengl")


class WorldWarmupBoundaryTest(unittest.TestCase):
    def test_menu_render_state_does_not_start_world_warmup(self) -> None:
        log_text = "\n".join(
            (
                "[12:00:00] rt render replacement pre-takeover deferred:",
                "[12:00:00] frameStateSeq=9, frameTarget=2560x1440, camera=(0,64,0)",
                "[12:00:00] gameLevelRender=0/0, frameRate{currentFps=10.3,currentFrameMillis=97.0}",
                "[12:00:01] gameLevelRender=1/1, frameRate{currentFps=1250.0,currentFrameMillis=0.8}",
                "[12:00:01] rt render replacement pre-takeover deferred:",
                "[12:00:01] gameLevelRender=8/8, frameRate{currentFps=1250.0,currentFrameMillis=0.8}",
                "[12:00:01] rt render replacement frame accepted:",
            )
        )

        world_index = run_mc_smoke.first_world_render_index(log_text)

        self.assertEqual(log_text.index("[12:00:01] gameLevelRender=1/1"), world_index)
        self.assertEqual(
            "",
            run_mc_smoke.fast_rt_warmup_smoke_reason(
                log_text,
                max_seconds=1.0,
                min_current_fps=500.0,
                max_current_frame_millis=1.0,
            ),
        )

    def test_incomplete_world_render_does_not_establish_boundary(self) -> None:
        log_text = "\n".join(
            (
                "[12:00:00] rt render replacement pre-takeover deferred:",
                "[12:00:00] gameLevelRender=0/7, frameStateSeq=12, frameTarget=2560x1440",
            )
        )

        self.assertEqual(-1, run_mc_smoke.first_world_render_index(log_text))
        self.assertEqual(
            "",
            run_mc_smoke.fast_rt_warmup_smoke_reason(
                log_text,
                max_seconds=1.0,
                min_current_fps=500.0,
                max_current_frame_millis=1.0,
            ),
        )

    def test_real_world_slow_frame_remains_a_failure(self) -> None:
        log_text = "\n".join(
            (
                "[12:00:00] rt render replacement pre-takeover deferred:",
                "[12:00:00] gameLevelRender=1/1, frameRate{currentFps=1250.0,currentFrameMillis=0.8}",
                "[12:00:00] gameLevelRender=8/8, frameRate{currentFps=20.0,currentFrameMillis=50.0}",
                "[12:00:00] rt render replacement frame accepted:",
            )
        )
        self.assertEqual(
            "rtWarmupCurrentFrameMillis=50.0>max=1.0",
            run_mc_smoke.fast_rt_warmup_smoke_reason(
                log_text,
                max_seconds=1.0,
                min_current_fps=500.0,
                max_current_frame_millis=1.0,
            ),
        )

    def test_rt_handoff_requires_complete_active_front_before_loading_hidden(self) -> None:
        ready_log = (
            "rt takeover telemetry: T_loading_hidden=850, T_rt_trace=120, "
            "T_first_present=820, T_first_complete_rt_frame=810, T_rt_active=820"
        )
        self.assertEqual("", run_mc_smoke.rt_takeover_handoff_smoke_reason(ready_log))
        self.assertTrue(run_mc_smoke.rt_takeover_handoff_telemetry_complete(ready_log))
        self.assertTrue(run_mc_smoke.rt_takeover_loading_hidden_observed(ready_log))

        stable_fps_log = (
            ready_log
            + ", T_stable_low_fps_sample=860, stableLowFps=10.1, stableLowFpsWindowFrames=8"
            + ", stableActiveFrameSamples=[10.1fps/99ms,10.2fps/98ms,10.3fps/97ms,10.4fps/96ms,10.5fps/95ms,10.6fps/94ms,10.7fps/93ms,10.8fps/92ms]"
        )
        self.assertEqual("", run_mc_smoke.rt_takeover_stable_fps_smoke_reason(stable_fps_log))
        self.assertTrue(run_mc_smoke.rt_takeover_stable_fps_sample_observed(stable_fps_log))
        self.assertEqual(
            "missingTakeoverFrameTraceSample=1",
            run_mc_smoke.rt_takeover_frame_trace_smoke_reason(stable_fps_log),
        )

        slow_fps_log = (
            ready_log
            + ", T_stable_low_fps_sample=860, stableLowFps=10.0, stableLowFpsWindowFrames=8"
            + ", stableActiveFrameSamples=[10.0fps/100ms,10.1fps/99ms,10.2fps/98ms,10.3fps/97ms,10.4fps/96ms,10.5fps/95ms,10.6fps/94ms,10.7fps/93ms]"
        )
        self.assertEqual(
            "stableLowFps=10.0<=10.0",
            run_mc_smoke.rt_takeover_stable_fps_smoke_reason(slow_fps_log),
        )

        late_active_log = (
            "rt takeover telemetry: T_loading_hidden=850, T_rt_trace=120, "
            "T_first_present=820, T_first_complete_rt_frame=810, T_rt_active=851"
        )
        self.assertEqual(
            "T_rt_activeAfterLoadingHidden=1ms",
            run_mc_smoke.rt_takeover_handoff_smoke_reason(late_active_log),
        )

        # Regression from the 2026-07-12 real-client flight recorder.  Do not
        # weaken the handoff gate merely because the renderer eventually gets
        # a complete frame: the player has already seen the loading screen go
        # away by this point.
        observed_late_handoff_log = (
            "rt takeover telemetry: T_loading_hidden=378, T_rt_trace=638, "
            "T_first_present=649, T_first_complete_rt_frame=649, T_rt_active=649, "
            "T_stable_low_fps_sample=944, stableLowFps=20.4, stableLowFpsWindowFrames=8, "
            "stableActiveFrameSamples=[20.4fps/49ms,20.4fps/49ms,20.4fps/49ms,20.4fps/49ms,"
            "20.4fps/49ms,20.4fps/49ms,20.4fps/49ms,20.4fps/49ms]"
        )
        self.assertEqual(
            "T_first_presentAfterLoadingHidden=271ms",
            run_mc_smoke.rt_takeover_handoff_smoke_reason(observed_late_handoff_log),
        )
        self.assertEqual("", run_mc_smoke.rt_takeover_stable_fps_smoke_reason(observed_late_handoff_log))

        missing_log = "rt takeover telemetry: T_loading_hidden=850, T_rt_trace=120"
        self.assertEqual(
            "missingTakeoverField=T_first_present",
            run_mc_smoke.rt_takeover_handoff_smoke_reason(missing_log),
        )
        self.assertTrue(run_mc_smoke.rt_takeover_loading_hidden_observed(missing_log))
        self.assertFalse(run_mc_smoke.rt_takeover_handoff_telemetry_complete(missing_log))
        self.assertFalse(run_mc_smoke.rt_takeover_stable_fps_sample_observed(missing_log))
        self.assertEqual(
            "missingStableLowFpsFields",
            run_mc_smoke.rt_takeover_stable_fps_smoke_reason(missing_log),
        )

    def test_rt_handoff_requires_correlated_active_frame_traces(self) -> None:
        telemetry = (
            "rt takeover telemetry: T_loading_hidden=850, T_rt_trace=120, "
            "T_first_present=820, T_first_complete_rt_frame=810, T_rt_active=820, "
            "T_stable_low_fps_sample=860, stableLowFps=10.1, stableLowFpsWindowFrames=8, "
            "stableActiveFrameSamples=[10.1fps/99ms,10.2fps/98ms,10.3fps/97ms,10.4fps/96ms,"
            "10.5fps/95ms,10.6fps/94ms,10.7fps/93ms,10.8fps/92ms]"
        )
        traces = "\n".join(
            "rt takeover frame trace: T=860ms, activeSample=" + str(sample)
            + ", fps=10.1, intervalMs=99, mc{seq=" + str(200 + sample)
            + ", totalUs=99000}, bridge{seq=" + str(200 + sample)
            + ", residentFlushUs=0}, native{totalUs=23}, rtRuntimeActivity{frameDispatches=1}, "
            + "dynamicGeneration{observedScene=41, activeBlas=7, activeTopology=5, activeGeometry=3, "
            + "residency={pending=0, queued=0, inactiveSlots=0, replacementSlots=0}, "
            + "boundTlas=7, boundTopology=5, boundGeometry=3, descriptor=9, "
            + "pipelineScene=41, dispatchedScene=41, completedScene=41}, presentation{blits=1}"
            for sample in range(1, 9)
        )
        self.assertEqual("", run_mc_smoke.rt_takeover_frame_trace_smoke_reason(traces + "\n" + telemetry))

        mismatched = traces.replace("bridge{seq=201", "bridge{seq=999", 1)
        self.assertEqual(
            "takeoverFrameSequenceMismatchSample=1:mc=201!=bridge=999",
            run_mc_smoke.rt_takeover_frame_trace_smoke_reason(mismatched + "\n" + telemetry),
        )

        missing_generation = traces.replace("dynamicGeneration{", "missingGeneration{", 1)
        self.assertEqual(
            "missingTakeoverFrameDynamicgenerationSample=1",
            run_mc_smoke.rt_takeover_frame_trace_smoke_reason(missing_generation + "\n" + telemetry),
        )

class ScreenshotSizeGateTest(unittest.TestCase):
    def test_exact_requested_dimensions_pass(self) -> None:
        self.assertEqual(
            "",
            run_mc_smoke.screenshot_dimension_reason(2560, 1440, 2560, 1440),
        )

    def test_wrong_capture_dimensions_fail(self) -> None:
        self.assertEqual(
            "requiredScreenshotSize=854x480!=expected=2560x1440",
            run_mc_smoke.screenshot_dimension_reason(854, 480, 2560, 1440),
        )


class HighFpsSmokeContractTest(unittest.TestCase):
    def test_global_forbidden_counter_keeps_absolute_positive_semantics(self) -> None:
        self.assertEqual(
            "vanillaFallback>0",
            run_mc_smoke.forbidden_smoke_reason("rt status: vanillaFallback=1"),
        )
        self.assertEqual(
            "",
            run_mc_smoke.forbidden_smoke_reason("rt status: vanillaFallback=0, visualHeldStaleBlits=0"),
        )

    @staticmethod
    def sustained_log(*extra_lines: str) -> str:
        return "\n".join((
            "rt render replacement frame accepted: "
            "failClosed=12, clearedFailClosed=12, vanillaFallback=0, visualHeldStaleBlits=0",
            *extra_lines,
            "hardwarePressure{heapMiB=512/1024/2048}",
            "geometryCachedSections=0",
            "frameRate{currentFps=20.0,lowFps=20.0,currentFrameMillis=50.0,maxFrameMillis=50.0}",
            "rtPresentation{fps=20.0}",
        ))

    @staticmethod
    def sustained_reason(log_text: str) -> str:
        return run_mc_smoke.sustained_visual_smoke_reason(
            log_text, 10.0, 10.0, 10.0, 100.0, 250.0, 4
        )

    def test_pre_takeover_fail_closed_total_remains_a_baseline(self) -> None:
        log_text = self.sustained_log(
            "rt runtime status: failClosed=12, clearedFailClosed=12, "
            "vanillaFallback=0, visualHeldStaleBlits=0"
        )

        self.assertEqual("", self.sustained_reason(log_text))

    def test_post_takeover_frame_lifecycle_fps_is_authoritative_fallback(self) -> None:
        log_text = "\n".join((
            "frame lifecycle end count=600, fpsCurrent=2.0, heapMiB=256/1024/2048",
            "rt render replacement frame accepted: "
            "failClosed=12, clearedFailClosed=12, vanillaFallback=0, visualHeldStaleBlits=0",
            "hardwarePressure{heapMiB=512/1024/2048}",
            "geometryCachedSections=0",
            "frame lifecycle end count=1200, fpsCurrent=96.5, heapMiB=768/1024/2048",
            "rtPresentation{fps=96.5}",
        ))

        self.assertEqual("", self.sustained_reason(log_text))

    def test_post_takeover_fail_closed_increment_fails(self) -> None:
        log_text = self.sustained_log(
            "rt runtime status: failClosed=13, clearedFailClosed=12, "
            "vanillaFallback=0, visualHeldStaleBlits=0"
        )

        self.assertEqual(
            "failClosed>0AfterRenderReplacementAccepted",
            self.sustained_reason(log_text),
        )

    def test_explicit_post_takeover_fail_closed_marker_fails(self) -> None:
        log_text = self.sustained_log("rt render replacement fail-closed: reason=test")

        self.assertEqual(
            "failClosedAfterRenderReplacementAccepted",
            self.sustained_reason(log_text),
        )

    def test_sustained_500_fps_gate_enables_benchmark_limit(self) -> None:
        self.assertEqual(600, run_mc_smoke.required_high_fps_smoke_limit(True, 500.0))

    def test_higher_sustained_gate_preserves_requested_floor(self) -> None:
        self.assertEqual(1441, run_mc_smoke.required_high_fps_smoke_limit(True, 1440.1))

    def test_non_benchmark_smoke_does_not_override_user_framerate(self) -> None:
        self.assertEqual(0, run_mc_smoke.required_high_fps_smoke_limit(True, 499.9))
        self.assertEqual(0, run_mc_smoke.required_high_fps_smoke_limit(False, 500.0))

    def test_sustained_gate_rejects_low_fps_below_hard_floor(self) -> None:
        log_text = "\n".join((
            "rt render replacement frame accepted:",
            "hardwarePressure{heapMiB=512/1024/2048}",
            "geometryCachedSections=0",
            "frameRate{currentFps=499.9,lowFps=0.7,currentFrameMillis=2.1,maxFrameMillis=1300.0}",
            "rtPresentation{fps=1400.0}",
        ))
        reason = run_mc_smoke.sustained_visual_smoke_reason(
            log_text,
            500.0,
            500.0,
            500.0,
            50.0,
            250.0,
            4,
        )
        self.assertEqual("currentFps=499.9<min=500.0", reason)

    def test_loading_low_fps_does_not_pollute_post_active_window(self) -> None:
        log_text = "\n".join((
            "frameRate{currentFps=0.7,lowFps=0.7,currentFrameMillis=1300.0,maxFrameMillis=1300.0}",
            "rt render replacement frame accepted:",
            "hardwarePressure{heapMiB=512/1024/2048}",
            "geometryCachedSections=0",
            "frameRate{currentFps=14.6,lowFps=0.7,currentFrameMillis=68.0,maxFrameMillis=1300.0}",
            "frameRate{currentFps=37.1,lowFps=0.7,currentFrameMillis=26.0,maxFrameMillis=1300.0}",
            "rtPresentation{fps=28.6}",
        ))
        self.assertEqual(
            "",
            run_mc_smoke.sustained_visual_smoke_reason(
                log_text,
                10.01,
                10.01,
                10.01,
                100.0,
                0.0,
                4,
            ),
        )

    def test_post_active_periodic_fps_drop_fails_low_fps_gate(self) -> None:
        log_text = "\n".join((
            "rt render replacement frame accepted:",
            "hardwarePressure{heapMiB=512/1024/2048}",
            "geometryCachedSections=0",
            "frameRate{currentFps=37.1,lowFps=0.7,currentFrameMillis=26.0,maxFrameMillis=1300.0}",
            "frameRate{currentFps=9.9,lowFps=0.7,currentFrameMillis=101.0,maxFrameMillis=1300.0}",
            "frameRate{currentFps=32.5,lowFps=0.7,currentFrameMillis=30.0,maxFrameMillis=1300.0}",
            "rtPresentation{fps=28.6}",
        ))
        self.assertEqual(
            "postActiveLowFps=9.9<min=10.01",
            run_mc_smoke.sustained_visual_smoke_reason(
                log_text,
                10.01,
                10.01,
                10.01,
                250.0,
                0.0,
                4,
            ),
        )

    def test_sustained_gate_rejects_retained_production_geometry(self) -> None:
        log_text = "\n".join((
            "rt render replacement frame accepted:",
            "hardwarePressure{heapMiB=512/1024/2048}",
            "geometryCachedSections=37",
            "frameRate{currentFps=20.0,currentFrameMillis=50.0,maxFrameMillis=50.0}",
            "rtPresentation{fps=20.0}",
        ))
        self.assertEqual(
            "productionGeometryCachedSections=37>0",
            run_mc_smoke.sustained_visual_smoke_reason(log_text, 10.01, 10.01, 10.01, 100.0, 250.0, 4),
        )

    def test_sustained_gate_rejects_heap_pressure_seen_anytime_after_active(self) -> None:
        log_text = "\n".join((
            "rt render replacement frame accepted:",
            "geometryCachedSections=0",
            "hardwarePressure{heapMiB=1900/2048/2048}",
            "hardwarePressure{heapMiB=800/2048/2048}",
            "frameRate{currentFps=20.0,currentFrameMillis=50.0,maxFrameMillis=50.0}",
            "rtPresentation{fps=20.0}",
        ))
        self.assertEqual(
            "postActiveHeapPressure=0.928>=max=0.900",
            run_mc_smoke.sustained_visual_smoke_reason(log_text, 10.01, 10.01, 10.01, 100.0, 250.0, 4),
        )


class DynamicViewSmokeContractTest(unittest.TestCase):
    def test_dynamic_view_is_opt_in_and_never_steals_manual_control_by_default(self) -> None:
        original_argv = sys.argv
        try:
            sys.argv = ["run_mc_smoke.py", "--version-dir", "C:/test-version"]
            defaults = run_mc_smoke.parse_args()
            self.assertFalse(defaults.smoke_dynamic_view)
            self.assertFalse(defaults.smoke_residency_traverse)
            sys.argv = [
                "run_mc_smoke.py",
                "--version-dir",
                "C:/test-version",
                "--smoke-dynamic-view",
            ]
            dynamic = run_mc_smoke.parse_args()
            self.assertTrue(dynamic.smoke_dynamic_view)
            self.assertFalse(dynamic.require_smoke_screenshot)
            sys.argv = [
                "run_mc_smoke.py",
                "--version-dir",
                "C:/test-version",
                "--no-smoke-dynamic-view",
            ]
            self.assertFalse(run_mc_smoke.parse_args().smoke_dynamic_view)
            sys.argv = [
                "run_mc_smoke.py",
                "--version-dir",
                "C:/test-version",
                "--smoke-residency-traverse",
            ]
            traversal = run_mc_smoke.parse_args()
            self.assertTrue(traversal.smoke_residency_traverse)
            self.assertFalse(traversal.smoke_dynamic_view)
            self.assertFalse(traversal.require_smoke_screenshot)
        finally:
            sys.argv = original_argv

    def test_dynamic_view_enforces_multiple_temporal_samples(self) -> None:
        args = type("Args", (), {"smoke_dynamic_view": True, "smoke_screenshot_capture_count": 1})()
        self.assertEqual(1, run_mc_smoke.dynamic_view_capture_count(args))

    def test_regular_screenshot_preserves_requested_capture_count(self) -> None:
        args = type("Args", (), {"smoke_dynamic_view": False, "smoke_screenshot_capture_count": 3})()
        self.assertEqual(3, run_mc_smoke.dynamic_view_capture_count(args))

    def test_residency_traversal_enforces_multiple_temporal_samples(self) -> None:
        args = type(
            "Args",
            (),
            {
                "smoke_dynamic_view": False,
                "smoke_residency_traverse": True,
                "smoke_screenshot_capture_count": 1,
            },
        )()
        self.assertEqual(1, run_mc_smoke.dynamic_view_capture_count(args))


class SmokeOptionsContractTest(unittest.TestCase):
    def test_smoke_temporarily_applies_and_restores_required_view_distance(self) -> None:
        with tempfile.TemporaryDirectory() as temporary_directory:
            version_dir = Path(temporary_directory)
            options_path = version_dir / "options.txt"
            original = "renderDistance:12\nfullscreen:true\n"
            options_path.write_text(original, encoding="utf-8")

            with run_mc_smoke.temporary_smoke_options(
                version_dir,
                max_fps=1200,
                disable_vsync=True,
                override_width=2560,
                override_height=1440,
                fullscreen=False,
                render_distance=run_mc_smoke.REQUIRED_RT_RENDER_DISTANCE_CHUNKS,
            ):
                current = options_path.read_text(encoding="utf-8")
                self.assertIn("renderDistance:32", current)
                self.assertIn("overrideWidth:2560", current)
                self.assertIn("overrideHeight:1440", current)
                self.assertIn("fullscreen:false", current)

            self.assertEqual(original, options_path.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
