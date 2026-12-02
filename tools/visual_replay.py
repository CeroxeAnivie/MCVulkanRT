"""Camera, crop and world-space sampling for the hidden 1122 glass and ocean sweeps."""

import csv
from dataclasses import dataclass
from importlib import import_module
import json

import numpy as np

floor = import_module('Verify-WaterFloorMotion')
ROUTES = ('glass', 'ocean-floor', 'ocean-top', 'ocean-up')
GLASS_BLOCKS = {
    'red': (-686, 66, 255), 'yellow': (-687, 66, 254),
    'light_blue': (-685, 66, 254), 'lime': (-686, 66, 253),
}
GLASS_SIZE = 1024, 800
FACE_GRID = 32


def read_json(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))


@dataclass
class Replay:
    capture: floor.Capture
    # (viewport width, height, GL readback origin x, y) in full-target pixels.
    viewport: tuple
    suite: dict


def load_glass(directory, fixture):
    bench = directory / 'benchmark'
    with (bench / 'glass-camera.csv').open(encoding='utf-8-sig', newline='') as stream:
        rows = list(csv.reader(stream, strict=True))  # Deliberately headerless.
    if len(rows) != 208 or any(len(row) != 39 or row[2] != 'true' for row in rows):
        raise ValueError('incomplete glass frames, camera record or RT presentation')
    sequences = [int(row[1]) for row in rows]
    if ([int(row[0]) for row in rows] != list(range(len(rows))) or
            sequences != list(range(sequences[0], sequences[0] + len(rows)))):
        raise ValueError('glass frame/sequence gap or duplicate')
    viewports = {tuple(map(int, row[3:7])) for row in rows}
    width, height = GLASS_SIZE
    if len(viewports) != 1:
        raise ValueError('glass crop changes during capture')
    viewport, = viewports
    vw, vh, x, y = viewport
    if x < 0 or y < 0 or x + width > vw or y + height > vh:
        raise ValueError(f'glass crop outside viewport {viewport}')
    matrices = np.array([row[7:] for row in rows], dtype=float).reshape(-1, 2, 4, 4)
    if not np.isfinite(matrices).all():
        raise ValueError('nonfinite glass matrix')
    path = bench / 'glass-1024x800.rgba'
    if path.stat().st_size != len(rows) * width * height * 4:
        raise ValueError('incomplete glass RGBA')
    rgb = np.memmap(path, dtype='u1', mode='r', shape=(len(rows), height, width, 4))[:, ::-1, :, :3]
    return floor.Capture(rgb, matrices[:, 0], matrices[:, 1], sequences, fixture), viewport


def load_replay(directory, route):
    suite = read_json(directory / 'suite.json')
    result = read_json(directory / 'process-result.json')
    if (result['Status'] != 'completed' or result['Process']['ExitCode'] != 0 or
            result['Process']['TimedOut'] or suite['windowVisible'] is not False):
        raise ValueError('hidden client did not complete successfully')
    fixture = read_json(directory / 'water-fixture.json')
    if fixture['route'] != route or fixture['timingOnly'] is not False:
        raise ValueError(f'expected visual route {route}')
    log = (directory / 'client.log').read_text(encoding='utf-8', errors='replace')
    if route == 'glass':
        capture, viewport = load_glass(directory, fixture)
        marker = 'GLASS_SWEEP_CAPTURE: frames=208, unlit=0,'
        region = directory / 'game/saves/water-sweep/dimensions/minecraft/overworld/region'
        origins = np.array(list(GLASS_BLOCKS.values()))
        terrain = floor.Terrain.load(region, origins, 1)
        for name, xyz in GLASS_BLOCKS.items():
            block = terrain.names[terrain.blocks[tuple(xyz - terrain.origin)]]
            if block != f'minecraft:{name}_stained_glass':
                raise ValueError(f'glass ROI at {xyz} expected {name}, got {block}')
    else:
        capture = floor.Capture.load(directory)
        frames, height, width, _ = capture.colors.shape
        if frames != 88 or fixture['motion'] != 'combined':
            raise ValueError(f'expected 88 combined wave/camera frames, got {frames} {fixture["motion"]}')
        viewport = width, height, 0, 0
        marker = f'WATER_SWEEP_CAPTURE: route={route}, frames=88, timingOnly=false,'
    if marker not in log or 'RT_WORLD_PRESENTATION_STOPPED' in log:
        raise ValueError(f'incomplete RT presentation, expected {marker}')
    if viewport[:2] != (suite['width'], suite['height']):
        raise ValueError('captured viewport differs from suite')
    return Replay(capture, viewport, suite)


def pair_replays(a, b):
    if a.viewport != b.viewport or a.capture.colors.shape != b.capture.colors.shape:
        raise ValueError('capture extents or readback origins differ')
    for field in ('suite', 'renderDistance', 'shadowScale'):
        if a.suite[field] != b.suite[field]:
            raise ValueError(f'suite mismatch: {field}')
    for field in ('route', 'motion', 'experimentalWater', 'skipOpticalDiffuse', 'staticOccluders', 'levelDatSha256'):
        if a.capture.fixture[field] != b.capture.fixture[field]:
            raise ValueError(f'fixture mismatch: {field}')
    for field in ('pose', 'projection'):
        lhs, rhs = getattr(a.capture, field), getattr(b.capture, field)
        mismatches = np.nonzero(np.any(lhs != rhs, axis=(1, 2)))[0]
        if mismatches.size:
            raise ValueError(f'{field} mismatch on frames {mismatches.tolist()}')
    if len(np.unique(a.capture.pose, axis=0)) < 2:
        raise ValueError('motion sweep has no camera movement')
    if a.capture.scenes is None or b.capture.scenes is None:
        return None
    signatures = {'localReceivers': [], 'opticalSections': [], 'sectionDifferencesByFrame': {}}
    for f, (x, y) in enumerate(zip(a.capture.scenes, b.capture.scenes, strict=True)):
        if x[0] != y[0]:
            signatures['localReceivers'].append(f)
        if x[1] != y[1]:
            left, right = [dict(item.split(':') for item in s.split(';') if item) for s in (x[1], y[1])]
            if left != right:
                signatures['opticalSections'].append(f)
                signatures['sectionDifferencesByFrame'][f] = {
                    'onlyReference': len(left.keys() - right.keys()), 'onlyCandidate': len(right.keys() - left.keys()),
                    'changedCommon': sum(left[k] != right[k] for k in left.keys() & right.keys())}
    return signatures


def glass_faces():
    """Fixed world samples identified by block, face and face-local grid cell."""
    axis_grid = (np.arange(FACE_GRID) + .5) / FACE_GRID
    u, v = (axis.ravel() for axis in np.meshgrid(axis_grid, axis_grid))
    for name, corner in GLASS_BLOCKS.items():
        faces, normals = [], []
        for axis in range(3):
            for side in (0, 1):
                points = np.empty((u.size, 3))
                points[:, axis] = side
                points[:, (axis + 1) % 3] = u
                points[:, (axis + 2) % 3] = v
                faces.append(points + corner)
                normals.append(np.broadcast_to(np.eye(3)[axis] * (2 * side - 1), points.shape))
        yield name, np.concatenate(faces), np.concatenate(normals)


def occluded(eye, points, corner):
    """A unit block nearer than the sampled surface hides that sample."""
    rays = points - eye
    parallel = rays == 0
    direction = np.where(parallel, 1, rays)
    lower = np.asarray(corner) - eye
    t0, t1 = lower / direction, (lower + 1) / direction
    near = np.where(parallel, -np.inf, np.minimum(t0, t1)).max(axis=1)
    far = np.where(parallel, np.inf, np.maximum(t0, t1)).min(axis=1)
    miss = np.any(parallel & ((lower > 0) | (lower + 1 < 0)), axis=1)
    return ~miss & (far >= np.maximum(near, 0)) & (near < 1 - 1e-8)


def glass_pixels(name, points, normals, replay, frame):
    pose = replay.capture.pose[frame]
    eye = pose[:3, 3]
    width, height, crop_x, crop_y = replay.viewport
    _, h, w, _ = replay.capture.colors.shape
    xy = floor.project(points, pose, replay.capture.projection[frame], width, height)
    xy -= [crop_x, height - crop_y - h]  # Convert GL crop origin to top-left.
    valid = np.all((xy >= 0) & (xy < [w - 1, h - 1]), axis=1)
    valid &= np.sum((eye - points) * normals, axis=1) > 0
    for other, corner in GLASS_BLOCKS.items():
        if other != name:
            valid &= ~occluded(eye, points, corner)
    return xy, valid
