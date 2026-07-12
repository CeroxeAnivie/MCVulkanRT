from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import run_mc_smoke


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
                min_current_fps=1000.0,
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
                min_current_fps=1000.0,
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
                min_current_fps=1000.0,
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
            + "pendingBuild=false, boundTlas=7, boundTopology=5, boundGeometry=3, descriptor=9, "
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
    def test_sustained_1000_fps_gate_enables_benchmark_limit(self) -> None:
        self.assertEqual(1200, run_mc_smoke.required_high_fps_smoke_limit(True, 1000.0))

    def test_higher_sustained_gate_preserves_requested_floor(self) -> None:
        self.assertEqual(1441, run_mc_smoke.required_high_fps_smoke_limit(True, 1440.1))

    def test_non_benchmark_smoke_does_not_override_user_framerate(self) -> None:
        self.assertEqual(0, run_mc_smoke.required_high_fps_smoke_limit(True, 999.9))
        self.assertEqual(0, run_mc_smoke.required_high_fps_smoke_limit(False, 1000.0))

    def test_sustained_gate_rejects_low_fps_below_hard_floor(self) -> None:
        log_text = "\n".join((
            "rt render replacement frame accepted:",
            "hardwarePressure{heapMiB=512/1024/2048}",
            "geometryCachedSections=0",
            "frameRate{currentFps=999.9,lowFps=0.7,currentFrameMillis=1.1,maxFrameMillis=1300.0}",
            "rtPresentation{fps=1400.0}",
        ))
        reason = run_mc_smoke.sustained_visual_smoke_reason(
            log_text,
            1000.0,
            1000.0,
            1000.0,
            50.0,
            250.0,
            4,
        )
        self.assertEqual("currentFps=999.9<min=1000.0", reason)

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
    def test_dynamic_view_enforces_multiple_temporal_samples(self) -> None:
        args = type("Args", (), {"smoke_dynamic_view": True, "smoke_screenshot_capture_count": 1})()
        self.assertEqual(6, run_mc_smoke.dynamic_view_capture_count(args))

    def test_regular_screenshot_preserves_requested_capture_count(self) -> None:
        args = type("Args", (), {"smoke_dynamic_view": False, "smoke_screenshot_capture_count": 3})()
        self.assertEqual(3, run_mc_smoke.dynamic_view_capture_count(args))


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
