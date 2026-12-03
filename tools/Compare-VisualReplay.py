"""Compare completed hidden 1122 sweeps. Requires NumPy and nbtlib (glass save).

Pass two directory prefixes, e.g. BENCH/compare-16-17-16 BENCH/compare-16-17-17.
Each prefix is followed by -glass, -ocean-floor, -ocean-top or -ocean-up on disk.
Exit 0 means the requested comparisons were measured. Inspect the differences and
same-build repeat before making a quality decision. Exit 1 records input failures.
"""

import argparse
import csv
import json
import sys
from pathlib import Path

from replay_capture import DISPLAY_JUMP
from visual_metrics import compare_route
from visual_replay import FACE_GRID, GLASS_BLOCKS, ROUTES


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('reference', type=Path)
    parser.add_argument('candidate', type=Path)
    parser.add_argument('--route', choices=ROUTES, action='append', help='repeat to select routes (default: all four)')
    parser.add_argument('--stride', type=int, default=4, help='sample every Nth screen pixel per axis (default 4)')
    parser.add_argument('--output', type=Path, required=True, help='write UTF-8 JSON with summaries and all frames')
    args = parser.parse_args()
    if args.stride < 1:
        parser.error('--stride must be positive')
    result = {'schema': 1, 'screenStride': args.stride, 'glassSamplesPerFaceAxis': FACE_GRID,
              'glassWorldBlocks': GLASS_BLOCKS, 'jumpDisplayLuma8': DISPLAY_JUMP, 'routes': {}, 'errors': {}}
    for route in dict.fromkeys(args.route or ROUTES):
        dirs = [prefix.with_name(prefix.name + '-' + route) for prefix in (args.reference, args.candidate)]
        try:
            result['routes'][route] = compare_route(dirs, route, args.stride)
            print(f'{route}: {result["routes"][route]["frames"]} paired frames', flush=True)
        except (OSError, ValueError, KeyError, csv.Error) as error:
            result['errors'][route] = str(error)
            print(f'{route}: {error}', file=sys.stderr, flush=True)
    args.output.write_text(json.dumps(result, ensure_ascii=False, allow_nan=False) + '\n', encoding='utf-8')
    return int(bool(result['errors']))


if __name__ == '__main__':
    sys.exit(main())
