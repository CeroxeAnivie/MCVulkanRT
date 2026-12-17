"""Capture a prepared hidden performance suite or analyze an existing capture offline."""

import argparse
from datetime import datetime, timezone
from pathlib import Path
import re
import subprocess
import time

from capture_support import (REPO, bounded_int, executable, python_command, read_json, run_cli,
                             spawn, stop_process, vtune_executable, wait_for, warning, write_json)

FIXTURES = {
    'WaterSweep': ('water-fixture.json', 'ocean-floor', 'WATER_SWEEP_TIMING_WINDOW_BEGIN'),
    'HiddenCombinedStress': ('combined-stress-fixture.json', 'new-world-combined-stress', 'COMBINED_STRESS_TIMING_WINDOW_BEGIN'),
}
JFR_STARTED = re.compile(r'\[jfr,startup\]\s+Started recording\b', re.IGNORECASE)
FABRIC_STARTED = re.compile(r'Loading Minecraft .* with Fabric Loader', re.IGNORECASE)
OLD_VM_OPTIONS = re.compile(
    r'^-Dmcvulkanrt\.(nativeSlowFrames|nativeSlowFrameDirectory|nativeSlowFrameMillis|nativeSlowFrameLimit|'
    r'nativeSlowFrameWindowOnly|componentTiming|componentTimingFile|frameTrace|frameTraceFile|cpuFrameTimeline)(?:=|$)|'
    r'^-XX:StartFlightRecording=', re.IGNORECASE)
CAPTURE_OPTIONS = (
    ('timeout-seconds', 60, 43200, 900), ('attach-timeout-seconds', 0, 43200, 0),
    ('vtune-finalize-timeout-seconds', 10, 3600, 240),
    ('native-slow-frame-limit', 1, 4096, 64), ('native-slow-frame-millis', 1, 1000, 1),
)


def parse_args():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--descriptor', type=Path)
    mode.add_argument('--analyze-existing', type=Path)
    parser.add_argument('--baseline', type=Path)
    parser.add_argument('--vtune-executable', default='')
    parser.add_argument('--vtune-report-timeout-seconds', type=bounded_int(60, 3600), default=900)
    parser.add_argument('--require-steady-deep', action='store_true')
    parser.add_argument('--attach-after-render-init', action='store_true')
    for name, minimum, maximum, default in CAPTURE_OPTIONS:
        parser.add_argument(f'--{name}', type=bounded_int(minimum, maximum), help=f'capture only (default: {default})')
    a = parser.parse_args()
    for name, _, _, default in CAPTURE_OPTIONS:
        attribute = name.replace('-', '_')
        if getattr(a, attribute) is None:
            setattr(a, attribute, default)
        elif a.analyze_existing:
            parser.error(f'--{name} requires --descriptor')
    if a.analyze_existing and a.attach_after_render_init:
        parser.error('--attach-after-render-init requires --descriptor')
    return a


def validate_suite(directory, *, historical=False):
    manifest = read_json(directory / 'suite.json')
    if manifest.get('windowVisible'):
        raise RuntimeError('Performance capture requires a hidden suite.')
    suite = manifest.get('suite')
    if suite not in FIXTURES:
        raise RuntimeError(f'Unsupported performance capture suite: {suite}')
    fixture_name, route, window_begin = FIXTURES[suite]
    fixture = read_json(directory / fixture_name)
    routes = (route, '1122-combined-stress') if historical and suite == 'HiddenCombinedStress' else (route,)
    if fixture.get('vanillaWater') is not False or fixture.get('route') not in routes or (suite == 'WaterSweep' and not fixture.get('timingOnly')):
        if suite == 'WaterSweep':
            raise RuntimeError('WaterSweep capture requires timing-only ocean-floor with effect water.')
        raise RuntimeError('Combined stress capture requires the new-world fixture with effect water.')
    if (manifest.get('width'), manifest.get('height')) != (2560, 1494):
        raise RuntimeError('Keep the established 2560x1494 resolution.')
    return window_begin


def enable_recordings(launch, path, a, *, combined=False):
    native = path / 'native'
    native.mkdir(parents=True, exist_ok=False)
    vm = [option for option in launch['vm'] if not OLD_VM_OPTIONS.search(option)]
    launch['vm'] = vm + [
        '-Dmcvulkanrt.nativeSlowFrames=true', '-Dmcvulkanrt.nativeSlowFrameWindowOnly=true',
        f'-Dmcvulkanrt.nativeSlowFrameDirectory={native}', f'-Dmcvulkanrt.nativeSlowFrameMillis={a.native_slow_frame_millis}',
        f'-Dmcvulkanrt.nativeSlowFrameLimit={a.native_slow_frame_limit}', '-Dmcvulkanrt.componentTiming=true',
        f'-Dmcvulkanrt.componentTimingFile={path / "component-timing.csv"}', '-Dmcvulkanrt.frameTrace=true',
        f'-Dmcvulkanrt.frameTraceFile={path / "frame-trace.csv"}',
        '-Dmcvulkanrt.cpuFrameTimeline=true',
        '-XX:StartFlightRecording=name=steady,settings=profile,disk=true,dumponexit=true,maxsize=0,'
        f'filename={(path / "steady.jfr").as_posix()}',
    ]
    if combined:
        launch['vm'] = [option for option in launch['vm'] if not re.match(r'^-Dmcvulkanrt\.glFrameTimeline(?:=|$)', option, re.I)]
        launch['vm'].append('-Dmcvulkanrt.glFrameTimeline=true')
        launch.setdefault('environmentOverrides', {}).update(
            RTR_RTXPT_GPU_TIMING='1', RTR_RTXPT_GPU_PROFILE_STRIDE='1', RTR_RTXPT_GPU_PROFILE=str(path / 'gpu-stages.csv'))


def capture(a, vtune, descriptor, path, window_begin):
    from capture_windows import process_paths, require_elevated_vtune

    suite = descriptor.parent
    owner_path, client_log = suite / 'native-launch-owner.json', suite / 'client.log'
    for reserved in (path, owner_path, client_log):
        if reserved.exists():
            raise RuntimeError(f'Already exists: {reserved}. Use --analyze-existing or prepare a fresh suite.')
    require_elevated_vtune()
    launch = read_json(descriptor)
    host = Path(launch['host']).resolve()
    enable_recordings(launch, path, a, combined=window_begin == 'COMBINED_STRESS_TIMING_WINDOW_BEGIN')
    write_json(descriptor, launch)
    status_path = path / 'capture-status.json'
    state = dict(schema=1, runnerExitCode=None, runnerTimedOut=False, vtuneStatus='pending',
                 vtuneExitCode=None, vtuneDataLimit=0, vtuneAttachRequestedUtc=None, vtuneAttachTrigger=None,
                 vtuneTargetPid=None, processTreeMemoryLimitGB=0, jfrMaxSizeMiB=0,
                 nativeSlowFrameLimit=a.native_slow_frame_limit, nativeSlowFrameMillis=a.native_slow_frame_millis,
                 nativeSlowFrameWindowOnly=True, cpuFrameTimeline=True, errors=[])
    write_json(status_path, state)
    runner = collector = dump = None
    try:
        runner = spawn(python_command('start_acceptance_suite.py', '--descriptor', descriptor,
                                      '--timeout-seconds', str(a.timeout_seconds), '--memory-limit-gb', '0'),
                       cwd=REPO, stdout=path / 'acceptance.stdout.log', stderr=path / 'acceptance.stderr.log')
        start = time.monotonic()
        dump_requested = process_warning = False
        target = None
        dump_deadline = 0
        while runner.poll() is None:
            elapsed = time.monotonic() - start
            if elapsed >= a.timeout_seconds + 60:
                state['runnerTimedOut'] = True
                raise RuntimeError(f'Hidden suite exceeded its outer deadline ({a.timeout_seconds + 60}s).')
            if dump and dump.poll() is None and elapsed >= dump_deadline:
                stop_process(dump, tree=True)
                warning('JVM thread dump timed out after 10s.')
            if state['vtuneStatus'] != 'pending':
                time.sleep(0.2)
                continue
            if target is None and owner_path.is_file():
                try:
                    owner = read_json(owner_path)
                except (OSError, ValueError):
                    owner = None
                if owner:
                    try:
                        target = next((p for p, exe in process_paths(parent_pid=int(owner['processId']))
                                       if exe.resolve() == host), None)
                    except (OSError, ValueError, KeyError) as exc:
                        if not process_warning:
                            warning(f'Could not query the native host yet: {exc}')
                            process_warning = True
            log = client_log.read_text(encoding='utf-8-sig', errors='replace') if client_log.is_file() else ''
            jfr_started = JFR_STARTED.search(log)
            jvm_started = jfr_started or FABRIC_STARTED.search(log)
            # A slow world startup is still eligible. The timing window itself is the default deadline.
            if f'{window_begin} utc=' in log or (a.attach_timeout_seconds > 0 and elapsed >= a.attach_timeout_seconds):
                state['vtuneStatus'] = 'missed-attach-window'
                warning('VTune missed the attach window. JFR and frame collection will continue.')
            elif target and jvm_started and (not a.attach_after_render_init or 'Backend library:' in log):
                trigger = 'render-initialized' if a.attach_after_render_init else ('jfr-started' if jfr_started else 'fabric-started')
                stamp = datetime.now(timezone.utc).isoformat()
                state.update(vtuneAttachRequestedUtc=stamp, vtuneAttachTrigger=trigger, vtuneTargetPid=target.pid)
                print(f'PERF_CAPTURE: attaching VTune hotspots to PID {target.pid} at {stamp} ({trigger}).', flush=True)
                try:
                    collector = spawn([vtune, '-collect', 'hotspots', f'-target-pid={target.pid}', '-data-limit=0',
                                       '-result-dir=' + str(path / 'vtune-hotspots')],
                                      stdout=path / 'vtune-hotspots.stdout.log', stderr=path / 'vtune-hotspots.stderr.log')
                    state['vtuneStatus'] = 'started'
                except OSError as exc:
                    warning(f'VTune did not start: {exc}. Continuing to preserve the other measurements.')
                    state['vtuneStatus'] = 'launch-failed'
                    state['errors'].append(str(exc))
            if target and not jvm_started and not dump_requested and elapsed >= 60:
                dump_requested = True
                try:
                    dump = spawn([executable('jcmd.exe'), str(target.pid), 'Thread.print', '-l'],
                                 stdout=path / 'startup-thread-dump.txt', stderr=path / 'startup-thread-dump.stderr.log')
                    dump_deadline = elapsed + 10
                except (OSError, RuntimeError) as exc:
                    warning(f'Could not request the startup thread dump: {exc}')
            time.sleep(0.2)
        state['runnerExitCode'] = runner.returncode
        print(f'PERF_CLIENT_EXIT: code={runner.returncode}', flush=True)
        if state['vtuneStatus'] == 'pending':
            state['vtuneStatus'] = 'client-exited-before-attach'
        if collector:
            print(f'PERF_VTUNE_FINALIZE: collector PID={collector.pid}', flush=True)
            if not wait_for(collector, a.vtune_finalize_timeout_seconds):
                state['vtuneStatus'] = 'finalization-timeout'
                state['errors'].append(f'VTune collector did not finalize within {a.vtune_finalize_timeout_seconds}s.')
            else:
                state.update(vtuneExitCode=collector.returncode, vtuneStatus='failed' if collector.returncode else 'completed')
    except (OSError, RuntimeError, subprocess.SubprocessError) as exc:
        state['errors'].append(str(exc))
        warning(exc)
    finally:
        for process in (dump, collector, runner):
            try:
                stop_process(process, tree=True)
            except (OSError, RuntimeError, subprocess.SubprocessError) as exc:
                state['errors'].append(str(exc))
        write_json(status_path, state)


def main():
    a = parse_args()
    jfr = executable('jfr.exe')
    descriptor = (REPO / a.descriptor).resolve() if a.descriptor else None
    suite = descriptor.parent if descriptor else (REPO / a.analyze_existing).resolve()
    window_begin = validate_suite(suite, historical=descriptor is None)
    path = suite / 'performance-capture'
    vtune = vtune_executable(a.vtune_executable) if descriptor else a.vtune_executable
    if descriptor:
        capture(a, vtune, descriptor, path, window_begin)
    baseline = a.baseline
    if baseline is None:
        pointer = REPO / 'tools' / 'performance-baseline.json'
        if not pointer.is_file():
            raise RuntimeError(f'No baseline supplied and no automatic baseline pointer exists: {pointer}')
        baseline = Path('build/acceptance') / read_json(pointer)['best']['run']
    command = python_command('Report-PerformanceCapture.py', suite, '--jfr-exe', jfr, '--vtune', vtune,
                             '--vtune-report-timeout-seconds', str(a.vtune_report_timeout_seconds), '--require-complete')
    command.extend(('--baseline', (REPO / baseline).resolve()))
    if descriptor:
        command.append('--require-frame-latency-reduction')
    if descriptor or a.require_steady_deep:
        command.append('--require-steady-deep')
    print(f'PERF_ANALYSIS: exporting steady JFR and VTune data to {path}', flush=True)
    report_code = subprocess.run(command).returncode
    if descriptor:
        promote = subprocess.run(python_command('promote_performance_baseline.py', '--candidate', suite))
        if promote.returncode:
            raise RuntimeError(f'Automatic baseline promotion failed for {suite}.')
    if report_code:
        raise RuntimeError(f'Performance evidence is incomplete or invalid; inspect {path}.')


if __name__ == '__main__':
    run_cli(main)
