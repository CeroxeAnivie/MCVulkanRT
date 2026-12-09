"""Compare lit surfaces across CorridorCrossing captures (fixed time, moving eye)."""
import argparse
import json
from pathlib import Path

import numpy as np
from PIL import Image


def matrices(path):
    pose = json.loads((path / 'camera.json').read_text())
    return tuple(np.array(pose[key]).reshape(4, 4) for key in ('viewToWorld', 'projection'))


def depth(path, h, w):
    return np.fromfile(path / '01-opaque-raster-depth.f32', dtype='<f4', offset=12).reshape(h, w)[::-1]


def luma(path, stage):
    return np.asarray(Image.open(path / (stage + '.png')).convert('RGB'), dtype=np.float32) @ np.array([.2126, .7152, .0722], dtype=np.float32)


def compare(a, b, stage):
    src, dst = luma(a, stage), luma(b, stage)
    va, pa = matrices(a); vb, pb = matrices(b)
    h, w = src.shape
    if np.array_equal(va, vb) and np.array_equal(pa, pb):
        valid = np.ones((h, w), dtype=bool)
        diff = src - dst
    else:
        # Compare the same world surface, not a nearby texture after camera motion.
        da, db = depth(a, h, w), depth(b, h, w)
        y, x = np.indices((h, w)); ndc = np.stack((2*(x+.5)/w-1, 1-2*(y+.5)/h, 1-da, np.ones_like(da)))
        clip = (pb @ np.linalg.inv(vb) @ va @ np.linalg.inv(pa) @ ndc.reshape(4, -1)).reshape(4, h, w)
        nx, ny, nz = clip[:3]/np.where(clip[3] > 0, clip[3], 1)
        sx = (nx+1)*w*.5-.5; sy = (1-ny)*h*.5-.5
        valid = (clip[3] > 0) & (da > 0) & (sx>=0) & (sx<w-1) & (sy>=0) & (sy<h-1)
        ix = np.clip(np.floor(sx).astype(int), 0, w-2); iy = np.clip(np.floor(sy).astype(int), 0, h-2)
        u = sx-ix; v = sy-iy; target = np.zeros((h, w))
        for dx, dy, weight in ((0,0,(1-u)*(1-v)), (1,0,u*(1-v)), (0,1,(1-u)*v), (1,1,u*v)):
            tap = db[iy+dy, ix+dx]; valid &= np.abs(tap-(1-nz)) < np.maximum(1e-6, np.abs(1-nz)*.025)
            target += weight*dst[iy+dy, ix+dx]
        diff = src-target
    # A shadow switching changes a whole patch in the same direction. Isolated
    # animated texels do not count as a patch; exclude occluded patch boundaries.
    def tiles(a):
        return a[:h//16*16,:w//16*16].reshape(h//16,16,w//16,16).mean(axis=(1,3))
    coverage=tiles(valid); measured=coverage>=.75
    strength=np.abs(tiles(np.where(valid, diff, 0))[measured]/coverage[measured])
    if not len(strength):
        raise ValueError(f'No matched patches: {a}, {b}')
    return dict(patches=len(strength), changed_percent=round(float(100*np.mean(strength>8)),3), p95_luma=round(float(np.percentile(strength,95)),3), mean_luma=round(float(src.mean()),2))


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__); parser.add_argument('capture',type=Path)
    args=parser.parse_args()
    for x in ('160','176'):
        pairs=[('2','settled'),('1','2')]
        # The original four-pose reproduction predates the wide traversal.
        if any((args.capture/(x+'-'+key)).is_dir() for key in ('4','5','6')):
            pairs.extend([('1','6'),('4','5')])
        for first,last in pairs:
            a=args.capture/(x+'-'+first); b=args.capture/(x+'-'+last)
            for stage in ('02-rt-light','03-diffuse-fill','13-world-final'):
                print(x,first,last,stage,json.dumps(compare(a,b,stage)))
