"""Check a continuous water-motion capture for missing coverage and isolated luminance jumps."""

import argparse
from collections import deque
import json
import math
import sys


DEFAULT_JUMP_THRESHOLD = 0.05


def sequence_number(value):
    return type(value) is int and value >= 0


def unique_json_object(pairs):
    result = {}
    for name, value in pairs:
        if name in result:
            raise ValueError(f"duplicate JSON key {ascii(name)}")
        result[name] = value
    return result


def parse_probes(record):
    probes = record.get("probes")
    if not isinstance(probes, list) or not probes:
        raise ValueError("probes must be a nonempty array")
    result = {}
    for index, probe in enumerate(probes):
        target = probe.get("id") if isinstance(probe, dict) else None
        if not ((isinstance(target, str) and target.strip()) or type(target) is int):
            raise ValueError(f"probe_index={index}: id must be a nonempty string or integer")
        if target in result:
            raise ValueError(f"target={ascii(target)}: duplicate probe id")
        expected = probe.get("expectedVisible")
        visible = probe.get("visible")
        if type(expected) is not bool or type(visible) is not bool:
            raise ValueError(f"target={ascii(target)}: expectedVisible and visible must be booleans")
        luminance = probe.get("luminance")
        if luminance is None and not visible and "luminance" in probe:
            result[target] = expected, visible, None
            continue
        try:
            if type(luminance) in (int, float) and math.isfinite(luminance) and luminance >= 0:
                result[target] = expected, visible, float(luminance)
                continue
        except OverflowError:
            pass
        raise ValueError(f"target={ascii(target)}: luminance must be finite and nonnegative (null only when invisible)")
    return result


def check_frames(lines, threshold, report, first=None, last=None):
    history = deque(maxlen=3)
    targets = None
    next_sequence = first
    frame_count = window_count = issues = 0

    def issue(message):
        nonlocal issues
        issues += 1
        report(message)

    for line_number, raw in enumerate(lines, 1):
        try:
            record = json.loads(raw.decode("utf-8-sig" if line_number == 1 else "utf-8"),
                                object_pairs_hook=unique_json_object)
            sequence = record.get("sequence") if isinstance(record, dict) else None
            if not sequence_number(sequence):
                raise ValueError("sequence must be a nonnegative integer")
        except (ValueError, RecursionError) as error:
            expected = "" if next_sequence is None else f" expected_sequence={next_sequence}"
            issue(f"MALFORMED_FRAME line={line_number}{expected}: {error}")
            history.clear()
            continue

        if next_sequence is not None and sequence < next_sequence:
            issue(f"OUT_OF_ORDER_FRAME line={line_number} sequence={sequence} expected_sequence={next_sequence}")
            history.clear()
            continue
        if last is not None and sequence > last:
            issue(f"OUT_OF_RANGE_FRAME line={line_number} sequence={sequence} last_sequence={last}")
            history.clear()
            continue
        if next_sequence is not None and sequence > next_sequence:
            issue(f"MISSING_FRAME first_sequence={next_sequence} last_sequence={sequence - 1} next_seen={sequence}")
            history.clear()
        next_sequence = sequence + 1

        try:
            probes = parse_probes(record)
        except ValueError as error:
            issue(f"MALFORMED_FRAME line={line_number} sequence={sequence}: {error}")
            history.clear()
            continue

        if targets is None:
            targets = probes.keys()
        if probes.keys() != targets:
            for target in targets:
                if target not in probes:
                    issue(f"MISSING_PROBE line={line_number} sequence={sequence} target={ascii(target)}")
            for target in probes:
                if target not in targets:
                    issue(f"UNEXPECTED_PROBE line={line_number} sequence={sequence} target={ascii(target)}")
            history.clear()
            continue

        frame_count += 1
        samples = {}
        for target, (expected, visible, luminance) in probes.items():
            if expected and not visible:
                issue(f"MISSING_COVERAGE line={line_number} sequence={sequence} target={ascii(target)} "
                      "expectedVisible=true visible=false")
            if expected and visible:
                samples[target] = luminance
        history.append((sequence, samples))
        if len(history) < 3:
            continue

        (_, previous), (middle_sequence, middle), (_, following) = history
        for target, value in middle.items():
            if target not in previous or target not in following:
                continue
            window_count += 1
            before, after = previous[target], following[target]
            incoming, outgoing = value - before, after - value
            # A smooth change can be fast. An isolated excursion must reverse on the next frame.
            if ((incoming >= threshold and outgoing <= -threshold)
                    or (incoming <= -threshold and outgoing >= threshold)):
                issue(f"LUMINANCE_JUMP sequence={middle_sequence} target={ascii(target)} "
                      f"previous={before:g} current={value:g} next={after:g} "
                      f"incoming={incoming:g} outgoing={outgoing:g} threshold={threshold:g}")

    if last is not None and next_sequence is not None and next_sequence <= last:
        issue(f"MISSING_FRAME first_sequence={next_sequence} last_sequence={last} next_seen=EOF")
    if not window_count and not issues:
        issue("INSUFFICIENT_SAMPLES: need three consecutive expected-visible and visible samples for a target")
    report(f"WATER_MOTION_{'FAIL' if issues else 'PASS'} frames={frame_count} "
           f"target_windows={window_count} issues={issues} threshold={threshold:g}")
    return 1 if issues else 0


def self_test():
    import unittest

    def probe(luminance, *, target="pool", expected=True, visible=True):
        return dict(id=target, expectedVisible=expected, visible=visible, luminance=luminance)

    def frame(sequence, *probes):
        return dict(sequence=sequence, probes=probes)

    class WaterMotionTest(unittest.TestCase):
        def check(self, records, *, threshold=DEFAULT_JUMP_THRESHOLD, failure=None, **bounds):
            lines = (record if isinstance(record, bytes) else json.dumps(record).encode("utf-8")
                     for record in records)
            messages = []
            status = check_frames(lines, threshold, messages.append, **bounds)
            self.assertEqual(status, int(failure is not None), messages)
            if failure is not None:
                self.assertIn(failure, "\n".join(messages))
            return messages

        def motion(self, *values):
            return [frame(index, probe(value)) for index, value in enumerate(values, 40)]

        def test_peak_and_trough_are_attributed_to_middle_frame(self):
            for values in ((0.25, 0.8, 0.27), (0.8, 0.25, 0.79)):
                with self.subTest(values=values):
                    messages = self.check(self.motion(*values), failure="LUMINANCE_JUMP sequence=41 target='pool'")
                    self.assertIn("threshold=0.05", messages[0])

        def test_only_the_isolated_target_is_reported(self):
            records = [frame(seq, *probes) for seq, probes in (
                (1, [probe(1.0), probe(1.2, target=7)]),
                (2, [probe(1.4, target=7), probe(2.0)]),
                (3, [probe(1.1), probe(1.6, target=7)]),
            )]
            messages = self.check(records, failure="LUMINANCE_JUMP sequence=2 target='pool'")
            self.assertEqual(len(messages), 2)

        def test_smooth_change_and_a_step_that_holds(self):
            self.check(self.motion(0.1, 0.4, 0.8, 1.3))
            self.check(self.motion(1.3, 0.8, 0.4, 0.1))
            self.check(self.motion(0.1, 0.1, 0.7, 0.7, 0.7))
            self.check(self.motion(0.4, 0.43, 0.4))

        def test_threshold_is_configurable_and_inclusive(self):
            values = self.motion(0.25, 0.375, 0.25)
            self.check(values, threshold=0.125, failure="threshold=0.125")
            self.check(values, threshold=0.126)

        def test_expected_visible_target_cannot_disappear(self):
            self.check([frame(4, probe(0.1)), frame(5, probe(None, visible=False)), frame(6, probe(0.1))],
                       failure="MISSING_COVERAGE line=2 sequence=5 target='pool'")

        def test_disocclusion_breaks_only_that_targets_window(self):
            records = [frame(index, sample, probe(1, target="shore")) for index, sample in enumerate((
                probe(0.2), probe(0.9), probe(None, expected=False, visible=False),
                probe(0.9), probe(0.2), probe(0.2),
            ))]
            messages = self.check(records)
            self.assertIn("target_windows=5", messages[-1])

        def test_missing_and_out_of_order_frames_break_history(self):
            for sequence, failure in ((44, "MISSING_FRAME first_sequence=42 last_sequence=43"),
                                      (41, "OUT_OF_ORDER_FRAME line=3 sequence=41 expected_sequence=42")):
                with self.subTest(sequence=sequence):
                    messages = self.check([*self.motion(0.2, 0.9), frame(sequence, probe(0.2))], failure=failure)
                    self.assertFalse(any(message.startswith("LUMINANCE_JUMP") for message in messages))

        def test_bounds_detect_missing_boundary_frames(self):
            messages = self.check(self.motion(0.1, 0.2, 0.3), first=39, last=44,
                                  failure="first_sequence=39 last_sequence=39 next_seen=40")
            self.assertIn("MISSING_FRAME first_sequence=43 last_sequence=44 next_seen=EOF", messages)
            self.check(self.motion(0.1, 0.2, 0.3), first=40, last=41, failure="OUT_OF_RANGE_FRAME")

        def test_malformed_line_resets_temporal_comparison(self):
            records = [*self.motion(0.2, 0.9), b'{"sequence":42,"sequence":41}', frame(42, probe(0.2))]
            messages = self.check(records, failure="MALFORMED_FRAME line=3 expected_sequence=42: duplicate JSON key")
            self.assertFalse(any(message.startswith("LUMINANCE_JUMP") for message in messages))

        def test_malformed_lines_and_probe_fields(self):
            bad_probe = (probe(None), probe(-0.1), probe(float("nan")), probe(float("inf")),
                         probe(True), probe(0.1, expected=1), probe(0.1, visible="true"),
                         dict(id="pool", expectedVisible=True, visible=False))
            for sample in bad_probe:
                with self.subTest(sample=sample):
                    self.check([frame(40, sample)], failure="MALFORMED_FRAME line=1 sequence=40: target='pool'")
            for record in (b"{bad json", b"\xff", b"", frame(True, probe(0.1)), frame(1.0, probe(0.1))):
                with self.subTest(record=record):
                    self.check([frame(39, probe(0.1)), record], failure="MALFORMED_FRAME line=2 expected_sequence=40")

        def test_missing_unexpected_and_duplicate_probe_ids(self):
            records = [frame(1, probe(0.1), probe(0.2, target="shore")),
                       frame(2, probe(0.1), probe(0.2, target="wrong"))]
            messages = self.check(records, failure="MISSING_PROBE line=2 sequence=2 target='shore'")
            self.assertIn("UNEXPECTED_PROBE line=2 sequence=2 target='wrong'", messages)
            self.check([frame(1, probe(0.1), probe(0.2))], failure="duplicate probe id")

        def test_capture_cannot_pass_without_comparable_frames(self):
            self.check([], failure="INSUFFICIENT_SAMPLES")
            self.check(self.motion(0.1, 0.1), failure="INSUFFICIENT_SAMPLES")
            self.check([frame(i, probe(None, expected=False, visible=False)) for i in range(4)],
                       failure="INSUFFICIENT_SAMPLES")

    suite = unittest.defaultTestLoader.loadTestsFromTestCase(WaterMotionTest)
    return 0 if unittest.TextTestRunner(verbosity=2).run(suite).wasSuccessful() else 1


def main():
    parser = argparse.ArgumentParser(
        description=__doc__,
        epilog="Use one UTF-8 JSON object per frame: sequence (consecutive integer) and probes "
               "([{id, expectedVisible, visible, luminance}]). Keep target IDs fixed across frames. "
               "Use expectedVisible=false for intentional occlusion/disocclusion; an invisible target may "
               "have null luminance. Exit 0 on pass, 1 on capture failure, 2 on usage or I/O errors.",
    )
    parser.add_argument("capture", nargs="?", help="JSONL path or '-' for stdin")
    parser.add_argument("--jump-threshold", type=float, default=DEFAULT_JUMP_THRESHOLD,
                        help="minimum absolute reversal on both sides, in linear luminance (default: %(default)s)")
    parser.add_argument("--first-sequence", type=int, help="expected first sequence, inclusive")
    parser.add_argument("--last-sequence", type=int, help="expected last sequence, inclusive")
    parser.add_argument("--self-test", action="store_true", help="run offline tests without a capture")
    args = parser.parse_args()
    if args.self_test:
        if args.capture is not None:
            parser.error("--self-test does not take a capture")
        return self_test()
    if args.capture is None:
        parser.error("supply a capture path, '-' or --self-test")
    if not (math.isfinite(args.jump_threshold) and args.jump_threshold > 0):
        parser.error("--jump-threshold must be finite and greater than zero")
    first, last = args.first_sequence, args.last_sequence
    if any(bound is not None and not sequence_number(bound) for bound in (first, last)):
        parser.error("sequence bounds must be nonnegative")
    if first is not None and last is not None and first > last:
        parser.error("--first-sequence cannot exceed --last-sequence")

    try:
        if args.capture == "-":
            return check_frames(sys.stdin.buffer, args.jump_threshold, print, first, last)
        with open(args.capture, "rb") as capture:
            return check_frames(capture, args.jump_threshold, print, first, last)
    except OSError as error:
        print(f"WATER_MOTION_IO_ERROR: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
