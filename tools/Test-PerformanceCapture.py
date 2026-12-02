"""Synthetic lighting frame timings for the offline capture report."""
import datetime as dt
from importlib import import_module
from pathlib import Path
import unittest
from unittest.mock import patch

report = import_module("Report-PerformanceCapture")


def frame(early, display, offered=45, submit=(20, 100)):
    return dict(waitStart=early[0], waitEnd=early[1], displayWaitStart=display[0],
                displayWaitEnd=display[1], outputOffered=offered, submitStart=submit[0], submitEnd=submit[1])


class LightingFrameTests(unittest.TestCase):
    def test_timing_gate_uses_unrounded_intervals(self):
        at_limits = report.frame_metrics([10_000_000] * 20 + [16_670_000])
        self.assertTrue(at_limits['passesTimingLimits'])
        self.assertEqual(at_limits['over10ms'], 1)
        self.assertEqual(at_limits['over16_67ms'], 0)
        maximum_fails = report.frame_metrics([10_000_000] * 20 + [16_670_001])
        self.assertFalse(maximum_fails['passesTimingLimits'])
        self.assertEqual(maximum_fails['over16_67ms'], 1)
        self.assertAlmostEqual(maximum_fails['overBudgetMs'], .000001)
        p95_fails = report.frame_metrics([10_000_001] * 20)
        self.assertFalse(p95_fails['passesTimingLimits'])
        self.assertEqual(p95_fails['over10ms'], 20)
        interpolated = report.frame_metrics([10_000_000] * 19 + [16_670_000])
        self.assertAlmostEqual(interpolated['p95Ms'], 10.3335)
        self.assertFalse(interpolated['passesTimingLimits'])

    def test_wait_union_and_output_lead(self):
        for early, display, union, inside, covered in (
            ((10, 50), (80, 110), 70, 50, 30),  # gap between waits
            ((10, 65), (50, 80), 70, 60, 20),   # partial overlap
            ((50, 60), (10, 80), 70, 60, 20),   # containment, reversed order
            ((10, 50), (50, 70), 60, 50, 30),   # touching endpoints
            ((10, 20), (100, 110), 20, 0, 55),  # touching submit only
            ((45, 45), (80, 80), 0, 0, 55),     # measured zero
        ):
            with self.subTest(early=early, display=display):
                # Absolute nanoTime stamps need not be exactly representable as doubles.
                stamps = {k: (1 << 55) + v for k, v in frame(early, display).items()}
                ns = report.lighting_frame_ns(stamps)
                self.assertEqual(ns["Render wait"], early[1] - early[0])
                self.assertEqual(ns["Display commit wait"], display[1] - display[0])
                self.assertEqual(ns["Render and display wait union"], union)
                self.assertEqual(ns["Native submit inside wait union"], inside)
                self.assertEqual(ns["Native submit after output offer"], 55)
                self.assertEqual(ns["Post-offer submit outside waits"], covered)

    def test_offer_at_submit_edges_and_outside(self):
        for offered, lead, covered in [(10, 80, 30), (20, 80, 30), (100, 0, 0), (105, 0, 0)]:
            with self.subTest(offered=offered):
                ns = report.lighting_frame_ns(frame((10, 50), (80, 110), offered))
                self.assertEqual(ns["Native submit after output offer"], lead)
                self.assertEqual(ns["Post-offer submit outside waits"], covered)

    def test_legacy_and_synchronous(self):
        legacy = dict(waitStart=10, waitEnd=50, submitStart=20, submitEnd=100)
        for values in [legacy, frame((10, 50), (0, 0), offered=0)]:
            ns = report.lighting_frame_ns(values)
            self.assertEqual(ns["Native submit inside render wait"], 30)
            self.assertEqual(ns["Native submit inside wait union"], 30)
            self.assertNotIn("Display commit wait", ns)
            self.assertNotIn("Native submit after output offer", ns)

    def test_unset_missing_and_reversed_display_end(self):
        for end in (0, None, 79):
            values = frame((10, 50), (80, end))
            if end is None:
                del values["displayWaitEnd"]
            ns = report.lighting_frame_ns(values)
            self.assertEqual(ns["Native submit after output offer"], 55)
            self.assertEqual(ns["Native submit inside render wait"], 30)
            self.assertNotIn("Display commit wait", ns)
            self.assertNotIn("Native submit inside wait union", ns)
            self.assertNotIn("Post-offer submit outside waits", ns)

    def test_window_field_counts_and_per_frame_aggregation(self):
        start = dt.datetime(2026, 12, 1, tzinfo=dt.timezone.utc)
        end = start + dt.timedelta(seconds=1)
        def event(stamps, stamp=start, presented=True):
            return {"type": report.LIGHTING_EVENT, "values": dict(stamps, startTime=stamp.isoformat(), presented=presented)}

        legacy = dict(waitStart=10, waitEnd=50, submitStart=20, submitEnd=100)
        scheduled = frame((10, 50), (80, 110))
        synchronous = frame((10, 50), (0, 0), offered=0)
        events = [event(legacy), event(scheduled), event(synchronous), event(scheduled, end),
                  event(scheduled, presented=False)]
        with patch.object(report, "exported_jfr_events", return_value=events):
            result = report.jfr_metrics(Path(__file__), None, None, start, end)
        self.assertEqual(result["lightingPresentedFrames"], 3)
        for field in ("outputOffered", "displayWaitStart", "displayWaitEnd"):
            self.assertEqual(result["lightingTimestampFrames"][field], {"present": 2, "nonzero": 1})
        metrics = result["framePathMs"]
        self.assertEqual(metrics["Display commit wait"], {"frames": 1, "mean": 30 / 1e6, "p95": 30 / 1e6})
        overlap = metrics["Native submit inside wait union"]
        self.assertEqual(overlap["frames"], 3)
        self.assertAlmostEqual(overlap["mean"] * 1e6, (30 + 50 + 30) / 3)
        self.assertEqual(overlap["p95"], 50 / 1e6)


if __name__ == "__main__":
    unittest.main()
