"""Rank same-thread native stack samples; uses sample counts, never an absolute FPS claim."""
import argparse
import collections
import csv
import datetime as dt
import json
import pathlib
import re
import struct
import os
import bisect


def exports(path):
    """Resolve OS syscall export stubs even when no Microsoft PDB is installed."""
    data = pathlib.Path(path).read_bytes()
    u16 = lambda p: struct.unpack_from('<H', data, p)[0]
    u32 = lambda p: struct.unpack_from('<I', data, p)[0]
    pe = u32(0x3c)
    optional = pe + 24
    directory = optional + (112 if u16(optional) == 0x20b else 96)
    export_rva, export_size = u32(directory), u32(directory + 4)
    sections = pe + 24 + u16(pe + 20)
    def offset(rva):
        if rva < u32(optional + 60):
            return rva
        for i in range(u16(pe + 6)):
            p = sections + i * 40
            virtual, address, raw_size, raw = (u32(p + n) for n in (8, 12, 16, 20))
            if address <= rva < address + max(virtual, raw_size):
                return raw + rva - address
        raise ValueError(f'Unmapped PE RVA {rva:x}')
    p = offset(export_rva)
    functions, names, ordinals = (offset(u32(p + n)) for n in (28, 32, 36))
    result = {}
    for i in range(u32(p + 24)):
        address = u32(functions + 4 * u16(ordinals + 2 * i))
        if export_rva <= address < export_rva + export_size:
            continue
        start = offset(u32(names + 4 * i))
        result[address] = data[start:data.index(b'\0', start)].decode('ascii')
    return sorted(result), result


def filetime(iso):
    instant = dt.datetime.fromisoformat(iso.replace('Z', '+00:00'))
    epoch = dt.datetime(1601, 1, 1, tzinfo=dt.timezone.utc)
    return int((instant - epoch).total_seconds() * 10_000_000)


def analyze(prefix, label, text):
    path = pathlib.Path(f'{prefix}-{label}')
    bounds = {}
    for match in re.finditer(r'MCVULKANRT_PERF_(BEGIN|END): label=' + re.escape(label) + r',.*?utc=([^,]+)', text):
        bounds[match[1]] = filetime(match[2])
    if len(bounds) != 2:
        raise ValueError(f'Missing capture window timestamps: {label}')
    groups = collections.defaultdict(list)
    os_exports = {}
    with pathlib.Path(f'{path}-modules.csv').open(encoding='utf-8-sig', newline='') as modules:
        for module in csv.DictReader(modules):
            name = module['module'].lower().removesuffix('.dll')
            if name in ('win32u', 'ntdll', 'kernelbase', 'user32'):
                keys, names = exports(pathlib.Path(os.environ['SystemRoot']) / 'System32' / f'{name}.dll')
                os_exports[name] = int(module['base']), keys, names
    with pathlib.Path(f'{path}-stacks.csv').open(encoding='utf-8-sig', newline='') as source:
        for row in csv.DictReader(source):
            if bounds['BEGIN'] <= int(row['utc_filetime_100ns']) <= bounds['END']:
                lookup = os_exports.get(row['module'].lower())
                if lookup and row['function'] == 'unresolved':
                    base, keys, names = lookup
                    rva = int(row['address']) - base
                    i = bisect.bisect_right(keys, rva) - 1
                    if i >= 0 and rva - keys[i] < 4096:
                        row['function'] = f'{names[keys[i]]}+0x{rva-keys[i]:x} [PE export]'
                groups[int(row['sample'])].append(row)
    if not groups:
        raise ValueError(f'No native samples in real-time window: {label}')
    leaf, owner, inclusive, waits = (collections.Counter() for _ in range(4))
    pauses = []
    for rows in groups.values():
        rows.sort(key=lambda r: int(r['depth']))
        pauses.append(float(rows[0]['suspended_us']))
        names = [f"{r['module']}!{r['function']}" for r in rows]
        leaf[names[0]] += 1
        native = [r for r in rows if r['module'].lower() == 'rtrenderer_rtxpt']
        if native:
            first = native[0]
            owner[f"{first['function']} ({first['source']}:{first['line']})"] += 1
        for name in set(f"{r['function']} ({r['source']}:{r['line']})" for r in native):
            inclusive[name] += 1
        if any(re.search(r'WaitFor|NtWait|Sleep|WaitOnAddress|WaitCondition', name) for name in names[:8]):
            waits[' → '.join(names[:8])] += 1
    rows = list(groups.values())
    first, last = rows[0][0], rows[-1][0]
    wall_ms = (int(last['utc_filetime_100ns']) - int(first['utc_filetime_100ns'])) / 10_000
    cpu_ms = (int(last['thread_cpu_100ns']) - int(first['thread_cpu_100ns'])) / 10_000
    report = [f'# Native CPU stack ranking: {label}', '',
              f'Samples: {len(groups)}. Observed render-thread CPU / wall span: {cpu_ms:.3f} / {wall_ms:.3f} ms.',
              f'Sampling suspension in this window: total {sum(pauses)/1000:.3f} ms; maximum {max(pauses)/1000:.3f} ms.',
              'Ranks are wall-time stack occupancy, including waits. Inclusive entries overlap. CPU counters are thread-wide and have OS timer granularity.',
              'A wait stack identifies a sampled waiting location; sample counts do not give exact individual wait durations. No absolute FPS or inter-run speedup is inferred.', '']
    for title, counts in [('Leaf locations', leaf), ('Nearest renderer caller', owner), ('Renderer inclusive callers', inclusive), ('Sampled wait stacks', waits)]:
        report += [f'## {title}', '', '|Samples|Window samples %|Function / stack|', '|---:|---:|---|']
        for name, count in counts.most_common(25):
            report.append(f'|{count}|{100*count/len(groups):.2f}|{name.replace("|", "&#124;")}|')
        report.append('')
    pathlib.Path(f'{path}-ranking.md').write_text('\n'.join(report), encoding='utf-8')
    print(json.dumps({'label': label, 'samples': len(groups), 'cpu_ms': cpu_ms, 'wall_ms': wall_ms,
                      'nearest_renderer': owner.most_common(8), 'leaf': leaf.most_common(8)}, ensure_ascii=False))


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('prefix')
    parser.add_argument('--phase', choices=('window-colors', 'fullscreen-colors'), action='append')
    args = parser.parse_args()
    log = pathlib.Path(f'{args.prefix}-client.log').read_text(encoding='utf-8-sig', errors='replace')
    for phase in args.phase or ('window-colors', 'fullscreen-colors'):
        analyze(args.prefix, phase, log)
