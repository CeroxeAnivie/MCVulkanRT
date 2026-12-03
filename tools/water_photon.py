"""Read the paired probe records and reconstruct the sampled camera ray."""

import csv
import math
import re
from dataclasses import dataclass
from pathlib import Path


COORDINATE_PREFIX = (
    r"MC_DIELECTRIC_PROBE stage=coordinates sequence=(?P<sequence>\d+)"
    r".*?cameraSequence=(?P<camera_sequence>\d+) phase=(?P<phase>\S+)"
)
SIGNAL_PIXEL = (
    r"signalExtent=(?P<width>\d+)x(?P<height>\d+)"
    r" signalPixelTopLeft=(?P<pixel_x>\d+),(?P<pixel_y>\d+)"
)
COORDINATES = re.compile(COORDINATE_PREFIX + r".*?" + SIGNAL_PIXEL)
COORDINATES_WITH_UV = re.compile(COORDINATE_PREFIX + r" uv=[0-9.eE+-]+,[0-9.eE+-]+ " + SIGNAL_PIXEL)
LOADED = re.compile(
    r"MC_DIELECTRIC_PROBE stage=loaded sequence=(?P<sequence>\d+)"
    r".*?linearRgbSignedHitDistance=\[[^,]+,[^,]+,[^,]+,(?P<distance>[^\]]+)\]"
)


@dataclass(frozen=True)
class Photon:
    sequence: int
    camera_sequence: int
    phase: str
    width: int
    height: int
    pixel_x: int
    pixel_y: int
    distance: float


def read_photons(path: Path, *, require_uv: bool = False) -> list[Photon]:
    coordinate_pattern = COORDINATES_WITH_UV if require_uv else COORDINATES
    coordinates = {}
    distances = {}
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        if match := coordinate_pattern.search(line):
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
        raise ValueError(
            "coordinate/distance records do not pair: "
            f"missing coordinates={sorted(distances.keys() - coordinates.keys())}, "
            f"missing distances={sorted(coordinates.keys() - distances.keys())}"
        )

    photons = []
    for sequence, match in coordinates.items():
        width, height = int(match["width"]), int(match["height"])
        pixel_x, pixel_y = int(match["pixel_x"]), int(match["pixel_y"])
        if width < 1 or height < 1 or pixel_x >= width or pixel_y >= height:
            raise ValueError(f"invalid signal pixel for sequence {sequence}")
        photons.append(Photon(sequence, int(match["camera_sequence"]), match["phase"],
                              width, height, pixel_x, pixel_y, distances[sequence]))
    return photons


def read_camera_by_sequence(path: Path) -> dict[int, dict[str, str]]:
    with path.open(encoding="utf-8-sig", newline="") as stream:
        return {int(row["sequence"]): row for row in csv.DictReader(stream)}


def trace_camera_ray(photon: Photon, camera: dict[str, str]):
    # The sampled distance belongs to the center of the signal texel.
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
    length = math.sqrt(sum(axis * axis for axis in direction))
    return (matrix[3], matrix[7], matrix[11]), tuple(axis / length for axis in direction)
