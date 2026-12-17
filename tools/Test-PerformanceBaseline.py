"""Tests for best-valid performance baseline selection."""

import importlib.util
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
spec = importlib.util.spec_from_file_location("promote_performance_baseline", TOOLS / "promote_performance_baseline.py")
baseline = importlib.util.module_from_spec(spec)
spec.loader.exec_module(baseline)


class BaselineSelectionTests(unittest.TestCase):
    def test_best_geometric_score_wins_across_six_metrics(self):
        metrics = [key for key, _ in baseline.METRICS]
        anchor = dict.fromkeys(metrics, 100.0)
        better_tail = dict.fromkeys(metrics, 90.0)
        worse_median = dict.fromkeys(metrics, 120.0)
        runs = [
            dict(run="a", values=better_tail, frames=100),
            dict(run="b", values=worse_median, frames=100),
        ]
        _, best, _ = baseline.choose(runs, Path("absent.json"))
        self.assertEqual(best["run"], "a")

    def test_previous_best_survives_when_source_capture_is_gone(self):
        keys = [key for key, _ in baseline.METRICS]
        old = dict.fromkeys(keys, 70.0)
        worse = dict.fromkeys(keys, 90.0)
        with TemporaryDirectory() as directory:
            pointer = Path(directory) / "baseline.json"
            baseline.write_json(pointer, {
                "schema": 1,
                "anchor": dict.fromkeys(keys, 100.0),
                "best": {"run": "archived-best", "score": .7, "frames": 200, "metrics": old},
            })
            runs = [dict(run="current", values=worse, frames=100)]
            _, best, _ = baseline.choose(runs, pointer)
            self.assertEqual(best["run"], "archived-best")
            self.assertEqual(best["values"], old)

    def test_maximum_frame_improvement_has_double_weight(self):
        keys = [key for key, _ in baseline.METRICS]
        old = dict.fromkeys(keys, 100.0)
        max_better = dict(old, maxMs=70.0)
        ordinary_better = dict(old, p50Ms=70.0)
        self.assertLess(baseline.score(max_better, old), baseline.score(ordinary_better, old))


if __name__ == "__main__":
    unittest.main()
