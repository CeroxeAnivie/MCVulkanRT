"""Compare uninstrumented WorldStageSweep captures with a pose-matched 1x reference.

Pass the two world-stages directories. The cave sweep uses hold/yaw/side/dolly,
the isolated overhead-beam fixture uses dolly. Use 17 frames (6 for hold).
"""
import argparse
import json
from pathlib import Path

import numpy as np
from PIL import Image


def capture(root, route, i):
    path = root / route / f'frame-{i}'
    info = json.loads((path / 'camera.json').read_text())
    pixels = np.array(Image.open(path / '13-world-final.png').convert('RGB'), dtype=float)
    return path, info, pixels


def pairs(test, reference, route):
    for i in range(6 if route == 'hold' else 17):
        path, info, image = capture(test, route, i)
        _, expected, target = capture(reference, route, i)
        for key in ('projection', 'viewToWorld', 'extent', 'roi'):
            np.testing.assert_allclose(info[key], expected[key], rtol=0, atol=1e-6)
        yield path, info, image, target


def cave(test, reference):
    yy, xx = np.mgrid[.1:.91:.025, .1:.91:.025]
    points = np.stack((169 + xx, 108 + yy, np.full_like(xx, 136)), axis=-1)
    good = True
    for route in ('hold', 'yaw', 'side', 'dolly'):
        series, lamp = [], []
        for path, info, image, target in pairs(test, reference, route):
            w, h = info['extent']
            x, y, width, height = info['roi']
            view = np.array(info['viewToWorld']).reshape(4, 4)
            clip = np.array(info['projection']).reshape(4, 4)
            # GL depth readback is bottom-up and reverse Z; colour is top-down.
            clip[2] = clip[3] - clip[2]
            with (path / '01-opaque-raster-depth.f32').open('rb') as stream:
                assert tuple(np.fromfile(stream, '<i4', 3)) == (width, height, 1)
                depth = np.fromfile(stream, '<f4').reshape(height, width)[::-1]
            v, u = np.mgrid[y:y+height, x:x+width]
            ndc = np.stack(((u+.5)*2/w-1, 1-(v+.5)*2/h, depth, np.ones_like(depth)), axis=-1)
            world = ndc @ (view @ np.linalg.inv(clip)).T
            X, Y, Z = np.moveaxis(world[..., :3] / world[..., 3:], -1, 0)
            mask = (abs(Z-136) < .0001) & (X > 169) & (X < 170) & (Y > 109) & (Y < 110)
            assert mask.sum() > 300
            # Compare the entire projected rim, not a box including background pixels.
            rim = mask & ((X < 169.15) | (X > 169.85) | (Y < 109.15) | (Y > 109.85))
            lamp.extend(np.max(abs(image[rim] - target[rim]), axis=1))
            q = (points-view[:3, 3]) @ view[:3, :3]
            xy = (q[..., :2]/-q[..., 2:] * [clip[0, 0], -clip[1, 1]] + 1)*[w/2, h/2] - [x+.5, y+.5]
            a, b = np.floor(xy).astype(int).transpose(2, 0, 1)
            r, s = (xy % 1).transpose(2, 0, 1)
            red = image[..., 0]
            assert np.all(abs(Z[b, a]-136) < .0001)
            series.append((1-s)*((1-r)*red[b, a]+r*red[b, a+1]) + s*((1-r)*red[b+1, a]+r*red[b+1, a+1]))
        diff = abs(np.diff(series, axis=0))
        print(route, 'receiver p99 / >40:', round(np.percentile(diff, 99), 2), (diff > 40).sum(),
              'lamp rim p99 / >40:', round(np.percentile(lamp, 99), 2), (np.array(lamp) > 40).sum())
        good &= np.percentile(diff, 99) < 20 and diff.max() <= 40
        good &= np.percentile(lamp, 99) < 20 and max(lamp) <= 40
    return good


def floor(test, reference):
    # Sum absolute coverage error vertically per column: a missing thin shadow
    # cannot cancel a displaced edge of another beam, or hide in a large ROI.
    rows = []
    for _, info, image, target in pairs(test, reference, 'dolly'):
        assert info['roi'] == [1000, 536, 560, 480]
        def shadow(rgb):
            return np.clip((230-rgb[..., 0])/105, 0, 1)
        rows.append(shadow(image) - shadow(target))
    errors = np.array(rows)
    good = True
    for name, limits, budget in [('far', (70, 98), 1.8), ('middle', (142, 196), 1.), ('near', (265, 380), 1.)]:
        a = errors[:, slice(*limits), 20:-20]
        loss = abs(a).sum(axis=1)
        jumps = abs(np.diff(a, axis=0)).sum(axis=1)
        print(name, 'error px mean / p95, temporal p95:', np.round([loss.mean(), np.percentile(loss, 95), np.percentile(jumps, 95)], 2))
        good &= loss.mean() < budget and np.percentile(jumps, 95) < 2*budget
    return good


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('scene', choices=['floor', 'cave'])
    parser.add_argument('test', type=Path)
    parser.add_argument('reference', type=Path)
    args = parser.parse_args()
    raise SystemExit(0 if (floor if args.scene == 'floor' else cave)(args.test, args.reference) else 1)
