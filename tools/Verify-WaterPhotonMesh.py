#!/usr/bin/env python3
"""Compare each traced water photon with the first physical water boundary in the section meshes."""

from __future__ import annotations

import argparse
import csv
import math
import re
import statistics
import unittest
from dataclasses import dataclass
from pathlib import Path


COORDINATES = re.compile(
    r"MC_DIELECTRIC_PROBE stage=coordinates sequence=(?P<sequence>\d+)"
    r".*?cameraSequence=(?P<camera_sequence>\d+) phase=(?P<phase>\S+)"
    r".*?signalExtent=(?P<width>\d+)x(?P<height>\d+)"
    r" signalPixelTopLeft=(?P<pixel_x>\d+),(?P<pixel_y>\d+)"
)
LOADED = re.compile(
    r"MC_DIELECTRIC_PROBE stage=loaded sequence=(?P<sequence>\d+)"
    r".*?linearRgbSignedHitDistance=\[[^,]+,[^,]+,[^,]+,(?P<distance>[^\]]+)\]"
)


@dataclass(frozen=True)
class Photon:
    camera_sequence: int
    phase: str
    width: int
    height: int
    pixel_x: int
    pixel_y: int
    distance: float


def read_photons(log_path: Path) -> dict[int, Photon]:
    coordinates = {}
    distances = {}
    for line in log_path.read_text(encoding="utf-8", errors="replace").splitlines():
        if match := COORDINATES.search(line):
            sequence = int(match["sequence"])
            if sequence in coordinates:
                raise ValueError(f"duplicate coordinate record for photon {sequence}")
            coordinates[sequence] = match
        if match := LOADED.search(line):
            sequence = int(match["sequence"])
            if sequence in distances:
                raise ValueError(f"duplicate distance record for photon {sequence}")
            distances[sequence] = float(match["distance"])
    if coordinates.keys() != distances.keys():
        raise ValueError("photon coordinate and signed-distance records do not pair")

    result = {}
    for sequence, match in coordinates.items():
        photon = Photon(
            camera_sequence=int(match["camera_sequence"]),
            phase=match["phase"],
            width=int(match["width"]),
            height=int(match["height"]),
            pixel_x=int(match["pixel_x"]),
            pixel_y=int(match["pixel_y"]),
            distance=distances[sequence],
        )
        if (photon.width < 1 or photon.height < 1 or photon.pixel_x >= photon.width
                or photon.pixel_y >= photon.height or photon.distance <= 0):
            raise ValueError(f"invalid photon sample {sequence}: {photon}")
        result[sequence] = photon
    return result


def read_meshes(paths: list[Path]) -> tuple[list[tuple[float, float, float]], list[tuple[int, int, int]]]:
    vertices = []
    triangles = []
    for path in paths:
        base = len(vertices)
        for line in path.read_text(encoding="utf-8").splitlines():
            fields = line.split()
            if fields[:1] == ["v"]:
                vertices.append(tuple(map(float, fields[1:4])))
            elif fields[:1] == ["f"]:
                if len(fields) != 4:
                    raise ValueError(f"non-triangle face in {path}")
                triangles.append(tuple(base + int(index.split("/")[0]) - 1 for index in fields[1:4]))
    if not triangles:
        raise ValueError("no water mesh triangles were loaded")
    return vertices, triangles


def dot(a, b):
    return sum(x * y for x, y in zip(a, b))


def subtract(a, b):
    return tuple(x - y for x, y in zip(a, b))


def cross(a, b):
    return (a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0])


def ray_triangle_distance(origin, direction, triangle, vertices):
    a, b, c = (vertices[index] for index in triangle)
    edge_a, edge_b = subtract(b, a), subtract(c, a)
    perpendicular = cross(direction, edge_b)
    determinant = dot(edge_a, perpendicular)
    if abs(determinant) < 1e-10:
        return None
    inverse = 1.0 / determinant
    offset = subtract(origin, a)
    barycentric_a = dot(offset, perpendicular) * inverse
    if barycentric_a < 0 or barycentric_a > 1:
        return None
    perpendicular = cross(offset, edge_a)
    barycentric_b = dot(direction, perpendicular) * inverse
    if barycentric_b < 0 or barycentric_a + barycentric_b > 1:
        return None
    distance = dot(edge_b, perpendicular) * inverse
    return (distance, 1 if determinant > 0 else -1) if distance > 1e-5 else None


def first_water_boundary(origin, direction, triangles, vertices):
    # Resident sections are closed independently. At a shared water/water cap,
    # the exiting and entering triangles coincide and cancel. A lone cap is a
    # boundary and must not be ignored, even if it lies on a section plane.
    hits = sorted(hit for triangle in triangles
                  if (hit := ray_triangle_distance(origin, direction, triangle, vertices)) is not None)
    index = 0
    while index < len(hits):
        distance = hits[index][0]
        orientation_sum = 0
        while index < len(hits) and hits[index][0] - distance <= 1e-7:
            orientation_sum += hits[index][1]
            index += 1
        if orientation_sum != 0:
            return distance
    return None


def trace_camera_ray(photon: Photon, camera: dict[str, str]):
    # The radiance alpha was read from this reduced-resolution texel. Trace its
    # center through the same frame's camera matrices, not the marker's ideal UV.
    u = (photon.pixel_x + 0.5) / photon.width
    v = (photon.pixel_y + 0.5) / photon.height
    local_x = (2 * u - 1) / float(camera["projection0"])
    local_y = (1 - 2 * v) / float(camera["projection5"])
    matrix = [float(camera[f"cameraToWorld{i}"]) for i in range(16)]
    direction = (
        matrix[0] * local_x + matrix[1] * local_y - matrix[2],
        matrix[4] * local_x + matrix[5] * local_y - matrix[6],
        matrix[8] * local_x + matrix[9] * local_y - matrix[10],
    )
    length = math.sqrt(dot(direction, direction))
    return (matrix[3], matrix[7], matrix[11]), tuple(axis / length for axis in direction)


def verify(log_path: Path, camera_path: Path, mesh_paths: list[Path], route: str, tolerance: float):
    photons = read_photons(log_path)
    vertices, triangles = read_meshes(mesh_paths)
    with camera_path.open(encoding="utf-8-sig", newline="") as stream:
        cameras = {int(row["sequence"]): row for row in csv.DictReader(stream)}

    results = []
    trailing = []
    seen_frames = set()
    for photon in photons.values():
        camera = cameras.get(photon.camera_sequence)
        if camera is None:
            trailing.append(photon)
            continue
        frame = int(camera["frame"])
        if photon.phase != f"{route}-{frame}" or frame in seen_frames:
            raise ValueError(f"photon/camera frame mismatch at capture frame {frame}: {photon.phase}")
        seen_frames.add(frame)
        origin, direction = trace_camera_ray(photon, camera)
        first_hit = first_water_boundary(origin, direction, triangles, vertices)
        if first_hit is None:
            raise ValueError(f"no exported water surface intersects photon frame {frame}")
        results.append((frame, photon.distance, first_hit))

    if seen_frames != set(range(88)):
        raise ValueError(f"expected capture frames 0..87; got {sorted(seen_frames)}")
    if len(trailing) > 1 or any(photon.phase != f"{route}-88" for photon in trailing):
        raise ValueError("unexpected photon records outside the 88-frame capture")
    errors = [abs(measured - mesh) for _, measured, mesh in results]
    if max(errors) > tolerance:
        worst = max(results, key=lambda row: abs(row[1] - row[2]))
        raise ValueError(
            f"photon/mesh first hit differs at frame {worst[0]}: photon={worst[1]:.8f}, "
            f"mesh={worst[2]:.8f}, error={abs(worst[1] - worst[2]):.8f}"
        )
    return results, len(trailing)


class WaterBoundaryTests(unittest.TestCase):
    def setUp(self):
        self.vertices = [(1, -1, -1), (1, 1, -1), (1, 0, 1)]
        self.forward = (0, 1, 2)
        self.reverse = (0, 2, 1)
        self.ray = ((0, 0, 0), (1, 0, 0))

    def test_unpaired_section_cap_is_a_boundary(self):
        self.assertEqual(1, first_water_boundary(*self.ray, [self.forward], self.vertices))

    def test_matching_opposite_caps_cancel(self):
        self.assertIsNone(first_water_boundary(*self.ray, [self.forward, self.reverse], self.vertices))

    def test_unbalanced_overlapping_caps_remain_a_boundary(self):
        self.assertEqual(1, first_water_boundary(
            *self.ray, [self.forward, self.forward, self.reverse], self.vertices))


def self_test():
    result = unittest.TextTestRunner(verbosity=2).run(
        unittest.defaultTestLoader.loadTestsFromTestCase(WaterBoundaryTests))
    return 0 if result.wasSuccessful() else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--self-test", action="store_true", help="run section-cap boundary tests")
    parser.add_argument("--log", type=Path)
    parser.add_argument("--camera", type=Path)
    parser.add_argument("--mesh", type=Path, action="append", default=[],
                        help="world-coordinate OBJ dumped from one resident water section; repeat for adjacent sections")
    parser.add_argument("--route", choices=("pool-top", "pool-flow", "pool-waterlogged", "pool-side", "pool-reload"))
    parser.add_argument("--tolerance", type=float, default=0.001)
    args = parser.parse_args()
    if args.self_test:
        return self_test()
    if not args.log or not args.camera or not args.mesh or not args.route:
        parser.error("supply --log, --camera, one or more --mesh values, and --route")
    results, trailing = verify(args.log, args.camera, args.mesh, args.route, args.tolerance)
    errors = [measured - mesh for _, measured, mesh in results]
    print(
        "WATER_PHOTON_MESH_PASS "
        f"route={args.route} frames={len(results)} trailing_probe_samples={trailing} "
        f"median_error={statistics.median(errors):.8g} "
        f"max_abs_error={max(map(abs, errors)):.8g} tolerance={args.tolerance:g}"
    )


if __name__ == "__main__":
    main()
