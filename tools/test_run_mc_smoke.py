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
    "\n[12:00:01] [Render thread/INFO] G2 semantic aggregate submitted=256 published=256 queued=0 "
    "dropped=0 workerFailures=0 latestComplete=true\n"
    "[12:00:01] [Render thread/INFO] G2 semantic package sealed package=1 submit=1 world=true complete=true "
    "submissions=1 rejections=0 events=900 auditValid=true auditEvents=900 sampledBytes=64 failure=null"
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

    def test_real_g3_gate_requires_separate_capture_and_preflight_phases(self) -> None:
        invalid_capture = run_mc_smoke.parse_args(["--gate-stage", "g3", "--capture-only"])
        with self.assertRaises(SystemExit):
            run_mc_smoke.validate_arguments(invalid_capture)
        invalid_stage = run_mc_smoke.parse_args(["--gate-stage", "g2", "--preflight-publication", "x.package"])
        with self.assertRaises(SystemExit):
            run_mc_smoke.validate_arguments(invalid_stage)
        invalid_overlap = run_mc_smoke.parse_args(["--gate-stage", "g3", "--high-observation", "--capture-only",
                                                   "--preflight-publication", "x.package"])
        with self.assertRaises(SystemExit):
            run_mc_smoke.validate_arguments(invalid_overlap)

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
        self.assertEqual(run_mc_smoke.smoke_reason("g2", RELAY, _Audit(), _Jfr()), "semanticAggregateMissing")
        self.assertEqual(run_mc_smoke.smoke_reason("g2", RELAY + SEMANTIC, _Audit(), _Jfr()), "")

    def test_ordinary_g2_requires_aggregate_but_not_package_seal(self) -> None:
        package_line = next(line for line in SEMANTIC.splitlines()
                            if "G2 semantic package sealed" in line)
        package_only = RELAY.splitlines()[0] + "\n" + package_line
        self.assertEqual(run_mc_smoke.semantic_reason(package_only, require_aggregate=False), "")
        self.assertEqual(run_mc_smoke.semantic_reason(package_only), "semanticAggregateMissing")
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

    def test_g2_rejects_worker_failure(self) -> None:
        self.assertEqual(
            run_mc_smoke.semantic_reason((RELAY + SEMANTIC).replace("workerFailures=0", "workerFailures=1"),
                                         require_package=False),
            "semanticAggregateWorkerFailure:count=1",
        )

    def test_semantic_aggregate_rejects_queue_loss_or_worker_failure(self) -> None:
        dropped = SEMANTIC.replace("dropped=0", "dropped=1")
        self.assertEqual(run_mc_smoke.semantic_reason(RELAY + dropped, require_package=False),
                         "semanticAggregateQueueOverflow:dropped=1")
        failed = SEMANTIC.replace("workerFailures=0", "workerFailures=1")
        self.assertEqual(run_mc_smoke.semantic_reason(RELAY + failed, require_package=False),
                         "semanticAggregateWorkerFailure:count=1")

    def test_g2_rejects_incomplete_sealed_package_even_with_healthy_aggregates(self) -> None:
        failed_package = SEMANTIC.replace("complete=true", "complete=false").replace("rejections=0", "rejections=17")
        log = RELAY + failed_package
        self.assertEqual(run_mc_smoke.semantic_reason(log), "semanticPackageIncomplete")

    def test_g2_ignores_rejected_startup_package_but_requires_complete_world_package(self) -> None:
        startup = SEMANTIC.replace("world=true complete=true", "world=false complete=false") \
                .replace("rejections=0", "rejections=13") \
                .replace("auditValid=true", "auditValid=false")
        self.assertEqual(run_mc_smoke.semantic_reason(RELAY + startup + SEMANTIC), "")
        self.assertEqual(run_mc_smoke.semantic_reason(RELAY + startup), "semanticWorldPackageMissing")

    def test_g2_rejects_missing_package_proof(self) -> None:
        self.assertEqual(run_mc_smoke.semantic_reason(RELAY + SEMANTIC.replace(
            "\n[12:00:01] [Render thread/INFO] G2 semantic package sealed", "")),
                         "semanticPackageSealMissing")

    def test_semantic_parser_accepts_real_boolean_audit_field(self) -> None:
        boolean_log = (RELAY + SEMANTIC).replace("auditValid=true", "auditValid=true")
        self.assertEqual(run_mc_smoke.semantic_reason(boolean_log), "")

    def test_high_observation_requires_checks_and_package_audit(self) -> None:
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
            run_mc_smoke.semantic_reason((RELAY + SEMANTIC).replace("auditValid=true", "auditValid=false")),
            "semanticPackageAuditMissing",
        )

    def test_high_observation_rejects_incomplete_or_missing_package_audit(self) -> None:
        observed = (RELAY + SEMANTIC).replace("stateChecks=0", "stateChecks=100")
        missing = observed.replace("G2 semantic package sealed", "G2 semantic package missing")
        self.assertEqual(run_mc_smoke.high_observation_reason(missing, _Trace()),
                         "highObservationPackageEvidenceMissing")
        unknown = observed.replace("auditValid=true", "auditValid=false")
        self.assertEqual(run_mc_smoke.high_observation_reason(unknown, _Trace()),
                         "highObservationPackageAuditMissing")

    def test_g3_requires_accepted_and_visible_host_evidence(self) -> None:
        complete = RELAY + SEMANTIC + TAKEOVER
        self.assertEqual(run_mc_smoke.smoke_reason("g3", complete, _Audit(), _Jfr()), "")
        self.assertEqual(run_mc_smoke.takeover_reason(RELAY + SEMANTIC + TAKEOVER.rsplit("\n", 1)[0]),
                         "rendererApiFrameNotVisible")
        self.assertEqual(run_mc_smoke.takeover_reason(RELAY + SEMANTIC + TAKEOVER.replace("RT frame accepted", "RT frame rejected")),
                         "rendererApiFrameNotAccepted")

    def test_g3_accepts_generic_graphics_execution_evidence(self) -> None:
        graphics = RELAY + SEMANTIC + TAKEOVER.replace(
            "RendererAPI RT frame accepted", "RendererAPI graphics frame accepted")
        self.assertEqual(run_mc_smoke.takeover_reason(graphics), "")

    def test_g3_early_failure_stop_is_disabled(self) -> None:
        failures = "\n".join("G3 package execution failed closed: reason" for _ in range(11))
        self.assertEqual(run_mc_smoke.g3_early_failure_reason("g3", failures), "")
        self.assertEqual(run_mc_smoke.g3_early_failure_reason("g2", failures), "")
        self.assertEqual(run_mc_smoke.g3_early_failure_reason("g3", "\n".join(
            "G3 package execution failed closed: reason" for _ in range(10))), "")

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
