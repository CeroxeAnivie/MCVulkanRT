"""Validate acceptance launch inputs, collect GPU context and run the suite."""

import argparse
import csv
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time

from acceptance_preparation import SMOKE_SUITES, SUITES
from invoke_bounded_build import REPOSITORY, full_path, run_bounded
from invoke_prepared_rtxpt_client import invoke_prepared_client
from script_support import configure_utf8, read_json, tool_command, write_json
from privacy import redact

KNOWN_SUITES = {*SUITES, 'NativeTests'}


def resolve(path, base=REPOSITORY):
    return full_path(path, base)


def normalize_directory(path):
    path = Path(os.path.abspath(path))
    return Path(path.anchor) if path == Path(path.anchor) else Path(str(path).rstrip('\\/'))


def path_within(path, parent):
    try:
        return os.path.commonpath((str(path), str(parent))).casefold() == str(parent).casefold()
    except ValueError:
        return False


def assert_hidden_host(host_path, game_directory, runtime_bin=None):
    host_path = resolve(host_path)
    if not host_path.is_file():
        raise ValueError(f'Native JVM host is missing: {host_path}')
    host_directory = host_path.parent
    managed_root = resolve(game_directory) / 'mcvulkanrt'
    host_in_managed = path_within(host_directory, managed_root)
    if runtime_bin:
        runtime_bin = resolve(runtime_bin, game_directory)
        if not (runtime_bin / 'rtrenderer_rtxpt.dll').is_file():
            raise ValueError(f'RTXPT runtime is missing rtrenderer_rtxpt.dll. Set --rtxpt-runtime to the installed runtime bin directory: {runtime_bin}')
        if host_in_managed and (host_directory != runtime_bin or not (runtime_bin.parent / '.complete').is_file()):
            raise ValueError('The JVM host is inside a refreshable RTXPT cache. A cached host is usable only when it is in the explicitly selected, complete runtime bin directory.')
    elif host_in_managed:
        raise ValueError('The JVM host is inside the refreshable RTXPT cache. Use a host outside the cache or prepare with --rtxpt-runtime pointing to an installed runtime bin directory.')
    agility = host_directory / 'D3D12' / 'D3D12Core.dll'
    if not agility.is_file():
        raise ValueError(f'The JVM host is missing its Agility SDK DLL: {agility}. Use a host with D3D12\\D3D12Core.dll beside it.')


def collect_gpu_samples(nvidia_smi):
    samples, failure = [], None
    if not nvidia_smi:
        return samples, 'nvidia-smi is unavailable'
    query = '--query-gpu=timestamp,index,utilization.gpu,clocks.current.graphics,memory.used'
    for sample in range(3):
        result = subprocess.run([nvidia_smi, query, '--format=csv,noheader,nounits'],
                                text=True, encoding='utf-8', errors='replace', capture_output=True)
        if result.returncode:
            failure = 'nvidia-smi could not read pre-launch GPU load'; break
        devices = list(csv.reader(result.stdout.splitlines(), skipinitialspace=True))
        if not devices:
            failure = 'No GPU samples returned'; break
        try:
            for device in devices:
                values = [value.strip() for value in device]
                if len(values) != 5:
                    raise ValueError
                utilization = int(values[2])
                samples.append(dict(sample=sample, timestamp=values[0], index=values[1],
                                    utilizationPercent=utilization, graphicsMHz=values[3], memoryMiB=values[4]))
        except ValueError:
            failure = 'GPU utilization is unavailable'; break
        if sample < 2:
            time.sleep(1)
    return samples, failure


def has_text(path, text):
    return text in Path(path).read_text(encoding='utf-8', errors='replace')


def require_text(path, text, message):
    if not has_text(path, text):
        raise RuntimeError(message)


def verify_suite(manifest, descriptor, log, flags, fixture):
    code = manifest.get('_clientExit', 1)
    if code:
        return
    suite = manifest['suite']
    if suite == 'WaterSweep':
        expected = (r'enabled=false residentWaterMeshes=0' if fixture['vanillaWater'] else r'enabled=true residentWaterMeshes=[1-9][0-9]*')
        if not re.search('WATER_SWEEP_MODE ' + expected + r'\b', Path(log).read_text(encoding='utf-8', errors='replace')):
            raise RuntimeError(f'WaterSweep did not observe the requested water mode and geometry in the running client: {expected}')
    expected_markers = {
        'AtmosphericFog': ('ATMOSPHERIC_FOG_GAME_PASS', 'AtmosphericFog client exited without completing the air, rain, and submerged views'),
        'TorchCorners': ('TORCH_CORNERS_PASS', 'Missing final torch corner verification'),
        'LightingCorrectness': ('LIGHT_BRIGHTNESS_ACCEPTANCE_OK', 'Missing final static and dynamic lighting verification'),
        'OreVeins': ('ORE_VEIN_ROOM_PASS', 'Missing diamond ore dark-room verification'),
        'WaterfallFaces': ('WATERFALL_FACES_PASS mode=' + ('vanilla' if '-Dmcvulkanrt.vanillaWater=true' in flags else 'effect'), 'Missing WaterfallFaces verification'),
        'ModelGlass': ('MODEL_GLASS_PASS', 'Missing glass transmission verification'),
        'ContentBlocks': ('CONTENT_BLOCKS_PASS', 'Missing content block verification')}
    if suite in expected_markers:
        marker, message = expected_markers[suite]
        require_text(log, marker, message)
    if suite in SMOKE_SUITES:
        require_text(log, SMOKE_SUITES[suite][1], f'Missing {suite} verification')
    if suite == 'ChunkBuild':
        require_text(log, 'LOCAL_CHUNK_ROUND_TRIP_PASS', 'Missing chunk unload/reload verification')
    if suite == 'LampFaces':
        verifier = Path(__file__).with_name('verify_lamp_faces.py')
        if not verifier.is_file():
            verifier = verifier.with_name('Verify-LampFaces.py')
        result = subprocess.run([sys.executable, str(verifier), str(Path(log).parent)], check=False)
        if result.returncode:
            raise RuntimeError('Lamp face image verification failed')
    if suite == 'CinematicAtmosphere':
        stage_capture = '-Dmcvulkanrt.captureWorldStages=true' in flags
        if stage_capture:
            route_flags = [flag.split('=', 1)[1] for flag in flags if flag.startswith('-Dmcvulkanrt.captureRoute=')]
            frame_flags = [flag.split('=', 1)[1] for flag in flags if flag.startswith('-Dmcvulkanrt.captureFrames=')]
            counts = [int(frame_flags[-1])] if frame_flags else [1]
            if route_flags:
                counts = [int(stop.split('|')[3]) for stop in route_flags[-1].split(';')]
            capture_root = Path(manifest['runDirectory']) / 'world-stages'
            for stop, count in enumerate(counts):
                capture = capture_root / f'stop-{stop}' if route_flags else capture_root
                for frame in range(count):
                    directory = capture / f'frame-{frame}' if count > 1 else capture
                    if not (directory / 'camera.json').is_file() or not (directory / '13-world-final.png').is_file():
                        raise RuntimeError(f'Incomplete hidden world-stage capture: {directory}')
            print(f'WORLD_STAGE_CAPTURE_PASS views={len(counts)}')
        elif not has_text(log, 'CINEMATIC_ATMOSPHERE_GAME_PASS') or Path(log).read_text(encoding='utf-8', errors='replace').count('ATMOSPHERE_TIMING enabled=') != 4:
            raise RuntimeError('Missing atmosphere views or one of the four steady frame windows')


def launch_suite(descriptor, *, log_path=None, show_window=False, check_only=False, timeout_seconds=600,
                 memory_limit_gb=0, file_path=None, argument_list=None, background_desktop=False):
    descriptor = resolve(descriptor)
    directory = descriptor.parent
    manifest = read_json(directory / 'suite.json')
    if manifest.get('schema') != 1 or manifest.get('suite') not in KNOWN_SUITES:
        raise ValueError('Unknown acceptance suite')
    if resolve(manifest['descriptor']) != descriptor:
        raise ValueError('The descriptor does not belong to this suite manifest')
    visible = manifest['suite'] in ('WindowedManual', 'WindowedCombinedStress')
    if visible and not show_window:
        raise ValueError('Pass --show-window to open this visible suite')
    if not visible and show_window:
        raise ValueError('Automatic suites remain hidden; prepare WindowedManual for human inspection')
    log = resolve(log_path) if log_path else directory / 'client.log'
    if log != directory / 'client.log':
        raise ValueError('The client log must remain inside its acceptance output directory')
    launcher = read_json(descriptor)
    run_directory = normalize_directory(resolve(launcher['directory']))
    if run_directory != normalize_directory(resolve(manifest['runDirectory'])):
        raise ValueError('The descriptor game directory differs from the suite manifest; prepare a fresh suite')
    if not visible and manifest['suite'] != 'NativeTests':
        isolated = directory / 'game'
        if run_directory != isolated or isolated.is_symlink():
            raise ValueError('Hidden clients require an isolated game directory inside this run; prepare a fresh suite')
    flags = launcher['vm']
    actual_visible = ('-Dmcvulkanrt.visibleAcceptance=true' in flags or '-Dmcvulkanrt.visibleMotionDemo=true' in flags)
    if actual_visible != visible:
        raise ValueError('Launch visibility differs from the suite manifest')
    if visible and '-Dmcvulkanrt.debugSpecularPlane=true' in flags:
        raise ValueError('The reflection diagnostic is only available in hidden suites')
    if visible and not all(flag in flags for flag in ('-Dmcvulkanrt.normalTerrain=true', '-Dmcvulkanrt.creativeBenchmark=true')):
        raise ValueError('Manual acceptance requires normal terrain and creative mode')
    if not visible and manifest['suite'] != 'NativeTests':
        runtime_flags = [flag.split('=', 1)[1] for flag in flags if flag.startswith('-Dtop.ceroxe.rt.rtxpt.runtime=')]
        assert_hidden_host(launcher['host'], run_directory, runtime_flags[-1] if runtime_flags else None)
    fixture = None
    if manifest['suite'] == 'WaterSweep':
        fixture_path, fixture_save = directory / 'water-fixture.json', run_directory / 'saves' / 'water-sweep' / 'level.dat'
        if not fixture_path.is_file() or not fixture_save.is_file():
            raise ValueError('WaterSweep fixture metadata or save is missing; prepare a fresh suite')
        fixture = read_json(fixture_path)
        if not isinstance(fixture.get('vanillaWater'), bool):
            raise ValueError('WaterSweep fixture is missing its expected water mode')
        if fixture['vanillaWater'] != ('-Dmcvulkanrt.vanillaWater=true' in flags):
            raise ValueError('WaterSweep launch options do not match the fixture water mode; prepare a fresh suite')
        if fixture.get('skipOpticalDiffuse') != ('-Dmcvulkanrt.disableOpticalDiffuse=true' in flags):
            raise ValueError('WaterSweep launch options do not match the fixture optical diffuse mode; prepare a fresh suite')
    executable, *command = tool_command('invoke_prepared_rtxpt_client.py', '--descriptor', descriptor, '--log-path', log)
    if manifest['suite'] == 'WindowedManual':
        if not check_only and log.exists():
            raise ValueError('This suite already ran; prepare a fresh suite to preserve its log')
        if check_only:
            return invoke_prepared_client(descriptor, log, check_only=True, unprofiled_manual=True)
        command.append('--unprofiled-manual')
        return run_bounded(file_path or executable, argument_list or command, working_directory=REPOSITORY,
                           memory_limit_gb=memory_limit_gb, result_log_path=directory / 'process-result.json',
                           timeout_seconds=timeout_seconds, background_desktop=background_desktop)
    if check_only:
        return invoke_prepared_client(descriptor, log, check_only=True)
    if log.exists():
        raise ValueError('This suite already ran; prepare a fresh suite to preserve its evidence')
    nvidia_smi = shutil.which('nvidia-smi.exe') or shutil.which('nvidia-smi')
    samples, failure = collect_gpu_samples(nvidia_smi)
    eligible = failure is None and len(samples) >= 3 and not any(item['utilizationPercent'] > 10 for item in samples)
    mode = 'performance-reference' if eligible else 'internal-work-only'
    write_json(directory / 'reference-policy.json', redact(dict(schema=1, recordedUtc=datetime.now(timezone.utc).isoformat(),
        thresholdPercent=10, mode=mode, latencyAndFpsReferenceEligible=eligible, gpuReadFailure=failure, samples=samples)))
    if samples:
        with (directory / 'gpu-before.csv').open('w', encoding='utf-8-sig', newline='') as out:
            writer = csv.DictWriter(out, fieldnames=samples[0].keys()); writer.writeheader(); writer.writerows(samples)
    print(f"BENCHMARK_REFERENCE_MODE: {mode}; pre-launch GPU >10% or unavailable means internal work only; samples=" +
          ','.join(str(row['utilizationPercent']) for row in samples))
    env = os.environ.copy(); env['RTR_RTXPT_BACKGROUND_WINDOW'] = '1'; env['RTR_RTXPT_REQUIRE_PRECOMPILED'] = '1'
    sampler = None
    if nvidia_smi:
        query = '--query-gpu=timestamp,utilization.gpu,utilization.memory,clocks.current.graphics,clocks.current.memory,power.draw,temperature.gpu,memory.used,clocks_event_reasons.active,clocks_event_reasons.sw_power_cap,clocks_event_reasons.hw_thermal_slowdown,clocks_event_reasons.hw_power_brake_slowdown,clocks_event_reasons.sw_thermal_slowdown'
        try:
            output = (directory / 'gpu-during.csv').open('xb')
            errors = (directory / 'gpu-sampler-errors.txt').open('xb')
            sampler = subprocess.Popen([nvidia_smi, query, '--format=csv,noheader,nounits', '-lms', '1000'],
                                       stdout=output, stderr=errors, creationflags=subprocess.CREATE_NO_WINDOW)
            print('BENCHMARK_GPU_TELEMETRY: intervalMs=1000; utilization, clocks, power, temperature, VRAM and limit reasons')
        except OSError as exc:
            print(f'GPU sampler unavailable; client will continue: {exc}', file=sys.stderr)
            if 'output' in locals(): output.close()
            if 'errors' in locals(): errors.close()
            sampler = None
    try:
        client_exit = run_bounded(file_path or executable, argument_list or command, working_directory=REPOSITORY,
                                  memory_limit_gb=memory_limit_gb, memory_log_path=directory / 'memory.csv',
                                  result_log_path=directory / 'process-result.json', timeout_seconds=timeout_seconds,
                                  background_desktop=background_desktop, env=env)
    finally:
        if sampler:
            sampler.terminate(); sampler.wait(timeout=10); output.close(); errors.close()
    manifest['_clientExit'] = client_exit
    verify_suite(manifest, descriptor, log, flags, fixture)
    return client_exit


def main():
    configure_utf8()
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument('--descriptor')
    parser.add_argument('--log-path')
    parser.add_argument('--show-window', action='store_true')
    parser.add_argument('--check-only', action='store_true')
    parser.add_argument('--timeout-seconds', type=int, default=600)
    parser.add_argument('--memory-limit-gb', type=float, default=0)
    parser.add_argument('--background-desktop', action='store_true')
    parser.add_argument('--file-path')
    parser.add_argument('--argument-list', nargs=argparse.REMAINDER)
    parser.add_argument('--jvm-host')
    parser.add_argument('--run-directory')
    parser.add_argument('--rtxpt-runtime')
    args = parser.parse_args()
    try:
        if args.jvm_host:
            assert_hidden_host(args.jvm_host, args.run_directory, args.rtxpt_runtime)
            return 0
        if not args.descriptor:
            parser.error('--descriptor is required unless --jvm-host is supplied')
        return launch_suite(args.descriptor, log_path=args.log_path, show_window=args.show_window, check_only=args.check_only,
                            timeout_seconds=args.timeout_seconds, memory_limit_gb=args.memory_limit_gb,
                            background_desktop=args.background_desktop, file_path=args.file_path,
                            argument_list=args.argument_list)
    except (ValueError, RuntimeError, OSError) as exc:
        print(f'Start acceptance suite: {exc}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    configure_utf8()
    raise SystemExit(main())
