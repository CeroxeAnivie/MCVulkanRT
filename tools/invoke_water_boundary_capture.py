"""Stage and profile the hidden ocean-floor boundary route against its warm baseline."""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess

from script_support import bounded, cli, read_json, run_tool, write_json


def file_hash(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').digest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('save-directory', 'runtime-directory', 'cache-seed', 'baseline', 'stage-directory', 'replay-directory'):
        parser.add_argument('--' + name, required=True, type=Path)
    parser.add_argument('--reuse-stage', action='store_true')
    parser.add_argument('--gl-frame-timeline', action='store_true')
    parser.add_argument('--native-slow-frame-millis', type=bounded(int, 1, 1000), default=14)
    args = parser.parse_args()
    stage, replay = args.stage_directory.resolve(), args.replay_directory.resolve()
    if replay.exists():
        raise ValueError(f'Replay directory already exists: {replay}')
    if not args.reuse_stage and stage.exists():
        raise ValueError(f'Stage directory already exists: {stage}')
    if not args.cache_seed.is_file():
        raise ValueError(f'Cache seed missing: {args.cache_seed}')
    reference = read_json(args.baseline / 'performance-capture/performance-summary.json')
    if (reference['route'], reference['resolution'], reference['frames']['frames']) != ('ocean-floor', '2560x1494', 1407):
        raise ValueError(f'Baseline does not match the 16-cycle 2560x1494 ocean-floor route: {args.baseline}')
    cache = stage / 'game/mcvulkanrt/D3D12PipelineCache/pipeline-library.bin'
    if args.reuse_stage:
        if file_hash(cache) != file_hash(args.cache_seed):
            raise ValueError('Frozen stage uses a different PSO seed')
    else:
        run_tool('prepare_acceptance_suite.py', '--suite', 'WaterSweep', '--width', 2560, '--height', 1494,
                 '--water-sweep-save', args.save_directory.resolve(), '--water-sweep-route', 'ocean-floor',
                 '--water-sweep-timing', '--water-sweep-steady-timing-cycles', 16,
                 '--rtxpt-runtime', args.runtime_directory.resolve(), '--output-directory', stage)
        cache.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(args.cache_seed, cache)
    run_tool('Prepare-WaterSweepReplay.py', stage, args.save_directory, replay)
    descriptor = replay / 'launch.json'
    launch = read_json(descriptor)
    launch['vm'].extend(('-Dmcvulkanrt.nativeSampleStride=12', '-Dmcvulkanrt.scheduledLighting=true'))
    if args.gl_frame_timeline:
        launch['vm'].append('-Dmcvulkanrt.glFrameTimeline=true')
    write_json(descriptor, launch)
    env = dict(os.environ, RTR_RTXPT_GPU_PROFILE=str(replay / 'gpu-stages.csv'), RTR_RTXPT_GPU_PROFILE_STRIDE='3')
    run_tool('invoke_performance_capture.py', '--descriptor', descriptor, '--baseline', args.baseline,
             '--native-slow-frame-millis', args.native_slow_frame_millis, '--native-slow-frame-limit', 256,
             '--require-steady-deep', env=env)
    owner = run_tool('Report-NativeOwner.py', replay, stdout=subprocess.PIPE).stdout
    (replay / 'performance-capture/native-owner.json').write_text(owner.decode('utf-8-sig'), encoding='utf-8')


if __name__ == '__main__':
    cli(main)
