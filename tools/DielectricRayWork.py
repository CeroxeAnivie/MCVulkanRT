"""Select exact refinement rays from a fixed-view capture and extract probe work totals."""

import argparse
from collections import defaultdict
from pathlib import Path
import re

import numpy as np

from capture_artifacts import read_json
from replay_capture import pixel_rays, project
from replay_preparation import write_json


def texture(path):
    with path.open('rb') as stream:
        w, h, channels = np.fromfile(stream, dtype='<i4', count=3)
        if min(w, h) <= 0 or channels != 4 or path.stat().st_size != 12 + 16 * int(w) * int(h):
            raise ValueError(f'Invalid RGBA32F capture: {path}')
        return np.fromfile(stream, dtype='<f4').reshape(h, w, channels)


def select_points(capture, viewport):
    camera = read_json(capture / 'camera.json')
    pose = np.array(camera['viewToWorld']).reshape(4, 4)
    projection = np.array(camera['projection']).reshape(4, 4)
    coarse = texture(capture / '08b-interface-radiance-distance.f32')
    atlas = texture(capture / '08c-interface-refinement.f32')
    if coarse.shape != atlas.shape:
        raise ValueError(f'Coarse signal and refinement atlas extents differ: {capture}')
    grid = np.array(coarse.shape[1::-1])
    viewport = np.array(viewport)
    stride = (viewport + grid - 1) // grid
    if np.any((stride < 1) | (stride > 4)):
        raise ValueError('Viewport/grid stride is outside the shader contract')
    metadata_texels = (int(grid.prod()) + 3) // 4
    atlas = atlas.reshape(-1, 4)
    pointers = atlas[:metadata_texels].ravel()[:grid.prod()]
    # Native atlas coordinates and screen ray coordinates both start at the top left.
    cells = np.flatnonzero((pointers > 0) & (coarse[..., 3].ravel() > 0))
    if not len(cells):
        raise ValueError(f'No exact refinement cell with a coarse medium hit: {capture}')
    xy = np.column_stack((cells % grid[0], cells // grid[0]))
    begin = (2 * xy * viewport + grid - 1) // (2 * grid)
    end = (2 * (xy + 1) * viewport + grid - 1) // (2 * grid)
    jobs = pointers[cells].astype(int) - 1
    if np.any(jobs + 1 != pointers[cells]) or np.any(metadata_texels + (jobs + 1) * stride.prod() > len(atlas)):
        raise ValueError(f'Invalid exact atlas pointer: {capture}')
    offsets = np.array([(x, y) for y in range(stride[1]) for x in range(stride[0])])
    pixels = begin[:, None] + offsets
    payload = atlas[metadata_texels + jobs[:, None] * stride.prod() + np.arange(len(offsets))]
    cell_index, lane = np.where(np.all(pixels < end[:, None], axis=2) & (payload[..., 3] > 0)
                                & np.isfinite(payload).all(axis=2))
    pixels = pixels[cell_index, lane]
    if not len(pixels):
        raise ValueError(f'No exact viewport ray with a medium hit: {capture}')
    # Pick a positive hit near the center of each occupied region of a 3x2 grid.
    origin = pose[:3, 3]
    points = []
    for row in range(2):
        for column in range(3):
            region = np.array([column, row])
            options = np.flatnonzero(np.all(pixels * [3, 2] // viewport == region, axis=1))
            if not len(options):
                continue
            center = (region + .5) * viewport / [3, 2]
            index = options[np.argmin(np.sum((pixels[options] - center) ** 2, axis=1))]
            pixel = pixels[index:index + 1]
            cell = cell_index[index]
            signal = payload[cell, lane[index]]
            direction = pixel_rays(pixel, pose, projection, *viewport)[0]
            coarse_direction = pixel_rays(xy[cell:cell + 1], pose, projection, *grid)[0]
            world = origin + direction * signal[3]
            if not np.allclose(project(world[None], pose, projection, *viewport), pixel, rtol=0, atol=1e-6):
                raise ValueError('Selected world point fails viewport projection round trip')
            points.append(dict(pixel=pixel[0].tolist(), coarseCell=xy[cell].tolist(),
                               atlasJob=int(jobs[cell]), world=world.tolist(), signal=signal.tolist(),
                               coarseSignal=coarse[xy[cell, 1], xy[cell, 0]].tolist(),
                               direction=direction.tolist(), coarseDirection=coarse_direction.tolist()))
    return dict(sequence=camera['sequence'], eye=origin.tolist(), viewport=viewport.tolist(),
                grid=grid.tolist(), points=points)


COUNTERS = ('pathSteps', 'boundaryContactQueries', 'terminalShadings', 'resumedBranches',
            'shadowSamples', 'lightTreeNodes', 'lightCandidates')
PROBE_LINE = re.compile(r'\bRTXPT_DIELECTRIC_(PROBE|VIEWPORT_PROBE) (.*)')


def parse_log(log, target):
    if 'points' in target:
        if not target['points']:
            raise ValueError('Probe validation requires a selected point')
        target = {**target, **target['points'][0]}
    traces = defaultdict(list)
    outputs = defaultdict(list)
    with log.open(encoding='utf-8-sig', errors='replace') as stream:
        for line in stream:
            if match := PROBE_LINE.search(line):
                tag, text = match.groups()
                values = dict(item.split('=', 1) for item in text.split() if '=' in item)
                if 'sequence' in values:
                    sequence = int(values['sequence'])
                    if tag == 'PROBE' and text.startswith('output '):
                        outputs[sequence].append(values)
                    else:
                        traces[sequence, tag].append(values)
    if not traces or any((sequence, tag) not in traces for sequence, _ in list(traces)
                         for tag in ('PROBE', 'VIEWPORT_PROBE')):
        raise ValueError('Expected both coarse and viewport traces for every probe frame')
    results = []
    for (sequence, tag), rows in sorted(traces.items()):
        headers = [row for row in rows if 'count' in row]
        records = [row for row in rows if 'slot' in row]
        if tag == 'VIEWPORT_PROBE':
            pixel, extent, direction = target['pixel'], target['viewport'], target['direction']
        else:
            pixel, extent, direction = target['coarseCell'], target['grid'], target['coarseDirection']
        actual_pixel = [int(headers[0][k]) for k in ('x', 'y')] if headers else None
        actual_extent = [int(headers[0][k]) for k in ('width', 'height')] if headers else None
        events = [int(row['event']) for row in records]
        if (len(headers) != 1 or len(records) != int(headers[0]['count'])
                or events[:2] != [1, 2]
                or events[-2:] != [34, 16] or events.count(34) != 1
                or [int(row['slot']) for row in records] != list(range(len(records)))
                or actual_pixel != pixel or actual_extent != extent):
            raise ValueError(f'Incomplete probe or wrong pixel in {tag} frame {sequence}')
        eye = [float(records[0][f'f{i}']) for i in range(3)]
        if not np.allclose(eye, target['eye'], rtol=0, atol=1e-4):
            raise ValueError(f'Wrong camera origin in {tag} frame {sequence}: {eye}')
        actual_direction = [float(records[1][f'f{i}']) for i in range(3)]
        if not np.allclose(actual_direction, direction, rtol=0, atol=1e-4):
            raise ValueError(f'Wrong camera direction in {tag} frame {sequence}: {actual_direction}')
        work = records[-2]
        counts = [int(work[f'i{i}']) for i in range(3)] + [int(float(work[f'f{i}'])) for i in range(4)]
        signal = [float(records[-1][f'f{i}']) for i in range(4)]
        if not np.isfinite(signal).all() or signal[3] <= 0:
            raise ValueError(f'Expected a resolved dielectric hit in {tag} frame {sequence}')
        if tag == 'PROBE':
            matched = [row for row in outputs[sequence] if row.get('status') == 'ok']
            if len(matched) != 1:
                raise ValueError(f'Expected one successful world-point mapping in frame {sequence}')
            output = matched[0]
            world = [float(output[f'world{axis}']) for axis in 'XYZ']
            coarse_signal = [float(output[k]) for k in ('r', 'g', 'b', 'a')]
            if (not np.allclose(world, target['world'], rtol=0, atol=1e-5)
                    or [int(output[k]) for k in ('x', 'y')] != pixel
                    or not np.isclose(coarse_signal[3], target['coarseSignal'][3], rtol=2e-3, atol=2e-4)):
                raise ValueError(f'World point or coarse hit distance differs from fixed capture in frame {sequence}')
        elif not np.isclose(signal[3], target['signal'][3], rtol=2e-3, atol=2e-4):
            raise ValueError(f'Viewport hit distance differs from fixed capture in frame {sequence}')
        results.append(dict(sequence=sequence, lane=tag, pixel=pixel, signal=signal,
                            coarseSignal=coarse_signal if tag == 'PROBE' else None,
                            traceComplete=not bool(int(headers[0]['overflow'])),
                            recordedEvents=len(records),work=dict(zip(COUNTERS, counts))))
    return results


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    select = commands.add_parser('select')
    select.add_argument('capture', type=Path)
    select.add_argument('output', type=Path)
    select.add_argument('--viewport', type=int, nargs=2, required=True)
    analyze = commands.add_parser('analyze')
    analyze.add_argument('log', type=Path)
    analyze.add_argument('target', type=Path)
    analyze.add_argument('output', type=Path)
    args = parser.parse_args()
    if args.command == 'select':
        write_json(args.output, select_points(args.capture, args.viewport))
    else:
        write_json(args.output, parse_log(args.log, read_json(args.target)))
