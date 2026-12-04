"""Measure changes in the fixed pool-shadow-top scene, using world-anchored probes and a repeat control."""

import argparse
import json
from pathlib import Path

import numpy as np

from replay_capture import Capture, DISPLAY_JUMP, LUMA_WEIGHTS, project


# All positions are in blocks; the projected footprint follows the receiver, not the screen.
# Probes can be occluded by the named caster: these metrics describe the visible neighborhood.
PATCHES = {'stone': (-633, -627, 238.5, 242), 'fence': (-633, -628, 233.5, 237.5),
           'foliage': (-629, -624, 242, 245.5), 'glass': (-630, -626, 236.5, 239),
           'water': (-625.9, -623.1, 239.1, 242.9)}


def load(directory, expected_scale):
    meta = json.loads((directory / 'process-result.json').read_text(encoding='utf-8-sig'))
    suite = json.loads((directory / 'suite.json').read_text(encoding='utf-8-sig'))
    if (meta['Process']['ExitCode'] or meta['Status'] != 'completed' or suite['windowVisible']
            or suite['shadowScale'] != expected_scale):
        raise ValueError(f'{directory}: expected a successful hidden replay at 1/{expected_scale}')
    c = Capture.load(directory)
    if (c.fixture['route'] != 'pool-shadow-top' or not c.fixture['staticOccluders'] or
            c.fixture['motion'] != 'camera' or len(c.colors) != 88):
        raise ValueError(f'{directory}: expected 88 frames of the fixed, moving-camera shadow sweep')
    return c


def compare(a, b):
    if (a.fixture != b.fixture or a.colors.shape != b.colors.shape or
            not np.array_equal(a.pose, b.pose) or not np.array_equal(a.projection, b.projection)):
        raise ValueError('fixture, binary hashes, output size or camera matrices differ')
    _, h, w, _ = a.colors.shape
    report = {}
    for name, (x0, x1, z0, z1) in PATCHES.items():
        x,z = np.meshgrid(np.linspace(x0,x1,180), np.linspace(z0,z1,120))
        points = np.column_stack((x.ravel(), np.full(x.size,83.89 if name=='water' else 84.),z.ravel()))
        errors, jumps, previous = [], [], None
        for i in range(len(a.colors)):
            pos = project(points,a.pose[i],a.projection[i],w,h)
            ok = np.isfinite(pos).all(axis=1) & ((pos >= 0) & (pos < [w-1,h-1])).all(axis=1)
            ix,iy = np.rint(np.where(ok[:,None],pos,0)).astype(int).T
            delta = a.colors[i,iy,ix].astype(np.float32) - b.colors[i,iy,ix]
            errors.append(np.abs(delta[ok]).max(axis=-1))
            luma = delta @ LUMA_WEIGHTS
            if previous is not None and not np.array_equal(a.pose[i],a.pose[i-1]):
                prev, valid = previous
                valid = ok & valid
                jumps.append(np.abs(luma[valid]-prev[valid]))
            previous = luma,ok
        e,j = np.concatenate(errors),np.concatenate(jumps)
        if not (len(e) and len(j)):
            raise ValueError(f'{name}: no comparable moving samples')
        report[name] = dict(samples=int(e.size), maxChannelDeltaP95=float(np.percentile(e,95)),
                            changed12Percent=float(100*np.mean(e>=DISPLAY_JUMP)),
                            movingDeltaPairs=int(j.size), movingLumaResidualP95=float(np.percentile(j,95)),
                            movingResidual12Percent=float(100*np.mean(j>=DISPLAY_JUMP)))
    return report


def stone_coverage(reference, third, quarter):
    # Sun travels in the XY plane. The two sides of the stone shadow therefore
    # lie exactly on z=240 and z=241 of the receiver at y=84 in this fixture.
    # Use their interior spans only, away from contact, end caps and other geometry.
    errors = {key: [] for key in ('third', 'quarter', 'quarterWithKnownEdge')}
    _, h, w, _ = reference.colors.shape
    for i, pose in enumerate(reference.pose):
        for z, inside in ((240, 1), (241, -1)):
            world = np.array([[-632.2,84.,z],[-631.35,84.,z],[-632.,84.,z+.1*inside]])
            ends = project(world,pose,reference.projection[i],w,h)
            direction = ends[1]-ends[0]
            normal = np.array([-direction[1],direction[0]]) / np.linalg.norm(direction)
            normal *= np.sign((ends[2]-ends[0]) @ normal)
            lo,hi = np.floor(ends[:2].min(axis=0)-4).astype(int),np.ceil(ends[:2].max(axis=0)+4).astype(int)
            xx,yy = np.meshgrid(np.arange(lo[0],hi[0]+1),np.arange(lo[1],hi[1]+1))
            centers = np.column_stack((xx.ravel(),yy.ravel()))
            offset = centers-ends[0]
            t = (offset @ direction) / np.dot(direction,direction)
            d = offset @ normal
            accepted = (t>=0) & (t<=1) & (np.abs(d)<=2.) & ((centers>8)&(centers<[w-9,h-9])).all(axis=1)
            centers,d = centers[accepted],d[accepted]
            if not len(d):
                continue
            # Exact area of the pixel square on the shadowed side of the projected line.
            a,b = abs(normal)
            if min(a,b)<1e-6:
                coverage = np.clip(.5+d/max(a,b),0,1)
            else:
                u = np.clip(d+.5*(a+b),0,a+b)
                coverage = np.clip((u*u-np.maximum(0,u-a)**2-np.maximum(0,u-b)**2)/(2*a*b),0,1)
            xy = centers.T
            truth = reference.colors[i,xy[1],xy[0]] @ LUMA_WEIGHTS
            masked = centers-d[:,None]*normal
            lit,dark = (np.rint(masked+k*normal).astype(int).T for k in (-6,6))
            rgb = quarter.colors[i]
            plateau = [rgb[v[1],v[0]] @ LUMA_WEIGHTS for v in (lit,dark)]
            reconstructed = plateau[0]+coverage*(plateau[1]-plateau[0])
            estimates = (third.colors[i,xy[1],xy[0]] @ LUMA_WEIGHTS, rgb[xy[1],xy[0]] @ LUMA_WEIGHTS, reconstructed)
            for dest, estimate in zip(errors.values(),estimates):
                dest.append(np.abs(estimate-truth))
    return {key: {'edgePixels': int(e.size), 'lumaMae8': float(e.mean()), 'lumaErrorP95': float(np.percentile(e,95))}
            for key, items in errors.items() if (e := np.concatenate(items)).size}


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    for key in ('reference','repeat','candidate','output'):
        ap.add_argument(key,type=Path)
    ap.add_argument('--native-reference',type=Path,help='same sweep with one lighting sample per display pixel')
    args = ap.parse_args()
    a, repeat, candidate = (load(p,scale) for p,scale in
                            ((args.reference,3),(args.repeat,3),(args.candidate,4)))
    result = {'repeat':compare(a,repeat), 'candidate':compare(a,candidate)}
    if args.native_reference:
        native = load(args.native_reference,1)
        result['thirdVsNative'] = compare(native,a)
        result['quarterVsNative'] = compare(native,candidate)
        result['stoneKnownEdgeVsNative'] = stone_coverage(native,a,candidate)
    args.output.write_text(json.dumps(result,indent=2)+'\n',encoding='utf-8')


if __name__ == '__main__':
    main()
