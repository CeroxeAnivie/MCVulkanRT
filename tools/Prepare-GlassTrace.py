"""Prepare (never launch) a fresh hidden glass sweep with auditable shader/native inputs.

Use the same source candidate and probe bin on both sides of a shader-only comparison.
--composite accepts a compiled main resource tree or a reference mod JAR. Omit it to
use the staged candidate. Supply a probe build compatible with that candidate's JNI.
"""

import argparse
import hashlib
from importlib import import_module
from pathlib import Path
import shutil
from zipfile import ZipFile

replay = import_module('Prepare-WaterSweepReplay')
FRAGMENTS = tuple(f'assets/mcvulkanrt/shaders/precompiled/{api}/dielectric_composite.fsh.spv' for api in ('gl', 'vk'))
NATIVE = ('rtrenderer_rtxpt.dll', 'AdapterShaders/app/ProcessingPasses/RtrNativeDielectric.bin')
POINT = '-686,66.921875,254.546875'
FIRST, LAST = 149, 170  # Includes the identical outward/return poses at 151 and 167.


def fragments(source):
    if source.is_dir():
        shaders = {name: (source / name).read_bytes() for name in FRAGMENTS}
    else:
        with ZipFile(source) as jar:
            shaders = {name: jar.read(name) for name in FRAGMENTS}
    if any(not blob.startswith(b'\x03\x02\x23\x07') for blob in shaders.values()):
        raise ValueError(f'expected precompiled SPIR-V in {source}')
    return shaders


def stage_jar(source, output, shaders):
    with ZipFile(source) as original, ZipFile(output, 'x') as staged:
        for entry in original.infolist():
            if entry.filename in shaders:
                staged.writestr(entry, shaders[entry.filename])
            else:
                with original.open(entry) as src, staged.open(entry, 'w') as dst:
                    shutil.copyfileobj(src, dst)


def prepare(args):
    output = args.output.resolve()
    descriptor = replay.prepare(args.source.resolve(), args.save.resolve(), output, 'glass')
    launch = replay.read_json(descriptor)
    flag, = (v for v in launch['vm'] if v.startswith('-Dfabric.addMods='))
    original = Path(flag.partition('=')[2])
    original_shaders = fragments(original)
    selected = fragments(args.composite) if args.composite else original_shaders
    staged = original
    if selected != original_shaders:
        staged = output / original.name
        stage_jar(original, staged, selected)
        launch['vm'][launch['vm'].index(flag)] = f'-Dfabric.addMods={staged}'
    native = output / 'runtime/bin'
    if args.probe_bin:
        for name in NATIVE:
            shutil.copyfile(args.probe_bin / name, native / name)
    env = launch.setdefault('environmentOverrides', {})
    env.update(RTR_DIELECTRIC_PROBE_MOTION=f'{POINT},0,{LAST-FIRST+1}',
               RTR_DIELECTRIC_PROBE_FIRST_TIME_NS=str(FIRST*1_000_000_000//60),
               RTR_DIELECTRIC_PROBE_VIEWPORT='1')
    launch['vm'].append('-Dmcvulkanrt.glassForensics=true')
    replay.write_json(output / 'glass-trace-inputs.json', {
        'sourceModSha256': replay.sha256(original), 'loadedModSha256': replay.sha256(staged),
        'fragmentSha256': {k: hashlib.sha256(v).hexdigest() for k, v in selected.items()},
        'nativeSha256': {k: replay.sha256(native / k) for k in NATIVE},
        'worldPoint': POINT, 'frames': [FIRST, LAST]})
    replay.write_json(descriptor, launch)
    return descriptor


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for positional in ('source', 'save', 'output'):
        parser.add_argument(positional, type=Path)
    parser.add_argument('--probe-bin', type=Path)
    parser.add_argument('--composite', type=Path)
    args = parser.parse_args()
    print(prepare(args))
