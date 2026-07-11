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
            "frameRate{currentFps=1400.0,lowFps=999.9,currentFrameMillis=0.7,maxFrameMillis=0.9}",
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
        self.assertEqual("lowFps=999.9<min=1000.0", reason)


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
