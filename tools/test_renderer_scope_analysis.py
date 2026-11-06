import unittest
from renderer_scope_analysis import slow_scope_groups


class ScopeGroupsTest(unittest.TestCase):
    def test_groups_share_a_poll_but_keep_distinct_roots_and_local_completeness(self):
        records = {'rtxpt-native-slow-cpu.csv': [], 'rtxpt-native-slow-groups.csv': [],
                   'rtxpt-native-status.csv': [dict(session='2', poll='10', overwritten_slow_events='100')],
                   'rtxpt-flight-slow-cpu.csv': []}
        submits = {}
        for trigger, root, complete in [('3', '100', True), ('4', '200', False)]:
            records['rtxpt-native-slow-cpu.csv'].append(dict(session='2', poll='10', trigger_id=trigger,
                revision=trigger, sequence=trigger, scope_id=root, parent_scope_id='0', flags='0',
                trigger_root_scope_id=root, stage='SUBMIT', wall_inclusive_ns='60000000'))
            records['rtxpt-native-slow-groups.csv'].append(dict(session='2', poll='10', trigger_id=trigger,
                generation='8', root_scope_id=root, complete=str(complete).lower(),
                expected_events='1' if complete else '2', retained_events='1', dropped_events='0' if complete else '1'))
            records['rtxpt-flight-slow-cpu.csv'].append(dict(session='2', trigger_id=trigger,
                trigger_root_scope_id=root, revision=trigger, sequence=trigger, scope_id=root))
            submits[('2', trigger, root)] = dict(session='2', sequence=trigger, revision=trigger,
                                                scope_id=root, inclusive_ns='60000000')
        groups = slow_scope_groups(lambda name: iter(records.get(name, [])), submits)
        self.assertEqual([True, False], [g['capture_complete'] for g in groups])
        self.assertTrue(all(g['matches_submission'] for g in groups))
        self.assertTrue(all(g['native_vs_flight_scope_ids']['missing_flight'] == 0 for g in groups))


if __name__ == '__main__':
    unittest.main()
