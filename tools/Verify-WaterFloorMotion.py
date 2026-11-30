"""Audit paired underwater RGBA8 sweeps with CPU ray casts into the saved terrain.

Requires numpy and nbtlib. Pixels in the JSON have a top-left origin. Color
differences are in displayed 8-bit luma, with linear luminance also reported
for the selected examples. Run with --self-test for synthetic controls.
"""

import argparse
import csv
from dataclasses import dataclass
import heapq
import io
import json
from pathlib import Path
import re
import unittest
import gzip
import zlib

import numpy as np


OPEN, SOLID, VEGETATION, UNKNOWN = range(4)
PLANTS = {'seagrass', 'tall_seagrass', 'kelp', 'kelp_plant'}
OPEN_BLOCKS = {'air', 'cave_air', 'void_air', 'water', 'bubble_column'}
FULL_BLOCKS = {
    'stone', 'granite', 'andesite', 'diorite', 'deepslate', 'tuff', 'calcite',
    'gravel', 'sand', 'red_sand', 'sandstone', 'clay', 'dirt', 'grass_block',
    'coarse_dirt', 'mud', 'packed_mud', 'muddy_mangrove_roots', 'bedrock',
    'moss_block', 'magma_block', 'obsidian', 'cobblestone', 'terracotta',
}
WEIGHTS = np.array([.2126, .7152, .0722], dtype=np.float32)
DISPLAY_JUMP = 12
EDGE_CONTRAST = 10
MIN_PLANT_CHROMA = 7
EXAMPLES = 12


def material(name):
    if not name.startswith('minecraft:'):
        return UNKNOWN
    name = name.removeprefix('minecraft:')
    if name in OPEN_BLOCKS:
        return OPEN
    if name in PLANTS:
        return VEGETATION
    if name in FULL_BLOCKS or name.endswith('_ore'):
        return SOLID
    return UNKNOWN


def block_indices(states):
    palette = states['palette']
    if len(palette) == 1:
        return np.zeros(4096, dtype=np.intp)
    bits = max(4, (len(palette) - 1).bit_length())
    per_word = 64 // bits
    offsets = np.arange(4096, dtype=np.uint64)
    words = np.asarray(states['data'], dtype=np.int64).view(np.uint64)
    return ((words[offsets // per_word] >> ((offsets % per_word) * bits)) & ((1 << bits)-1)).astype(np.intp)


@dataclass
class Terrain:
    origin: np.ndarray
    blocks: np.ndarray
    types: np.ndarray
    names: list

    @classmethod
    def load(cls, region, eyes, distance):
        import nbtlib

        lower = np.floor((eyes.min(axis=0) - distance) / 16).astype(int)
        upper = np.floor((eyes.max(axis=0) + distance) / 16).astype(int) + 1
        blocks = np.zeros(tuple((upper - lower) * 16), np.uint16)
        names = ['(unavailable)']
        by_name = {names[0]: 0}
        headers = {}
        for cx in range(lower[0], upper[0]):
            for cz in range(lower[2], upper[2]):
                path = region / f'r.{cx // 32}.{cz // 32}.mca'
                if path not in headers:
                    headers[path] = path.read_bytes() if path.is_file() else b''
                data = headers[path]
                slot = 4 * ((cx % 32) + 32 * (cz % 32))
                offset = 4096 * int.from_bytes(data[slot:slot+3], 'big')
                if offset == 0:
                    continue
                if offset + 5 > len(data):
                    raise ValueError(f'Invalid chunk offset in {path}, chunk {(cx, cz)}')
                length = int.from_bytes(data[offset:offset+4], 'big')
                if length < 1 or offset + 4 + length > len(data):
                    raise ValueError(f'Truncated chunk in {path}, chunk {(cx, cz)}')
                payload = data[offset+5:offset+4+length]
                codec = data[offset+4]
                if codec == 1:
                    payload = gzip.decompress(payload)
                elif codec == 2:
                    payload = zlib.decompress(payload)
                elif codec != 3:
                    raise ValueError(f'Unsupported Anvil compression {codec} in {path}')
                chunk = nbtlib.File.parse(io.BytesIO(payload))
                if (int(chunk['xPos']), int(chunk['zPos'])) != (cx, cz):
                    raise ValueError(f'Mismatched chunk location in {path}, chunk {(cx, cz)}')
                x, z = (cx - lower[0]) * 16, (cz - lower[2]) * 16
                for section in chunk['sections']:
                    sy = int(section['Y'])
                    if not lower[1] <= sy < upper[1]:
                        continue
                    y = (sy - lower[1]) * 16
                    states = section.get('block_states')
                    if states is None:
                        continue
                    palette_ids = []
                    for state in states['palette']:
                        name = str(state['Name'])
                        if name not in by_name:
                            by_name[name] = len(names)
                            names.append(name)
                        palette_ids.append(by_name[name])
                    section_ids = np.asarray(palette_ids)[block_indices(states)]
                    blocks[x:x+16, y:y+16, z:z+16] = section_ids.reshape(16, 16, 16).transpose(2, 0, 1)
        return cls(lower * 16, blocks, np.array([material(name) for name in names]), names)

    def cast(self, eye, rays, distance):
        """Find opaque face and first intersected plant voxel independently."""
        count = len(rays)
        cells = np.broadcast_to(np.floor(eye).astype(int) - self.origin, (count, 3)).copy()
        step = np.sign(rays).astype(int)
        inv = np.divide(1., rays, out=np.zeros_like(rays), where=rays != 0)
        boundary = (cells + self.origin + (step > 0) - eye) * inv
        boundary[step == 0] = np.inf
        advance = np.abs(inv)
        active = np.arange(count)
        depth = np.zeros(count)
        face = np.full(count, -1, dtype=np.int8)
        hit = np.full(count, -1, dtype=np.intp)
        plant = hit.copy()
        entry = face.copy()
        bound = np.array(self.blocks.shape)
        yz = bound[1] * bound[2]
        while active.size:
            cell = cells[active]
            inside = np.all((cell >= 0) & (cell < bound), axis=1)
            active, cell = active[inside], cell[inside]
            index = cell[:, 0] * yz + cell[:, 1] * bound[2] + cell[:, 2]
            kind = self.types[self.blocks.ravel()[index]]
            new_plant = (kind == VEGETATION) & (plant[active] < 0)
            plant[active[new_plant]] = index[new_plant]
            solid = (kind == SOLID) & (entry[active] >= 0)
            hit[active[solid]] = index[solid]
            face[active[solid]] = entry[active[solid]]
            active = active[(kind == OPEN) | (kind == VEGETATION)]
            axis = boundary[active].argmin(axis=1)
            next_depth = boundary[active, axis]
            within = next_depth <= distance
            active, axis = active[within], axis[within]
            depth[active] = next_depth[within]
            direction = step[active, axis]
            cells[active, axis] += direction
            boundary[active, axis] += advance[active, axis]
            entry[active] = axis * 2 + (direction < 0)
        return hit, face, depth, plant

    def describe(self, index):
        if index < 0:
            return None
        return dict(block=(self.origin + np.unravel_index(index, self.blocks.shape)).tolist(),
                    name=self.names[self.blocks.ravel()[index]])


@dataclass
class Capture:
    colors: np.ndarray
    pose: np.ndarray
    projection: np.ndarray
    sequences: list
    fixture: dict
    scenes: list | None = None

    @classmethod
    def load(cls, directory):
        (camera,) = (directory / 'benchmark').glob('*-camera.csv')
        match = re.search(r'-(\d+)x(\d+)-camera\.csv$', camera.name)
        if not match:
            raise ValueError(f'Missing viewport in {camera.name}')
        width, height = map(int, match.groups())
        rgba = camera.with_name(camera.name.removesuffix('-camera.csv') + '.rgba')
        with camera.open(newline='', encoding='utf-8-sig') as stream:
            rows = list(csv.DictReader(stream))
        sequences = [int(row['sequence']) for row in rows]
        if (width < 2 or height < 2 or len(rows) < 3 or
                [int(row['frame']) for row in rows] != list(range(len(rows))) or
                sequences != list(range(sequences[0], sequences[0] + len(rows))) or
                rgba.stat().st_size != len(rows) * width * height * 4):
            raise ValueError(f'Invalid frame or RGBA coverage in {directory}')
        matrix = lambda field: np.array([[float(row[f'{field}{i}']) for i in range(16)]
                                         for row in rows]).reshape(-1, 4, 4)
        pose, projection = matrix('cameraToWorld'), matrix('projection')
        if not (np.isfinite(pose).all() and np.isfinite(projection).all() and
                np.allclose(pose[:, 3], [0, 0, 0, 1]) and
                np.allclose(pose[:, :3, :3].transpose(0, 2, 1) @ pose[:, :3, :3], np.eye(3), atol=1e-5)):
            raise ValueError(f'Invalid camera or projection in {directory}')
        colors = np.memmap(rgba, dtype='u1', mode='r', shape=(len(rows), height, width, 4))[:, ::-1, :, :3]
        fixture = json.loads((directory / 'water-fixture.json').read_text(encoding='utf-8-sig'))
        scenes = ([(row['localReceivers'], row['opticalSections']) for row in rows]
                  if {'localReceivers', 'opticalSections'} <= rows[0].keys() else None)
        return cls(colors, pose, projection, sequences, fixture, scenes)


def check_pair(rt, control, allow_renderer_change=False, same_water_mode=False, require_scene=False):
    if (rt.colors.shape != control.colors.shape or not np.array_equal(rt.pose, control.pose) or
            not np.array_equal(rt.projection, control.projection)):
        raise ValueError('RT and control camera tracks or extents differ')
    if rt.fixture.get('experimentalWater') is not True or control.fixture.get('experimentalWater') is not same_water_mode:
        raise ValueError('Capture water mode differs from the requested comparison')
    if require_scene:
        if bool(rt.fixture.get('staticOccluders')) != bool(control.fixture.get('staticOccluders')):
            raise ValueError('Capture fixture mismatch: staticOccluders')
        if rt.scenes is None or control.scenes is None:
            raise ValueError('Capture is missing the per-frame receiver and optical-section signatures')
        for field, i in (('receiver', 0), ('optical section', 1)):
            frames = [n for n, (a, b) in enumerate(zip(rt.scenes, control.scenes, strict=True)) if a[i] != b[i]]
            if frames:
                raise ValueError(f'{field} mismatch on {len(frames)} frames: {frames}')
    for key in ('route', 'motion', 'levelDatSha256', 'jvmHostSha256'):
        if not rt.fixture.get(key) or rt.fixture[key] != control.fixture.get(key):
            raise ValueError(f'Capture fixture mismatch: {key}')
    keys = ('modJarSha256', 'rtxptDllSha256', 'dielectricShaderSha256', 'fluxDepositShaderSha256',
            'fluxResolveShaderSha256', 'skipOpticalDiffuse')
    changes = {key: [control.fixture.get(key), rt.fixture.get(key)] for key in keys
               if rt.fixture.get(key) != control.fixture.get(key)}
    if changes and not allow_renderer_change:
        raise ValueError(f'Renderer differs from control: {", ".join(changes)}. Use --allow-renderer-change to compare versions.')
    return changes


def pixel_rays(pixel, pose, projection, width, height):
    ndc = (pixel + .5) * [2 / width, -2 / height] + [-1, 1]
    clip = np.column_stack((ndc, np.full(len(ndc), .5), np.ones(len(ndc))))
    eye = clip @ np.linalg.inv(projection).T
    rays = (eye[:, :3] / eye[:, 3:4]) @ pose[:3, :3].T
    return rays / np.linalg.norm(rays, axis=1, keepdims=True)


def project(points, pose, projection, width, height):
    local = (points - pose[:3, 3]) @ np.linalg.inv(pose[:3, :3]).T
    clip = np.column_stack((local, np.ones(len(local)))) @ projection.T
    ndc = clip[:, :3] / np.where(clip[:, 3:4] > 0, clip[:, 3:4], np.nan)
    return (ndc[:, :2] + [1, -1]) * [width / 2, -height / 2] - .5


def footprint(pixel, width, height):
    safe = np.nan_to_num(pixel, nan=-1., posinf=-1., neginf=-1.)
    lower = np.floor(np.clip(safe, -1, max(width, height))).astype(int)
    valid = np.all((lower >= 0) & (lower < [width-1, height-1]), axis=1)
    lower = np.clip(lower, [0, 0], [width-2, height-2])
    corners = lower[:, None, :] + [[0, 0], [1, 0], [0, 1], [1, 1]]
    fraction = np.clip(safe - lower, 0, 1)
    x, y = fraction.T
    weights = np.stack(((1-x)*(1-y), x*(1-y), (1-x)*y, x*y), axis=1)
    return corners, weights, valid


def vegetation_color(rgb):
    # Paired control is the opacity observation. A crossed plant voxel alone
    # only bounds where a cutout can occur. Leave ambiguous colors unclassified.
    red, green, blue = np.moveaxis(rgb.astype(np.int16), -1, 0)
    return (green - red >= MIN_PLANT_CHROMA) & (green > blue)


def edge_contrasts(front_rt, back_rt, front_control, back_control):
    """Both contrasts are foreground minus background in display luma."""
    return ((front_rt @ WEIGHTS)[:, None] - back_rt @ WEIGHTS,
            (front_control @ WEIGHTS)[:, None] - back_control @ WEIGHTS)


def sample_receiver(terrain, points, hit, face, capture, control, frame, distance):
    height, width = capture.colors.shape[1:3]
    pose, projection = capture.pose[frame], capture.projection[frame]
    pixel = project(points, pose, projection, width, height)
    corners, weights, valid = footprint(pixel, width, height)
    x, y = corners.transpose(2, 0, 1)
    ref = control.colors[frame, y, x]
    rays = pixel_rays(corners.reshape(-1, 2), pose, projection, width, height)
    other_hit, other_face, _, other_plant = (a.reshape(-1, 4) for a in terrain.cast(pose[:3, 3], rays, distance))
    # Require the full interpolation footprint to stay on this opaque face.
    # Exclude all plant voxels here, including transparent parts of the texture.
    valid &= np.all((other_hit == hit[:, None]) & (other_face == face[:, None]) & (other_plant < 0), axis=1)
    return pixel, valid, np.sum(capture.colors[frame, y, x] * weights[..., None], axis=1), np.sum(ref * weights[..., None], axis=1)


def impulse(before, current, after):
    return np.minimum(current - before, current - after)


def linear_luma(rgb):
    value = np.asarray(rgb) / 255
    return float(np.where(value <= .04045, value / 12.92, ((value + .055) / 1.055) ** 2.4) @ WEIGHTS)


class Examples:
    def __init__(self):
        self.items = []
        self.serial = 0

    def add(self, scores, selected, describe):
        indices = np.flatnonzero(selected)
        if len(indices) > EXAMPLES:
            indices = indices[np.argpartition(scores[indices], -EXAMPLES)[-EXAMPLES:]]
        for index in indices:
            score = float(scores[index])
            if len(self.items) == EXAMPLES and score <= self.items[0][0]:
                continue
            self.serial += 1
            entry = score, self.serial, describe(index)
            if len(self.items) < EXAMPLES:
                heapq.heappush(self.items, entry)
            else:
                heapq.heapreplace(self.items, entry)

    def report(self):
        return [item[2] for item in sorted(self.items, reverse=True)]


def audit(rt, control, terrain, distance, stride):
    frames, height, width, _ = rt.colors.shape
    counts = dict(solidPixels=0, stableReceiverWindows=0, controlStableReceiverWindows=0,
                  positiveReceiverImpulses=0, positiveControlImpulses=0, edgePairs=0,
                  reversedEdgePairs=0, reversedEdgePairsWithPlantFreeBackground=0,
                  reversedEdgePairsWithControlCutoutBackground=0, reversedEdgePairsWithForegroundColorOnBackground=0)
    examples, edges = Examples(), Examples()
    offsets = np.array([[1, 0], [-1, 0], [0, 1], [0, -1], [2, 0], [-2, 0], [0, 2], [0, -2]])
    for frame in range(frames):
        gy, gx = np.mgrid[1+(frame % stride):height-3:stride, 1+((frame // stride) % stride):width-3:stride]
        pixel = np.column_stack((gx.ravel(), gy.ravel()))
        x, y = pixel.T
        pose = rt.pose[frame]
        eye = pose[:3, 3]
        rays = pixel_rays(pixel, pose, rt.projection[frame], width, height)
        hit, face, depth, plant = terrain.cast(eye, rays, distance)
        solid = hit >= 0
        counts['solidPixels'] += int(solid.sum())
        control_rgb = control.colors[frame, y, x]
        rt_rgb = rt.colors[frame, y, x]
        foreground = np.flatnonzero(solid & (plant >= 0) & vegetation_color(control_rgb) &
                                    (x >= 2) & (y >= 2))
        if len(foreground):
            front = pixel[foreground]
            back = front[:, None, :] + offsets
            bx, by = back.transpose(2, 0, 1)
            back_rt, back_control = rt.colors[frame, by, bx], control.colors[frame, by, bx]
            back_rays = pixel_rays(back.reshape(-1, 2), pose, rt.projection[frame], width, height)
            bh, bf, _, bp = (a.reshape(back.shape[:2]) for a in terrain.cast(eye, back_rays, distance))
            # A neighboring open ray must hit the same backdrop face. The
            # nearby plant itself can cover some of the other neighbors.
            same_face = (bh == hit[foreground, None]) & (bf == face[foreground, None])
            rt_contrast, control_contrast = edge_contrasts(rt_rgb[foreground], back_rt, control_rgb[foreground], back_control)
            edge = same_face & ~vegetation_color(back_control) & (control_contrast <= -EDGE_CONTRAST)
            # Use a geometrically plant-free neighbor when one exists. A
            # transparent cutout in the same plant is a lower-confidence tier.
            known_open = edge & (bp < 0)
            edge = np.where(known_open.any(axis=1, keepdims=True), known_open, edge)
            reversed_edge = edge & (rt_contrast >= EDGE_CONTRAST)
            counts['edgePairs'] += int(edge.sum())
            counts['reversedEdgePairs'] += int(reversed_edge.sum())
            counts['reversedEdgePairsWithPlantFreeBackground'] += int((reversed_edge & (bp < 0)).sum())
            counts['reversedEdgePairsWithControlCutoutBackground'] += int((reversed_edge & (bp >= 0)).sum())
            foreground_color_on_background = np.all(back_rt == control_rgb[foreground, None], axis=2)
            counts['reversedEdgePairsWithForegroundColorOnBackground'] += int((reversed_edge & foreground_color_on_background).sum())

            def edge_example(index):
                row, col = divmod(index, len(offsets))
                source = foreground[row]
                return dict(frame=frame, rtSequence=rt.sequences[frame], controlSequence=control.sequences[frame],
                            foreground=front[row].tolist(), background=back[row, col].tolist(),
                            plant=terrain.describe(plant[source]), backdrop=terrain.describe(hit[source]),
                            backdropWorld=(eye + rays[source] * depth[source]).tolist(),
                            backgroundPlantVoxel=terrain.describe(bp[row, col]),
                            rt=[rt_rgb[source].tolist(), back_rt[row, col].tolist()],
                            control=[control_rgb[source].tolist(), back_control[row, col].tolist()],
                            rtForegroundMinusBackground=float(rt_contrast[row, col]),
                            controlForegroundMinusBackground=float(control_contrast[row, col]))

            edges.add((rt_contrast - control_contrast).ravel(), reversed_edge.ravel(), edge_example)
        if not 0 < frame < frames-1:
            continue
        # The center must also be plant-free. Pixels near subpixel silhouettes
        # are checked separately above against the contemporaneous control.
        candidates = np.flatnonzero(solid & (plant < 0))
        if not len(candidates):
            continue
        point = eye + rays[candidates] * depth[candidates, None]
        def sample(index):
            return sample_receiver(terrain, point, hit[candidates], face[candidates], rt, control, index, distance)
        prev_pixel, prev_ok, prev_rt, prev_control = sample(frame-1)
        next_pixel, next_ok, next_rt, next_control = sample(frame+1)
        current_rt, current_control = rt_rgb[candidates], control_rgb[candidates]
        rt_jump = impulse(prev_rt @ WEIGHTS, current_rt @ WEIGHTS, next_rt @ WEIGHTS)
        control_jump = impulse(prev_control @ WEIGHTS, current_control @ WEIGHTS, next_control @ WEIGHTS)
        stable = prev_ok & next_ok
        # A one-pixel texture sample is retained only if the neighboring control
        # captures corroborate the receiver color under the same projection.
        control_span = np.maximum(np.max(np.abs(prev_control-current_control), axis=1),
                                  np.max(np.abs(next_control-current_control), axis=1))
        control_stable = stable & (control_span <= DISPLAY_JUMP/2)
        counts['stableReceiverWindows'] += int(stable.sum())
        counts['controlStableReceiverWindows'] += int(control_stable.sum())
        counts['positiveReceiverImpulses'] += int((control_stable & (rt_jump >= DISPLAY_JUMP)).sum())
        counts['positiveControlImpulses'] += int((stable & (control_jump >= DISPLAY_JUMP)).sum())

        def receiver_example(index):
            source = candidates[index]
            rgb_rt = [v[index].round(3).tolist() for v in (prev_rt, current_rt, next_rt)]
            rgb_control = [v[index].round(3).tolist() for v in (prev_control, current_control, next_control)]
            return dict(frame=frame, rtSequence=rt.sequences[frame], controlSequence=control.sequences[frame],
                        pixels=[prev_pixel[index].tolist(), pixel[source].tolist(), next_pixel[index].tolist()],
                        world=point[index].tolist(), receiver=terrain.describe(hit[source]), face=int(face[source]),
                        rt=rgb_rt, control=rgb_control, rtLinearLuma=[linear_luma(v) for v in rgb_rt],
                        rtImpulse=float(rt_jump[index]), controlImpulse=float(control_jump[index]),
                        controlMaxChannelDrift=float(control_span[index]))

        examples.add(rt_jump, control_stable, receiver_example)
    return dict(frames=frames, extent=[width, height], stride=stride, maxRayDistance=distance,
                thresholds=dict(receiverImpulse=DISPLAY_JUMP, edgeContrast=EDGE_CONTRAST,
                                controlMaxChannelDrift=DISPLAY_JUMP/2), counts=counts,
                receiverExamples=examples.report(), reversedEdges=edges.report())


def self_test():
    class Tests(unittest.TestCase):
        def test_project_ray_roundtrip(self):
            pose = np.eye(4)
            pose[:3, 3] = [-633.2, 56.22, 239.5]
            projection = np.array([[1, 0, 0, 0], [0, 1, 0, 0], [0, 0, -1.1, -.05], [0, 0, -1, 0]])
            pixels = np.array([[10, 20], [99, 35], [0, 0]])
            rays = pixel_rays(pixels, pose, projection, 200, 160)
            np.testing.assert_allclose(project(pose[:3, 3] + 4*rays, pose, projection, 200, 160), pixels, atol=1e-10)

        def test_plant_and_opaque_backdrop_are_independent(self):
            cells = np.zeros((4, 4, 4), np.uint16)
            cells[:, 0, :] = 1
            cells[1, 1, 1] = 2
            terrain = Terrain(np.zeros(3, int), cells, np.array([OPEN, SOLID, VEGETATION]), ['water', 'stone', 'seagrass'])
            hit, face, depth, plant = terrain.cast(np.array([1.5, 2.5, 1.5]), np.array([[0., -1, 0], [1., 0, 0]]), 5)
            self.assertEqual(terrain.describe(hit[0])['block'], [1, 0, 1])
            self.assertEqual(terrain.describe(plant[0])['block'], [1, 1, 1])
            self.assertEqual((face[0], depth[0]), (3, 1.5))
            self.assertEqual(hit[1], -1)

        def test_unknown_space_blocks_certification(self):
            cells = np.array([[[1], [2], [0]]])
            terrain = Terrain(np.zeros(3, int), cells, np.array([OPEN, SOLID, UNKNOWN]), ['water', 'stone', 'unknown'])
            hit, *_ = terrain.cast(np.array([.5, 2.5, .5]), np.array([[0., -1, 0]]), 5)
            self.assertEqual(hit[0], -1)

        def test_footprint_and_impulse(self):
            corners, weight, valid = footprint(np.array([[1.25, 2.5], [9, 0]]), 10, 10)
            np.testing.assert_array_equal(corners[0], [[1, 2], [2, 2], [1, 3], [2, 3]])
            np.testing.assert_allclose(weight[0], [.375, .125, .375, .125])
            self.assertEqual(valid.tolist(), [True, False])
            self.assertEqual(impulse(60, 90, 65), 25)
            self.assertLess(impulse(60, 70, 80), 0)

        def test_palette_non_straddling_words(self):
            expected = np.arange(4096, dtype=np.uint64) % 19
            data = np.zeros((4096 + 11)//12, np.uint64)
            for i, value in enumerate(expected):
                data[i//12] |= value << np.uint64(5*(i % 12))
            np.testing.assert_array_equal(block_indices(dict(palette=list(range(19)), data=data.view(np.int64))), expected)

        def test_foreground_background_reversal(self):
            plant = np.array([[15, 37, 26]])
            backdrop = np.array([[[90, 87, 96]]])
            self.assertTrue(vegetation_color(plant)[0])
            self.assertFalse(vegetation_color(backdrop)[0, 0])
            rt, control = edge_contrasts(backdrop[:, 0], plant[:, None], plant, backdrop)
            self.assertGreater(rt[0, 0], EDGE_CONTRAST)
            self.assertLess(control[0, 0], -EDGE_CONTRAST)
            same, _ = edge_contrasts(plant, backdrop, plant, backdrop)
            self.assertLess(same[0, 0], 0)

        def test_candidate_requires_explicit_renderer_difference(self):
            fixture = dict(route='floor', motion='camera', levelDatSha256='a', jvmHostSha256='b',
                           modJarSha256='a', rtxptDllSha256='c')
            view = np.eye(4)[None]
            color = np.zeros((1, 2, 2, 3), np.uint8)
            control = Capture(color, view, view, [9], dict(fixture, experimentalWater=False))
            rt = Capture(color, view, view, [20], dict(fixture, experimentalWater=True, modJarSha256='b'))
            with self.assertRaisesRegex(ValueError, 'Renderer differs'):
                check_pair(rt, control)
            self.assertEqual(check_pair(rt, control, True), {'modJarSha256': ['a', 'b']})

        def test_single_shader_bypass_keeps_water_enabled(self):
            fixture = dict(route='floor', motion='camera', levelDatSha256='world', jvmHostSha256='host',
                           experimentalWater=True)
            view = np.eye(4)[None]
            color = np.zeros((1, 2, 2, 3), np.uint8)
            rt = Capture(color, view, view, [20], dict(fixture, fluxDepositShaderSha256='render'))
            control = Capture(color, view, view, [9], dict(fixture, fluxDepositShaderSha256='bypass'))
            with self.assertRaisesRegex(ValueError, 'water mode'):
                check_pair(rt, control, True)
            self.assertEqual(check_pair(rt, control, True, True),
                             {'fluxDepositShaderSha256': ['bypass', 'render']})
            with self.assertRaisesRegex(ValueError, 'missing the per-frame'):
                check_pair(rt, control, True, True, True)
            rt.scenes = [('stone', 'a;b')]
            control.scenes = [('stone', 'a')]
            with self.assertRaisesRegex(ValueError, 'optical section mismatch on 1 frames'):
                check_pair(rt, control, True, True, True)
            control.scenes = rt.scenes
            check_pair(rt, control, True, True, True)

    return unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(Tests)).wasSuccessful()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('rt', nargs='?', type=Path)
    parser.add_argument('control', nargs='?', type=Path)
    parser.add_argument('--region', type=Path, help='Overworld region directory of the saved fixture')
    parser.add_argument('--distance', type=float, default=14, help='Maximum ray distance in blocks')
    parser.add_argument('--stride', type=int, default=2, help='Pixel sampling stride, interleaved across frames')
    parser.add_argument('--allow-renderer-change', action='store_true', help='Permit candidate/control binary or renderer option differences')
    parser.add_argument('--same-water-mode', action='store_true', help='Require experimental water in both captures')
    parser.add_argument('--require-scene', action='store_true', help='Reject comparisons unless local receiver and global optical geometry match every frame')
    parser.add_argument('--self-test', action='store_true')
    args = parser.parse_args()
    if args.self_test:
        return 0 if self_test() else 1
    if not args.rt or not args.control or not 1 <= args.stride <= 8 or not 1 <= args.distance <= 64:
        parser.error('Specify RT and control directories, stride 1..8 and distance 1..64')
    rt, control = Capture.load(args.rt), Capture.load(args.control)
    changes = check_pair(rt, control, args.allow_renderer_change, args.same_water_mode, args.require_scene)
    region = args.region or args.rt / 'game/saves/water-sweep/dimensions/minecraft/overworld/region'
    if not region.is_dir():
        parser.error(f'Overworld region directory missing: {region}')
    terrain = Terrain.load(region, rt.pose[:, :3, 3], args.distance)
    report = audit(rt, control, terrain, args.distance, args.stride)
    report.update(rt=str(args.rt.resolve()), control=str(args.control.resolve()), region=str(region.resolve()), rendererChanges=changes)
    print(json.dumps(report, allow_nan=False, indent=2))
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
