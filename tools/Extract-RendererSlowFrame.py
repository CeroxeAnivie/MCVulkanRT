"""Preserve an identified slow frame without modifying or replaying its inputs."""
import argparse
import csv
import hashlib
import json
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument('recording', type=Path)
parser.add_argument('destination', type=Path)
parser.add_argument('--frame', required=True)
parser.add_argument('--session', required=True)
parser.add_argument('--sequence', required=True)
args = parser.parse_args()
inputs = {}


def rows(name):
    files = sorted((p for p in args.recording.glob(name + '.*') if p.suffix[1:].isdigit()),
                   key=lambda p: int(p.suffix[1:]), reverse=True)
    for path in files + [args.recording / name]:
        if path.exists():
            with path.open('rb') as stream:
                inputs[path.name] = hashlib.file_digest(stream, 'sha256').hexdigest()
            with path.open(encoding='utf-8-sig', newline='') as stream:
                yield from csv.DictReader(stream)


frames = [r for r in rows('frames.csv') if r['frame'] == args.frame]
assert len(frames) == 1, 'Host frame must be uniquely identified'
frame = frames[0]
if 'session' in frame:
    assert frame['session'] == args.session, 'Host frame belongs to a different renderer session'
    assert frame['submission'] == args.sequence, 'Host frame belongs to a different API submission'
revision = frame['scene_revision']
slow_native = [r for r in rows('rtxpt-native-slow-cpu.csv')
               if (r['session'], r['sequence'], r['revision']) == (args.session, args.sequence, revision)]
scope_source = 'rtxpt-native-slow-cpu.csv' if slow_native else 'rtxpt-native-cpu.csv'
native = {}
native_rows = slow_native if slow_native else [r for r in rows('rtxpt-native-cpu.csv')
    if (r['session'], r['sequence'], r['revision']) == (args.session, args.sequence, revision)
    and r['source'] != 'incomplete']
for row in native_rows:
    native[row['scope_id']] = row
scopes = sorted(native.values(), key=lambda r: int(r['start_native_ns']))
submit = [r for r in scopes if r['stage'] == 'SUBMIT' and r['parent_scope_id'] == '0']
assert len(submit) == 1, 'Slow-scope group must contain exactly one root submit'
submission_records = [r for r in rows('rtxpt-submits.csv')
    if (r['session'], r['sequence'], r['revision'], r['scope_id']) ==
       (args.session, args.sequence, revision, submit[0]['scope_id'])]
assert len(submission_records) == 1, 'Captured root must match one submit by session, sequence, revision, and scope id'
assert int(submission_records[0]['inclusive_ns']) == int(submit[0]['wall_inclusive_ns'])
owner = submit[0]['thread']
scene = [r for r in rows('scene-updates.csv')
         if r['revision'] == revision and r.get('session', args.session) == args.session]
host_stages = [r for r in rows('cpu-stages.csv') if r['frame'] == args.frame]
host_admission = next((r for r in host_stages if r['stage'] == 'ADMISSION'), None)
if int(frame.get('owner_completed_java_ns', '0')):
    owner_duration = int(frame['owner_completed_java_ns'])-int(frame['owner_started_java_ns'])
    assert owner_duration >= int(submit[0]['wall_inclusive_ns']), 'API root exceeds measured owner work'
else:
    assert host_admission and int(host_admission['inclusive_ns']) >= int(submit[0]['wall_inclusive_ns'])
queue = list(rows('queue-health.csv'))
flight = [r for r in rows('rtxpt-flight-status.csv') if r['session'] == args.session]
polls = {row['poll'] for row in native_rows if row.get('poll')}
status = [r for r in rows('rtxpt-native-status.csv') if r['session'] == args.session and r['poll'] in polls]
flight_scopes = [r for r in rows('rtxpt-flight-slow-cpu.csv')
                 if (r['session'], r['sequence'], r['revision']) == (args.session, args.sequence, revision)]
native_ids = set(native)
flight_ids = {r['scope_id'] for r in flight_scopes}
overwritten = max((int(r['overwritten_slow_events']) for r in status), default=None)
monitor_row = next((r for r in status if r['poll'] in polls), None)
previous_status = [r for r in rows('rtxpt-native-status.csv')
                   if r['session'] == args.session and int(r['poll']) < min(map(int, polls))] if polls else []
trigger_delta = None
if monitor_row and previous_status:
    prior = max(previous_status, key=lambda r: int(r['poll']))
    trigger_delta = int(monitor_row['slow_triggers']) - int(prior['slow_triggers'])
from renderer_scope_analysis import slow_scope_groups
submission_index={(r['session'],r['sequence'],r['scope_id']):r for r in rows('rtxpt-submits.csv')}
groups=[g for g in slow_scope_groups(rows,submission_index) if g['session']==args.session
        and g['sequence']==args.sequence and g['revision']==revision and g['root_scope_id']==submit[0]['scope_id']]
capture_complete = bool(len(groups)==1 and groups[0]['capture_complete'])
result = dict(recording=str(args.recording), frame=frame, host_stages=host_stages,
              scene_transactions=scene, native_scopes=scopes,
              native_scope_source=scope_source,
              submit_match=dict(session=args.session, sequence=args.sequence, revision=revision,
                                scope_id=submit[0]['scope_id'], duration_ms=int(submit[0]['wall_inclusive_ns'])/1e6,
                                matches_submit_csv=True),
              slow_capture=dict(polls=sorted(polls,key=int),retained_scopes=len(native_ids),
                                overwritten_slow_events=overwritten,trigger_delta=trigger_delta,
                                native_vs_flight_scope_ids=dict(native=len(native_ids),flight=len(flight_ids),
                                    missing_native=len(flight_ids-native_ids),missing_flight=len(native_ids-flight_ids)),
                                complete=capture_complete,groups=groups),
              owner_nonoverlapping_self_ms=sorted([
                  dict(stage=r['stage'], scope=r['scope_id'], self_ms=int(r['wall_self_ns'])/1e6)
                  for r in scopes if r['thread'] == owner], key=lambda r: -r['self_ms']),
              queue_final=queue[-1] if queue else None,
              flight_final=flight[-1] if flight else None, input_sha256=inputs,
              limitations=['Inclusive parent and child durations overlap.',
                            'Windows thread CPU granularity does not distinguish short waits from CPU work.',
                            'Upload function scope does not isolate individual driver calls.',
                            'This is a measured slow frame, not an estimate of steady-state FPS improvement.'])
args.destination.parent.mkdir(parents=True, exist_ok=True)
if args.destination.exists():
    raise FileExistsError(args.destination)
args.destination.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print(json.dumps(dict(frame=frame['frame'], revision=frame['scene_revision'], scene=scene,
                     wall_ms=int(frame['wall_ns'])/1e6,
                     admission_ms=int(host_admission['inclusive_ns'])/1e6 if host_admission else None,
                     submit_ms=int(submit[0]['wall_inclusive_ns'])/1e6,
                     slow_capture=result['slow_capture'],
                     largest_self_ms=result['owner_nonoverlapping_self_ms'][:7]), ensure_ascii=False))
