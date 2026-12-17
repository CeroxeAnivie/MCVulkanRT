"""Offline regression probe for one confirmed flashing blade in the F3 strafe capture."""
import argparse
import json
import struct
from pathlib import Path

import numpy as np
from PIL import Image

# Rest-mesh point triangulated from the failing F3 capture. Check its raster identity
# on every frame: an occluding blade at the projected pixel is not a lighting change.
REST = np.array([161.93644373, 98.05783081, 131.80311062, 1.0])
SIZE = (2560, 1494)


def raster_plane(folder, name):
    path = folder / (name + '.f32')
    with path.open('rb') as stream:
        w, h, c = struct.unpack('<3i', stream.read(12))
    if (w, h) != SIZE or c not in (1, 4) or path.stat().st_size != 12 + 4*w*h*c:
        raise ValueError(f'Unexpected raster plane: {path}')
    return np.memmap(path, dtype='<f4', mode='r', offset=12, shape=(h, w, c))[::-1]


def rgb(folder, stage, pixel):
    with Image.open(folder / (stage + '.png')) as image:
        if image.size != SIZE:
            raise ValueError(f'Unexpected image size: {image.size}')
        return np.array(image.getpixel(pixel)[:3], dtype=int)


def observe(folder):
    camera = json.loads((folder / 'camera.json').read_text(encoding='utf-8'))
    p, t = (np.array(camera[k]).reshape(4, 4) for k in ('projection', 'viewToWorld'))
    clip_from_world = p @ np.linalg.inv(t)
    motion = raster_plane(folder, '01m-receiver-displacement')
    point = REST.copy()
    last = None
    for _ in range(8):
        clip = clip_from_world @ point
        if clip[3] <= 0:
            return None
        nx, ny, nz = clip[:3] / clip[3]
        x, y = np.floor(np.array([1 + nx, 1 - ny]) * SIZE / 2).astype(int)
        if not (0 <= x < SIZE[0] and 0 <= y < SIZE[1]):
            return None
        if (x, y) == last:
            break
        point[[0, 2]] = REST[[0, 2]] + motion[y, x, :2]
        last = (x, y)
    else:
        return None
    depth = raster_plane(folder, '01-opaque-raster-depth')[y, x, 0]
    # The camera matrix uses forward [0,1]; the depth texture uses reverse [0,1].
    if abs(depth - (1 - nz)) > depth * .001:
        return None
    pixel = (int(x), int(y))
    albedo = rgb(folder, '02a-albedo', pixel)
    if max(abs(albedo - [93, 118, 81])) > 3:
        return None
    signal = raster_plane(folder, '01i-final-gain-path')[y, x].copy()
    # Reproduce the shader's rest-coordinate lookup from the measured depth,
    # not from the approximate reference point used to track the blade.
    clip = [2*(x+.5)/SIZE[0]-1, 1-2*(y+.5)/SIZE[1], 1-float(depth), 1]
    world = np.linalg.solve(clip_from_world, clip)
    world /= world[3]
    world[[0, 2]] -= motion[y, x, :2]
    rest = clip_from_world @ world
    dst = np.floor((rest[:2]/rest[3]*[.5, -.5]+.5)*SIZE).astype(int)
    with (folder/'01b-contour.f32').open('rb') as f:
        w, h, c = struct.unpack('<3i', f.read(12))
        if (w, h, c) != (854, 498, 4):
            raise ValueError(f'Unexpected contour dimensions: {(w, h, c)}')
        grid, display = np.array([w, h]), np.array(SIZE)
        owner = ((2*dst+1)*grid)//(2*display)
        sub = dst-(2*owner*display+grid-1)//(2*grid)
        bit = int(sub[0]+3*sub[1])
        f.seek(12+16*int(owner[1]*w+owner[0]))  # Coarse row already uses shader coordinates.
        tag, endpoints, first_row, second_row = struct.unpack('<4f', f.read(16))
    if -1535 <= tag <= -1024:
        rows = [int(first_row), int(second_row), int(-tag-1024)]
        code = (rows[sub[1]] >> (3*sub[0])) & 7
        detail = f'level={code} endpoints={int(endpoints)&15},{int(endpoints)>>4} covered={bool(code)}'
    else:
        mask = int(-tag-2) if -513 <= tag < -2 else 0
        detail = f'mask=0x{mask:03x} covered={bool(mask & (1<<bit))}'
    packet = f'owner={owner.tolist()} bit={bit} {detail}'
    return pixel, rgb(folder, '01-opaque-raster', pixel), rgb(folder, '02-rt-light', pixel), signal, packet


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('world_stages', type=Path)
    stages = parser.parse_args().world_stages
    frames = [observe(stages / f'frame-{i}') for i in range(7)]
    compared = flashes = shadowed = refined = 0
    for i, item in enumerate(frames):
        if item is None:
            print(f'{i}: not visible or not the reference blade')
            continue
        pixel, raw, lit, signal, packet = item
        gain, path = signal[:3], int(signal[3])
        refined += int(path == 13)
        print(f'{i}: {pixel} raster={raw.tolist()} lit={lit.tolist()} gain={[round(float(g), 3) for g in gain]} path={path} {packet}')
        shadowed += int(max(gain) < .5)
        prev = frames[i - 1] if i else None
        if prev is not None and prev[0] != pixel and max(abs(raw - prev[1])) <= 2:
            compared += 1
            flashes += int(max(abs(lit - prev[2])) >= 12)
    if compared < 4:
        print(f'INCONCLUSIVE: only {compared} comparable moving pairs')
        return 2
    # Flattening the blade to unshadowed vanilla color also suppresses flicker.
    # This point is under shadow on the reference route; require both properties.
    ok = flashes == 0 and shadowed == sum(x is not None for x in frames) and refined > 0
    print(f'{"PASS" if ok else "FAIL"} (one blade only): pairs={compared}, flashes={flashes}, shadowed_frames={shadowed}, refined_frames={refined}')
    return 0 if ok else 1


if __name__ == '__main__':
    raise SystemExit(main())
