"""Measure the three stable approach windows in a private receiver fixture."""
import argparse
from collections import defaultdict
import csv
from pathlib import Path
import re
import subprocess
import threading
import time
from concurrent.futures import ThreadPoolExecutor

from script_support import bounded, bounded_client, cli, private_game, read_json, write_json

REPLACED = re.compile(r'^-D(fabric\.addMods|top\.ceroxe\.rt\.rtxpt\.runtime|mcvulkanrt\.(capturePose|corridorSeconds|approach\w+|captureTime|nativeSlowFrameDirectory|frameTraceFile|componentTimingFile))=|^-XX:StartFlightRecording', re.I)
STAGES = {'DielectricClassify', 'DielectricQuota', 'DielectricAllocation', 'DielectricTraceJobs'}


def collect_vtune(root, exe, seconds, cancel, finished):
    from capture_windows import process_paths
    deadline = time.monotonic() + 170
    while not cancel.wait(0.25):
        if finished.is_set():
            return
        if time.monotonic() >= deadline:
            raise RuntimeError('Game never reached the RT scene: VTune not attached')
        log = root / 'client.log'
        if log.is_file() and 'RESIDENT_RTXPT_SCENE:' in log.read_text(encoding='utf-8-sig', errors='replace'):
            break
    if cancel.is_set():
        return
    owner = read_json(root / 'native-launch-owner.json')
    pids = [p.pid for p, exe_path in process_paths('rtrenderer_jvm_host.exe', int(owner['processId']))
            if exe_path.resolve() == Path(owner['host']).resolve()]
    if len(pids) != 1:
        raise RuntimeError(f'Cannot identify actual native game process for {root}')
    for command, name, timeout in (
        (['-collect', 'hotspots', '-knob', 'sampling-mode=sw', '-target-pid', str(pids[0]),
          '-duration', str(40 + 3 * seconds), '-data-limit=0', '-result-dir', str(root / 'vtune')],
         'vtune.log', 70 + 3 * seconds),
        (['-report', 'summary', '-r', str(root / 'vtune')], 'vtune-summary.txt', 120),
    ):
        with (root / name).open('wb') as log:
            with subprocess.Popen([exe, *command], stdout=log, stderr=subprocess.STDOUT) as process:
                deadline = time.monotonic() + timeout
                while process.poll() is None:
                    if cancel.wait(0.25) or time.monotonic() >= deadline:
                        process.kill()
                        returncode = process.wait()
                        if not cancel.is_set():
                            raise RuntimeError(f'VTune timed out: {root / name}')
                        return
                returncode = process.returncode
        if returncode:
            raise RuntimeError(f'VTune failed ({returncode}): {root / name}')
    if not re.search(r'CPU Time:\s*[1-9]|CPU Time:\s*0\.[0-9]*[1-9]',
                     (root / 'vtune-summary.txt').read_text(encoding='utf-8-sig', errors='replace')):
        raise RuntimeError(f'VTune report has no CPU samples: {root}')


def validate_windows(root, breakdown):
    lines = (root / 'client.log').read_text(encoding='utf-8-sig', errors='replace').splitlines()
    windows = [line for line in lines if 'APPROACH_PLATEAU ' in line]
    if len(windows) != 3 or not (root / 'approach.jfr').is_file():
        raise RuntimeError(f'Incomplete timing or profiler evidence: {root}')
    with (root / 'gpu.csv').open(encoding='utf-8-sig', newline='') as stream:
        gpu = [(int(row['begin_native_ns']), row) for row in csv.DictReader(line for line in stream if not line.startswith('#'))
               if row['status'] == 'complete' and float(row['duration_ms']) > 0]
    for window in windows:
        bounds = re.search(r'beginNs=(\d+) endNs=(\d+)', window)
        if not bounds:
            raise RuntimeError(f'No window bounds: {window}')
        first, last = map(int, bounds.groups())
        events = [row for begin, row in gpu if first <= begin < last]
        names = {row['name'] for row in events}
        if not {'DielectricRadiance', 'DielectricRefinement'} <= names:
            raise RuntimeError(f'Missing stable-window GPU samples: {window}')
        if breakdown:
            parents = {row['event'] for row in events if row['name'] == 'DielectricRefinement'}
            stages = defaultdict(list)
            for row in events:
                if row['name'] in STAGES and row['parent'] in parents:
                    stages[row['parent']].append(row['name'])
            if not any(len(names) == len(STAGES) and set(names) == STAGES for names in stages.values()):
                raise RuntimeError(f'No complete four-stage GPU refinement sample in window: {window}')
    return windows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('descriptor', 'output', 'runtime', 'jar'):
        parser.add_argument('--' + name, required=True, type=Path)
    parser.add_argument('--pose', required=True)
    parser.add_argument('--time-of-day', type=int, default=13568)
    parser.add_argument('--seconds', type=bounded(int, 1, 60), default=8)
    parser.add_argument('--distance', type=bounded(float, 0.1, 32), default=6)
    parser.add_argument('--vtune', type=Path)
    parser.add_argument('--refinement-breakdown', action='store_true')
    args = parser.parse_args()
    root, runtime, jar = args.output.resolve(), args.runtime.resolve(), args.jar.resolve()
    if root.exists():
        raise ValueError(f'Capture already exists: {root}')
    launch = read_json(args.descriptor)
    for file in (jar, runtime / 'rtrenderer_rtxpt.dll', runtime / 'D3D12/D3D12Core.dll',
                 runtime / 'AdapterShaders/app/ProcessingPasses/RtrNativeDielectric.bin'):
        if not file.is_file():
            raise ValueError(f'Capture input missing: {file}')
    if args.vtune:
        from capture_windows import require_elevated_vtune
        from capture_support import vtune_executable
        require_elevated_vtune()
        args.vtune = Path(vtune_executable(args.vtune))
    game = root / 'game'
    private_game(launch['directory'], game)
    launch['directory'] = str(game)
    launch['vm'] = [option for option in launch['vm'] if not REPLACED.search(option)] + [
        f'-Dfabric.addMods={jar}', f'-Dtop.ceroxe.rt.rtxpt.runtime={runtime}',
        f'-Dmcvulkanrt.capturePose={args.pose}', f'-Dmcvulkanrt.captureTime={args.time_of_day}',
        '-Dmcvulkanrt.approachPlateaus=true', f'-Dmcvulkanrt.approachBlocks={args.distance:g}',
        f'-Dmcvulkanrt.corridorSeconds={args.seconds}', f'-Dmcvulkanrt.nativeSlowFrameDirectory={root / "native"}',
        f'-Dmcvulkanrt.frameTraceFile={root / "frames.csv"}', f'-Dmcvulkanrt.componentTimingFile={root / "components.csv"}',
        f'-XX:StartFlightRecording=name=approach,settings=profile,dumponexit=true,filename={root / "approach.jfr"}',
    ]
    launch['environmentOverrides'] = dict(RTR_RTXPT_GPU_TIMING='1', RTR_RTXPT_GPU_PROFILE=str(root / 'gpu.csv'))
    if args.refinement_breakdown:
        launch['vm'] = [option for option in launch['vm'] if not option.startswith('-Dmcvulkanrt.nativeSlowFrameMillis=')]
        launch['vm'].append('-Dmcvulkanrt.nativeSlowFrameMillis=16')
    descriptor = root / 'probe.json'
    write_json(descriptor, launch)
    cancel = threading.Event()
    with ThreadPoolExecutor(max_workers=1) as pool:
        finished = threading.Event()
        collector = pool.submit(collect_vtune, root, args.vtune, args.seconds, cancel, finished) if args.vtune else None
        try:
            bounded_client(descriptor, root / 'client.log', 240 + 3 * args.seconds)
            finished.set()
            if collector:
                collector.result()
        finally:
            cancel.set()
    print('\n'.join(validate_windows(root, args.refinement_breakdown)))


if __name__ == '__main__':
    cli(main)
