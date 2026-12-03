"""Compare the same water interface, GPU path and displayed color across a hidden sweep."""

import argparse
import csv
import json
import math
import re
from pathlib import Path

from capture_artifacts import read_json


def verify(directory, first, last):
    fixture = read_json(directory / 'water-fixture.json')
    route, motion = fixture['route'], fixture.get('motion', 'camera')
    log = (directory / 'client.log').read_text(encoding='utf-8', errors='replace')
    if 'RT_WORLD_PRESENTATION_STOPPED' in log or f'route={route}, frames=88' not in log:
        raise ValueError('Missing complete RT presentation')
    with next((directory / 'benchmark').glob('*-camera.csv')).open() as stream:
        rows = list(csv.DictReader(stream))
    poses = {tuple(row[f'cameraToWorld{i}'] for i in range(16)) for row in rows}
    if len(rows) != 88 or (motion == 'waves') != (len(poses) == 1):
        raise ValueError(f'Unexpected camera trajectory for {motion}: {len(poses)} distinct poses')
    normals, colors, residuals = [], [], []
    for index in range(first, last + 1):
        phase = re.escape(f'{route}-{index}') + r' '
        camera = re.search(r'stage=coordinates sequence=(\d+) revision=(\d+) .*?phase=' + phase + r'.*?signalPixelTopLeft=(\d+),(\d+)', log)
        if not camera:
            raise ValueError(f'Missing host coordinates at {index}')
        seq, rev, x, y = camera.groups()
        native = rf'RTXPT_DIELECTRIC_PROBE sequence={seq} '
        header = re.search(native + rf'revision={rev} .*?x={x} y={y} count=(\d+) overflow=0', log)
        events = re.findall(native + r'slot=(\d+) event=\d+ name=(\S+) i0=(\d+) i1=\d+ i2=(\d+) f0=(\S+) f1=(\S+) f2=(\S+) f3=(\S+)', log)
        if not header or [int(e[0]) for e in events] != list(range(int(header[1]))):
            raise ValueError(f'Incomplete photon at {index}, sequence {seq}')
        slopes, branches, signal = [], [], None
        for _, name, path, detail, *values in events:
            v = tuple(map(float, values[:3]))
            if not all(math.isfinite(c) for c in v):
                raise ValueError(f'Nonfinite {name} at {index}')
            if name == 'normal' and path == '0' and detail == '2': slopes.append(v)
            if name in ('terminal-contribution', 'escape-contribution'): branches.append(v)
            if name == 'signal': signal = v
        if not slopes or not branches or signal is None:
            raise ValueError(f'Missing optical normal, endpoint or signal at {index}')
        residuals.append(max(abs(sum(c) - s) for c, s in zip(zip(*branches), signal)))
        normals.append(slopes[0])
        pixel = re.search(rf'stage=tracked-color sequence={seq} phase=' + phase + r'.*?rgba=\[([^\]]+)\]', log)
        if not pixel: raise ValueError(f'Missing final color at {index}')
        colors.append(tuple(float(c) for c in pixel[1].split(',')[:3]))
    normal_span = max(math.dist(normals[0], n) for n in normals)
    if motion == 'waves' and normal_span < 1e-5: raise ValueError('Normal remained frozen while the wave clock advanced')
    if max(residuals) > 1e-4: raise ValueError(f'Optical branch sum mismatch: {max(residuals)}')
    return dict(motion=motion, frames=len(rows), poses=len(poses), sample=[first,last], normalSpan=normal_span,
                maxPowerResidual=max(residuals), finalRgb8=[[round(v*255) for v in rgb] for rgb in colors])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    parser.add_argument('--first', type=int, default=58)
    parser.add_argument('--last', type=int, default=62)
    args = parser.parse_args()
    print(json.dumps(verify(args.directory, args.first, args.last)))
