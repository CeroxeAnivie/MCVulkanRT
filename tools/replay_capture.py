"""Water replay camera, framebuffer and projection conventions."""

import csv
import re
from dataclasses import dataclass

import numpy as np

from capture_artifacts import read_json


LUMA_WEIGHTS = np.array([.2126, .7152, .0722], dtype=np.float32)
DISPLAY_JUMP = 12


@dataclass
class Capture:
    colors: np.ndarray
    pose: np.ndarray
    projection: np.ndarray
    sequences: list
    fixture: dict
    scenes: list | None = None

    @classmethod
    def load(cls, directory):
        (camera,) = (directory / 'benchmark').glob('*-camera.csv')
        match = re.search(r'-(\d+)x(\d+)-camera\.csv$', camera.name)
        if not match:
            raise ValueError(f'Missing viewport in {camera.name}')
        width, height = map(int, match.groups())
        rgba = camera.with_name(camera.name.removesuffix('-camera.csv') + '.rgba')
        with camera.open(newline='', encoding='utf-8-sig') as stream:
            rows = list(csv.DictReader(stream))
        sequences = [int(row['sequence']) for row in rows]
        if (width < 2 or height < 2 or len(rows) < 3 or
                [int(row['frame']) for row in rows] != list(range(len(rows))) or
                sequences != list(range(sequences[0], sequences[0] + len(rows))) or
                rgba.stat().st_size != len(rows) * width * height * 4):
            raise ValueError(f'Invalid frame or RGBA coverage in {directory}')
        def matrices(field):
            return np.array([[float(row[f'{field}{i}']) for i in range(16)] for row in rows]).reshape(-1, 4, 4)

        pose, projection = matrices('cameraToWorld'), matrices('projection')
        if not (np.isfinite(pose).all() and np.isfinite(projection).all() and
                np.allclose(pose[:, 3], [0, 0, 0, 1]) and
                np.allclose(pose[:, :3, :3].transpose(0, 2, 1) @ pose[:, :3, :3], np.eye(3), atol=1e-5)):
            raise ValueError(f'Invalid camera or projection in {directory}')
        colors = np.memmap(rgba, dtype='u1', mode='r', shape=(len(rows), height, width, 4))[:, ::-1, :, :3]
        fixture = read_json(directory / 'water-fixture.json')
        scenes = ([(row['localReceivers'], row['opticalSections']) for row in rows]
                  if {'localReceivers', 'opticalSections'} <= rows[0].keys() else None)
        return cls(colors, pose, projection, sequences, fixture, scenes)


def pixel_rays(pixel, pose, projection, width, height):
    ndc = (pixel + .5) * [2 / width, -2 / height] + [-1, 1]
    clip = np.column_stack((ndc, np.full(len(ndc), .5), np.ones(len(ndc))))
    eye = clip @ np.linalg.inv(projection).T
    rays = (eye[:, :3] / eye[:, 3:4]) @ pose[:3, :3].T
    return rays / np.linalg.norm(rays, axis=1, keepdims=True)


def project(points, pose, projection, width, height):
    local = (points - pose[:3, 3]) @ np.linalg.inv(pose[:3, :3]).T
    clip = np.column_stack((local, np.ones(len(local)))) @ projection.T
    ndc = clip[:, :3] / np.where(clip[:, 3:4] > 0, clip[:, 3:4], np.nan)
    return (ndc[:, :2] + [1, -1]) * [width / 2, -height / 2] - .5
