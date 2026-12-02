"""Reconstruct the two glass resolve policies from actual probe taps on a known world plane."""

import numpy as np

WORLD = np.array([-686., 66.921875, 254.546875])


def match(sample, pixel, extent, pose, projection):
    if sample is None or not np.isfinite(sample).all() or sample[3] <= 0:
        return None
    ndc = (np.array(pixel) + .5) / extent * [2, -2] + [-1, 1]
    near = np.linalg.solve(projection, [*ndc, 0, 1])
    direction = pose[:3, :3] @ (near[:3] / near[3])
    dx = direction[0] / np.linalg.norm(direction)
    error = abs(dx * sample[3] - (WORLD[0] - pose[0, 3]))
    return np.array(sample[:3]) if error <= max(.002, sample[3] * .00004) else None


def resolve(pixel, viewport, size, pose, projection, taps, exact):
    exact_rgb = match(exact, pixel, viewport, pose, projection)
    position = (np.array(pixel) + .5) * size / viewport - .5
    corner = np.floor(position + .5).astype(int)
    step = np.where(position >= corner, 1, -1)
    dx, dy = abs(position - corner)
    weights = np.array([(1-dx)*(1-dy), dx*(1-dy), (1-dx)*dy, dx*dy])
    colors = []
    for offset in ([0, 0], [1, 0], [0, 1], [1, 1]):
        xy = tuple(corner + step * offset)
        if xy not in taps and np.all(np.array(xy) >= 0) and np.all(np.array(xy) < size):
            raise ValueError(f'coarse tap missing at {xy}')
        colors.append(match(taps.get(xy), xy, size, pose, projection))
    if exact_rgb is not None:
        colors[0] = exact_rgb
    valid = np.array([c is not None and w > 0 for c, w in zip(colors, weights)])
    if not valid.any():
        return None, None, False
    h_first = bool(valid[1] and (not valid[2] or weights[1] >= weights[2]))
    ref = colors[0 if valid[0] else 1 if h_first else 2 if valid[2] else 3]
    rgb = np.array([np.zeros(3) if c is None else c for c in colors])
    valid &= np.all(np.maximum(rgb, ref) <= 2.5 * np.minimum(rgb, ref) + .001, axis=1)
    if valid[0]:
        valid[3] &= valid[1] or valid[2]
    elif not valid[3]:
        valid[1] &= h_first
        valid[2] &= not h_first
    legacy = np.average(rgb[valid], axis=0, weights=weights[valid])
    return legacy, exact_rgb if exact_rgb is not None else legacy, exact_rgb is not None


def eligible(cell, taps, size):
    center = np.array(taps[cell]); other_rays = []
    for dx in (-1, 0, 1):
        for dy in (-1, 0, 1):
            xy = (cell[0]+dx, cell[1]+dy)
            if xy == cell or not (0 <= xy[0] < size[0] and 0 <= xy[1] < size[1]):
                continue
            if xy not in taps:
                return None  # The logged 3x3 window is centered on the projected world UV.
            other_rays.append(np.array(taps[xy]))
    def metric(value):
        rgb = np.maximum(value[:3], 0)
        return np.sqrt(rgb / (1 + rgb))
    return bool(center[3] >= 0 and any((center[3] > 0) != (s[3] > 0) or
                (center[3] > 0 and np.any(abs(metric(center)-metric(s)) > .075)) for s in other_rays))


def display8(rgb):
    return None if rgb is None else np.rint(255 * np.clip(rgb, 0, 1)**(1/2.2)).astype(int).tolist()
