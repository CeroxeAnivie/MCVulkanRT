"""Validate slow scope trees by immutable IDs; polling time is only observation metadata."""
from collections import defaultdict


def slow_scope_groups(rows, submits):
    descriptors = {(r['session'], r['poll'], r['trigger_id']): r
                   for r in rows('rtxpt-native-slow-groups.csv')}
    status = {(r['session'], r['poll']): r for r in rows('rtxpt-native-status.csv')}
    native, flight = defaultdict(dict), defaultdict(set)
    metadata = {}
    for r in rows('rtxpt-native-slow-cpu.csv'):
        trigger = r.get('trigger_id', '0')
        descriptor = descriptors.get((r['session'], r['poll'], trigger))
        key = (r['session'], descriptor['generation'] if descriptor else '',
               trigger if trigger != '0' else r['sequence'], r['revision'],
               descriptor['root_scope_id'] if descriptor else r.get('trigger_root_scope_id', '0'))
        native[key][r['scope_id']] = r
        metadata[key] = descriptor
    for r in rows('rtxpt-flight-slow-cpu.csv'):
        trigger = r.get('trigger_id', '0')
        # Group trigger/root is shared by independent monitors; host observation frame may differ.
        key = (r['session'], trigger if trigger != '0' else r['sequence'], r['revision'],
               r.get('trigger_root_scope_id', '0'))
        flight[key].add(r['scope_id'])
    result = []
    for key, unique in native.items():
        session, generation, trigger, revision, declared_root = key
        group = list(unique.values()); descriptor = metadata[key]
        roots = [r for r in group if (r['scope_id'] == declared_root if declared_root != '0'
                                     else r['stage'] == 'SUBMIT' and r['parent_scope_id'] == '0')]
        root = roots[0] if len(roots) == 1 else None
        ids = set(unique)
        missing_parents = [r['scope_id'] for r in group
                           if r is not root and r['parent_scope_id'] != '0' and r['parent_scope_id'] not in ids]
        matching = [s for s in submits.values() if root and s['session'] == session
                    and s['sequence'] == root['sequence'] and s['revision'] == revision
                    and s['scope_id'] == root['scope_id']]
        duration_matches = bool(len(matching) == 1 and
                                matching[0]['inclusive_ns'] == root['wall_inclusive_ns'])
        observed = status.get((session, group[0]['poll']))
        overwritten = int(observed['overwritten_slow_events']) if observed else None
        monitor_ids = flight.get((session, trigger, revision, declared_root), set())
        complete = bool(descriptor and descriptor['complete'] == 'true'
                        and int(descriptor['expected_events']) == int(descriptor['retained_events']) == len(ids)
                        and int(descriptor['dropped_events']) == 0 and root
                        and not missing_parents and not any(int(r['flags']) & 512 for r in group))
        # v5 lacks descriptors. A full matching SUBMIT tree with no recorded truncation is usable.
        if descriptor is None:
            complete = bool(root and duration_matches and overwritten == 0 and not missing_parents
                            and not any(int(r['flags']) & 512 for r in group))
        result.append(dict(session=session, generation=generation, poll=group[0]['poll'], trigger_id=trigger,
            root_scope_id=root['scope_id'] if root else declared_root,
            trigger_stage=root['stage'] if root else None,
            sequence=root['sequence'] if root else group[0]['sequence'], revision=revision,
            scopes=len(group), unique_scope_ids=len(ids), missing_parent_scopes=missing_parents,
            root_submit_scopes=sum(r['stage'] == 'SUBMIT' and r['parent_scope_id'] == '0' for r in group),
            matches_submission=duration_matches,
            submit_ms=int(matching[0]['inclusive_ns'])/1e6 if matching else None,
            native_vs_flight_scope_ids=dict(native=len(ids),flight=len(monitor_ids),
                missing_native=len(monitor_ids-ids),missing_flight=len(ids-monitor_ids)) if monitor_ids else None,
            overwritten_slow_events_at_poll=overwritten, descriptor=descriptor,
            capture_complete=complete))
    return result
