"""Analyze explicit legacy/current diagnostic CSV schemas without inventing coverage."""
import argparse
import collections
import csv
import json
import math
import pathlib
import re


class CsvEvidence:
    def __init__(self, allow_truncated_tail=False):
        self.allow_truncated_tail = allow_truncated_tail
        self.schemas = {}
        self.excluded_tails = []

    def rows(self, directory, name, kind, optional=False):
        paths = [p for p in directory.glob(name + '*')
                 if p.name == name or re.fullmatch(re.escape(name) + r'\.\d+', p.name)]
        paths.sort(key=lambda p: int(p.name.rsplit('.', 1)[1]) if p.name != name else 0,
                   reverse=True)  # Numeric rotation suffix: oldest segment first.
        if not paths and not optional:
            raise ValueError(f'Missing required CSV: {directory / name}')
        result = []
        for path in paths:
            with path.open(encoding='utf-8-sig', newline='') as source:
                header_line = source.readline()
                if not header_line:
                    raise ValueError(f'{path}: empty CSV (header missing)')
                header = next(csv.reader([header_line], strict=True))
                if len(set(header)) != len(header) or not all(header):
                    raise ValueError(f'{path}: invalid/duplicate header')
                schema = identify_schema(kind, set(header))
                if name in self.schemas and self.schemas[name] != schema:
                    raise ValueError(f'{path}: rotated segments mix schemas')
                self.schemas[name] = schema
                line, number = source.readline(), 2
                while line:
                    following = source.readline()
                    location = f'{path}:{number}'
                    try:
                        values = next(csv.reader([line], strict=True))
                        if len(values) != len(header):
                            raise ValueError(f'expected {len(header)} columns, got {len(values)}')
                        row = normalize(kind, schema, dict(zip(header, values)))
                    except (ValueError, csv.Error) as error:
                        # A newline-terminated malformed record is not a crash tail.
                        if (self.allow_truncated_tail and not following
                                and not line.endswith(('\n', '\r'))):
                            self.excluded_tails.append({'location': location, 'reason': str(error)})
                            break
                        raise ValueError(f'{location}: {error}') from error
                    row['_location'] = location
                    result.append(row)
                    line, number = following, number + 1
        return result


def identify_schema(kind, fields):
    required = {
        'java': {'frame', 'stage', 'inclusive_ns', 'self_ns', 'calls'},
        'native': {'session', 'source', 'sequence', 'revision', 'thread', 'stage', 'flags'},
        'submit': {'session', 'revision', 'inclusive_ns'},
        'gpu': {'session', 'sequence', 'revision', 'queue', 'native_frame', 'event', 'parent',
                'name', 'inclusive_ms'},
        'status': {'session', 'poll'},
    }[kind]
    if not required <= fields:
        raise ValueError(f'{kind} CSV missing columns: {sorted(required - fields)}')
    if kind == 'native':
        current = {'wall_inclusive_ns', 'wall_self_ns'}
        legacy = {'inclusive_ns', 'self_ns'}
        if current <= fields and not fields & legacy:
            return 'current-wall'
        if legacy <= fields and not fields & current:
            return 'legacy-wall'
        raise ValueError('native CPU timing columns are missing or ambiguous')
    if kind == 'submit':
        current = {'sequence', 'entered_native_frame', 'scope_id', 'failed', 'cancelled', 'truncated'}
        legacy = {'submission', 'rendered'}
        if current <= fields and not fields & legacy:
            return 'current-entered-native-frame'
        if legacy <= fields and not fields & {'sequence', 'entered_native_frame'}:
            return 'legacy-rendered'
        raise ValueError('submit CSV must use one complete, unambiguous current or legacy schema')
    return kind


def integer(row, field, minimum=0):
    value = int(row[field])
    if value < minimum:
        raise ValueError(f'{field} must be >= {minimum}')
    row[field] = value
    return value


def boolean(row, field):
    if row[field] not in ('true', 'false'):
        raise ValueError(f'{field} must be true or false')
    row[field] = row[field] == 'true'


STATUS_FIELDS = (
    'active_scopes', 'overwritten_cpu_events', 'overwritten_active', 'overwritten_submits',
    'gpu_pending', 'gpu_dropped', 'gpu_overwritten', 'missed_slow_groups',
    'missed_submissions', 'gpu_monitor_missed_scopes',
)


def normalize(kind, schema, row):
    row['_schema'] = schema
    fields = {
        'java': ('frame', 'inclusive_ns', 'self_ns', 'calls'),
        'native': ('session', 'sequence', 'revision', 'thread', 'flags'),
        'submit': ('session', 'revision', 'inclusive_ns'),
        'gpu': ('session', 'sequence', 'revision', 'native_frame', 'event'),
        'status': ('session', 'poll'),
    }[kind]
    for field in fields:
        integer(row, field)
    if kind == 'native':
        if schema == 'current-wall':
            row['inclusive_ns'] = integer(row, 'wall_inclusive_ns')
            row['self_ns'] = integer(row, 'wall_self_ns')
        else:
            integer(row, 'inclusive_ns'); integer(row, 'self_ns')
        for field in ('scope_id', 'root_scope_id', 'native_frame_scope_id', 'ordinal'):
            if field in row:
                integer(row, field)
        for field in ('thread_cpu_ns', 'thread_cpu_self_ns'):
            if field in row:
                integer(row, field, -1)
    if kind in ('java', 'native') and row['self_ns'] > row['inclusive_ns']:
        raise ValueError('self_ns exceeds inclusive_ns')
    if kind == 'submit':
        if schema == 'legacy-rendered':
            row['sequence'] = integer(row, 'submission')
            boolean(row, 'rendered')
            row['_entered'] = row['rendered']
        else:
            integer(row, 'sequence'); integer(row, 'scope_id')
            boolean(row, 'entered_native_frame')
            row['_entered'] = row['entered_native_frame']
        for field in ('failed', 'cancelled', 'truncated'):
            if field in row:
                boolean(row, field)
    if kind == 'gpu':
        integer(row, 'parent', -1)
        value = float(row['inclusive_ms'])
        if not math.isfinite(value) or value < 0:
            raise ValueError('inclusive_ms must be finite and nonnegative')
        row['inclusive_ms'] = value
        if {'begin_tick', 'end_tick', 'frequency'} <= row.keys():
            begin = integer(row, 'begin_tick'); end = integer(row, 'end_tick')
            frequency = integer(row, 'frequency', 1)
            if end < begin or not math.isclose(value, (end-begin)*1000/frequency,
                                               rel_tol=1e-6, abs_tol=1e-6):
                raise ValueError('GPU duration disagrees with timestamp ticks/frequency')
    if kind == 'status':
        for field in STATUS_FIELDS:
            if field in row:
                integer(row, field)
    return row


def percentile(values, fraction):
    ordered = sorted(values)
    return ordered[max(0, math.ceil(len(ordered)*fraction)-1)] if ordered else None


def phase_bounds(text, label):
    markers = {}
    for kind in ('BEGIN', 'END', 'WINDOW'):
        matches = [dict(re.findall(r'(\w+)=([^,\r\n]+)', line))
                   for line in re.findall(r'MCVULKANRT_PERF_' + kind + r':[^\r\n]*', text)]
        matches = [m for m in matches if m.get('label') == label]
        if len(matches) != 1:
            raise ValueError(f'Expected one {kind} marker for {label}, got {len(matches)}')
        markers[kind] = matches[0]
    bounds = (int(markers['BEGIN']['costFrame']), int(markers['END']['costFrame']),
              int(markers['WINDOW']['first']), int(markers['WINDOW']['last']))
    if bounds[0] >= bounds[1] or bounds[2] >= bounds[3]:
        raise ValueError(f'Invalid phase bounds for {label}: {bounds}')
    return bounds


def identity(row):
    return row['session'], row['sequence'], row['revision']


def valid_submissions(submits, excluded):
    grouped = collections.defaultdict(dict)
    for row in submits:
        signature = tuple((k, row.get(k)) for k in
                          ('scope_id', 'inclusive_ns', '_entered', 'failed', 'cancelled', 'truncated'))
        grouped[identity(row)][signature] = row
    accepted = {}
    for key, attempts in grouped.items():
        if len(attempts) != 1:
            excluded['ambiguous_submission_attempts'] += len(attempts)
            continue  # GPU rows have no attempt/root ID: do not guess which attempt they measure.
        row = next(iter(attempts.values()))
        reasons = [name for name in ('failed', 'cancelled', 'truncated') if row.get(name, False)]
        if not row['_entered']:
            reasons.append('did_not_enter_native_frame')
        for reason in reasons:
            excluded['submission_' + reason] += 1
        if not reasons:
            accepted[key] = row
    return accepted


def gpu_key(row):
    return identity(row), row['queue'], row['native_frame']


def gpu_statistics(commands):
    groups = collections.defaultdict(list)
    for row in commands:
        groups[gpu_key(row)].append(row)
    references = {}
    for key, scopes in groups.items():
        for name in ('NativeLightingFrameFull', 'Frame'):
            candidates = [r for r in scopes if r['name'] == name]
            if candidates:
                if len(candidates) != 1:
                    raise ValueError(f'Ambiguous GPU reference {key}: {name}')
                references[key] = candidates[0]
                break
    result = {}
    for queue in sorted({r['queue'] for r in commands}):
        names = {}
        for name in sorted({r['name'] for r in commands if r['queue'] == queue}):
            selected = [r for r in commands if r['queue'] == queue and r['name'] == name]
            covered = {k for k, scopes in groups.items() if k[1] == queue and k in references
                       and any(r['name'] == name for r in scopes)}
            denominator = sum(references[k]['inclusive_ms'] for k in covered)
            numerator = sum(r['inclusive_ms'] for r in selected if gpu_key(r) in covered)
            names[name] = {'samples': len(selected),
                           'mean_ms': sum(r['inclusive_ms'] for r in selected)/len(selected),
                           'p95_ms': percentile([r['inclusive_ms'] for r in selected], .95),
                           'reference_groups': len(covered),
                           'reference_share_percent': 100*numerator/denominator if denominator else None}
        result[queue] = {'scopes': names,
                         'reference_names': dict(collections.Counter(
                             r['name'] for k, r in references.items() if k[1] == queue)),
                         'groups_without_reference': sum(k[1] == queue and k not in references for k in groups)}
    return result


def analyze(directory, log, output, allow_truncated_tail=False):
    evidence = CsvEvidence(allow_truncated_tail)
    text = log.read_text(encoding='utf-8-sig')
    java = evidence.rows(directory, 'cpu-stages.csv', 'java')
    native = evidence.rows(directory, 'rtxpt-native-cpu.csv', 'native')
    gpu = evidence.rows(directory, 'rtxpt-native-gpu.csv', 'gpu', optional=True)
    submits = evidence.rows(directory, 'rtxpt-submits.csv', 'submit')
    status = evidence.rows(directory, 'rtxpt-native-status.csv', 'status', optional=True)
    sessions = {r['session'] for r in native + gpu + submits + status}
    if len(sessions) != 1:
        raise ValueError('Phase sequence bounds require exactly one session; split sessions explicitly')
    labels = re.findall(r'MCVULKANRT_PERF_BEGIN:[^\r\n]*?label=([^,\r\n]+)', text)
    if not labels:
        raise ValueError('No performance phase markers found')
    if len(labels) != len(set(labels)):
        raise ValueError('Repeated phase labels; split repeated runs explicitly')
    report = ['# Host diagnostic ranks', '',
              'CPU tables rank wall self time, including waits; inclusive scopes overlap. '
              'Thread CPU is a separate measurement. NativeLightingFrameFull and Frame are queue '
              'elapsed timestamp ranges, including CPU submission gaps/scheduling/preemption; '
              'they are not GPU busy time. Queue spans overlap and are not additive across CPU or queues. '
              'RequestFull is never substituted for the frame reference. No absolute FPS/speedup '
              'claim is made; check the independent initial GPU-load baseline.', '',
              'CSV schemas: ' + json.dumps(evidence.schemas, sort_keys=True), '']
    result = {'schemas': evidence.schemas, 'excluded_tails': evidence.excluded_tails,
              'records': {'java': len(java), 'native': len(native), 'submits': len(submits),
                          'gpu': len(gpu), 'status': len(status)},
              'gpu_available': bool(gpu),
              'status': {'available': bool(status), 'sessions': {}}, 'phases': {}}
    if status:
        latest = max(status, key=lambda r: r['poll'])
        result['status']['sessions'][str(latest['session'])] = {
            'last_poll': latest['poll'],
            'latest': {k: latest[k] for k in STATUS_FIELDS if k in latest},
            'observed_maxima': {k: max(r[k] for r in status if k in r)
                                for k in STATUS_FIELDS if any(k in r for r in status)}}
    report += ['Status (pending/active are unfinished, not zero-duration samples; counters are '
               'observed values, not sums): ' + json.dumps(result['status']), '']
    for label in labels:
        begin, end, first, last = phase_bounds(text, label)
        excluded = collections.Counter()
        phase_submits = [r for r in submits if first < r['sequence'] <= last]
        accepted = valid_submissions(phase_submits, excluded)
        selected_native = []
        for row in native:
            if not first < row['sequence'] <= last:
                continue
            if row['source'] != 'rolling':
                excluded['native_source_' + row['source']] += 1
                continue
            if row['flags'] & (2 | 256 | 512 | 1024):
                excluded['native_failed_active_truncated_cancelled'] += 1
                continue
            submit = accepted.get(identity(row))
            if submit is None:
                excluded['native_without_valid_submission'] += 1
                continue
            if (row.get('root_scope_id', 0) and submit.get('scope_id', 0)
                    and row['root_scope_id'] != submit['scope_id']):
                excluded['native_root_mismatch'] += 1
                continue
            selected_native.append(row)
        frames = [r for r in selected_native if r['stage'] == 'FRAME']
        owners = collections.defaultdict(set)
        for row in frames:
            owners[identity(row)].add(row['thread'])
        excluded['submissions_without_completed_frame'] = len(set(accepted)-owners.keys())
        owner = [r for r in selected_native if r['thread'] in owners.get(identity(r), ())]
        phase_gpu = [r for r in gpu if first < r['sequence'] <= last]
        commands = [r for r in phase_gpu if identity(r) in owners]
        excluded['gpu_without_completed_frame'] = len(phase_gpu)-len(commands)
        selected_java = [r for r in java if begin < r['frame'] < end]
        data = {'java_frames': len({r['frame'] for r in selected_java}), 'native_frames': len(frames),
                'valid_submissions': len(accepted), 'gpu_records': len(phase_gpu),
                'matched_gpu_records': len(commands), 'excluded': dict(excluded),
                'gpu': gpu_statistics(commands)}
        waits = [r['inclusive_ns'] for r in owner if r['stage'] == 'TASK_WAIT']
        data.update(task_wait_events=len(waits), task_wait_p95_ns=percentile(waits, .95),
                    task_wait_max_ns=max(waits) if waits else None)
        result['phases'][label] = data
        report += [f'## {label}', '', f'Java frames ({begin}, {end}); native sequence bounds '
                   f'({first}, {last}]. Valid native FRAME samples: {len(frames)}. '
                   'Entering FRAME alone is not successful completion; failure flags and '
                   'a completed matching FRAME are checked separately.', '']
        for title, samples, denominator in (
                ('Java wall self', selected_java, sum(r['inclusive_ns'] for r in selected_java if r['stage'] == 'FRAME')),
                ('Native owner wall self', owner, sum(accepted[k]['inclusive_ns'] for k in owners))):
            totals = collections.Counter()
            for row in samples:
                totals[row['stage']] += row['self_ns']
            report += [f'### {title}', '',
                       '|Stage|Wall self ms|Share of matched frame/submission wall|', '|---|---:|---:|']
            for stage, total in totals.most_common(15):
                share = f'{100*total/denominator:.3f}%' if denominator else 'unavailable'
                report.append(f'|{stage}|{total/1e6:.6f}|{share}|')
            report.append('')
        report += ['### GPU queue elapsed scopes (overlapping)', '',
                   '|Queue|Scope|Samples|Mean ms|P95 ms|Matched reference share|', '|---|---|---:|---:|---:|---:|']
        for queue, queue_data in data['gpu'].items():
            for name, values in queue_data['scopes'].items():
                share = values['reference_share_percent']
                share = f'{share:.3f}%' if share is not None else 'unavailable'
                report.append(f'|{queue}|{name}|{values["samples"]}|{values["mean_ms"]:.6f}|'
                              f'{values["p95_ms"]:.6f}|{share}|')
        report += ['', 'Evidence and exclusions: ' + json.dumps(data, ensure_ascii=False), '']
    report += ['## Integrity disclosures', '',
               'Explicitly excluded truncated tails: ' + json.dumps(evidence.excluded_tails),
               'Legacy rendered and current entered_native_frame are distinct input contracts. '
               'Missing GPU/reference/status/work evidence remains unavailable. CSV retention '
               'and pending/dropped counters limit coverage; missing records are not filled with zeros.', '']
    output.write_text('\n'.join(report), encoding='utf-8')
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=pathlib.Path)
    parser.add_argument('client_log', type=pathlib.Path)
    parser.add_argument('output', type=pathlib.Path)
    parser.add_argument('--allow-truncated-tail', action='store_true',
                        help='Exclude only an invalid final unterminated record per CSV; disclose path/line/reason')
    args = parser.parse_args()
    analyze(args.directory, args.client_log, args.output, args.allow_truncated_tail)
