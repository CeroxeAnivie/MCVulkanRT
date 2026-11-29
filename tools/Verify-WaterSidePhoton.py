#!/usr/bin/env python3
"""Verify RTXPT's sampled first-hit distance against the side-water boundary."""

from __future__ import annotations

import argparse
import csv
import math
import re
import statistics
from dataclasses import dataclass
from pathlib import Path


COORDINATES = re.compile(
    r"MC_DIELECTRIC_PROBE stage=coordinates sequence=(?P<sequence>\d+)"
    r".*?cameraSequence=(?P<camera_sequence>\d+) phase=(?P<phase>\S+)"
    r" uv=(?P<u>[0-9.eE+-]+),(?P<v>[0-9.eE+-]+)"
    r" signalExtent=(?P<width>\d+)x(?P<height>\d+)"
    r" signalPixelTopLeft=(?P<pixel_x>\d+),(?P<pixel_y>\d+)"
)
LOADED = re.compile(
    r"MC_DIELECTRIC_PROBE stage=loaded sequence=(?P<sequence>\d+)"
    r".*?linearRgbSignedHitDistance=\[[^,]+,[^,]+,[^,]+,(?P<distance>[^\]]+)\]"
)


@dataclass(frozen=True)
class Sample:
    sequence: int
    camera_sequence: int
    phase: str
    signal_width: int
    signal_height: int
    pixel_x: int
    pixel_y: int
    distance: float


def read_log(path: Path) -> dict[int, Sample]:
    coordinates: dict[int, re.Match[str]] = {}
    distances: dict[int, float] = {}
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        if match := COORDINATES.search(line):
            sequence = int(match["sequence"])
            if sequence in coordinates:
                raise ValueError(f"duplicate photon coordinate record for sequence {sequence}")
            coordinates[sequence] = match
        if match := LOADED.search(line):
            sequence = int(match["sequence"])
            if sequence in distances:
                raise ValueError(f"duplicate photon distance record for sequence {sequence}")
            distances[sequence] = float(match["distance"])

    if coordinates.keys() != distances.keys():
        missing_coordinates = sorted(distances.keys() - coordinates.keys())
        missing_distances = sorted(coordinates.keys() - distances.keys())
        raise ValueError(
            f"coordinate/distance records do not pair: missing coordinates={missing_coordinates}, "
            f"missing distances={missing_distances}"
        )

    samples = {}
    for sequence, match in coordinates.items():
        width, height = int(match["width"]), int(match["height"])
        pixel_x, pixel_y = int(match["pixel_x"]), int(match["pixel_y"])
        if width < 1 or height < 1 or pixel_x >= width or pixel_y >= height:
            raise ValueError(f"invalid signal pixel for sequence {sequence}")
        samples[sequence] = Sample(
            sequence=sequence,
            camera_sequence=int(match["camera_sequence"]),
            phase=match["phase"],
            signal_width=width,
            signal_height=height,
            pixel_x=pixel_x,
            pixel_y=pixel_y,
            distance=distances[sequence],
        )
    return samples


def ray_distance_to_x_plane(sample: Sample, camera: dict[str, str], plane_x: float) -> float:
    # The photon is read from a reduced-resolution signal texel, so use that
    # texel's center rather than the unquantized marker UV or the full-res pixel.
    u = (sample.pixel_x + 0.5) / sample.signal_width
    v = (sample.pixel_y + 0.5) / sample.signal_height
    projection_x = float(camera["projection0"])
    projection_y = float(camera["projection5"])
    local_x = (2.0 * u - 1.0) / projection_x
    local_y = (1.0 - 2.0 * v) / projection_y

    transform = [float(camera[f"cameraToWorld{i}"]) for i in range(16)]
    direction = (
        transform[0] * local_x + transform[1] * local_y - transform[2],
        transform[4] * local_x + transform[5] * local_y - transform[6],
        transform[8] * local_x + transform[9] * local_y - transform[10],
    )
    length = math.sqrt(sum(component * component for component in direction))
    direction_x = direction[0] / length
    if direction_x <= 0:
        raise ValueError(f"photon sequence {sample.sequence} does not point toward the pool side")
    origin_x = transform[3]
    distance = (plane_x - origin_x) / direction_x
    if distance <= 0:
        raise ValueError(f"boundary is behind photon sequence {sample.sequence}")
    return distance


def verify(log_path: Path, camera_path: Path, route: str, plane_x: float, tolerance: float) -> list[tuple[int, float, float]]:
    samples = read_log(log_path)
    with camera_path.open(encoding="utf-8-sig", newline="") as camera_file:
        cameras = {int(row["sequence"]): row for row in csv.DictReader(camera_file)}

    results = []
    seen_frames = set()
    trailing_samples = []
    for sample in samples.values():
        camera = cameras.get(sample.camera_sequence)
        if camera is None:
            trailing_samples.append(sample)
            continue
        frame = int(camera["frame"])
        if sample.phase != f"{route}-{frame}":
            raise ValueError(f"photon/camera phase mismatch: {sample.phase} vs frame {frame}")
        if frame in seen_frames:
            raise ValueError(f"duplicate capture frame {frame}")
        seen_frames.add(frame)
        expected = ray_distance_to_x_plane(sample, camera, plane_x)
        results.append((frame, sample.distance, expected))

    if seen_frames != set(range(88)):
        raise ValueError(f"capture frames are incomplete: {sorted(seen_frames)}")
    if any(sample.phase != f"{route}-88" for sample in trailing_samples) or len(trailing_samples) > 1:
        raise ValueError(f"unexpected photon samples outside the 88-frame capture: {trailing_samples}")
    errors = [abs(measured - expected) for _, measured, expected in results]
    if max(errors) > tolerance:
        worst = max(results, key=lambda row: abs(row[1] - row[2]))
        raise ValueError(
            f"first-hit distance mismatch at frame {worst[0]}: measured={worst[1]:.8f}, "
            f"boundary={worst[2]:.8f}, error={abs(worst[1] - worst[2]):.8f}"
        )
    return results


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--log", type=Path, required=True, help="hidden client.log")
    parser.add_argument("--camera", type=Path, required=True, help="pool-side camera CSV")
    parser.add_argument("--route", choices=("pool-side", "pool-flow", "pool-waterlogged", "pool-reload"),
                        default="pool-side")
    parser.add_argument("--plane-x", type=float, default=-616.0,
                        help="world X of the known outer water boundary")
    parser.add_argument("--tolerance", type=float, default=0.001)
    args = parser.parse_args()
    results = verify(args.log, args.camera, args.route, args.plane_x, args.tolerance)
    errors = [measured - expected for _, measured, expected in results]
    print(
        "WATER_SIDE_PHOTON_PASS "
        f"frames={len(results)} trailing_probe_samples={len(read_log(args.log)) - len(results)} plane_x={args.plane_x:g} "
        f"median_error={statistics.median(errors):.8g} "
        f"max_abs_error={max(map(abs, errors)):.8g} tolerance={args.tolerance:g}"
    )


if __name__ == "__main__":
    main()
