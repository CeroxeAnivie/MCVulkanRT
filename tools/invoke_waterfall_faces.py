"""Run the hidden waterfall fixture in separate effect and vanilla game directories."""
import argparse
from pathlib import Path
import subprocess

from script_support import REPO, bounded, cli, run_tool, stamp


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--rtxpt-runtime', required=True)
    parser.add_argument('--output-directory', type=Path)
    parser.add_argument('--mode', default='both', type=str.lower, choices=('both', 'effect', 'vanilla'))
    parser.add_argument('--timeout-seconds', default=900, type=bounded(int, 1, 43200))
    parser.add_argument('--plan-only', action='store_true')
    args = parser.parse_args()
    output = args.output_directory or Path(f'build/acceptance/waterfall-faces-{stamp()}')
    output = (REPO / output).resolve()
    failures = []
    for mode in ('effect', 'vanilla') if args.mode == 'both' else (args.mode,):
        directory = output / mode
        flags = (['--vanilla-water'] if mode == 'vanilla' else []) + (['--plan-only'] if args.plan_only else [])
        try:
            run_tool('prepare_acceptance_suite.py', '--suite', 'WaterfallFaces', '--rtxpt-runtime', args.rtxpt_runtime,
                     '--output-directory', directory, '--width', 960, '--height', 640, *flags)
            if not args.plan_only:
                run_tool('start_acceptance_suite.py', '--descriptor', directory / 'launch.json',
                         '--timeout-seconds', args.timeout_seconds)
        except (OSError, subprocess.CalledProcessError) as exc:
            failures.append(f'{mode.title()}: {exc} ({directory})')
    if failures:
        raise RuntimeError('\n'.join(failures))
    if not args.plan_only:
        print(f'WATERFALL_ACCEPTANCE_PASS mode={args.mode.title()} directory={output}')


if __name__ == '__main__':
    cli(main)
