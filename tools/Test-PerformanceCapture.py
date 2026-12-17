"""Tests for the offline capture report."""
from contextlib import closing
import datetime as dt
from importlib import import_module
from pathlib import Path
import sqlite3
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

report = import_module("Report-PerformanceCapture")


def frame(early, display, offered=45, submit=(20, 100)):
    return dict(waitStart=early[0], waitEnd=early[1], displayWaitStart=display[0],
                displayWaitEnd=display[1], outputOffered=offered, submitStart=submit[0], submitEnd=submit[1])


class LightingFrameTests(unittest.TestCase):
    def test_whole_frame_gate_requires_all_six_metrics(self):
        base = report.frame_metrics([10_000_000] * 20 + [100_000_000])
        at_limit = {key: base[key] * .7 for _, key, _ in report.FRAME_LATENCY_METRICS}
        self.assertTrue(report.frame_latency_gate(at_limit, base)["passed"])
        for label, key, _ in report.FRAME_LATENCY_METRICS:
            with self.subTest(metric=key):
                candidate = at_limit | {key: at_limit[key] + 1e-9}
                gate = report.frame_latency_gate(candidate, base)
                self.assertFalse(gate["passed"])
                self.assertEqual([row["metric"] for row in gate["rows"] if not row["passed"]], [label])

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


class CpuFrameDiagnosticsTests(unittest.TestCase):
    def test_tail_join_keeps_nested_waits_and_checks_thread_and_sequence(self):
        frames = [{"frame": "0", "monotonic_ns": "101000000"}, {"frame": "1", "monotonic_ns": "201000000"}]
        first = dict(cpuStart=2_000_000, cpuEnd=100_000_000, sequence=41, threadId=3)
        slow = dict(cpuStart=103_000_000, cpuEnd=200_000_000, sequence=42, threadId=3,
                    submitStart=120_000_000, submitEnd=150_000_000, fenceStart=121_000_000, fenceEnd=149_000_000,
                    presentStart=151_000_000, presentEnd=195_000_000, swapStart=153_000_000, swapEnd=193_000_000,
                    acquireStart=104_000_000)
        upload = dict(startNs=108_000_000, endNs=118_000_000, operation="gl-update", slot=1, success=True, threadId=3)
        # GPU timestamps have a separate clock. Join these by sequence, never by time.
        gpu = {41: dict(gpuStart=800_000_000, gpuAfterSubmit=801_000_000, gpuEnd=826_000_000)}
        joined = report.cpu_frame_diagnostics(frames, [100_000_000] * 2, [first, slow],
                                             [upload, dict(upload, threadId=4)], {}, gpu, limit=2)
        row = joined['tail'][1]
        self.assertEqual(joined['matchedFrames'], 2)
        self.assertEqual(joined['incomplete'], {'acquire': 1})
        self.assertEqual(row['phasesMs'], dict(submit=30, fence=28, present=44, swap=40))
        self.assertEqual(row['previousSequence'], 41)
        self.assertIsNone(row['glGpuMs'])
        self.assertEqual(row['previousGlGpuAfterSubmitMs'], 25)
        self.assertEqual(row['dryUploads'], [dict(operation="gl-update", slot=1, success=True, ms=10, offsetMs=5)])

    def test_does_not_assign_a_duplicate_or_out_of_window_event(self):
        frame_rows = [{"frame": "0", "monotonic_ns": "100"}, {"frame": "1", "monotonic_ns": "200"}]
        a = dict(cpuStart=10, cpuEnd=20, sequence=41, threadId=3)
        joined = report.cpu_frame_diagnostics(frame_rows, [100, 100], [a, a, dict(a, cpuEnd=201)], [], {}, {})
        self.assertEqual(joined['ambiguousFrames'], 1)
        self.assertEqual(joined['unmatchedSamples'], 1)
        self.assertEqual([row['matches'] for row in joined['tail']], [2, 0])
        self.assertFalse(report.cpu_frame_diagnostics(frame_rows, [100, 100], [], [], {}, {})['available'])

    def test_native_gpu_scopes_exclude_incomplete_rows(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / 'gpu-stages.csv'
            path.write_text('status,sequence,name,queue,duration_ms\n# clock is relative\n'
                            'incomplete,42,Discarded,graphics,\ncomplete,42,Copy,graphics,2\n'
                            'complete,42,Dispatch,compute,56\n', encoding='utf-8')
            self.assertEqual(report.native_gpu_by_sequence(path), {42: [
                dict(name='Dispatch', queue='compute', ms=56), dict(name='Copy', queue='graphics', ms=2)]})


class VtuneWindowTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.capture = Path(temp.name)
        self.database = self.capture / "vtune-hotspots" / "sqlite-db" / "dicer.db"
        self.database.parent.mkdir(parents=True)
        self.summary = self.capture / "vtune-hotspots.stdout.log"
        self.summary.write_text("""Elapsed Time: 10.000s
    CPU Time: 0.100s
    Paused Time: 0s
    Collection start time: 00:00:00 04/12/2026 UTC
    Collection stop time: 00:00:10 04/12/2026 UTC
    Collector Type: User-mode sampling and tracing
""", encoding="utf-8")
        self.progress = self.capture / "vtune-hotspots.stderr.log"
        self.progress.write_text("vtune: Executing actions 100 % done  \n", encoding="utf-8")
        self.csv = self.capture / "vtune-route-hotspots.csv"
        self.start = dt.datetime(2026, 12, 4, tzinfo=dt.timezone.utc)
        self.status = {"vtuneStatus": "failed", "vtuneExitCode": -1073741819, "vtuneTargetPid": 1234}

        origin = 1 << 60
        ticks = report.VTUNE_DICER_TICKS_PER_SECOND
        with closing(sqlite3.connect(self.database)) as db, db:
            db.executescript("""
                CREATE TABLE dd_context_value(key, value);
                CREATE TABLE global_elapsed_time_data(start_tsc, end_tsc);
                CREATE TABLE cpu_data(start_tsc, end_tsc, duration, count, attr);
                CREATE TABLE dd_sample(callsite);
                CREATE TABLE dd_callsite(bottom_user_cs, type_cs, code_loc);
                CREATE TABLE dd_code_location(func_range);
                CREATE TABLE dd_function_range(func_inst);
                CREATE TABLE dd_function_instance(function, mod_seg);
                CREATE TABLE dd_function(name, type);
                CREATE TABLE dd_module_segment(mod_file);
                CREATE TABLE dd_module_file(bin_name);
                CREATE TABLE dd_function_type(name);
                INSERT INTO dd_sample VALUES (NULL);
            """)
            db.executemany("INSERT INTO dd_context_value VALUES (?, ?)", [
                ("__internal@internalSchemaMinor@version", 9), ("__internal@schemaMinor@version", 272),
                ("appRunsCount", 1), ("calleeAttributionMode", "topSystem"), ("loopAttributionMode", "function"),
                ("scPids", "1234"), ("collectionStartTsc", origin),
            ])
            db.execute("INSERT INTO global_elapsed_time_data VALUES (?, ?)", (origin, origin + 10 * ticks))
            db.executemany("INSERT INTO cpu_data VALUES (?, ?, ?, 1, 1)", [
                (origin + second * ticks, origin + second * ticks + ticks // 100, ticks // 100)
                for second in range(10)
            ])

    def window(self, begin=2, end=8, **kwargs):
        return report.vtune_window(self.capture, "unused", self.start + dt.timedelta(seconds=begin),
                                   self.start + dt.timedelta(seconds=end), 10, self.status, **kwargs)

    def assert_unavailable(self, result, reason):
        self.assertFalse(result["valid"])
        self.assertEqual(result["collectorStatus"], self.status["vtuneStatus"])
        self.assertEqual(result["collectorExitCode"], self.status["vtuneExitCode"])
        self.assertIn(str(self.status["vtuneExitCode"]), result["reason"])
        self.assertIn(reason, result["reason"])
        self.assertNotIn("sampleCount", result)
        self.assertFalse(self.csv.exists())

    def test_recovers_guarded_slice_without_clearing_collector_failure(self):
        result = self.window()
        self.assertTrue(result["valid"], result)
        self.assertEqual(result["collectorStatus"], "failed")
        self.assertEqual(result["collectorExitCode"], -1073741819)
        self.assertIn("recovered", result["collectorWarning"])
        self.assertEqual(result["coverageStatus"], "covered")
        self.assertEqual((result["reportStartOffsetSeconds"], result["reportEndOffsetSeconds"]), (3, 7))
        self.assertEqual(result["sampleCount"], 4)
        self.assertAlmostEqual(result["totalCpuSeconds"], .04)
        self.assertEqual(report.read_csv(self.csv), result["hotspots"])

    def test_completed_collector_still_exports(self):
        self.status.update(vtuneStatus="completed", vtuneExitCode=0)
        self.progress.unlink()
        result = self.window()
        self.assertTrue(result["valid"], result)
        self.assertNotIn("collectorWarning", result)

    def test_rejects_other_failure_and_unfinished_finalization(self):
        self.status["vtuneExitCode"] = 1
        self.assert_unavailable(self.window(), "status=failed")
        self.status["vtuneExitCode"] = -1073741819
        self.progress.write_text("vtune: Executing actions 75 % Generating a report\n", encoding="utf-8")
        self.assert_unavailable(self.window(), "completion were not logged")

    def test_rejects_missing_database_or_wrong_pid(self):
        self.status["vtuneTargetPid"] = 4321
        self.assert_unavailable(self.window(), "target PID differs")
        self.database.unlink()
        self.assert_unavailable(self.window(), "database is missing")

    def test_rejects_partial_window_even_with_samples(self):
        for begin, end in ((-.25, 8), (2, 10.25)):
            with self.subTest(begin=begin, end=end):
                result = self.window(begin, end)
                self.assert_unavailable(result, "did not cover")
                self.assertEqual(result["coverageStatus"], "partial")
        self.assert_unavailable(self.window(end=8.5), "does not bracket")

    def test_rejects_database_with_missing_cpu_data_inside_window(self):
        with closing(sqlite3.connect(self.database)) as db, db:
            db.execute("DELETE FROM cpu_data WHERE rowid = 5")
        self.assert_unavailable(self.window(), "CPU time does not match collection summary")

    def test_rejects_paused_sampling(self):
        text = self.summary.read_text(encoding="utf-8").replace("Paused Time: 0s", "Paused Time: 0.200s")
        self.summary.write_text(text, encoding="utf-8")
        self.assert_unavailable(self.window(), "does not confirm uninterrupted sampling")


if __name__ == "__main__":
    unittest.main()
