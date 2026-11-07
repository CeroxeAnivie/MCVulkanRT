"""Small CPU-only fixtures for the diagnostic CSV consumer; no renderer/JVM/GPU."""
import contextlib
import csv
import importlib.util
import io
import pathlib
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
SPEC = importlib.util.spec_from_file_location('rtxpt_diagnostic_analysis',
                                             pathlib.Path(__file__).with_name('Analyze-RtxptDiagnostics.py'))
ANALYSIS = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(ANALYSIS)

JAVA = ['frame', 'stage', 'inclusive_ns', 'self_ns', 'calls']
NATIVE = ['session', 'source', 'sequence', 'revision', 'thread', 'stage', 'flags',
          'scope_id', 'root_scope_id', 'wall_inclusive_ns', 'wall_self_ns']
SUBMIT = ['session', 'sequence', 'revision', 'inclusive_ns', 'scope_id', 'failed',
          'cancelled', 'truncated', 'entered_native_frame']
GPU = ['session', 'sequence', 'revision', 'queue', 'native_frame', 'event', 'parent',
       'name', 'inclusive_ms', 'begin_tick', 'end_tick', 'frequency']
STATUS = ['session', 'poll', 'gpu_pending', 'gpu_dropped', 'active_scopes']


class AnalysisTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = pathlib.Path(self.temp.name)
        self.log = self.root / 'client.log'
        self.log.write_text('MCVULKANRT_PERF_BEGIN: label=creative-flight, costFrame=10\n'
                            'MCVULKANRT_PERF_END: label=creative-flight, costFrame=20\n'
                            'MCVULKANRT_PERF_WINDOW: label=creative-flight, first=6, last=9\n', encoding='utf-8')
        self.java = [[11, 'FRAME', 20_000_000, 5_000_000, 1]]
        self.native = [self.native_row(7)]
        self.submits = [self.submit_row(7)]
        self.gpu = [self.gpu_row(7, 'NativeLightingFrameFull', 4, 0),
                    self.gpu_row(7, 'NativeLightingDispatch', 1, 1)]
        self.write_fixtures()

    @staticmethod
    def native_row(sequence, flags=0, source='rolling', root=70):
        return [1, source, sequence, 2, 100, 'FRAME', flags, 71, root, 5_000_000, 5_000_000]

    @staticmethod
    def submit_row(sequence, failed='false', cancelled='false', truncated='false', entered='true', scope=70):
        return [1, sequence, 2, 8_000_000, scope, failed, cancelled, truncated, entered]

    @staticmethod
    def gpu_row(sequence, name, elapsed, event, queue='graphics', native_frame=22):
        return [1, sequence, 2, queue, native_frame, event, -1, name, elapsed, 1000,
                1000+elapsed*1000, 1_000_000]

    def write(self, name, header, rows):
        with (self.root / name).open('w', encoding='utf-8', newline='') as output:
            writer = csv.writer(output, lineterminator='\n')
            writer.writerow(header)
            writer.writerows(rows)

    def write_fixtures(self):
        self.write('cpu-stages.csv', JAVA, self.java)
        self.write('rtxpt-native-cpu.csv', NATIVE, self.native)
        self.write('rtxpt-submits.csv', SUBMIT, self.submits)
        self.write('rtxpt-native-gpu.csv', GPU, self.gpu)
        self.write('rtxpt-native-status.csv', STATUS, [[1, 1, 2, 3, 1]])

    def run_analysis(self, **kwargs):
        output = self.root / 'report.md'
        with contextlib.redirect_stdout(io.StringIO()):
            result = ANALYSIS.analyze(self.root, self.log, output, **kwargs)
        return result, output.read_text(encoding='utf-8')

    def test_current_schema_and_noncontiguous_retained_sequences(self):
        result, report = self.run_analysis()
        phase = result['phases']['creative-flight']
        self.assertEqual(1, phase['native_frames'])
        self.assertEqual('current-entered-native-frame', result['schemas']['rtxpt-submits.csv'])
        self.assertEqual(25, phase['gpu']['graphics']['scopes']['NativeLightingDispatch']['reference_share_percent'])
        self.assertEqual(2, result['status']['sessions']['1']['latest']['gpu_pending'])
        self.assertIn('not GPU busy time', report)

    def test_legacy_is_explicit_and_uses_old_frame_scope(self):
        self.write('rtxpt-submits.csv', ['session', 'submission', 'revision', 'inclusive_ns', 'rendered'],
                   [[1, 7, 2, 8_000_000, 'true']])
        header = [h.replace('wall_inclusive_ns', 'inclusive_ns').replace('wall_self_ns', 'self_ns') for h in NATIVE]
        self.write('rtxpt-native-cpu.csv', header, self.native)
        self.write('rtxpt-native-gpu.csv', GPU, [self.gpu_row(7, 'Frame', 4, 0)])
        result, report = self.run_analysis()
        self.assertEqual('legacy-rendered', result['schemas']['rtxpt-submits.csv'])
        self.assertEqual({'Frame': 1}, result['phases']['creative-flight']['gpu']['graphics']['reference_names'])
        self.assertIn('distinct input contracts', report)

    def test_mixed_submit_columns_are_rejected(self):
        self.write('rtxpt-submits.csv', SUBMIT + ['rendered'], [self.submits[0] + ['true']])
        with self.assertRaisesRegex(ValueError, 'unambiguous'):
            self.run_analysis()

    def test_ambiguous_wall_columns_are_rejected(self):
        for extra in (['inclusive_ns', 'self_ns'], ['inclusive_ns'], ['self_ns']):
            with self.subTest(extra=extra):
                self.write('rtxpt-native-cpu.csv', NATIVE + extra,
                           [self.native[0] + [5_000_000]*len(extra)])
                with self.assertRaisesRegex(ValueError, 'ambiguous'):
                    self.run_analysis()
        legacy = [h.replace('wall_inclusive_ns', 'inclusive_ns').replace('wall_self_ns', 'self_ns')
                  for h in NATIVE]
        for extra in (['wall_inclusive_ns'], ['wall_self_ns']):
            with self.subTest(extra=extra):
                self.write('rtxpt-native-cpu.csv', legacy + extra, [self.native[0] + [5_000_000]])
                with self.assertRaisesRegex(ValueError, 'ambiguous'):
                    self.run_analysis()

    def test_entered_frame_does_not_override_failure(self):
        self.submits.append(self.submit_row(8, failed='true'))
        self.native.append(self.native_row(8))
        self.gpu.append(self.gpu_row(8, 'NativeLightingFrameFull', 999, 0, native_frame=23))
        self.write_fixtures()
        result, _ = self.run_analysis()
        phase = result['phases']['creative-flight']
        self.assertEqual(1, phase['native_frames'])
        self.assertEqual(1, phase['excluded']['submission_failed'])
        self.assertEqual(1, phase['excluded']['gpu_without_completed_frame'])
        self.assertEqual(3, phase['gpu_records'])
        self.assertEqual(2, phase['matched_gpu_records'])
        self.assertEqual(4, phase['gpu']['graphics']['scopes']['NativeLightingFrameFull']['mean_ms'])

    def test_truncated_cancelled_and_no_frame_submissions_are_excluded(self):
        self.submits += [self.submit_row(8, truncated='true'), self.submit_row(9, cancelled='true', entered='false')]
        self.write_fixtures()
        result, _ = self.run_analysis()
        counts = result['phases']['creative-flight']['excluded']
        self.assertEqual(1, counts['submission_truncated'])
        self.assertEqual(1, counts['submission_cancelled'])
        self.assertEqual(1, counts['submission_did_not_enter_native_frame'])

    def test_incomplete_native_scope_cannot_supply_frame(self):
        for flags in (2, 256, 512, 1024):
            with self.subTest(flags=flags):
                self.write('rtxpt-native-cpu.csv', NATIVE, [self.native_row(7, flags)])
                result, _ = self.run_analysis()
                phase = result['phases']['creative-flight']
                self.assertEqual(0, phase['native_frames'])
                self.assertEqual({}, phase['gpu'])
                self.assertEqual(1, phase['excluded']['submissions_without_completed_frame'])

    def test_root_mismatch_and_ambiguous_attempts_are_not_guessed(self):
        self.write('rtxpt-native-cpu.csv', NATIVE, [self.native_row(7, root=99)])
        result, _ = self.run_analysis()
        self.assertEqual(1, result['phases']['creative-flight']['excluded']['native_root_mismatch'])
        self.write('rtxpt-native-cpu.csv', NATIVE, self.native)
        self.write('rtxpt-submits.csv', SUBMIT, self.submits + [self.submit_row(7, failed='true', scope=99)])
        result, _ = self.run_analysis()
        self.assertEqual(2, result['phases']['creative-flight']['excluded']['ambiguous_submission_attempts'])
        self.assertEqual({}, result['phases']['creative-flight']['gpu'])

    def test_unknown_new_scope_has_no_invented_reference(self):
        self.write('rtxpt-native-gpu.csv', GPU, [self.gpu_row(7, 'BridgeQueueBoundary', 3, 0)])
        result, report = self.run_analysis()
        values = result['phases']['creative-flight']['gpu']['graphics']['scopes']['BridgeQueueBoundary']
        self.assertIsNone(values['reference_share_percent'])
        self.assertEqual(3, values['mean_ms'])
        self.assertIn('unavailable', report)

    def test_queues_have_independent_denominators(self):
        self.gpu += [self.gpu_row(7, 'Frame', 10, 0, queue='compute'),
                     self.gpu_row(7, 'ComputePass', 5, 1, queue='compute')]
        self.write_fixtures()
        result, _ = self.run_analysis()
        queues = result['phases']['creative-flight']['gpu']
        self.assertEqual(50, queues['compute']['scopes']['ComputePass']['reference_share_percent'])
        self.assertEqual(25, queues['graphics']['scopes']['NativeLightingDispatch']['reference_share_percent'])

    def test_invalid_unterminated_tail_requires_explicit_opt_in_and_is_disclosed(self):
        path = self.root / 'cpu-stages.csv'
        with path.open('a', encoding='utf-8') as output:
            output.write('12,FRAME,123')
        with self.assertRaisesRegex(ValueError, 'expected 5 columns'):
            self.run_analysis()
        result, report = self.run_analysis(allow_truncated_tail=True)
        self.assertEqual(1, len(result['excluded_tails']))
        self.assertIn('cpu-stages.csv:3', result['excluded_tails'][0]['location'])
        self.assertIn('expected 5 columns', report)

    def test_middle_and_newline_terminated_bad_rows_always_fail(self):
        for suffix in ('12,FRAME,123\n', '12,FRAME,123\n13,FRAME,1,1,1\n'):
            self.write('cpu-stages.csv', JAVA, self.java)
            with (self.root / 'cpu-stages.csv').open('a', encoding='utf-8') as output:
                output.write(suffix)
            with self.assertRaisesRegex(ValueError, 'expected 5 columns'):
                self.run_analysis(allow_truncated_tail=True)

    def test_rotation_is_numeric_and_schema_changes_fail(self):
        for suffix, frame in [('.10', 1), ('.2', 2), ('.1', 3), ('', 4)]:
            self.write('cpu-stages.csv' + suffix, JAVA, [[frame, 'FRAME', 1, 1, 1]])
        reader = ANALYSIS.CsvEvidence()
        self.assertEqual([1, 2, 3, 4], [r['frame'] for r in reader.rows(self.root, 'cpu-stages.csv', 'java')])
        self.write('rtxpt-submits.csv.1', ['session', 'submission', 'revision', 'inclusive_ns', 'rendered'],
                   [[1, 7, 2, 1, 'true']])
        with self.assertRaisesRegex(ValueError, 'mix schemas'):
            self.run_analysis()

    def test_invalid_gpu_numbers_and_ticks_fail(self):
        for value in ('nan', 'inf', '-1', 'wrong', 3):
            row = self.gpu[0].copy(); row[8] = value
            self.write('rtxpt-native-gpu.csv', GPU, [row])
            with self.subTest(value=value), self.assertRaises(ValueError):
                self.run_analysis()

    def test_multiple_sessions_and_incomplete_phase_fail_closed(self):
        row = self.submits[0].copy(); row[0] = 2
        self.write('rtxpt-submits.csv', SUBMIT, [row])
        with self.assertRaisesRegex(ValueError, 'exactly one session'):
            self.run_analysis()
        self.write('rtxpt-submits.csv', SUBMIT, self.submits)
        self.log.write_text('MCVULKANRT_PERF_BEGIN: label=creative-flight, costFrame=10\n', encoding='utf-8')
        with self.assertRaisesRegex(ValueError, 'END marker'):
            self.run_analysis()

    def test_optional_gpu_and_status_are_explicitly_unavailable(self):
        (self.root / 'rtxpt-native-gpu.csv').unlink()
        (self.root / 'rtxpt-native-status.csv').unlink()
        result, _ = self.run_analysis()
        self.assertFalse(result['gpu_available'])
        self.assertEqual(0, result['records']['gpu'])
        self.assertFalse(result['status']['available'])
        self.assertEqual({}, result['phases']['creative-flight']['gpu'])


if __name__ == '__main__':
    unittest.main()
