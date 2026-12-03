import runpy
import tempfile
import unittest
from pathlib import Path


report = runpy.run_path(str(Path(__file__).with_name("Report-ManualProfile.py")))


def pose(ordinal, x=0, y=0, z=0, world=1):
    return dict(ordinal=ordinal, cameraX=x, cameraY=y, cameraZ=z, cameraWorld=world)


class ManualTiming(unittest.TestCase):
    def test_dxgi_stage_timings_attach_to_the_presenting_base_frame(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            lines = [f'mcvulkanrt.ManualFrame\t{start}\t1\tordinal={ordinal}\tcpuStart={start}'
                     for ordinal, start in enumerate((100, 20_000_100, 40_000_100), 1)]
            fields = ('deliveryFrame=41\tmodeChange=1\thistoryReset=true\tdrainNs=0\toptionsNs=1000'
                      '\tconstantsNs=2000\tslotNs=3000\tinputFenceNs=0\tglCopyNs=4000'
                      '\td3dSubmitNs=5000\tpresentNs=8000000\tstateNs=6000')
            lines.append('mcvulkanrt.FrameDeliveryTiming\t20000100\t9000000\tcpuStart=20000100\t' + fields)
            (folder / 'events.tsv').write_text('\n'.join(lines), encoding='utf-8')
            _, frames = report['report'](folder, 16.67)
            self.assertEqual(frames[0]['frame_delivery'], [])
            delivery, = frames[1]['frame_delivery']
            self.assertEqual(delivery['delivery_frame'], 41)
            self.assertEqual(delivery['mode_change'], 1)
            self.assertTrue(delivery['history_reset'])
            self.assertEqual(delivery['total_ms'], 9)
            self.assertEqual(delivery['stages_ms']['present'], 8)

    def test_rt_acceptance_on_fast_foreground(self):
        defaults = 'Applied client defaults: renderDistance=12, liquidMediaEnabled=true'
        first = 'RESIDENT_RTXPT_SCENE: nativeLifecycle=true, cameraSelectionChurn=false, sections=4, extent=854x498'
        water = 'LIQUID_MEDIA_READY: nativeBoundaries=true, analyticAbsorption=true, sections=4'
        ready = [defaults, first, water]
        frame = 'mcvulkanrt.ManualFrame\t{t}\t1\tordinal={i}\tcpuStart={t}\tinWorld=true\tpaused=false\tfocused=true'
        timing = 'mcvulkanrt.LightingFrameTiming\t3\t0\tsequence={seq}\tsubmitStart=2\tsubmitEnd=3\tpresented={presented}'
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            log = folder / 'client.log'
            def check(messages, expected, seq=100, presented='true'):
                if messages is not None:
                    log.write_text(''.join('[02:25:00] [Render thread/INFO] (MCVulkanRT) '+msg+'\n' for msg in messages), encoding='utf-8')
                else:
                    log.unlink(missing_ok=True)
                lines = [frame.format(t=1, i=1), frame.format(t=4_032_259, i=2),
                         'mcvulkanrt.GlFrameTimeline\t2\t0\tcpuStart=2\tsequence=100', timing.format(seq=seq, presented=presented)]
                (folder / 'events.tsv').write_text('\n'.join(lines), encoding='utf-8')
                summary, _ = report['report'](folder, 35)
                self.assertEqual(summary['foreground']['average_fps'], 248)
                self.assertTrue(summary['foreground']['timing_passes_limits'])
                self.assertEqual(summary['acceptance']['status'], expected)
                self.assertIs(summary['foreground']['passes_limits'], {'pass':True, 'fail':False, 'unknown':None}[expected])
                return summary['acceptance']['renderer']

            check(ready, 'pass')
            for marker in ('RT_WORLD_PRESENTATION_STOPPED', 'RTXPT_STARTUP_FAILED'):
                with self.subTest(marker=marker):
                    gate = check(ready + [marker+': phase=presentation'] + ready, 'fail')
                    self.assertEqual(gate['log_first_lines'][marker], 4)
                    self.assertIn(marker, gate['failures'])
            check([defaults, 'RTXPT_STARTUP_FAILED: stage=start'], 'fail', seq=0)
            check([defaults.replace('liquidMediaEnabled=true', 'liquidMediaEnabled=false'), first, water], 'fail')
            for incomplete in (None, [], [defaults, first], [defaults, water, 'RTXPT_STARTUP_WARMUP_COMPLETE: nativeFrameSubmitted=true'], [first, water]):
                with self.subTest(incomplete=incomplete):
                    self.assertTrue(check(incomplete, 'unknown')['missing'])
            check(ready, 'unknown', presented='false')
            check(ready, 'unknown', seq=101)

    def test_camera_translation(self):
        distance = report["camera_translation"]
        a = pose(1)
        self.assertEqual(distance(a, pose(2, 3, 0, 4)), 5)
        self.assertEqual(distance(a, dict(pose(2), yaw=90)), 0)
        self.assertGreater(distance(a, pose(2, 1e-9)), 0)
        for invalid in ({"ordinal": 2}, pose(2, world=0), pose(2, world=2), pose(3), pose(2, z="NaN")):
            self.assertIsNone(distance(a, invalid))

    def test_limits_before_display_rounding(self):
        metrics = lambda ns: report["metrics"]([dict(interval_ns=n) for n in ns])
        result = metrics([10_000_000] * 20 + [16_670_000])
        self.assertEqual((result['passes_limits'], result['over_10_ms'], result['over_16_67_ms']), (True, 1, 0))
        over = metrics([10_000_000] * 20 + [16_670_001])
        self.assertEqual((over['passes_limits'], over['over_16_67_ms']), (False, 1))
        self.assertFalse(metrics([10_000_001])['passes_limits'])
        self.assertIsNone(metrics([])['passes_limits'])

    def test_foreground_includes_unmatched_slow_frames(self):
        lines = []
        for i, (start, x, focus) in enumerate([(1, 0, 'true'), (9_000_001, 1, 'true'),
                                              (49_000_001, 2, 'true'), (60_000_001, 2, 'false')], 1):
            fields = dict(pose(i, x), cpuStart=start, inWorld='true', paused='false', focused=focus)
            lines.append('\t'.join(['mcvulkanrt.ManualFrame', str(start), '1', *(f'{k}={v}' for k,v in fields.items())]))
        lines.extend(['mcvulkanrt.GlFrameTimeline\t2\t0\tcpuStart=2\tsequence=100',
                      'mcvulkanrt.LightingFrameTiming\t3\t0\tsequence=100\tsubmitStart=2\tsubmitEnd=3\tpresented=true'])
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'events.tsv'
            path.write_text('\n'.join(lines), encoding='utf-8')
            summary, _ = report['report'](path.parent, 35)
            self.assertEqual(summary['matched_steady_rt_subset']['max_ms'], 9)
            for key in ('foreground', 'moving_foreground', 'steady_moving_foreground'):
                self.assertEqual((summary[key]['frames'], summary[key]['max_ms'], summary[key]['passes_limits']), (2, 40, False))
            self.assertEqual(summary['camera_motion']['coverage'], 'complete')
            path.write_text('\n'.join('\t'.join(k for k in line.split('\t') if not k.startswith('camera')) for line in lines), encoding='utf-8')
            legacy, _ = report['report'](path.parent, 35)
            self.assertEqual(legacy['camera_motion'], dict(coverage='unknown', unknown_frames=2, stationary_frames=None, moving_frames=None))
            self.assertIsNone(legacy['moving_foreground']['passes_limits'])
            self.assertEqual(legacy['foreground'], summary['foreground'])


if __name__ == '__main__':
    unittest.main()
