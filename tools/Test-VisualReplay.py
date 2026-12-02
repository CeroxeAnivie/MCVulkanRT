"""Small deterministic tests for the visual replay comparator."""

from copy import deepcopy
from importlib import import_module
from pathlib import Path
import tempfile
import unittest

import numpy as np


import visual_replay as replay

compare = import_module('Compare-VisualReplay')


class VisualReplayTests(unittest.TestCase):
    def test_prominence_ignores_constant_motion(self):
        self.assertEqual(compare.prominence(np.array([10]), np.array([20]), np.array([30])).tolist(), [0])

    def test_prominence_finds_one_frame_bright_and_dark_events(self):
        self.assertEqual(compare.prominence(np.array([10, 30]), np.array([30, 10]), np.array([10, 30])).tolist(), [20, -20])

    def test_screen_grid_is_inside_requested_region(self):
        xy = compare.screen_grid(20, 10, 2, (.25, .2, .75, .8))
        self.assertTrue(np.all((xy[:, 0] >= 5) & (xy[:, 0] < 15)))
        self.assertTrue(np.all((xy[:, 1] >= 2) & (xy[:, 1] < 8)))

    def test_temporal_reports_candidate_only_bright_event(self):
        xy = np.array([[4, 4]])
        frames = []
        for value in (20, 50, 20):
            frames.append(compare.Observation(xy, np.array([True]), np.array([20.0]), np.array([value])))
        result = compare.temporal(frames)
        self.assertEqual(result['candOnlyBright'], 1)
        self.assertEqual(result['refOnlyBright'], 0)

    def test_shared_darkening_and_hidden_samples(self):
        observations = [compare.Observation(np.array([[6 + i, 4], [3, 5]]), np.array([True, i != 0]),
                                            np.array([value, 20]), np.array([value, value]))
                        for i, value in enumerate((30, 0, 30))]
        event = compare.temporal(observations)
        self.assertEqual((event['samples'], event['sharedDark'], event['candOnlyDark']), (1, 1, 0))
        observations[1].visible[:] = False
        self.assertEqual(compare.temporal(observations), {'samples': 0})

    def test_absence_is_not_a_zero_difference(self):
        rgb = np.zeros((2, 2, 3), dtype='u1')
        _, spatial = compare.observe(rgb, rgb, np.array([[0, 0]]), np.array([False]))
        self.assertIsNone(spatial['rgbMae8'])
        self.assertEqual(compare.summarize([spatial])['visibleFrames'], 0)

    def test_nearer_block_hides_only_intersecting_rays(self):
        eye = np.array([.5, .5, 0])
        targets = np.array([[.5, .5, 5], [6, .5, 5], [.5, .5, 1]])
        self.assertEqual(replay.occluded(eye, targets, [0, 0, 2]).tolist(), [True, False, False])

    def test_glass_crop_origin_converts_from_bottom_left(self):
        pose = np.eye(4)[None]
        capture = replay.floor.Capture(np.zeros((1, 40, 50, 3)), pose, pose, [7], {})
        sample = replay.Replay(capture, (100, 100, 25, 20), {})
        # Full target centre (49.5,49.5), top-left crop starts at (25,40).
        xy, valid = replay.glass_pixels('red', np.array([[0., 0., -1.]]), np.array([[0, 0, 1]]), sample, 0)
        np.testing.assert_array_equal(xy[0], [24.5, 9.5])
        self.assertTrue(valid[0])

    def test_pairing_rejects_one_mismatched_projection_and_reports_scene_changes(self):
        pose = np.repeat(np.eye(4)[None], 3, axis=0)
        pose[2, 0, 3] = 1
        fixture = {'route': 'ocean-floor', 'motion': 'combined', 'experimentalWater': True,
                   'skipOpticalDiffuse': False, 'staticOccluders': False, 'levelDatSha256': 'x'}
        capture = replay.floor.Capture(np.zeros((3, 2, 2, 3)), pose, pose.copy(), [7, 8, 9], fixture,
                                       [('r', 'a:1;b:2')] * 3)
        a = replay.Replay(capture, (2, 2, 0, 0), {'suite': 'water', 'renderDistance': 12, 'shadowScale': 3})
        b = deepcopy(a)
        b.capture.sequences = [90, 91, 92]
        b.capture.scenes[0:2] = [('r', 'b:2;a:1'), ('s', 'a:7;c:3')]
        comparison = replay.pair_replays(a, b)
        self.assertEqual(comparison['opticalSections'], [1])
        self.assertEqual(comparison['localReceivers'], [1])
        self.assertEqual(comparison['sectionDifferencesByFrame'][1],
                         {'onlyReference': 1, 'onlyCandidate': 1, 'changedCommon': 1})
        b.capture.projection[1, 0, 0] += .00001
        with self.assertRaisesRegex(ValueError, r'projection mismatch on frames \[1\]'):
            replay.pair_replays(a, b)

    def test_glass_duplicate_and_truncated_rgba(self):
        with tempfile.TemporaryDirectory() as directory:
            bench = Path(directory) / 'benchmark'
            bench.mkdir()
            rows = [f'{f},{f+100},true,1024,800,0,0,' + ','.join(['0']*32) for f in range(208)]
            csv_path = bench / 'glass-camera.csv'
            csv_path.write_text('\n'.join([rows[0], *rows[:-1]]), encoding='utf-8')
            with self.assertRaisesRegex(ValueError, 'gap or duplicate'):
                replay.load_glass(bench.parent, {})
            csv_path.write_text('\n'.join(rows), encoding='utf-8')
            (bench / 'glass-1024x800.rgba').write_bytes(b'x')
            with self.assertRaisesRegex(ValueError, 'incomplete glass RGBA'):
                replay.load_glass(bench.parent, {})


if __name__ == '__main__':
    unittest.main()
