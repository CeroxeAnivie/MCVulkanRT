"""Check the 1122 lamp faces in texture coordinates, across still and moving RT frames."""

import argparse
import json
from pathlib import Path
import re

import numpy as np
from PIL import Image


def face_samples(rgb, corners):
    """Reproject the same 4x4 interior points of each MC texel; never sample the texel edge."""
    h, w = rgb.shape[:2]
    rows = []
    screen = corners * [w, h]
    for (u, v), (x, y) in zip(((0, 0), (1, 0), (0, 1), (1, 1)), screen):
        rows.extend(([u, v, 1, 0, 0, 0, -x*u, -x*v], [0, 0, 0, u, v, 1, -y*u, -y*v]))
    project = np.append(np.linalg.solve(rows, screen.ravel()), 1).reshape(3, 3)
    # Leave one outer texel out: a different surface may cover the silhouette between taps.
    axis = ((np.arange(1, 15)[:, None] + [.28, .43, .57, .72]) / 16).ravel()
    u, v = np.meshgrid(axis, axis)
    projected = np.stack([u, v, np.ones_like(u)], axis=-1) @ project.T
    xy = np.floor(projected[:, :, :2] / projected[:, :, 2:]).astype(int)
    inside = (xy[:, :, 0] >= 0) & (xy[:, :, 0] < w) & (xy[:, :, 1] >= 0) & (xy[:, :, 1] < h)
    luma = rgb[xy[:, :, 1].clip(0, h-1), xy[:, :, 0].clip(0, w-1)] @ [.2126, .7152, .0722]
    luma[~inside] = np.nan
    return luma.reshape(14, 4, 14, 4).transpose(0, 2, 1, 3).reshape(-1, 16)


def verify(run):
    records = re.findall(r'LAMP_FACE_ROI shot=(\S+) block=(\S+) corners= ([^\r\n]+)',
                         (run/'client.log').read_text(encoding='utf-8'))
    corners = {(name, block): np.array([list(map(float, p.split(','))) for p in values.split()])
               for name, block, values in records}
    results, failures = {}, []
    for face in ('up', 'down'):
        stages = [f'active-{i}' for i in range(6)] + [f'move-{i}' for i in range(1, 9)]
        stages += ['no-local-0', 'no-fill-0', 'no-atmosphere-0', 'native-0']
        samples = {block: {} for block in ('sea', 'pumpkin')}
        for stage in stages:
            name = f'lamp-face-{face}-{stage}'
            paths = list((run/'game/screenshots').glob('*'+name+'.png'))
            if len(paths) != 1:
                raise ValueError(f'Expected one screenshot of {name}, found {len(paths)}')
            rgb = np.array(Image.open(paths[0]).convert('RGB'))
            for block, group in samples.items():
                group[stage] = face_samples(rgb, corners[name, block])
            if face == 'up' and stage in ('active-0', 'no-local-0'):
                # Stone to the right of the pumpkin, not part of either lamp. Local lighting must survive.
                h, w = rgb.shape[:2]
                lamp = corners[name, 'pumpkin'] * [w, h]
                left = round(lamp[:, 0].max() + .12*np.ptp(lamp[:, 0]))
                top = round(lamp[:, 1].mean() - .15*np.ptp(lamp[:, 1]))
                side = max(4, round(.20*np.ptp(lamp[:, 0])))
                patch = rgb[top:top+side, left:left+side].astype(float)
                if stage == 'active-0':
                    lit_wall = patch
                else:
                    change = float(np.mean(np.abs(lit_wall-patch)))
                    results['adjacent_stone_rgb_change'] = change
                    if change < 5:
                        failures.append('Adjacent stone no longer responds to local lights')

        for block, group in samples.items():
            valid = np.all([np.isfinite(a).all(axis=1) for a in group.values()], axis=0)
            if valid.sum() < 150:
                raise ValueError(f'Too few visible texels: {block} {face} {valid.sum()}')
            group = {k: v[valid] for k, v in group.items()}
            stats = {'texels': int(valid.sum())}
            results[face+'_'+block] = stats
            for mode in ('active', 'move', 'no-local', 'no-fill', 'no-atmosphere', 'native'):
                series = np.stack([v for stage, v in group.items() if stage.rsplit('-', 1)[0] == mode])
                # P90 over texels, worst captured frame. Display luma ranges from 0 to 255.
                noise = float(np.percentile(series.std(axis=2), 90, axis=1).max())
                stats[mode+'_noise'] = noise
                if noise > 3.0:
                    failures.append(f'{face} {block} {mode} intra-texel noise {noise:.2f} > 3')
                if mode in ('active', 'move'):
                    # A texture animation may change a whole texel. Compare only the residual inside it.
                    residual = series - np.median(series, axis=2, keepdims=True)
                    flicker = float(np.percentile(np.abs(np.diff(residual, axis=0)), 95))
                    stats[mode+'_flicker'] = flicker
                    if flicker > 5.0:
                        failures.append(f'{face} {block} {mode} frame delta {flicker:.2f} > 5')
                    if series.mean() < 30 or np.percentile(series, 90)-np.percentile(series, 10) < 6:
                        failures.append(f'{face} {block} {mode} missing lit face texture')
    report = dict(results=results, failures=failures)
    (run/'lamp-face-metrics.json').write_text(json.dumps(report, indent=2)+'\n', encoding='utf-8')
    if failures:
        raise SystemExit('\n'.join(failures))
    print('LAMP_FACES_PASS: both faces of both lamps; 6 still and 8 moving frames per face')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('run', type=Path)
    verify(parser.parse_args().run)
