"""Compare completed hidden 1122 sweeps. Requires NumPy and nbtlib (glass save).

Pass two directory prefixes, e.g. BENCH/compare-16-17-16 BENCH/compare-16-17-17.
Each prefix is followed by -glass, -ocean-floor, -ocean-top or -ocean-up on disk.
Exit 0 means the requested comparisons were measured. Inspect the differences and
same-build repeat before making a quality decision. Exit 1 records input failures.
"""

import argparse
import csv
from collections import deque
from dataclasses import dataclass
import json
from pathlib import Path
import sys

import numpy as np

from visual_replay import FACE_GRID, GLASS_BLOCKS, ROUTES, floor, glass_faces, glass_pixels, load_replay, pair_replays


# Top-left normalized screen regions chosen to keep sky out of the surface-water ROI.
WATER_REGIONS = {'ocean-floor': (.15, .30, .85, .85), 'ocean-top': (.15, .55, .85, .90),
                 'ocean-up': (.20, .20, .80, .80)}
DISPLAY_JUMP = floor.DISPLAY_JUMP


def screen_grid(width, height, stride, bounds):
    x0, y0, x1, y1 = bounds
    x = np.arange(0, width, stride)
    y = np.arange(0, height, stride)
    xx, yy = np.meshgrid(x[(x >= width*x0) & (x < width*x1)], y[(y >= height*y0) & (y < height*y1)])
    return np.column_stack((xx.ravel(), yy.ravel())).astype(np.int32)


@dataclass
class Observation:
    xy: np.ndarray
    visible: np.ndarray
    ref: np.ndarray
    candidate: np.ndarray


def observe(frame_a, frame_b, xy, valid):
    if not np.any(valid):
        empty = np.empty(0, dtype=np.float32)
        return Observation(np.empty((0, 2), dtype=np.int32), valid, empty, empty), {
            'samples': 0, 'rgbMae8': None, 'rgbBias8': None, 'changed12': 0}
    # Keep world point IDs stable even as individual faces enter or leave the crop.
    pixels = np.rint(np.where(valid[:, None], xy, 0)).astype(np.int32) if xy.dtype.kind == 'f' else xy
    a = frame_a[pixels[:, 1], pixels[:, 0]].astype(np.float32)
    b = frame_b[pixels[:, 1], pixels[:, 0]].astype(np.float32)
    difference = (b - a)[valid]
    spatial = {'samples': len(difference), 'rgbMae8': float(np.abs(difference).mean()),
               'rgbBias8': difference.mean(axis=0, dtype=np.float64).tolist(),
               'changed12': int((np.abs(difference).max(axis=1) >= DISPLAY_JUMP).sum())}
    return Observation(pixels, valid, a @ floor.WEIGHTS, b @ floor.WEIGHTS), spatial


def prominence(left, middle, right):
    """Signed height of a one-frame peak/dip above/below both neighbours."""
    return np.maximum(middle - np.maximum(left, right), 0) - np.maximum(np.minimum(left, right) - middle, 0)


def temporal(window):
    left, middle, right = window
    ids, = np.nonzero(left.visible & middle.visible & right.visible)
    if not ids.size:
        return {'samples': 0}
    a = prominence(left.ref[ids], middle.ref[ids], right.ref[ids])
    b = prominence(left.candidate[ids], middle.candidate[ids], right.candidate[ids])
    out = {'samples': len(ids)}
    for sign, mode in ((1, 'Bright'), (-1, 'Dark')):
        ref, cand = sign * a >= DISPLAY_JUMP, sign * b >= DISPLAY_JUMP
        out['refOnly' + mode] = int(np.count_nonzero(ref & ~cand))
        out['candOnly' + mode] = int(np.count_nonzero(cand & ~ref))
        out['shared' + mode] = int(np.count_nonzero(ref & cand))
    # Preserve a locatable triplet from the strongest unshared event on either side.
    exclusive = ((np.abs(a) >= DISPLAY_JUMP) | (np.abs(b) >= DISPLAY_JUMP)) & ~(
        (np.sign(a) == np.sign(b)) & (np.minimum(np.abs(a), np.abs(b)) >= DISPLAY_JUMP))
    if exclusive.any():
        k = int(np.argmax(np.where(exclusive, np.abs(b - a), -1)))
        i = ids[k]
        out['example'] = {'xy': [s.xy[i].tolist() for s in window], 'sampleId': int(i),
                          'refY8': [round(float(s.ref[i]), 2) for s in window],
                          'candidateY8': [round(float(s.candidate[i]), 2) for s in window]}
    return out


def phase(route, center, poses):
    if route == 'glass':
        # Frame 112 repositions to the fine sweep. Its two crossing triplets are
        # retained in a separate group so the cut cannot dominate moving flicker.
        if center in (111, 112):
            return 'reposition'
        if center in (63, 159):
            return 'turn'
        if center >= 113:
            return 'fine'
    if np.array_equal(poses[center-1], poses[center]) and np.array_equal(poses[center], poses[center+1]):
        return 'still'
    return 'move'


def summarize(rows):
    visible = [r for r in rows if r['samples']]
    spatial_count = sum(row['samples'] for row in visible)
    result = {'frames': len(rows), 'visibleFrames': len(visible), 'samples': spatial_count, 'phases': {}}
    if not spatial_count:
        return result
    result.update(rgbMae8=sum(r['rgbMae8'] * r['samples'] for r in visible) / spatial_count,
                  rgbBias8=(sum(np.array(r['rgbBias8']) * r['samples'] for r in visible) / spatial_count).tolist(),
                  changed12Pct=100 * sum(r['changed12'] for r in visible) / spatial_count)
    for group in sorted({r['phase'] for r in rows if 'phase' in r}):
        windows = [r for r in rows if r.get('phase') == group]
        n = sum(r['triplet']['samples'] for r in windows)
        counts = {key: sum(r['triplet'][key] for r in windows) for key in windows[0]['triplet']
                  if key not in ('samples', 'example')}
        def exclusive_candidate_fraction(r):
            t = r['triplet']
            return (t['candOnlyBright'] + t['candOnlyDark']) / t['samples']
        worst = max(windows, key=exclusive_candidate_fraction)
        result['phases'][group] = dict(windows=len(windows), samples=n, **counts, worstCenter=worst['frame'],
                                       worstCandOnlyPct=100 * exclusive_candidate_fraction(worst))
    return result


def compare_route(directories, route, stride):
    a, b = [load_replay(d, route) for d in directories]
    signatures = pair_replays(a, b)
    ca, cb = a.capture, b.capture
    frames, h, w, _ = ca.colors.shape
    regions = {'screen': (0, 0, 1, 1)}
    if route in WATER_REGIONS:
        regions['water'] = WATER_REGIONS[route]
    grids = {k: screen_grid(w, h, stride, bounds) for k, bounds in regions.items()}
    fixed = {k: (xy, np.ones(len(xy), dtype=bool)) for k, xy in grids.items()}
    faces = list(glass_faces()) if route == 'glass' else []
    names = [*fixed, *(name for name, _, _ in faces)]
    history = {name: deque(maxlen=3) for name in names}
    metrics = {name: [] for name in names}
    for f in range(frames):
        samples = fixed.copy()
        for name, points, normals in faces:
            samples[name] = glass_pixels(name, points, normals, a, f)
        for name, (xy, valid) in samples.items():
            obs, spatial = observe(ca.colors[f], cb.colors[f], xy, valid)
            metrics[name].append(dict(frame=f, **spatial))
            history[name].append(obs)
            if f >= 2:
                triplet = temporal(history[name])
                if triplet['samples']:
                    metrics[name][-2].update(phase=phase(route, f - 1, ca.pose), triplet=triplet)
    return {'directories': list(map(str, directories)), 'fixtures': [ca.fixture, cb.fixture],
            'frames': frames, 'camera': {'matchingFrames': frames, 'uniquePoses': len(np.unique(ca.pose, axis=0)),
            'sequenceRanges': [[c.sequences[0], c.sequences[-1]] for c in (ca, cb)],
            'viewportWidthHeightCropGL': a.viewport, 'captureSize': [w, h]},
            'sceneSignatures': signatures, 'screenBoundsNormalized': regions,
            'summary': {k: summarize(v) for k, v in metrics.items()}, 'byFrame': metrics}


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('reference', type=Path)
    parser.add_argument('candidate', type=Path)
    parser.add_argument('--route', choices=ROUTES, action='append', help='repeat to select routes (default: all four)')
    parser.add_argument('--stride', type=int, default=4, help='sample every Nth screen pixel per axis (default 4)')
    parser.add_argument('--output', type=Path, required=True, help='write UTF-8 JSON with summaries and all frames')
    args = parser.parse_args()
    if args.stride < 1:
        parser.error('--stride must be positive')
    result = {'schema': 1, 'screenStride': args.stride, 'glassSamplesPerFaceAxis': FACE_GRID,
              'glassWorldBlocks': GLASS_BLOCKS, 'jumpDisplayLuma8': DISPLAY_JUMP, 'routes': {}, 'errors': {}}
    for route in dict.fromkeys(args.route or ROUTES):
        dirs = [prefix.with_name(prefix.name + '-' + route) for prefix in (args.reference, args.candidate)]
        try:
            result['routes'][route] = compare_route(dirs, route, args.stride)
            print(f'{route}: {result["routes"][route]["frames"]} paired frames', flush=True)
        except (OSError, ValueError, KeyError, csv.Error) as error:
            result['errors'][route] = str(error)
            print(f'{route}: {error}', file=sys.stderr, flush=True)
    args.output.write_text(json.dumps(result, ensure_ascii=False, allow_nan=False) + '\n', encoding='utf-8')
    return int(bool(result['errors']))


if __name__ == '__main__':
    sys.exit(main())
