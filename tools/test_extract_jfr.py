from __future__ import annotations

import argparse
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))

import extract_jfr


class ExtractJfrTest(unittest.TestCase):
    def test_newest_file_uses_mtime_then_name(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            older = root / "mcvulkanrt-smoke-1.jfr"
            newer = root / "mcvulkanrt-smoke-2.jfr"
            older.write_bytes(b"old")
            newer.write_bytes(b"new")
            older.touch()
            newer.touch()
            self.assertEqual(extract_jfr.newest_file(root, "*.jfr"), newer)

    def test_summary_command_uses_log_and_bounds_top(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            java = root / "java.exe"
            jfr = root / "capture.jfr"
            log = root / "latest.log"
            for path in (java, jfr, log):
                path.write_bytes(b"x")
            args = argparse.Namespace(
                jfr=jfr,
                log=log,
                version_dir=root,
                mode="summary",
                top=17,
                zone="Asia/Shanghai",
                active_start=None,
                java=java,
                cache_dir=root / "cache",
                output=None,
                refresh=False,
                print_path=False,
            )
            request = extract_jfr.resolve_request(args)
            command = extract_jfr.analyzer_command(request, root, "summary")
            self.assertIn("--log", command)
            self.assertIn("17", command)
            self.assertEqual(command[-2:], ["--zone", "Asia/Shanghai"])

    def test_matching_cache_avoids_analyzer_process(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            tools = root / "tools"
            tools.mkdir()
            java = root / "java.exe"
            jfr = root / "capture.jfr"
            log = root / "latest.log"
            for path in (java, jfr, log):
                path.write_bytes(b"x")
            (tools / "AnalyzeSmokeJfr.java").write_text("class X {}", encoding="utf-8")
            request = extract_jfr.ExtractionRequest(
                jfr=jfr,
                log=log,
                modes=("summary",),
                java=java,
                top=20,
                zone=None,
                active_start=None,
                cache_dir=root / "cache",
                refresh=False,
            )
            report_path = request.cache_dir / f"{jfr.stem}-{extract_jfr.cache_key(request, tools)}.txt"
            extract_jfr.atomic_write(report_path, "cached\n")
            with mock.patch.object(extract_jfr, "run_analyzer") as analyzer:
                actual_path, report, cache_hit = extract_jfr.extract(request, tools)
            analyzer.assert_not_called()
            self.assertEqual(actual_path, report_path)
            self.assertEqual(report, "cached\n")
            self.assertTrue(cache_hit)

    def test_atomic_write_replaces_complete_utf8_report(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            report = Path(temporary) / "report.txt"
            extract_jfr.atomic_write(report, "旧内容\n")
            extract_jfr.atomic_write(report, "新内容\n")
            self.assertEqual(report.read_text(encoding="utf-8"), "新内容\n")
            self.assertEqual(list(report.parent.glob(".*.tmp")), [])


if __name__ == "__main__":
    unittest.main()
