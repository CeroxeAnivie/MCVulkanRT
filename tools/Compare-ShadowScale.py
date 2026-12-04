"""Compare completed hidden 1122 runs. Join GPU events to presented JFR frames, not launch time."""

import argparse
import csv
import json
import statistics
import subprocess
from collections import defaultdict
from datetime import datetime
from pathlib import Path


def read(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))


def measure(root):
    suite = read(root / 'suite.json')
    fixture = read(root / 'combined-stress-fixture.json')
    bench = read(root / 'benchmark/combined-stress-rt.json')
    prof = root / 'performance-capture'
    result = read(prof / 'performance-summary.json')
    if not (result['complete'] and result['referencePolicy']['latencyAndFpsReferenceEligible']
            and result['vtune']['valid'] and bench['valid'] and bench['fallback'] == 0
            and not bench['frameGeneration'] and not suite['windowVisible']):
        raise ValueError(f'{root}: not a complete comparable hidden run')
    start, end = (datetime.fromisoformat(bench[k]) for k in ('sampleStartedUtc', 'sampleEndedUtc'))
    raw = subprocess.check_output(['jfr', 'print', '--json', '--events', 'mcvulkanrt.LightingFrameTiming',
                                   str(prof / 'steady.jfr')])
    sequences = {int(v['sequence']) for event in json.loads(raw)['recording']['events']
                 if (v := event['values'])['presented'] and start <= datetime.fromisoformat(v['startTime']) < end}
    if len(sequences) != result['jfr']['lightingPresentedFrames'] or abs(len(sequences) - bench['frames']) > 1:
        raise ValueError(f'{root}: incomplete presented frame sequence')
    stages = defaultdict(list)
    with (root / 'gpu-stages.csv').open(encoding='utf-8') as stream:
        for row in csv.DictReader(line for line in stream if not line.startswith('#')):
            if row['status'] == 'complete' and int(row['sequence']) in sequences:
                stages[row['name']].append(float(row['duration_ms']))
    if len(stages['NativeLightingDispatch']) != len(sequences):
        raise ValueError(f'{root}: GPU dispatch timestamps do not cover presented frames')
    with (prof / 'component-timing.csv').open(encoding='utf-8-sig') as stream:
        waits = {x['stage']: float(x['ms_per_frame']) for x in csv.DictReader(stream)
                 if x['stage'] in ('api.traceSubmit', 'shared.displayCommitWait', 'shared.traceWait')}
    return dict(run=root.name, scale=suite['shadowScale'], fixture=fixture,
                config=[bench[k] for k in ('route', 'width', 'height', 'renderDistance', 'ticks', 'blocksPerTick',
                                             'hardTurns', 'startX', 'startY', 'startZ')],
                frames=result['frames'], memory=result['memory'], fallback=bench['fallback'],
                steadySequences=len(sequences), cpuMsPerFrame=waits,
                gpu={k: dict(calls=len(v), msPerCall=statistics.mean(v), msPerFrame=sum(v)/len(sequences))
                     for k, v in stages.items()})


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('runs', type=Path, nargs='+')
    ap.add_argument('--output', type=Path, required=True)
    args = ap.parse_args()
    runs = [measure(path) for path in args.runs]
    if {r['scale'] for r in runs} != {3, 4} or any(r['fixture'] != runs[0]['fixture'] or
            r['config'] != runs[0]['config'] for r in runs[1:]):
        ap.error('expected 1/3 and 1/4 with identical fixture, binaries, route and output dimensions')
    args.output.write_text(json.dumps({'runs': runs}, indent=2) + '\n', encoding='utf-8')


if __name__ == '__main__':
    main()
