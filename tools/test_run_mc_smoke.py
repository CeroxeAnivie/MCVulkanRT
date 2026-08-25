from __future__ import annotations

import argparse
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import run_mc_smoke


RELAY = (
    "[12:00:00] [Render thread/INFO] terminal submission relay active from first mixin hit; "
    "borrowedBytesCopied=0, gpuCowBytes=0, deferredBorrow=0, backgroundBorrowConsumer=0\n"
    "[12:00:01] [Render thread/INFO] terminal capture: submissions=256, passes=120, draws=900, "
    "direct=800, multi=90, indirect=10, resourceCreates=30, resourceWrites=50, binds=600, presents=20, "
    "borrowedBytes=1000, rejected=0, copied=0, cow=0, deferred=0, background=0, stateChecks=0"
)

SEMANTIC = (
    "\n[12:00:01] [Render thread/INFO] semantic stream: submissions=256, directDraws=800, "
    "indirectPackets=10, indirectDraws=100, bindings=600, renderTargetWrites=20, resourcesLive=30, "
    "resourcesRegistered=40, resourcesClosed=10, pipelines=5, borrowedWrites=50, borrowedBytes=1000, "
    "promotedWrites=50, promotedChanges=45, promotedUnchanged=5, sourceBytesCopied=1000, ownedBytes=2000, "
    "history=0, deferred=0, transientLive=0, preparedPipelines=5, replayCommands=900, "
    "replayFingerprint=42, replayResources=30, replayDynamicPending=0\n"
    "[12:00:01] [Render thread/INFO] semantic owned pages: fullKnown=10, partialKnown=2\n"
    "[12:00:01] [Render thread/INFO] SEMANTIC_CHAIN coverage sequence=1 checks=900 known=900 unknown=0 "
    "requiredBytes=0 producedRanges=40 invalidatedRanges=2 validation=ordered-replay\n"
    "[12:00:01] [Render thread/INFO] G2 semantic package sealed sequence=1 complete=true "
    "events=900 baselineEvents=10 submissions=1 rejections=0 uniquePayloads=30 capturedPayloadReferences=30"
)

TAKEOVER = (
    "\n[12:00:02] [Render thread/INFO] RendererAPI runtime active preset=builtin provider=example captureAttached=true\n"
    "[12:00:03] [Render thread/INFO] RendererAPI RT frame accepted sequence=7 trace=8 composition=9 consumer=10\n"
    "[12:00:04] [Render thread/INFO] RendererAPI RT frame visible consumerSequence=10 commandSequence=11"
)


class GateEvidenceTest(unittest.TestCase):
    def test_one_click_parser_does_not_require_machine_paths(self) -> None:
        parsed = run_mc_smoke.parse_args([])
        self.assertIsNone(parsed.version_dir)
        self.assertEqual(parsed.gate_stage, "g2")

    def test_only_three_public_gates_exist(self) -> None:
        self.assertEqual(run_mc_smoke.GATES, ("g1", "g2", "g3"))
        parsed = run_mc_smoke.parse_args(["--version-dir", "D:/game", "--gate-stage", "g3"])
        self.assertEqual(parsed.gate_stage, "g3")
        with self.assertRaises(SystemExit):
            run_mc_smoke.parse_args(["--version-dir", "D:/game", "--gate-stage", "g4"])

    def test_g2_observation_mode_is_explicit_and_never_enables_g3(self) -> None:
        normal = run_mc_smoke.parse_args(["--version-dir", "D:/game", "--gate-stage", "g2"])
        observed = run_mc_smoke.parse_args([
            "--version-dir", "D:/game", "--gate-stage", "g2", "--high-observation",
        ])
        self.assertFalse(normal.high_observation)
        self.assertTrue(observed.high_observation)
        self.assertNotEqual(normal.gate_stage, "g3")
        self.assertNotEqual(observed.gate_stage, "g3")

    def test_g1_accepts_only_zero_copy_terminal_relay(self) -> None:
        self.assertEqual(run_mc_smoke.relay_reason(RELAY), "")
        self.assertEqual(run_mc_smoke.smoke_reason("g1", RELAY, _Audit(), _Jfr()), "")

    def test_g1_rejects_hidden_copy_or_borrow_escape(self) -> None:
        self.assertEqual(
            run_mc_smoke.relay_reason(RELAY.replace("copied=0", "copied=1")),
            "terminalCaptureInvariantViolation:copied=1",
        )
        self.assertEqual(
            run_mc_smoke.relay_reason(RELAY.replace("deferredBorrow=0", "deferredBorrow=1")),
            "terminalRelayOwnershipInvariantMissing",
        )

    def test_g2_requires_semantics_but_g1_does_not(self) -> None:
        self.assertEqual(run_mc_smoke.smoke_reason("g1", RELAY, _Audit(), _Jfr()), "")
        self.assertEqual(run_mc_smoke.smoke_reason("g2", RELAY, _Audit(), _Jfr()), "semanticStreamAggregateMissing")
        self.assertEqual(run_mc_smoke.smoke_reason("g2", RELAY + SEMANTIC, _Audit(), _Jfr()), "")

    def test_ordinary_g2_requires_aggregate_but_not_package_seal(self) -> None:
        package_line = next(line for line in SEMANTIC.splitlines()
                            if "G2 semantic package sealed" in line)
        package_only = RELAY.splitlines()[0] + "\n" + package_line
        self.assertEqual(run_mc_smoke.semantic_reason(package_only, require_aggregate=False), "")
        self.assertEqual(run_mc_smoke.semantic_reason(package_only), "semanticStreamAggregateMissing")
        ordinary_log = RELAY + "\n".join(line for line in SEMANTIC.splitlines()
                                            if "G2 semantic package sealed" not in line)
        self.assertEqual(run_mc_smoke.smoke_reason("g2", ordinary_log, _Audit(), _Jfr()), "")

    def test_ordinary_g2_does_not_require_high_observation_terminal_logging(self) -> None:
        relay_marker_only = RELAY.splitlines()[0]
        self.assertEqual(run_mc_smoke.smoke_reason(
            "g2", relay_marker_only + SEMANTIC, _Audit(), _Jfr(), high_observation=False), "")
        self.assertEqual(run_mc_smoke.smoke_reason(
            "g2", relay_marker_only + SEMANTIC, _Audit(), _Jfr(), high_observation=True),
            "terminalCaptureAggregateMissing")
        self.assertEqual(run_mc_smoke.smoke_reason(
            "g1", relay_marker_only, _Audit(), _Jfr()), "terminalCaptureAggregateMissing")

    def test_g2_rejects_history_or_deferred_semantics(self) -> None:
        self.assertEqual(
            run_mc_smoke.semantic_reason((RELAY + SEMANTIC).replace("history=0", "history=1")),
            "semanticStreamRetainsUnconsumedHistory",
        )

    def test_terminal_semantic_aggregate_allows_closed_resources_only(self) -> None:
        terminal = SEMANTIC.replace("resourcesLive=30", "resourcesLive=0").replace(
            "resourcesClosed=10", "resourcesClosed=40")
        terminal = terminal.replace("replayDynamicPending=0", "replayDynamicPending=0, terminal=true")
        self.assertEqual(run_mc_smoke.semantic_reason(RELAY + terminal), "")
        still_open = terminal.replace("resourcesClosed=40", "resourcesClosed=39")
        self.assertEqual(run_mc_smoke.semantic_reason(RELAY + still_open),
                         "semanticTerminalResourcesRemainOpen")
        non_terminal_zero = SEMANTIC.replace("resourcesLive=30", "resourcesLive=0")
        self.assertEqual(run_mc_smoke.semantic_reason(RELAY + non_terminal_zero),
                         "semanticStreamHasNoResources")

    def test_g2_rejects_incomplete_sealed_package_even_with_healthy_aggregates(self) -> None:
        failed_package = SEMANTIC.replace("complete=true", "complete=false").replace(
            "rejections=0", "rejections=17")
        log = RELAY + failed_package
        self.assertEqual(run_mc_smoke.semantic_reason(log), "semanticPackageIncomplete")

    def test_g2_rejects_missing_package_proof(self) -> None:
        self.assertEqual(run_mc_smoke.semantic_reason(RELAY + SEMANTIC.replace(
            "\n[12:00:01] [Render thread/INFO] G2 semantic package sealed", "")),
                         "semanticPackageSealMissing")

    def test_semantic_parser_accepts_real_boolean_dynamic_pending(self) -> None:
        boolean_log = (RELAY + SEMANTIC).replace("replayDynamicPending=0", "replayDynamicPending=false")
        self.assertEqual(run_mc_smoke.semantic_reason(boolean_log), "")

    def test_high_observation_requires_checks_replay_and_trace(self) -> None:
        observed = (RELAY + SEMANTIC).replace("stateChecks=0", "stateChecks=100")
        self.assertEqual(
            run_mc_smoke.high_observation_reason(observed, _Trace()),
            "",
        )
        self.assertEqual(
            run_mc_smoke.high_observation_reason(RELAY + SEMANTIC, _Trace()),
            "highObservationBindingChecksMissing",
        )
        self.assertEqual(
            run_mc_smoke.semantic_reason((RELAY + SEMANTIC).replace("replayDynamicPending=0", "replayDynamicPending=1")),
            "semanticStreamRetainsUnconsumedHistory",
        )

    def test_high_observation_rejects_missing_or_unknown_coverage(self) -> None:
        observed = (RELAY + SEMANTIC).replace("stateChecks=0", "stateChecks=100")
        missing = observed.replace(
            "[12:00:01] [Render thread/INFO] SEMANTIC_CHAIN coverage sequence=1 checks=900 known=900 unknown=0 "
            "requiredBytes=0 producedRanges=40 invalidatedRanges=2 validation=ordered-replay\n", "")
        self.assertEqual(run_mc_smoke.high_observation_reason(missing, _Trace()),
                         "highObservationCoverageEvidenceMissing")
        unknown = observed.replace("known=900 unknown=0", "known=899 unknown=1").replace("requiredBytes=0", "requiredBytes=4")
        self.assertEqual(run_mc_smoke.high_observation_reason(unknown, _Trace()),
                         "highObservationCoverageUnknownRange")

    def test_g3_requires_accepted_and_visible_host_evidence(self) -> None:
        complete = RELAY + SEMANTIC + TAKEOVER
        self.assertEqual(run_mc_smoke.smoke_reason("g3", complete, _Audit(), _Jfr()), "")
        self.assertEqual(run_mc_smoke.takeover_reason(RELAY + SEMANTIC + TAKEOVER.rsplit("\n", 1)[0]),
                         "rendererApiFrameNotVisible")
        self.assertEqual(run_mc_smoke.takeover_reason(RELAY + SEMANTIC + TAKEOVER.replace("RT frame accepted", "RT frame rejected")),
                         "rendererApiFrameNotAccepted")

    def test_g3_rejects_post_acceptance_presentation_failure(self) -> None:
        self.assertEqual(
            run_mc_smoke.takeover_reason(RELAY + SEMANTIC + TAKEOVER + "\nRendererAPI RT frame not presented: failure"),
            "rendererApiPresentationFailure",
        )

    def test_opengl_is_the_only_smoke_backend(self) -> None:
        arguments = ["--graphicsBackend", "vulkan", "--foo", "bar", "--graphicsBackend", "opengl"]
        self.assertEqual(run_mc_smoke.force_opengl_backend(arguments), ["--foo", "bar", "--graphicsBackend", "opengl"])

    def test_fixed_timeout_heap_and_resolution(self) -> None:
        valid = argparse.Namespace(timeout=40.0, max_heap="5G", width="2560", height="1440",
                                  smoke_max_fps=0, runtime_audit_interval=5.0)
        run_mc_smoke.validate_arguments(valid)
        invalid = argparse.Namespace(**{**vars(valid), "timeout": 41.0})
        with self.assertRaises(SystemExit):
            run_mc_smoke.validate_arguments(invalid)
        self.assertEqual(run_mc_smoke.smoke_heap_bytes("5G"), 5 * 1024 ** 3)

    def test_world_entry_requires_server_login_and_join(self) -> None:
        log = "Starting integrated minecraft server\nCodexSmoke[local] logged in with entity id 1\nCodexSmoke joined the game"
        self.assertEqual(run_mc_smoke.world_entry_reason(log, "CodexSmoke"), "")
        self.assertEqual(run_mc_smoke.world_entry_reason("Starting integrated minecraft server", "CodexSmoke"),
                         "noManagedPlayerLogin")

    def test_options_are_rewritten_without_duplicate_keys(self) -> None:
        text = "maxFps:120\nmaxFps:60\nenableVsync:true\n"
        result = run_mc_smoke.upsert_options(text, {"maxFps": "260", "enableVsync": "false"})
        self.assertEqual(result, "maxFps:260\nenableVsync:false\n")


class _Audit:
    def evidence_reason(self) -> str:
        return ""


class _Jfr:
    def is_file(self) -> bool:
        return True

    def stat(self):
        return type("Stat", (), {"st_size": 1})()


class _Trace(_Jfr):
    def is_file(self) -> bool:
        return True


if __name__ == "__main__":
    unittest.main()
