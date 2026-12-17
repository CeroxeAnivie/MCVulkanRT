"""Record a prepared visible client equipped with manual-profile.jar."""

import argparse
from datetime import datetime, timedelta
import hashlib
from pathlib import Path
import re
import subprocess
import time

from capture_support import (TOOLS, bounded_int, executable, python_command, read_json, run_cli,
                             spawn, stop_process, vtune_executable, wait_for, warning, write_json)

MOD_OPTION = '-Dfabric.addMods='
RUNTIME_OPTION = '-Dtop.ceroxe.rt.rtxpt.runtime='
FG_OPTION = re.compile(r'^-Dmcvulkanrt\.frameGeneration(?:=(.*))?$')
TAKEOVER = re.compile(r'^\[(\d\d:\d\d:\d\d)\].*\bRESIDENT_RTXPT_SCENE:', re.IGNORECASE)
GENERATED = re.compile(r'SDK_presents=(?:[2-9]|[1-9]\d+) generated_total=[1-9]\d* status=0x0\b', re.IGNORECASE)
RT_FAILURE = re.compile(r'RTXPT_STARTUP_FAILED:|RT_WORLD_PRESENTATION_STOPPED:', re.IGNORECASE)


def parse_args():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--descriptor', type=Path, required=True)
    parser.add_argument('--vtune-executable', default='')
    parser.add_argument('--seconds-after-takeover', type=bounded_int(0, 3600), default=0)
    return parser.parse_args()


def prepare_runtime(launch, game, capture, java):
    from capture_windows import process_paths

    candidates = [option[len(MOD_OPTION):] for option in launch['vm'] if option.startswith(MOD_OPTION)]
    if len(candidates) != 1:
        raise RuntimeError('Expected one packaged MCVulkanRT candidate for the manual capture.')
    candidate = (game / candidates[0]).resolve()
    cache = (game / 'mcvulkanrt').resolve()
    if any(exe.resolve().is_relative_to(cache) for _, exe in process_paths(name='rtrenderer_jvm_host.exe')):
        raise RuntimeError('Close the running game before preparing its packaged runtime.')
    result = subprocess.run([java, TOOLS / 'PrepareManualRuntime.java', candidate, cache],
                            stdout=subprocess.PIPE, encoding='utf-8')
    bundle = result.stdout.strip()
    if result.returncode or not re.fullmatch(r'RTXPT-[\d.]+-[a-f0-9]+', bundle, re.IGNORECASE):
        raise RuntimeError('Could not verify the runtime embedded in the manual candidate.')
    with open(launch['host'], 'rb') as host:
        if hashlib.file_digest(host, 'sha256').hexdigest() != launch['hostSha256'].lower():
            raise RuntimeError('The prepared development JVM host has changed.')
    launch['vm'] = [option for option in launch['vm'] if not option.startswith(RUNTIME_OPTION)]
    launch['vm'].append(f'{RUNTIME_OPTION}{cache / bundle / "bin"}')
    if (launch.get('environmentOverrides') or {}).get('RTR_RTXPT_GPU_PROFILE'):
        # Keep GPU timing alongside the JFR and VTune artifacts of this run.
        launch['environmentOverrides']['RTR_RTXPT_GPU_PROFILE'] = str(capture / 'gpu-stages.csv')


def read_recording_pid(runner, pid_path, startup):
    while runner.poll() is None and time.monotonic() - startup < 120:
        try:
            pid = int(pid_path.read_text(encoding='utf-8-sig'))
            if pid > 0:
                return pid
        except (FileNotFoundError, ValueError):
            pass
        time.sleep(0.2)
    raise RuntimeError('The manual-profile mod did not publish the recording PID. Inspect client.log.')


class TakeoverWindow:
    """Detect takeover and, where required, confirm SDK-generated frames before timing."""

    def __init__(self, vm, seconds):
        self.requires_fg = True
        for option in vm:
            if match := FG_OPTION.fullmatch(option):
                self.requires_fg = (match[1] or '').lower() == 'true'
        self.seconds = seconds
        self.scene_time = None
        self.generated = False
        self.end = None
        self.error = None
        self.completed = False
        self.partial = ''

    def observe(self, text, startup, session):
        *lines, self.partial = (self.partial + text).split('\n')
        for line in lines:
            if not self.error and RT_FAILURE.search(line):
                self.error = f'RT capture failed: {line}'
            if not self.scene_time and (scene := TAKEOVER.search(line)):
                self.scene_time = scene[1]
            if self.requires_fg:
                if not self.error and 'Could not install bundled frame generation runtime' in line:
                    self.error = f'FG capture failed: {line}'
                if GENERATED.search(line):
                    self.generated = True
                if 'DXGI frame delivery stopped' in line:
                    self.error = 'DXGI frame delivery failed. See client.log for the native error.'
        if self.requires_fg and self.seconds and not self.error and self.end is None and time.monotonic() - startup >= 240:
            self.error = 'Timed out waiting for both RT takeover and confirmed generated frames.'
        if self.seconds and self.end is None and not self.error and self.scene_time and (not self.requires_fg or self.generated):
            now = datetime.now().astimezone()
            takeover = now
            if not self.requires_fg:
                stamp = datetime.strptime(self.scene_time, '%H:%M:%S')
                takeover = now.replace(hour=stamp.hour, minute=stamp.minute, second=stamp.second, microsecond=0)
                if takeover > now:
                    takeover -= timedelta(days=1)
            self.end = takeover + timedelta(seconds=self.seconds)
            write_json(session / 'manual-window.json', dict(takeover=takeover.isoformat(), end=self.end.isoformat()))
            print(f'MANUAL_TAKEOVER end={self.end.isoformat()}', flush=True)


def stop_recording(runner, collector, pid, host, vtune, capture, client_log):
    from psutil import NoSuchProcess

    from capture_windows import close_main_window, main_window, target_host

    snapshot = capture / 'manual-before-close.jfr'
    # jcmd joins the arguments into one diagnostic command, so the filename
    # needs quotes inside that command as well as subprocess' argv quoting.
    dump = spawn([executable('jcmd.exe'), str(pid), 'JFR.dump', 'name=MCVulkanRT-Manual', f'filename="{snapshot}"'],
                 stdout=capture / 'jfr-dump.log', stderr=capture / 'jfr-dump.err')
    if not wait_for(dump, 10):
        stop_process(dump)
    stop = None
    try:
        if collector.poll() is None:
            stop = spawn([vtune, '-r', capture / 'vtune', '-command', 'stop'],
                         stdout=capture / 'vtune-stop.log', stderr=capture / 'vtune-stop.err')
        client = target_host(pid, host)
        if client:
            close_main_window(pid)
    finally:
        if stop and not wait_for(stop, 15):
            stop_process(stop)
    if not wait_for(runner, 30) and client and client.is_running() and not main_window(pid) and snapshot.is_file():
        with client_log.open(encoding='utf-8-sig', errors='replace') as log:
            if any('All dimensions are saved' in line for line in log):
                try:
                    client.kill()
                except (NoSuchProcess, ProcessLookupError):
                    pass
    runner.wait()


def drive_window(window, runner, collector, startup, session, capture, pid, host, vtune):
    client_log = capture / 'client.log'
    stop_marker = session / 'stop.request'
    log = None
    try:
        while not wait_for(runner, 0.4):
            if log is None and client_log.is_file():
                log = client_log.open(encoding='utf-8-sig', errors='replace')
            window.observe(log.read() if log else '', startup, session)
            if window.error:
                stop_marker.write_text(window.error, encoding='utf-8')
            now = datetime.now().astimezone()
            if window.end and now >= window.end and not stop_marker.exists():
                window.completed = True
                stop_marker.write_text(now.isoformat(), encoding='utf-8')
            if stop_marker.exists():
                stop_recording(runner, collector, pid, host, vtune, capture, client_log)
                break
    finally:
        if log:
            log.close()


def capture_profile(a, vtune, descriptor, java, request, capture, session, launch):
    runner = collector = None
    result = dict(clientPid=None, clientExitCode=None, vtunePid=None, vtuneExitCode=None,
                  vtuneReportExitCode=None, error=None)
    status = session / 'session.json'
    jfr, vtune_result = capture / 'manual.jfr', capture / 'vtune'
    try:
        runner = spawn(python_command('invoke_prepared_rtxpt_client.py', '--descriptor', descriptor,
                                      '--log-path', capture / 'client.log'),
                       stdout=capture / 'launcher.stdout.log', stderr=capture / 'launcher.stderr.log')
        startup = time.monotonic()
        pid = read_recording_pid(runner, capture / 'game.pid', startup)
        from capture_windows import target_host
        if not target_host(pid, launch['host']):
            raise RuntimeError(f'Published recording PID {pid} does not belong to the prepared JVM host.')
        result['clientPid'] = pid
        collector = spawn([vtune, '-collect', 'hotspots', f'-target-pid={pid}', '-data-limit=0',
                           f'-result-dir={vtune_result}'], stdout=capture / 'vtune.stdout.log', stderr=capture / 'vtune.stderr.log')
        result['vtunePid'] = collector.pid
        write_json(status, result)
        print(f'MANUAL_CAPTURE_STARTED client={pid} vtune={collector.pid} directory={capture}', flush=True)
        window = TakeoverWindow(launch['vm'], a.seconds_after_takeover)
        drive_window(window, runner, collector, startup, session, capture, pid, launch['host'], vtune)
        result['clientExitCode'] = runner.returncode
        if not wait_for(collector, 180):
            with (capture / 'vtune-stop.log').open('wb') as log:
                subprocess.run([vtune, '-r', vtune_result, '-command', 'stop'],
                               stdout=log, stderr=subprocess.STDOUT, timeout=60)
            if not wait_for(collector, 60):
                raise RuntimeError('VTune did not finish after client exit and an explicit stop.')
        result['vtuneExitCode'] = collector.returncode
        if collector.returncode:
            raise RuntimeError('VTune collection failed. Inspect vtune.stderr.log.')
        with (capture / 'vtune-report.log').open('wb') as log:
            report = subprocess.run([vtune, '-report', 'hotspots', '-result-dir', vtune_result, '-format', 'csv',
                                     '-report-output', capture / 'vt-hotspots.csv'], stdout=log, stderr=subprocess.STDOUT,
                                    timeout=900)
        result['vtuneReportExitCode'] = report.returncode
        if report.returncode:
            raise RuntimeError('VTune report export failed. Inspect vtune-report.log.')
        if runner.returncode:
            raise RuntimeError(f'Minecraft exited with code {runner.returncode}.')
        if not jfr.is_file():
            raise RuntimeError('JFR did not save the manual recording.')
        if subprocess.run([java, '-Xmx256m', TOOLS / 'Export-ManualProfile.java', jfr, capture / 'events.tsv']).returncode:
            raise RuntimeError('Manual JFR event export failed.')
        if window.error:
            raise RuntimeError(window.error)
        if window.requires_fg and window.seconds and not window.completed:
            raise RuntimeError('FG acceptance window was interrupted.')
        print(f'MANUAL_CAPTURE_SAVED directory={capture}', flush=True)
    except Exception as exc:
        result['error'] = str(exc)
        raise
    finally:
        for process in (collector, runner):
            try:
                stop_process(process, tree=True)
            except Exception as exc:
                warning(f'Could not clean up capture PID {process.pid}: {exc}')
        try:
            if request.is_file() and request.read_text(encoding='utf-8-sig') == str(capture):
                request.unlink()
        finally:
            write_json(status, result)


def main():
    from capture_windows import require_elevated_vtune

    a = parse_args()
    vtune = vtune_executable(a.vtune_executable)
    descriptor = a.descriptor.resolve(strict=True)
    session = descriptor.parent
    launch = read_json(descriptor)
    game = Path(launch['directory'])
    capture = session / 'capture'
    request = game / 'mcvulkanrt/manual-profile.request'
    started = game / 'mcvulkanrt/manual-profile.started'
    if '-dmcvulkanrt.visibleacceptance=true' not in (arg.casefold() for arg in launch['vm']):
        raise RuntimeError('Use a visible prepared client.')
    if capture.exists():
        raise RuntimeError(f'Capture already exists: {capture}')
    if request.exists():
        raise RuntimeError(f'Manual capture request already exists: {request}')
    require_elevated_vtune()
    java = Path(launch['jvm']).parent.parent / 'java.exe'
    prepare_runtime(launch, game, capture, java)
    descriptor = session / 'capture-launch.json'
    write_json(descriptor, launch)
    subprocess.run(python_command('invoke_prepared_rtxpt_client.py', '--descriptor', descriptor,
                                  '--log-path', capture / 'client.log', '--check-only'), check=True)
    capture.mkdir()
    request.parent.mkdir(parents=True, exist_ok=True)
    if started.exists():
        started.rename(session / 'previous-manual-profile.started')
    with request.open('x', encoding='utf-8') as marker:
        marker.write(str(capture))
    capture_profile(a, vtune, descriptor, java, request, capture, session, launch)


if __name__ == '__main__':
    run_cli(main)
