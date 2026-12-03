"""Load the saved Anvil terrain and trace rays across its block grid."""

import gzip
import io
import zlib
from dataclasses import dataclass

import numpy as np


OPEN, SOLID, VEGETATION, UNKNOWN = range(4)
PLANTS = {'seagrass', 'tall_seagrass', 'kelp', 'kelp_plant'}
OPEN_BLOCKS = {'air', 'cave_air', 'void_air', 'water', 'bubble_column'}
FULL_BLOCKS = {
    'stone', 'granite', 'andesite', 'diorite', 'deepslate', 'tuff', 'calcite',
    'gravel', 'sand', 'red_sand', 'sandstone', 'clay', 'dirt', 'grass_block',
    'coarse_dirt', 'mud', 'packed_mud', 'muddy_mangrove_roots', 'bedrock',
    'moss_block', 'magma_block', 'obsidian', 'cobblestone', 'terracotta',
}


def material(name):
    if not name.startswith('minecraft:'):
        return UNKNOWN
    name = name.removeprefix('minecraft:')
    if name in OPEN_BLOCKS:
        return OPEN
    if name in PLANTS:
        return VEGETATION
    if name in FULL_BLOCKS or name.endswith('_ore'):
        return SOLID
    return UNKNOWN


def block_indices(states):
    palette = states['palette']
    if len(palette) == 1:
        return np.zeros(4096, dtype=np.intp)
    bits = max(4, (len(palette) - 1).bit_length())
    per_word = 64 // bits
    offsets = np.arange(4096, dtype=np.uint64)
    words = np.asarray(states['data'], dtype=np.int64).view(np.uint64)
    return ((words[offsets // per_word] >> ((offsets % per_word) * bits)) & ((1 << bits)-1)).astype(np.intp)


@dataclass
class Terrain:
    origin: np.ndarray
    blocks: np.ndarray
    types: np.ndarray
    names: list

    @classmethod
    def load(cls, region, eyes, distance):
        import nbtlib

        lower = np.floor((eyes.min(axis=0) - distance) / 16).astype(int)
        upper = np.floor((eyes.max(axis=0) + distance) / 16).astype(int) + 1
        blocks = np.zeros(tuple((upper - lower) * 16), np.uint16)
        names = ['(unavailable)']
        by_name = {names[0]: 0}
        headers = {}
        for cx in range(lower[0], upper[0]):
            for cz in range(lower[2], upper[2]):
                path = region / f'r.{cx // 32}.{cz // 32}.mca'
                if path not in headers:
                    headers[path] = path.read_bytes() if path.is_file() else b''
                data = headers[path]
                slot = 4 * ((cx % 32) + 32 * (cz % 32))
                offset = 4096 * int.from_bytes(data[slot:slot+3], 'big')
                if offset == 0:
                    continue
                if offset + 5 > len(data):
                    raise ValueError(f'Invalid chunk offset in {path}, chunk {(cx, cz)}')
                length = int.from_bytes(data[offset:offset+4], 'big')
                if length < 1 or offset + 4 + length > len(data):
                    raise ValueError(f'Truncated chunk in {path}, chunk {(cx, cz)}')
                payload = data[offset+5:offset+4+length]
                codec = data[offset+4]
                if codec == 1:
                    payload = gzip.decompress(payload)
                elif codec == 2:
                    payload = zlib.decompress(payload)
                elif codec != 3:
                    raise ValueError(f'Unsupported Anvil compression {codec} in {path}')
                chunk = nbtlib.File.parse(io.BytesIO(payload))
                if (int(chunk['xPos']), int(chunk['zPos'])) != (cx, cz):
                    raise ValueError(f'Mismatched chunk location in {path}, chunk {(cx, cz)}')
                x, z = (cx - lower[0]) * 16, (cz - lower[2]) * 16
                for section in chunk['sections']:
                    sy = int(section['Y'])
                    if not lower[1] <= sy < upper[1]:
                        continue
                    y = (sy - lower[1]) * 16
                    states = section.get('block_states')
                    if states is None:
                        continue
                    palette_ids = []
                    for state in states['palette']:
                        name = str(state['Name'])
                        if name not in by_name:
                            by_name[name] = len(names)
                            names.append(name)
                        palette_ids.append(by_name[name])
                    section_ids = np.asarray(palette_ids)[block_indices(states)]
                    blocks[x:x+16, y:y+16, z:z+16] = section_ids.reshape(16, 16, 16).transpose(2, 0, 1)
        return cls(lower * 16, blocks, np.array([material(name) for name in names]), names)

    def cast(self, eye, rays, distance):
        """Find opaque face and first intersected plant voxel independently."""
        count = len(rays)
        cells = np.broadcast_to(np.floor(eye).astype(int) - self.origin, (count, 3)).copy()
        step = np.sign(rays).astype(int)
        inv = np.divide(1., rays, out=np.zeros_like(rays), where=rays != 0)
        boundary = (cells + self.origin + (step > 0) - eye) * inv
        boundary[step == 0] = np.inf
        advance = np.abs(inv)
        active = np.arange(count)
        depth = np.zeros(count)
        face = np.full(count, -1, dtype=np.int8)
        hit = np.full(count, -1, dtype=np.intp)
        plant = hit.copy()
        entry = face.copy()
        bound = np.array(self.blocks.shape)
        yz = bound[1] * bound[2]
        while active.size:
            cell = cells[active]
            inside = np.all((cell >= 0) & (cell < bound), axis=1)
            active, cell = active[inside], cell[inside]
            index = cell[:, 0] * yz + cell[:, 1] * bound[2] + cell[:, 2]
            kind = self.types[self.blocks.ravel()[index]]
            new_plant = (kind == VEGETATION) & (plant[active] < 0)
            plant[active[new_plant]] = index[new_plant]
            solid = (kind == SOLID) & (entry[active] >= 0)
            hit[active[solid]] = index[solid]
            face[active[solid]] = entry[active[solid]]
            active = active[(kind == OPEN) | (kind == VEGETATION)]
            axis = boundary[active].argmin(axis=1)
            next_depth = boundary[active, axis]
            within = next_depth <= distance
            active, axis = active[within], axis[within]
            depth[active] = next_depth[within]
            direction = step[active, axis]
            cells[active, axis] += direction
            boundary[active, axis] += advance[active, axis]
            entry[active] = axis * 2 + (direction < 0)
        return hit, face, depth, plant

    def describe(self, index):
        if index < 0:
            return None
        return dict(block=(self.origin + np.unravel_index(index, self.blocks.shape)).tolist(),
                    name=self.names[self.blocks.ravel()[index]])
