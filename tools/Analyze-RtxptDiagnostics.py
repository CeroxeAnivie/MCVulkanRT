"""Rank Java scopes and 7.0.5 native command scopes within showcase sample windows."""
import argparse
import collections
import csv
import json
import math
import pathlib
import re


def rows(directory, name):
    paths = sorted(directory.glob(name + '*'), reverse=True)
    for path in paths:
        if path.name != name and not re.fullmatch(re.escape(name) + r'\.\d+', path.name):
            continue
        with path.open(encoding='utf-8-sig', newline='') as source:
            yield from csv.DictReader(source)


def percentile(values, fraction):
    ordered = sorted(values)
    return ordered[max(0, math.ceil(len(ordered) * fraction) - 1)] if ordered else 0


def phase_bounds(text, label):
    lines = {}
    for kind in ('BEGIN', 'END', 'WINDOW'):
        match = re.search(r'MCVULKANRT_PERF_' + kind + r':[^\n]*label=' + label + r'[^\n]*', text)
        if not match:
            raise ValueError(f'Missing {kind} for {label}')
        lines[kind] = dict(re.findall(r'(\w+)=([^,\n]+)', match[0]))
    return (int(lines['BEGIN']['costFrame']), int(lines['END']['costFrame']),
            int(lines['WINDOW']['first']), int(lines['WINDOW']['last']))


def analyze(directory, log, output):
    text = log.read_text(encoding='utf-8-sig', errors='replace')
    java = list(rows(directory, 'cpu-stages.csv'))
    native = [r for r in rows(directory, 'rtxpt-native-cpu.csv') if r['source'] == 'rolling']
    gpu = list(rows(directory, 'rtxpt-native-gpu.csv'))
    submits = list(rows(directory, 'rtxpt-submits.csv'))
    # Showcase keeps one session. Every submit must render before delivered sequence can
    # be used to select native scopes. Fail closed if another run's lifecycle differs.
    if len({r['session'] for r in native}) != 1 or any(r['rendered'] != 'true' for r in submits):
        raise ValueError('Native phase mapping requires one session and every submit rendered')
    sequences = [int(r['submission']) for r in submits]
    if sequences != list(range(1, len(sequences) + 1)):
        raise ValueError('Native phase mapping requires contiguous submissions starting at one')
    report = ['# 7.0.5 host diagnostic ranks', '',
              'Initial GPU load exceeds 10%: only relative shares and hotspot ranks are interpreted. '
              'These instrumented samples do not establish absolute FPS or speedup. '
              'CPU inclusive scopes overlap; GPU command timestamps include scheduling/preemption. '
              'Native phase mapping is validated against one session with contiguous, rendered submissions. '
              'Sampler suspension is reported separately in the native stack-ranking files.', '']
    result = {}
    for label in ('window-colors', 'fullscreen-colors', 'background-large-colors'):
        if f'MCVULKANRT_PERF_BEGIN: label={label},' not in text:
            continue
        begin, end, first, last = phase_bounds(text, label)
        selected_java = [r for r in java if begin < int(r['frame']) < end]
        selected_native = [r for r in native if first < int(r['sequence']) <= last]
        frames = [r for r in selected_native if r['stage'] == 'FRAME']
        owners = {r['thread'] for r in frames}
        owner = [r for r in selected_native if r['thread'] in owners]
        frame_wall = sum(int(r['inclusive_ns']) for r in selected_java if r['stage'] == 'FRAME')
        native_wall = sum(int(r['inclusive_ns']) for r in frames)
        report += [f'## {label}', '', f'Java cost frames: {begin + 1}..{end - 1}; native submissions: {first + 1}..{last}.', '']
        for title, samples, denominator in [('Java CPU', selected_java, frame_wall), ('Native owner CPU', owner, native_wall)]:
            totals = collections.Counter()
            for row in samples:
                totals[row['stage']] += int(row['self_ns'])
            report += [f'### {title}', '', '|Stage|Self share of frame wall|', '|---|---:|']
            for stage, total in totals.most_common(15):
                report.append(f'|{stage}|{100 * total / max(1, denominator):.3f}%|')
            report.append('')
        commands = [r for r in gpu if first < int(r['sequence']) <= last]
        gpu_frame = sum(float(r['inclusive_ms']) for r in commands if r['name'] == 'Frame')
        totals = collections.Counter()
        for row in commands:
            totals[row['name']] += float(row['inclusive_ms'])
        report += ['### GPU commands (inclusive, not additive)', '', '|Scope|Share of sampled Frame ranges|', '|---|---:|']
        for name, total in totals.most_common(12):
            report.append(f'|{name}|{100 * total / max(1e-9, gpu_frame):.3f}%|')
        waits = [int(r['inclusive_ns']) for r in owner if r['stage'] == 'TASK_WAIT']
        compiles = [r for r in selected_native if r['stage'] in ('SHADER_COMPILE', 'PIPELINE', 'SHADER_TABLE')]
        data = {'java_frames': len({r['frame'] for r in selected_java}), 'native_frames': len(frames),
                'task_wait_events': len(waits), 'task_wait_p95_ns': percentile(waits, .95),
                'task_wait_max_ns': max(waits, default=0), 'compile_pipeline_sbt_events': len(compiles),
                'RR_share_percent': 100 * totals['DLSS-RR'] / max(1e-9, gpu_frame)}
        result[label] = data
        report += ['', 'Steady-window evidence: `' + json.dumps(data) + '`', '']
    output.write_text('\n'.join(report), encoding='utf-8')
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('directory', type=pathlib.Path)
    parser.add_argument('client_log', type=pathlib.Path)
    parser.add_argument('output', type=pathlib.Path)
    args = parser.parse_args()
    analyze(args.directory, args.client_log, args.output)
