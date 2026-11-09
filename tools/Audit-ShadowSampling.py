"""Offline sampling limits, using vanilla alpha and adversarial cutouts.

Requires numpy and Pillow. Does not launch Minecraft or modify its resources.
The reference integrates each rectangular pixel footprint, rather than treating
every visible change during motion as an error.
"""
import argparse
import io
import json
import math
from pathlib import Path
import zipfile

import numpy as np
from PIL import Image, ImageDraw


def integral_at(prefix, x, y):
    h, w = np.array(prefix.shape) - 1
    x, y = np.clip(x, 0, w), np.clip(y, 0, h)
    ix, iy = np.minimum(x.astype(int), w - 1), np.minimum(y.astype(int), h - 1)
    fx, fy = x - ix, y - iy
    return ((1 - fy) * ((1 - fx) * prefix[iy, ix] + fx * prefix[iy, ix + 1])
            + fy * ((1 - fx) * prefix[iy + 1, ix] + fx * prefix[iy + 1, ix + 1]))


def box_average(alpha, x, y, width, height):
    prefix = np.pad(alpha.cumsum(0).cumsum(1), ((1, 0), (1, 0)))
    x0, x1, y0, y1 = x - width / 2, x + width / 2, y - height / 2, y + height / 2
    return (integral_at(prefix, x1, y1) - integral_at(prefix, x0, y1)
            - integral_at(prefix, x1, y0) + integral_at(prefix, x0, y0)) / (width * height)


def nearest(alpha, x, y):
    h, w = alpha.shape
    return alpha[np.clip(y.astype(int), 0, h - 1), np.clip(x.astype(int), 0, w - 1)]


def mip_linear(alpha, x, y):
    h, w = alpha.shape
    x, y = x - .5, y - .5
    ix, iy, fx, fy = np.floor(x), np.floor(y), x % 1, y % 1
    a = nearest(alpha, np.clip(ix, 0, w - 1), np.clip(iy, 0, h - 1))
    b = nearest(alpha, np.clip(ix + 1, 0, w - 1), np.clip(iy, 0, h - 1))
    c = nearest(alpha, np.clip(ix, 0, w - 1), np.clip(iy + 1, 0, h - 1))
    d = nearest(alpha, np.clip(ix + 1, 0, w - 1), np.clip(iy + 1, 0, h - 1))
    return (1 - fy) * ((1 - fx) * a + fx * b) + fy * ((1 - fx) * c + fx * d)


def hierarchy(alpha):
    h, w = alpha.shape
    levels = []
    for level in range(max(w, h).bit_length()):
        mw, mh = max(1, w >> level), max(1, h >> level)
        x, y = np.meshgrid((np.arange(mw) + .5) * w / mw, (np.arange(mh) + .5) * h / mh)
        levels.append(np.rint(box_average(alpha, x, y, w / mw, h / mh) * 255) / 255)
    return levels


def filtered(levels, x, y, width, height):
    span = max(width, height)
    if span <= 1.25:
        return nearest(levels[0], x, y)
    lod = np.clip(math.log2(span), 0, len(levels) - 1)
    lo, hi = int(math.floor(lod)), int(math.ceil(lod))
    h, w = levels[0].shape
    def sample(level):
        mh, mw = levels[level].shape
        return mip_linear(levels[level], x * mw / w, y * mh / h)
    return sample(lo) * (1 - lod % 1) + sample(hi) * (lod % 1)


def run(jar, output):
    output.mkdir(parents=True, exist_ok=True)
    patterns = {}
    with zipfile.ZipFile(jar) as archive:
        for name in ('oak_leaves', 'spruce_leaves', 'cherry_leaves', 'copper_grate'):
            image = Image.open(io.BytesIO(archive.read('assets/minecraft/textures/block/' + name + '.png'))).convert('RGBA')
            alpha = np.array(image)[:, :, 3]
            # The first square is the first frame of vertically packed native animation.
            patterns[name] = (alpha[:image.width] >= 26).astype(float)
    for size in (16, 64, 512):
        y, x = np.indices((size, size))
        patterns.update({
            f'checker_{size}': ((x + y) % 2 == 0).astype(float),
            f'one_texel_slits_{size}': (x % 4 == 0).astype(float),
            f'diagonal_{size}': (x == y).astype(float),
            f'sparse_holes_{size}': ((x % 4 != 0) | (y % 4 != 0)).astype(float),
        })
    results = []
    canvas = Image.new('RGB', (4 * 224, 4 * 244), '#20242b')
    draw = ImageDraw.Draw(canvas)
    for index, (name, alpha) in enumerate(patterns.items()):
        h, w = alpha.shape
        tile = Image.fromarray(np.uint8(alpha * 255)).convert('RGB').resize((208, 208), Image.Resampling.NEAREST)
        ox, oy = (index % 4) * 224 + 8, (index // 4) * 244 + 8
        canvas.paste(tile, (ox, oy)); draw.text((ox, oy + 212), name, fill='white')
        levels = hierarchy(alpha)
        phase = np.arange(65) / 64
        # Interior footprints isolate alpha sampling from actual mesh silhouettes.
        cx, cy = np.meshgrid(np.linspace(w * .35, w * .65, 9), np.linspace(h * .35, h * .65, 9))
        x, y = cx[None] + phase[:, None, None] * .97, cy[None] + phase[:, None, None] * .71
        for width, height in ((.5, .5), (1, 1), (2, 2), (4, 4), (8, 8), (8, .5)):
            truth = box_average(alpha, x, y, width, height)
            point = nearest(alpha, x, y)
            coverage = filtered(levels, x, y, width, height)
            four = sum(nearest(alpha, x + dx * width, y + dy * height)
                       for dx, dy in ((.125, .375), (-.125, -.375), (.375, -.125), (-.375, .125))) / 4
            record = {'pattern': name, 'texels_per_pixel': [width, height]}
            for label, samples in (('point', point), ('four_rays', four), ('coverage', coverage)):
                record[label + '_mae'] = float(np.abs(samples - truth).mean())
                record[label + '_motion_error_rms'] = float(np.sqrt(np.mean((np.diff(samples - truth, axis=0)) ** 2)))
            results.append(record)
    canvas.save(output / 'extreme-materials.png')
    # Two different straight boundaries, yet every coarse center sample agrees.
    centers = np.arange(-4, 5) + .5
    a, b = (centers >= .1), (centers >= .4)
    assert np.array_equal(a, b)
    report = {
        'patterns': len(patterns), 'cases': len(results), 'phases': 65,
        'straight_edge_counterexample': {'edge_positions': [.1, .4], 'identical_coarse_samples': True,
                                        'minimum_worst_case_position_error_pixels': .15},
        'scope': 'Rectangular interior single-sheet footprints; not an in-game motion or performance benchmark.',
        'conclusion': 'No universal scalar unit precision. Use projected texture footprint and topology confidence; unresolved coverage must not be fitted to a single line.',
        'results': results,
    }
    (output / 'results.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    large = [r for r in results if r['texels_per_pixel'] in ([4, 4], [8, 8])]
    print(json.dumps({'patterns': len(patterns), 'cases': len(results),
                      'isotropic_minified_motion_rms': {name: float(np.mean([r[name + '_motion_error_rms'] for r in large]))
                                                       for name in ('point', 'four_rays', 'coverage')}}, indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--minecraft-jar', type=Path, required=True)
    parser.add_argument('--output', type=Path, default=Path('build/leaf-antialias/material-audit'))
    args = parser.parse_args()
    run(args.minecraft_jar, args.output)
