"""Project fixed world markers into a WaterSweepCapture and write detector JSONL to stdout.

Targets file: [{"name":"plate", "point":[-631.5,79,240.5],
                "match":{"dominant":["r","b"],"margin":12},
                "refraction":{"planeY":74.8889,"fromIor":1.333,"toIor":1.0},
                "occludedSequences":[[1030,1033]], "edgeMarginPixels":1}]
Choose points inside the intended visible face. Match accepts dominant channels
(all must exceed all other channels by margin, in RGBA8 byte units), inclusive
minRgb/maxRgb byte triples, or both. Occlusion ranges are optional and inclusive;
they must be based on the fixture, never on candidate pixel colors.
Refraction is optional. It models one horizontal interface with the camera
and target on opposite sides. fromIor applies to the camera side.
"""

import argparse
import csv
from dataclasses import dataclass
import json
import math
from pathlib import Path
import sys


CAMERA_COLUMNS = tuple(f"cameraToWorld{i}" for i in range(16))
PROJECTION_COLUMNS = tuple(f"projection{i}" for i in range(16))
RIGID_TOLERANCE = 1e-5  # CameraFrame rotation comes from an MC float matrix.
RGB_CHANNELS = ("r", "g", "b")
RGBA_BYTES = 4
REFRACTION_BISECTION_STEPS = 52
# Pool source cells occupy Y=74 and their top is the quantized unoffset 8/9 height.
POOL_UP_PLANE_Y = 74 + round(4096 * (8 / 9)) / 4096
POOL_UP_TARGETS = [
    {"name": f"magenta-{label}", "point": [-631.5, 79, z],
     "match": {"dominant": ["r", "b"], "margin": 12}, "edgeMarginPixels": 1,
     "refraction": {"planeY": POOL_UP_PLANE_Y, "fromIor": 1.333, "toIor": 1.0}}
    for label, z in (("near", 237.5), ("middle", 240.5), ("far", 242.5))
]
# POOL_COMMANDS uses inclusive block coordinates. These are world-space face bounds.
POOL_WATER_XZ = (-637, -616, 233, 247)
POOL_OPAQUE_BOXES = (
    ("floor", (-638, 68, 232), (-615, 69, 248)),
    ("west-wall", (-638, 69, 232), (-637, 76, 248)),
    ("east-wall", (-616, 69, 232), (-615, 76, 248)),
    ("north-wall", (-637, 69, 232), (-616, 76, 233)),
    ("south-wall", (-637, 69, 247), (-616, 76, 248)),
    ("magenta-plate", (-634, 79, 235), (-625, 80, 245)),
    ("cyan-marker", (-616, 76, 235), (-615, 79, 245)),
)
POOL_SIDE_OPAQUE_BOXES = tuple(box for box in POOL_OPAQUE_BOXES if box[0] != "east-wall") + (
    ("east-wall-lower", (-616, 69, 232), (-615, 72, 248)),
    ("east-wall-upper", (-616, 73, 232), (-615, 76, 248)),
    ("east-wall-south", (-616, 72, 232), (-615, 73, 239)),
    ("east-wall-north", (-616, 72, 242), (-615, 73, 248)),
)
POOL_MARKER_Z = (("near", 237.5), ("middle", 240.5), ("far", 242.5))
POOL_FLOOR_TARGETS = [
    {"name": f"yellow-{label}", "point": [-629.5, 69, z],
     "match": {"dominant": ["r", "g"], "margin": 12}, "edgeMarginPixels": 1}
    for label, z in POOL_MARKER_Z
]
POOL_TOP_TARGETS = [
    {"name": f"yellow-{label}", "point": [-627.5, 68.5, z],
     "match": {"dominant": ["r", "g"], "margin": 12}, "edgeMarginPixels": 1,
     "refraction": {"planeY": POOL_UP_PLANE_Y, "fromIor": 1.0, "toIor": 1.333}}
    for label, z in POOL_MARKER_Z
] + [
    {"name": f"cyan-{label}", "point": [-616, 77.5, z],
     "match": {"dominant": ["g", "b"], "margin": 12}, "edgeMarginPixels": 1}
    for label, z in POOL_MARKER_Z
]
POOL_SIDE_TARGETS = [
    {"name": "cyan-side", "point": [-614.5, 72.5, 241.5],
     "match": {"dominant": ["g", "b"], "margin": 12}, "edgeMarginPixels": 1}
]
POOL_FIXTURES = {"pool-up": POOL_UP_TARGETS, "pool-top": POOL_TOP_TARGETS,
                 "pool-floor": POOL_FLOOR_TARGETS, "pool-side": POOL_SIDE_TARGETS}


@dataclass(frozen=True)
class MarkerMatch:
    strong: tuple
    weak: tuple
    margin: int
    low: tuple
    high: tuple

    def accepts(self, rgb):
        if any(not low <= value <= high for value, low, high in zip(rgb, self.low, self.high)):
            return False
        return not self.strong or min(rgb[i] for i in self.strong) - max(rgb[i] for i in self.weak) >= self.margin


@dataclass(frozen=True)
class Refraction:
    plane_y: float
    from_ior: float
    to_ior: float

    def interface_point(self, camera, target):
        eye_side = camera[1] - self.plane_y
        target_side = target[1] - self.plane_y
        if not (eye_side < 0 < target_side or target_side < 0 < eye_side):
            raise ValueError("refraction requires camera and target on opposite sides of planeY")

        dx, dz = target[0] - camera[0], target[2] - camera[2]
        distance = math.hypot(dx, dz)
        if distance == 0:
            return camera[0], self.plane_y, camera[2]
        eye_height, target_height = abs(eye_side), abs(target_side)
        low, high = 0.0, 1.0
        # As the crossing moves toward the target, n_from*sin(theta_from) increases
        # and n_to*sin(theta_to) decreases. They bracket equality at the endpoints.
        for _ in range(REFRACTION_BISECTION_STEPS):
            fraction = (low + high) / 2
            from_run = distance * fraction
            to_run = distance * (1 - fraction)
            from_sine = from_run / math.hypot(from_run, eye_height)
            to_sine = to_run / math.hypot(to_run, target_height)
            if self.from_ior * from_sine < self.to_ior * to_sine:
                low = fraction
            else:
                high = fraction
        fraction = (low + high) / 2
        return camera[0] + fraction * dx, self.plane_y, camera[2] + fraction * dz


@dataclass(frozen=True)
class Target:
    name: str
    point: tuple
    match: MarkerMatch
    occluded_sequences: tuple
    edge_margin: int
    refraction: Refraction | None


def number_tuple(values, size, label, valid):
    if not isinstance(values, list) or len(values) != size or not all(valid(value) for value in values):
        raise ValueError(f"{label} must contain {size} valid numbers")
    return tuple(values)


def byte_value(value):
    return type(value) is int and 0 <= value <= 255


def nonnegative_int(value):
    return type(value) is int and value >= 0


def finite_number(value):
    return type(value) in (int, float) and math.isfinite(value)


def parse_match(spec):
    if not isinstance(spec, dict) or not spec or spec.keys() - {"dominant", "margin", "minRgb", "maxRgb"}:
        raise ValueError("match must specify dominant and/or minRgb/maxRgb")
    if "margin" in spec and "dominant" not in spec:
        raise ValueError("match.margin requires dominant channels")
    dominant = spec.get("dominant", [])
    if "dominant" in spec and (not isinstance(dominant, list) or not 1 <= len(dominant) <= 2
                               or any(channel not in RGB_CHANNELS for channel in dominant)
                               or len(set(dominant)) != len(dominant)):
        raise ValueError("match.dominant needs one or two distinct channels from r, g, b")
    margin = spec.get("margin", 1)
    if not byte_value(margin) or margin == 0:
        raise ValueError("match.margin must be an integer from 1 to 255")
    low = number_tuple(spec.get("minRgb", [0] * 3), 3, "match.minRgb", byte_value)
    high = number_tuple(spec.get("maxRgb", [255] * 3), 3, "match.maxRgb", byte_value)
    if any(a > b for a, b in zip(low, high)):
        raise ValueError("match.minRgb cannot exceed match.maxRgb")
    strong = tuple(RGB_CHANNELS.index(channel) for channel in dominant)
    weak = tuple(i for i in range(3) if i not in strong)
    return MarkerMatch(strong, weak, margin, low, high)


def parse_refraction(spec):
    if not isinstance(spec, dict) or spec.keys() != {"planeY", "fromIor", "toIor"}:
        raise ValueError("refraction requires planeY, fromIor, and toIor")
    plane_y, from_ior, to_ior = (spec[key] for key in ("planeY", "fromIor", "toIor"))
    if not all(map(finite_number, (plane_y, from_ior, to_ior))) or min(from_ior, to_ior) <= 0:
        raise ValueError("refraction values must be finite and both IORs must be positive")
    return Refraction(plane_y, from_ior, to_ior)


def parse_targets(specs):
    if not isinstance(specs, list) or not specs:
        raise ValueError("targets must be a nonempty JSON array")
    targets = {}
    for index, spec in enumerate(specs):
        if not isinstance(spec, dict):
            raise ValueError(f"target {index} must be an object")
        name = spec.get("name")
        if not isinstance(name, str) or not name.strip() or name in targets:
            raise ValueError(f"target {index} must have a unique nonempty name")
        try:
            if spec.keys() - {"name", "point", "match", "occludedSequences", "edgeMarginPixels", "refraction"}:
                raise ValueError("unknown target field")
            point = number_tuple(spec.get("point"), 3, "point", finite_number)
            match = parse_match(spec.get("match"))
            refraction = parse_refraction(spec["refraction"]) if "refraction" in spec else None
            if refraction is not None and point[1] == refraction.plane_y:
                raise ValueError("refracted target must lie off planeY")
            margin = spec.get("edgeMarginPixels", 0)
            if not nonnegative_int(margin):
                raise ValueError("edgeMarginPixels must be a nonnegative integer")
            ranges = spec.get("occludedSequences", [])
            if not isinstance(ranges, list):
                raise ValueError("occludedSequences must be an array of inclusive sequence ranges")
            ranges = tuple(number_tuple(pair, 2, "occludedSequences range", nonnegative_int) for pair in ranges)
            if any(first > last for first, last in ranges):
                raise ValueError("occluded sequence range start cannot exceed end")
        except (ValueError, OverflowError) as error:
            raise ValueError(f"target {name!r}: {error}") from error
        targets[name] = Target(name, point, match, ranges, margin, refraction)
    return tuple(targets.values())


def read_camera_rows(camera_csv):
    rows = csv.DictReader(camera_csv, strict=True)
    required = {"frame", "sequence", *CAMERA_COLUMNS, *PROJECTION_COLUMNS}
    fields = rows.fieldnames or []
    if len(fields) != len(set(fields)) or not required.issubset(fields):
        raise ValueError("camera CSV is missing required columns or has duplicate columns")
    cameras = []
    for frame, row in enumerate(rows):
        try:
            if None in row or None in row.values():
                raise ValueError("column count does not match the header")
            if int(row["frame"]) != frame:
                raise ValueError(f"expected raw frame index {frame}, got {row['frame']!r}")
            sequence = int(row["sequence"])
            if sequence < 0:
                raise ValueError("sequence must be nonnegative")
            camera = tuple(float(row[name]) for name in CAMERA_COLUMNS)
            projection = tuple(float(row[name]) for name in PROJECTION_COLUMNS)
            if not all(map(math.isfinite, (*camera, *projection))):
                raise ValueError("camera and projection matrices must be finite")
            validate_rigid(camera)
        except ValueError as error:
            raise ValueError(f"camera CSV line {rows.line_num}: {error}") from error
        cameras.append((sequence, camera, projection))
    if not cameras:
        raise ValueError("camera CSV has no frames")
    return cameras


def validate_rigid(matrix):
    def close(a, b):
        return math.isclose(a, b, rel_tol=0, abs_tol=RIGID_TOLERANCE)

    rotation = tuple(matrix[i:i + 3] for i in (0, 4, 8))
    if (not all(close(a, b) for a, b in zip(matrix[12:], (0, 0, 0, 1)))
            or not all(close(sum(a * b for a, b in zip(left, right)), float(i == j))
                       for i, left in enumerate(rotation) for j, right in enumerate(rotation))):
        raise ValueError("cameraToWorld is not a rigid affine transform")


def project_pixel(point, camera, projection, width, height):
    # Row-major cameraToWorld is [R,t]; its rigid inverse applies R^T to (point-t).
    delta = tuple(point[i] - camera[4 * i + 3] for i in range(3))
    eye = tuple(sum(camera[4 * row + col] * delta[row] for row in range(3)) for col in range(3)) + (1,)
    x, y, z, w = (sum(projection[row + col] * eye[col] for col in range(4)) for row in (0, 4, 8, 12))
    # CameraFrame already converts reverse Z to forward [0,w]; X and Y stay in GL orientation.
    if not all(map(math.isfinite, (x, y, z, w))) or not (w > 0 and -w <= x < w and -w <= y < w and 0 <= z <= w):
        return None
    return min(width - 1, int((x / w + 1) * (width / 2))), min(height - 1, int((y / w + 1) * (height / 2)))


def srgb_to_linear(value):
    return value / 12.92 if value <= 0.04045 else ((value + 0.055) / 1.055) ** 2.4


def segment_box_entry(start, end, lower, upper):
    """Find where the open ray segment enters the interior of an opaque box."""
    enter, leave = 0.0, 1.0
    for origin, dest, low, high in zip(start, end, lower, upper):
        delta = dest - origin
        if delta == 0:
            if not low < origin < high:
                return None
            continue
        t1, t2 = sorted(((low - origin) / delta, (high - origin) / delta))
        enter, leave = max(enter, t1), min(leave, t2)
        if enter >= leave:
            return None
    return enter


def pool_occluder(eye, target, interface, boxes=POOL_OPAQUE_BOXES):
    legs = ((eye, target),) if interface is None else ((eye, interface), (interface, target))
    for start, end in legs:
        first_hit, first_name = 1.0, None
        for name, lower, upper in boxes:
            hit = segment_box_entry(start, end, lower, upper)
            if hit is not None and hit < first_hit:
                first_hit, first_name = hit, name
        if first_name is not None:
            return first_name
    return None


def iter_frames(cameras, rgba, extent, targets, encoding, diagnostic=None, *, pool_geometry=False):
    width, height = extent
    frame_bytes = width * height * RGBA_BYTES
    actual_bytes = rgba.seek(0, 2)
    expected_bytes = len(cameras) * frame_bytes
    if actual_bytes != expected_bytes:
        raise ValueError(f"RGBA size mismatch: expected {expected_bytes} bytes for {len(cameras)} frames "
                         f"at {width}x{height}, got {actual_bytes}")
    if any(2 * target.edge_margin >= min(extent) for target in targets):
        raise ValueError("edgeMarginPixels leaves no interior pixels for this extent")
    linear = tuple(srgb_to_linear(i / 255) if encoding == "srgb" else i / 255 for i in range(256))
    for frame, (sequence, camera, projection) in enumerate(cameras):
        eye = (camera[3], camera[7], camera[11])
        probes = []
        for target in targets:
            interface = None
            if target.refraction is not None:
                try:
                    interface = target.refraction.interface_point(eye, target.point)
                except ValueError as error:
                    raise ValueError(f"frame={frame} sequence={sequence} target={target.name!r}: {error}") from error
            pixel = project_pixel(target.point if interface is None else interface, camera, projection, width, height)
            expected, reason = False, "outside_frustum"
            rgb = luminance = occluder = None
            visible = False
            if pixel is not None:
                x, y = pixel
                margin = target.edge_margin
                if not (margin <= x < width - margin and margin <= y < height - margin):
                    reason = "edge_margin"
                elif any(first <= sequence <= last for first, last in target.occluded_sequences):
                    reason = "declared_occlusion"
                elif pool_geometry and (occluder := pool_occluder(
                        eye, target.point, interface,
                        POOL_SIDE_OPAQUE_BOXES if target.name == "cyan-side" else POOL_OPAQUE_BOXES)) is not None:
                    reason = "geometry_occlusion"
                elif pool_geometry and interface is not None and not (
                        POOL_WATER_XZ[0] < interface[0] < POOL_WATER_XZ[1]
                        and POOL_WATER_XZ[2] < interface[2] < POOL_WATER_XZ[3]):
                    reason = "outside_water_surface"
                else:
                    expected, reason = True, "in_frustum"
                rgba.seek(frame * frame_bytes + (y * width + x) * RGBA_BYTES)
                sample = rgba.read(RGBA_BYTES)
                if len(sample) != RGBA_BYTES:
                    raise ValueError(f"short RGBA read at frame={frame} sequence={sequence} pixelGL={pixel}")
                rgb = tuple(sample[:3])
                visible = target.match.accepts(rgb)
                luminance = sum(linear[channel] * weight for channel, weight in zip(rgb, (0.2126, 0.7152, 0.0722)))
            probe = dict(id=target.name, expectedVisible=expected, visible=visible, luminance=luminance)
            probes.append(probe)
            if diagnostic is not None:
                diagnostic(dict(frame=frame, sequence=sequence, point=target.point, pixelGL=pixel,
                                interfacePoint=interface, rgb=rgb, expectation=reason, occluder=occluder, **probe))
        yield dict(sequence=sequence, probes=probes)


def self_test():
    import io
    import unittest

    identity = (1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1)
    # Perspective with a near plane at 0.1 and far plane at 10, forward Z in [0,1].
    projection = (1, 0, 0, 0, 0, 1, 0, 0, 0, 0, -100/99, -10/99, 0, 0, -1, 0)
    # World translation plus 90-degree yaw. The rotated negative Z axis points toward world -X.
    camera = (0, 0, 1, 10, 0, 1, 0, 20, -1, 0, 0, 30, 0, 0, 0, 1)
    center = (8, 20, 30)
    extent = (5, 5)

    def marker(name, point, **extra):
        return {"name": name, "point": list(point), "match": {"dominant": ["r", "b"], "margin": 12}, **extra}

    def image(*pixels):
        rgba = bytearray(extent[0] * extent[1] * RGBA_BYTES)
        for x, y, rgb in pixels:
            offset = (y * extent[0] + x) * RGBA_BYTES
            rgba[offset:offset + RGBA_BYTES] = bytes((*rgb, 255))
        return bytes(rgba)

    class ProjectorTest(unittest.TestCase):
        def test_centered_fixture_uses_rigid_inverse_and_marks_mismatch_as_missing(self):
            validate_rigid(camera)
            source = io.BytesIO(image((2, 2, (160, 48, 144))) + image((2, 2, (40, 90, 130))))
            cameras = [(7, camera, projection), (8, camera, projection)]
            diagnostics = []
            frames = list(iter_frames(cameras, source, extent, parse_targets([marker("center", center)]),
                                      "srgb", diagnostics.append))
            first, second = (frame["probes"][0] for frame in frames)
            self.assertEqual(diagnostics[0]["pixelGL"], (2, 2))
            self.assertEqual(diagnostics[0]["rgb"], (160, 48, 144))
            self.assertAlmostEqual(first["luminance"], 0.11601104446673997)
            self.assertTrue(first["expectedVisible"] and first["visible"])
            self.assertTrue(second["expectedVisible"])
            self.assertFalse(second["visible"])

        def test_bottom_up_sampling_and_explicit_exclusions(self):
            source = io.BytesIO(image((2, 3, (200, 30, 190)), (2, 1, (10, 220, 10))))
            targets = parse_targets([marker("upper", (0, 1, -2), occludedSequences=[[7, 7]]),
                                     marker("behind", (0, 0, 2)), marker("edge", (1.9, 0, -2), edgeMarginPixels=1)])
            diagnostics = []
            frame, = iter_frames([(7, identity, projection)], source, extent, targets, "linear", diagnostics.append)
            self.assertEqual(diagnostics[0]["pixelGL"], (2, 3))
            self.assertEqual(diagnostics[0]["rgb"], (200, 30, 190))
            self.assertAlmostEqual(frame["probes"][0]["luminance"], (200*.2126 + 30*.7152 + 190*.0722) / 255)
            self.assertTrue(frame["probes"][0]["visible"])
            self.assertTrue(all(not probe["expectedVisible"] for probe in frame["probes"]))
            self.assertEqual([item["expectation"] for item in diagnostics],
                             ["declared_occlusion", "outside_frustum", "edge_margin"])

        def test_clip_depth_uses_forward_zero_to_one(self):
            self.assertIsNone(project_pixel((0, 0, -.09), identity, projection, *extent))
            self.assertIsNone(project_pixel((0, 0, -10.2), identity, projection, *extent))
            self.assertIsNotNone(project_pixel((0, 0, -.3), identity, projection, *extent))

        def test_camera_csv_and_rgba_alignment_validation(self):
            fields = ("frame", "sequence", *CAMERA_COLUMNS, *PROJECTION_COLUMNS)
            csv_row = ",".join(map(str, (0, 17, *camera, *projection)))
            capture = ",".join(fields) + "\n" + csv_row
            cameras = read_camera_rows(io.StringIO(capture))
            self.assertEqual(cameras[0], (17, camera, projection))
            with self.assertRaisesRegex(ValueError, "expected raw frame index 1"):
                read_camera_rows(io.StringIO(capture + "\n" + csv_row))
            with self.assertRaisesRegex(ValueError, "RGBA size mismatch"):
                list(iter_frames(cameras, io.BytesIO(image()[:-1]), extent, parse_targets([marker("center", center)]), "srgb"))
            scaled = (2, *camera[1:])
            with self.assertRaisesRegex(ValueError, "not a rigid"):
                validate_rigid(scaled)

        def test_explicit_rgb_bounds(self):
            match = parse_match({"minRgb": [110, 0, 50], "maxRgb": [220, 50, 250]})
            self.assertTrue(match.accepts((110, 50, 250)))
            self.assertFalse(match.accepts((110, 51, 250)))

        def test_refraction_solves_known_snell_path_in_both_directions(self):
            eye, target = (0, -4, 0), (4.2, 3, 5.6)
            # The runs are 3 and 4, and the heights are 4 and 3. Both legs have length 5.
            for start, end, path in ((eye, target, Refraction(0, 4/3, 1)),
                                     (target, eye, Refraction(0, 1, 4/3))):
                hit = path.interface_point(start, end)
                for actual, expected in zip(hit, (1.8, 0, 2.4)):
                    self.assertAlmostEqual(actual, expected, places=12)

        def test_refraction_normal_incidence_and_equal_indices(self):
            self.assertEqual(Refraction(1, 1.333, 1).interface_point((2, -1, 3), (2, 5, 3)), (2, 1, 3))
            hit = Refraction(1, 1.333, 1.333).interface_point((2, -1, 3), (5, 5, 9))
            for actual, expected in zip(hit, (3, 1, 5)):
                self.assertAlmostEqual(actual, expected, places=12)

        def test_refracted_and_direct_targets_sample_different_pixels(self):
            underwater_view = identity[:7] + (-4,) + identity[8:]
            wide_projection = projection[:5] + (0.5,) + projection[6:]
            target = (0, 3, -7)
            targets = parse_targets([marker("direct", target), marker("refracted", target, refraction={
                "planeY": 0, "fromIor": 4/3, "toIor": 1,
            })])
            source = io.BytesIO(image((2, 3, (20, 70, 120)), (2, 4, (160, 40, 130))))
            diagnostics = []
            frame, = iter_frames([(8, underwater_view, wide_projection)], source, extent, targets,
                                 "srgb", diagnostics.append)
            self.assertEqual([probe["pixelGL"] for probe in diagnostics], [(2, 3), (2, 4)])
            self.assertTrue(all(probe["expectedVisible"] for probe in frame["probes"]))
            self.assertEqual([probe["visible"] for probe in frame["probes"]], [False, True])

        def test_invalid_refraction_configuration_is_reported(self):
            for invalid in ({"planeY": 0, "fromIor": 1}, {"planeY": 0, "fromIor": 0, "toIor": 1},
                            {"planeY": float("nan"), "fromIor": 1, "toIor": 1}):
                with self.subTest(invalid=invalid), self.assertRaisesRegex(ValueError, "target 'bad': refraction"):
                    parse_targets([marker("bad", (0, 1, -2), refraction=invalid)])
            with self.assertRaisesRegex(ValueError, "opposite sides"):
                Refraction(0, 1.333, 1).interface_point((0, 2, 0), (0, 3, -2))

        def test_pool_checks_both_refracted_legs_and_accepts_marker_surface_endpoints(self):
            interface = (-632, POOL_UP_PLANE_Y, 240)
            self.assertEqual(pool_occluder((-639, 75.5, 240), (-629.5, 69, 240), interface), "west-wall")
            self.assertEqual(pool_occluder((-633, 77, 240), (-615.5, 72, 240), interface), "east-wall")
            self.assertIsNone(pool_occluder((-633, 77, 240), (-629.5, 69, 240), interface))
            self.assertIsNone(pool_occluder((-633, 77, 240), (-616, 77.5, 240), None))
            self.assertIsNone(pool_occluder((-633, 72, 240), (-631.5, 79, 240), interface))

        def test_pool_wall_changes_expectation_with_camera_even_when_colors_match(self):
            # Both cameras look along world +X. Only the outside eye must cross the west wall.
            def east_camera(x):
                return (0, 0, -1, x, 0, 1, 0, 71, 1, 0, 0, 240, 0, 0, 0, 1)

            cameras = [(7, east_camera(-639), projection), (8, east_camera(-633), projection)]
            targets = parse_targets([marker("plate", (-630, 71, 240))])
            matching = image((2, 2, (160, 40, 130)))
            diagnostics = []
            frames = list(iter_frames(cameras, io.BytesIO(matching * 2), extent, targets, "srgb",
                                      diagnostics.append, pool_geometry=True))
            self.assertEqual([frame["probes"][0]["expectedVisible"] for frame in frames], [False, True])
            self.assertTrue(all(frame["probes"][0]["visible"] for frame in frames))
            self.assertEqual(diagnostics[0]["occluder"], "west-wall")

        def test_pool_refraction_requires_crossing_the_finite_water_surface(self):
            downward_camera = (1, 0, 0, -640, 0, 0, 1, 77, 0, -1, 0, 240, 0, 0, 0, 1)
            target = marker("outside-pool", (-640, 72, 240), refraction={
                "planeY": POOL_UP_PLANE_Y, "fromIor": 1.0, "toIor": 1.333,
            })
            diagnostics = []
            frame, = iter_frames([(7, downward_camera, projection)], io.BytesIO(image((2, 2, (160, 40, 130)))),
                                 extent, parse_targets([target]), "srgb", diagnostics.append, pool_geometry=True)
            self.assertFalse(frame["probes"][0]["expectedVisible"])
            self.assertTrue(frame["probes"][0]["visible"])
            self.assertEqual(diagnostics[0]["expectation"], "outside_water_surface")

    suite = unittest.defaultTestLoader.loadTestsFromTestCase(ProjectorTest)
    return 0 if unittest.TextTestRunner(verbosity=2).run(suite).wasSuccessful() else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--camera", type=Path, help="WaterSweepCapture camera CSV")
    parser.add_argument("--rgba", type=Path, help="packed RGBA8 frames, bottom row first")
    parser.add_argument("--extent", type=int, nargs=2, metavar=("WIDTH", "HEIGHT"))
    spec = parser.add_mutually_exclusive_group()
    spec.add_argument("--targets", type=Path, help="JSON array of fixed marker specs")
    spec.add_argument("--fixture", choices=POOL_FIXTURES,
                      help="pool markers with flat-water refraction and per-frame fixture occlusion")
    parser.add_argument("--rgb-encoding", choices=("srgb", "linear"), default="srgb",
                        help="RGB byte encoding for computing linear luminance (default: %(default)s)")
    parser.add_argument("--diagnostics", action="store_true", help="send per-target pixel and color evidence to stderr")
    parser.add_argument("--self-test", action="store_true", help="run offline projector tests")
    args = parser.parse_args()
    if args.self_test:
        return self_test()
    if not all((args.camera, args.rgba, args.extent, args.targets or args.fixture)):
        parser.error("supply --camera, --rgba, --extent WIDTH HEIGHT, and --targets or --fixture")
    if min(args.extent) <= 0:
        parser.error("extent must be positive")
    try:
        specs = json.loads(args.targets.read_text(encoding="utf-8-sig")) if args.targets else POOL_FIXTURES[args.fixture]
        targets = parse_targets(specs)
        with args.camera.open(encoding="utf-8-sig", newline="") as camera_csv:
            cameras = read_camera_rows(camera_csv)

        def diagnostic(record):
            print(json.dumps(record, allow_nan=False), file=sys.stderr)

        with args.rgba.open("rb") as rgba:
            for frame in iter_frames(cameras, rgba, args.extent, targets, args.rgb_encoding,
                                     diagnostic if args.diagnostics else None, pool_geometry=bool(args.fixture)):
                print(json.dumps(frame, allow_nan=False))
    except (OSError, ValueError, csv.Error) as error:
        print(f"WATER_MOTION_EXPORT_ERROR: {error}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
