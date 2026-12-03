#!/usr/bin/env python3
"""Verify RTXPT's sampled first-hit distance against the side-water boundary."""

from __future__ import annotations

import argparse
import statistics
from pathlib import Path

from water_photon import Photon, read_camera_by_sequence, read_photons, trace_camera_ray


def ray_distance_to_x_plane(sample: Photon, camera: dict[str, str], plane_x: float) -> float:
    origin, direction = trace_camera_ray(sample, camera)
    direction_x = direction[0]
    if direction_x <= 0:
        raise ValueError(f"photon sequence {sample.sequence} does not point toward the pool side")
    distance = (plane_x - origin[0]) / direction_x
    if distance <= 0:
        raise ValueError(f"boundary is behind photon sequence {sample.sequence}")
    return distance


def verify(log_path: Path, camera_path: Path, route: str, plane_x: float, tolerance: float):
    samples = read_photons(log_path, require_uv=True)
    cameras = read_camera_by_sequence(camera_path)

    results = []
    seen_frames = set()
    trailing_samples = []
    for sample in samples:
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
    return results, len(trailing_samples)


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
    results, trailing = verify(args.log, args.camera, args.route, args.plane_x, args.tolerance)
    errors = [measured - expected for _, measured, expected in results]
    print(
        "WATER_SIDE_PHOTON_PASS "
        f"frames={len(results)} trailing_probe_samples={trailing} plane_x={args.plane_x:g} "
        f"median_error={statistics.median(errors):.8g} "
        f"max_abs_error={max(map(abs, errors)):.8g} tolerance={args.tolerance:g}"
    )


if __name__ == "__main__":
    main()
