"""Summarize DEEP internal work; busy-GPU runs never establish absolute FPS gains."""
import argparse
import collections
import csv
import hashlib
import json
import math
from pathlib import Path
from renderer_measurement_context import memory_snapshot_interference

parser = argparse.ArgumentParser()
parser.add_argument('runs', type=Path, nargs='+')
parser.add_argument('--output', type=Path, required=True)
parser.add_argument('--allow-truncated-tail', action='store_true',
                    help='Exclude only an incomplete final record in an active CSV after a crash; preserve and report the original.')
args = parser.parse_args()
root = Path(__file__).resolve().parents[1]


def stats(values):
    values = sorted(values)
    if not values:
        return {'samples': 0}
    return dict(samples=len(values), mean=sum(values)/len(values),
                p50=values[math.ceil(len(values)*.5)-1],
                p95=values[math.ceil(len(values)*.95)-1],
                p99=values[math.ceil(len(values)*.99)-1], maximum=values[-1])


def read_run(directory):
    context = json.loads((directory/'run.json').read_text(encoding='utf-8-sig'))
    recording = Path(context['diagnostics'])
    log = (directory/'run.log').read_text(encoding='utf-8-sig')
    result_path = directory/'run-result.json'
    launch_result = json.loads(result_path.read_text(encoding='utf-8-sig')) if result_path.exists() else None
    interference = memory_snapshot_interference(directory)
    process_succeeded = launch_result.get('exitCode') == 0 if launch_result is not None else 'BUILD SUCCESSFUL' in log
    inputs = {}
    truncated_tails = {}

    def rows(name):
        paths = sorted((p for p in recording.glob(name+'.*') if p.suffix[1:].isdigit()),
                       key=lambda p: int(p.suffix[1:]), reverse=True) + [recording/name]
        for path in paths:
            if path.exists():
                with path.open('rb') as stream:
                    inputs[path.name] = hashlib.file_digest(stream, 'sha256').hexdigest()
                    size = path.stat().st_size
                    stream.seek(max(0, size-1))
                    unterminated_tail = size > 0 and stream.read(1) not in (b'\n', b'\r')
                with path.open(encoding='utf-8-sig', newline='') as stream:
                    reader = csv.DictReader(stream)
                    for row in reader:
                        if None in row or any(v is None for v in row.values()):
                            line = reader.line_num
                            if (args.allow_truncated_tail and path == recording/name
                                    and unterminated_tail and None not in row
                                    and any(v is None for v in row.values())
                                    and next(reader, None) is None):
                                truncated_tails[path.name] = dict(file=str(path), line=line,
                                    excluded_records=1, reason='Crash left an incomplete final record without a line terminator.')
                                continue
                            raise ValueError(f'Incomplete CSV in {path}')
                        yield row

    submits = {(r['session'], r['sequence'], r['scope_id']): r for r in rows('rtxpt-submits.csv')}
    kinds = {(r['session'], r['sequence']): r['kind'] for r in submits.values()}
    native = {}
    for filename in ('rtxpt-native-cpu.csv', 'rtxpt-native-slow-cpu.csv'):
        for row in rows(filename):
            if row['source'] == 'incomplete':
                continue
            key = row['session'], row['scope_id']
            if key not in native or row['source'] == 'slow':
                native[key] = row
    owner = {r['session']: r['thread'] for r in native.values() if r['stage'] == 'SUBMIT'}
    ordinary = [r for r in native.values() if int(r['sequence']) > 1 and r['thread'] == owner.get(r['session'])]
    parent_stage = {(r['session'], r['scope_id']): r['stage'] for r in native.values()}
    stages = collections.defaultdict(list)
    for r in ordinary:
        name = r['stage']
        if name == 'UPLOAD' and parent_stage.get((r['session'], r['parent_scope_id'])) == 'FRAME':
            name = 'SDK_TLAS_UPLOAD'
        stages[name].append(r)
    submit_ms = sum(int(r['wall_inclusive_ns']) for r in ordinary if r['stage'] == 'SUBMIT')/1e6
    stage_stats = {}
    for name, data in stages.items():
        total_self = sum(int(r['wall_self_ns']) for r in data)/1e6
        stage_stats[name] = dict(inclusive_ms=stats([int(r['wall_inclusive_ns'])/1e6 for r in data]),
                                self_total_ms=total_self,
                                submit_self_share_percent=100*total_self/submit_ms if submit_ms else None,
                                items=sum(int(r['items']) for r in data), bytes=sum(int(r['bytes']) for r in data),
                                by_reason=dict(collections.Counter(r['reason'] for r in data)))
    # The slow-tree validator streams these files again; release the first decoded copy first.
    data = None
    del native, ordinary, parent_stage, stages
    good = [r for r in submits.values() if r['failed']=='false' and r['cancelled']=='false' and r['truncated']=='false']
    frames = list(rows('frames.csv'))
    owner_frames=[r for r in frames if int(r.get('owner_completed_java_ns','0'))>0]
    owner_work=dict(samples=len(owner_frames),
        wall_ms=stats([(int(r['owner_completed_java_ns'])-int(r['owner_started_java_ns']))/1e6 for r in owner_frames]),
        queue_ms=stats([(int(r['owner_started_java_ns'])-int(r['owner_queued_java_ns']))/1e6 for r in owner_frames]),
        thread_cpu_ms=stats([int(r['owner_thread_cpu_ns'])/1e6 for r in owner_frames if int(r['owner_thread_cpu_ns'])>=0]),
        scene_apply_ms=stats([int(r['owner_scene_apply_ns'])/1e6 for r in owner_frames if 'owner_scene_apply_ns' in r]))
    phases = {r['frame']: r['phase'] for r in frames}
    host_stages = collections.defaultdict(list)
    for r in rows('cpu-stages.csv'):
        if phases.get(r['frame']) in ('steady', 'update'):
            host_stages[r['stage']].append(int(r['inclusive_ns'])/1e6)
    gpu = {(r['session'], r['queue'], r['event'], r['sequence'], r['begin_tick']): r for r in rows('rtxpt-native-gpu.csv')}
    gpu_scopes = collections.defaultdict(list)
    for r in gpu.values():
        if int(r['sequence']) > 6:
            gpu_scopes[r['name']].append(float(r['inclusive_ms']))
    snapshots = {}
    for filename in ('rtxpt-arena.csv', 'rtxpt-lighting.csv', 'rtxpt-maintenance.csv',
                     'rtxpt-resources.csv', 'rtxpt-preparation.csv'):
        by_session = collections.defaultdict(list)
        for r in rows(filename):
            by_session[r['session']].append(r)
        snapshots[filename] = {s: dict(first=data[0], last=data[-1]) for s, data in by_session.items()}
    scene = list(rows('scene-updates.csv'))
    api_events = {(r['session'], r['ordinal']): r for r in rows('rtxpt-api-events.csv')}
    completed_api_frames = {(r['session'], r['sequence']) for r in api_events.values()
                            if r['stage'] == 'RTXPT_FRAME' and r['failed'] == 'false' and int(r['sequence']) > 1}
    bridge = {}
    for row in rows('rtxpt-boundary-events.csv'):
        key = row['session'], row['generation'], row['ordinal']
        if key in bridge and bridge[key] != row:
            raise ValueError(f'Conflicting bridge event identity: {key}')
        if (row['session'], row['sequence']) in completed_api_frames:
            bridge[key] = row
    bridge_groups = collections.defaultdict(list)
    for row in bridge.values():
        bridge_groups[row['stage']].append(row)
    bridge_stats = {name: dict(scope_count=len(data),
                              frames_with_stage=len({(r['session'], r['sequence']) for r in data}),
                              scopes_per_completed_frame=len(data)/len(completed_api_frames),
                              inclusive_ms=stats([int(r['inclusive_wall_ns'])/1e6 for r in data]),
                              self_ms=stats([int(r['self_wall_ns'])/1e6 for r in data]),
                              items=sum(int(r['items']) for r in data), bytes=sum(int(r['bytes']) for r in data))
                    for name, data in bridge_groups.items()}
    queue = list(rows('queue-health.csv'))
    flight = list(rows('rtxpt-flight-status.csv'))
    from renderer_scope_analysis import slow_scope_groups as validate_slow_groups
    slow_scope_groups = validate_slow_groups(rows, submits)
    windows = {}
    benchmark = root/'run-client/clientGameTest'/context['benchmark']
    for path in sorted(benchmark.glob('*-rt.csv')):
        with path.open(encoding='utf-8-sig', newline='') as stream:
            intervals = [float(r['interval_ms']) for r in csv.DictReader(stream)]
        windows[path.stem] = dict(interval_ms=stats(intervals),
                                  raw_fps=len(intervals)*1000/sum(intervals),
                                  stalls={str(t): sum(v>t for v in intervals) for t in (16.7, 25, 33, 50, 100)},
                                  details=path.with_suffix('.txt').read_text(encoding='utf-8-sig').splitlines())
    scope = context.get('acceptanceScenario', 'standard')
    if scope == 'motion-then-manual':
        complete = (process_succeeded and 'MC_VISIBLE_ACCEPTANCE_SAMPLED_OK' in log
                    and 'MC_VISIBLE_INSPECTION_FINISHED' in log and len(windows)==1)
    elif 'MC_FAST_FLIGHT_CHECK_OK' in log:
        scope = 'movement-only'
        static_window = ('stationary-2560x1600-rt' if context.get('movementOnly', False) or 'mcvulkanrt.movementOnly=true' in context.get('javaToolOptions', '')
                         else 'valley-2560x1600-rt')
        complete = (process_succeeded and 'MC_FAST_FLIGHT_CHECK_OK' in log
                    and set(windows) == {static_window, 'dynamic-motion-rt'})
    else:
        complete = process_succeeded and 'MCVULKANRT_COMPLEX_BENCHMARK_OK' in log and len(windows)==3
    return dict(context=context, completed=complete, benchmark_scope=scope, benchmark_windows=windows,
                absolute_fps_gain_claim_allowed=(bool(context.get('absoluteFpsEligible', False))
                    and not interference['interference_detected']),
                memory_snapshot_interference=interference,
                caveat=('Intrusive memory snapshots were captured; FPS/latency are profiling observations. See movement analysis for exact overlap.'
                        if interference['interference_detected'] else
                        'Initial GPU <=10%; sequential runs still require matching inputs and carry scheduling variance.'
                        if context.get('absoluteFpsEligible') else 'Initial GPU busy or unavailable; absolute FPS is ineligible.'),
                submission_count=len(submits), accepted_count=len(good), failed_or_incomplete=len(submits)-len(good),
                regular_submit_ms=stats([int(r['inclusive_ns'])/1e6 for r in good if int(r['sequence'])>1]),
                update_submit_ms=stats([int(r['inclusive_ns'])/1e6 for r in good if int(r['sequence'])>1 and r['kind']=='UPDATE']),
                initial_submit_ms=stats([int(r['inclusive_ns'])/1e6 for r in good if int(r['sequence'])==1]),
                native_owner_stages=stage_stats, host_stages_ms={k: stats(v) for k,v in host_stages.items()},
                launch_result=launch_result,
                bridge_boundary=dict(available=bool(bridge), completed_frames=len(completed_api_frames),
                                     upstream_internals_expanded=False, stages=bridge_stats,
                                     measurement='Adapter boundary wall time including waits; nested scopes overlap, not upstream-internal or GPU-busy timing'),
                gpu_scopes_ms={k: stats(v) for k,v in gpu_scopes.items()},
                snapshots=snapshots, scene_transaction_count=len(scene),
                scene_totals={k:sum(int(r[k]) for r in scene) for k in ('mesh_upserts','instance_upserts','removals','mesh_vertices','mesh_triangles')},
                queue_final=queue[-1] if queue else None,
                slow_scope_groups=slow_scope_groups, owner_work=owner_work,
                flight_max_missed=max((int(r['missed_since_registration']) for r in flight), default=None),
                input_sha256=inputs, excluded_truncated_tails=list(truncated_tails.values()))


runs = [read_run(path) for path in args.runs]
same_source = all(r['context']['sources']==runs[0]['context']['sources'] for r in runs)
result = dict(runs=runs, identical_mc_sources=same_source,
              all_runs_completed=all(r['completed'] for r in runs),
              comparison='Internal metrics only; differing update counts must be normalized before interpreting reductions.')
args.output.parent.mkdir(parents=True, exist_ok=True)
args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2)+'\n', encoding='utf-8')
for r in runs:
    print(json.dumps(dict(version=r['context']['rendererVersion'], tag=r['context']['runTag'], completed=r['completed'],
                          updates=r['scene_transaction_count'], submit=r['update_submit_ms'],
                          tlas=r['native_owner_stages'].get('TLAS_ALLOCATE'),
                          upload=r['native_owner_stages'].get('SDK_TLAS_UPLOAD'),
                          index=r['native_owner_stages'].get('RESOURCE_INDEX'), queue=r['queue_final'],
                          absolute_fps_gain_claim_allowed=r['absolute_fps_gain_claim_allowed'],
                          bridge={name: dict(count=data['scope_count'], mean_ms=data['inclusive_ms']['mean'],
                                  p95_ms=data['inclusive_ms']['p95'])
                                  for name,data in r['bridge_boundary']['stages'].items()
                                  if name in ('Frame','SceneFullRefresh','Materials','ResourceIndex','TlasAllocate')}), ensure_ascii=False))
