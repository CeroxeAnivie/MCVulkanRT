"""Measure projected glass boundaries in the optical caustic GameTest motion capture."""
import argparse
import csv
import json
from pathlib import Path

import numpy as np
from PIL import Image


def read_rgb(folder, stage):
    with Image.open(folder / f"{stage}.png") as image:
        return np.array(image.convert("RGB"), dtype=np.float64) / 255


def linear(rgb):
    return np.where(rgb <= .04045, rgb / 12.92, ((rgb + .055) / 1.055) ** 2.4)


def sample(rgb, xy):
    x, y = np.floor(xy).astype(int).T
    u, v = (xy - np.column_stack((x, y))).T
    return (
        rgb[y, x] * ((1-u)*(1-v))[:, None] + rgb[y, x+1] * (u*(1-v))[:, None]
        + rgb[y+1, x] * ((1-u)*v)[:, None] + rgb[y+1, x+1] * (u*v)[:, None]
    )


def crossing(s, ratio, target):
    rising = np.flatnonzero((ratio[:-1] < target) & (ratio[1:] >= target))
    if not len(rising):
        return np.nan
    index = min(rising, key=lambda j: abs(s[j]))
    return s[index] + (s[index+1]-s[index]) * (target-ratio[index]) / (ratio[index+1]-ratio[index])


def measure(folder, index, center):
    camera = json.loads((folder / "camera.json").read_text(encoding="utf-8"))
    view = np.array(camera["viewToWorld"]).reshape(4, 4)
    projection = np.array(camera["projection"]).reshape(4, 4)
    lit = read_rgb(folder, "02-rt-light")
    zero = read_rgb(folder, "02-rt-light-zero-indirect")
    final = read_rgb(folder, "13-world-final")
    size = np.array(lit.shape[1::-1])
    with (folder / "01e-indirect.f32").open("rb") as native:
        fw, fh, channels = np.fromfile(native, dtype="<i4", count=3)
        irradiance = np.fromfile(native, dtype="<f4").reshape(fh, fw, channels)[:, :, :3]

    def project(position):
        clip = projection @ np.r_[np.linalg.solve(view[:3, :3], position-view[:3, 3]), 1]
        return (.5+.5*clip[:2]/clip[3]*[1, -1])*size-.5

    # Compare the same world edges each frame, not the same screen indices.
    # Use the RGB vector between both plateaus so equal-luma color edges count.
    signals = {
        "indirect": linear(lit)-linear(zero),
        "zero_indirect": linear(zero),
        "composite": linear(lit),
        "final": linear(final),
    }
    for axis in (0, 2):
        for boundary in (-1, 0, 1, 2):
            for lane in (-.5, .5, 1.5):
                along = 2-axis
                point = np.array(center, dtype=float)
                point[axis] += boundary
                point[along] += lane
                shifted = point.copy()
                shifted[along] += .1
                xy = project(point)
                tangent = project(shifted)-xy
                tangent /= np.linalg.norm(tangent)
                normal = np.array([tangent[1], -tangent[0]])
                s = np.linspace(-5, 5, 101)
                offsets = np.linspace(-2, 2, 17)
                points = xy + offsets[:, None, None]*tangent + s[None, :, None]*normal
                for stage, rgb in signals.items():
                    profile = np.median(sample(rgb, points.reshape(-1, 2)).reshape(len(offsets), len(s), 3), axis=0)
                    low, high = np.median(profile[:11], axis=0), np.median(profile[-11:], axis=0)
                    direction = high-low
                    contrast = np.linalg.norm(direction)
                    if contrast < .003:
                        continue
                    ratio = (profile-low) @ direction / contrast**2
                    lo, mid, hi = (crossing(s, ratio, v) for v in (.1, .5, .9))
                    yield dict(frame=index, camera_seq=camera["sequence"], camera_x=view[0, 3],
                               grid_width=fw, grid_height=fh, native_peak=irradiance.max(),
                               native_lit=np.any(irradiance > 0, axis=2).sum(), stage=stage,
                               axis="X" if axis == 0 else "Z", boundary=boundary, lane=lane,
                               kind="outer" if boundary in (-1, 2) else "interior",
                               contrast=contrast, width_px=hi-lo, offset_px=mid)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("capture", type=Path)
    parser.add_argument("--center", nargs=3, type=float, default=(8, -51, 8),
                        metavar=("X", "Y", "Z"), help="origin of the middle receiver block, at its top")
    args = parser.parse_args()
    frames = sorted(args.capture.glob("frame-*"), key=lambda f: int(f.name.split("-")[-1]))
    if len(frames) != 20:
        parser.error(f"expected 20 motion frames, found {len(frames)}")
    rows = [r for i, frame in enumerate(frames) for r in measure(frame, i, args.center)]
    if not rows:
        raise ValueError("no measurable optical edge")
    out = args.capture / "edge-profiles.csv"
    with out.open("w", newline="", encoding="utf-8") as file:
        writer = csv.DictWriter(file, fieldnames=rows[0].keys())
        writer.writeheader()
        writer.writerows(rows)
    grid = {(r["grid_width"], r["grid_height"]) for r in rows}
    print(f"{len(frames)} frames; native grids: {sorted(grid)}; {out}")
    for stage in ("indirect", "zero_indirect", "composite", "final"):
        for kind in ("outer", "interior"):
            for phase, indices in (("hold", {0, 1, 10, 19}), ("motion", set(range(2, 19))-{10})):
                values = [r for r in rows if r["stage"] == stage and r["kind"] == kind and r["frame"] in indices
                          and np.isfinite(r["width_px"]) and 0 <= r["width_px"] <= 10]
                if not values:
                    continue
                width = np.quantile([r["width_px"] for r in values], [.5, .9])
                offset = np.quantile([abs(r["offset_px"]) for r in values], [.5, .9])
                print(f"{stage:14} {kind:8} {phase:6} n={len(values):3} width median/P90={width.round(2)} px; "
                      f"absolute edge offset median/P90={offset.round(2)} px")


if __name__ == "__main__":
    main()
