"""Map positive exact refinement distances to the saved blocks on both sides of the hit."""

import argparse
from collections import Counter
from pathlib import Path

import numpy as np
from scipy.ndimage import label

from DielectricRayWork import texture
from capture_artifacts import read_json
from replay_capture import pixel_rays
from replay_preparation import write_json
from replay_terrain import Terrain


def census(capture, region, viewport):
    camera = read_json(capture / 'camera.json')
    pose = np.array(camera['viewToWorld']).reshape(4, 4)
    proj = np.array(camera['projection']).reshape(4, 4)
    tex = texture(capture / '08c-interface-refinement.f32')
    h, w = tex.shape[:2]
    grid = np.array([w, h])
    stride = (viewport + grid - 1) // grid
    flat = tex.reshape(-1, 4)
    head = (w*h + 3)//4
    ptr = flat[:head].ravel()[:w*h]
    cells = np.flatnonzero(ptr > 0)
    jobs = ptr[cells].astype(int) - 1
    if not np.array_equal(jobs + 1, ptr[cells]) or np.any(head+(jobs+1)*stride.prod() > len(flat)):
        raise ValueError('Invalid exact-atlas pointer')
    xy = np.column_stack((cells % w, cells // w))
    begin = (2*xy*viewport + grid-1)//(2*grid)
    end = (2*(xy+1)*viewport + grid-1)//(2*grid)
    offsets = np.array([(x, y) for y in range(stride[1]) for x in range(stride[0])])
    px = begin[:, None] + offsets
    valid = np.all(px < end[:, None], axis=2)
    d = flat[head + jobs[:, None]*stride.prod() + np.arange(len(offsets)), 3]
    if not np.all(np.isfinite(d[valid])):
        raise ValueError('Non-finite exact depth')
    hit = valid & (d > 0)
    ray = pixel_rays(px[hit], pose, proj, *viewport)
    world = pose[:3, 3] + ray*d[hit, None]
    # Probe a milliblock to either side; keep mixed/ambiguous pairs rather than guessing ownership.
    sides = np.floor(world[:, None] + ray[:, None]*np.array([-.001, .001])[None, :, None]).astype(int)
    bounds = sides.reshape(-1, 3)
    terrain = Terrain.load(region, np.array([bounds.min(axis=0), bounds.max(axis=0)]), 0)
    idx = sides - terrain.origin
    pair = terrain.blocks[tuple(idx.transpose(2, 0, 1))]
    pairs, counts = np.unique(pair, axis=0, return_counts=True)
    materials = {f'{terrain.names[a]} -> {terrain.names[b]}': int(n) for (a, b), n in zip(pairs, counts)}
    candidates = Counter()
    disconnected = Counter()
    for side in (0, 1):
        sec = idx[:, side] // 16
        keys, freq = np.unique(np.column_stack((sec, pair[:, side])), axis=0, return_counts=True)
        for (x, y, z, block), n in zip(keys, freq):
            name = terrain.names[block]
            if name != 'minecraft:glass' and not name.endswith('_stained_glass'):
                continue
            pane = name + '_pane'
            section = terrain.blocks[16*x:16*x+16,16*y:16*y+16,16*z:16*z+16]
            if pane not in terrain.names:
                continue
            panes = section == terrain.names.index(pane)
            if not panes.any():
                continue
            which = ('near', 'far')[side]
            candidates[which] += int(n)
            # MC compiles a closed volume per section; even a corner touch may share an RT fan.
            groups, _ = label((section == block) | panes, structure=np.ones((3, 3, 3)))
            mask = np.all(sec == [x, y, z], axis=1) & (pair[:, side] == block)
            local = idx[mask, side] % 16
            disconnected[which] += int((~np.isin(groups[tuple(local.T)], groups[panes])).sum())
    return dict(capture=str(capture), sequence=camera['sequence'], viewport=viewport.tolist(), exactPixels=int(valid.sum()),
                positiveHits=int(hit.sum()), glassCubeSidesInSameProfilePaneSection=dict(candidates),
                glassCubeSidesDisconnectedFromPanes=dict(disconnected),
                savedBlockPairs=dict(sorted(materials.items(), key=lambda item: -item[1])))


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('capture', type=Path)
    p.add_argument('region', type=Path)
    p.add_argument('output', type=Path)
    p.add_argument('--viewport', nargs=2, type=int, required=True)
    args = p.parse_args()
    write_json(args.output, census(args.capture, args.region, np.array(args.viewport)))
