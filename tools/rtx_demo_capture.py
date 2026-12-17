"""Launch the RTX Demo fixed-view profiles and dielectric probe from local acceptance directories."""
import argparse
from contextlib import ExitStack
from datetime import datetime, timezone
import os
from pathlib import Path
import re
import subprocess
import time

from script_support import REPO, bounded, cli, copy_fixture, read_json, run_tool, tool_command, write_json

VIEWS = dict(zip(('crystal-ravine', 'crystal-ravine-overlook', 'glacier-boardwalk', 'ice-sea-ship'),
                 ('312 110 18 0 22', '255 118 62 -45 18', '448 100 128 0 20', '460 105 198 180 18')))
CACHE = 'mcvulkanrt/D3D12PipelineCache'
JAR = 'artifacts/mcvulkanrt-fabric-26.2-v1.0.9.jar'


def now():
    return datetime.now(timezone.utc).isoformat()


def route(pose):
    return f'{pose}|6000|clear|1|0'


def settings(root):
    return read_json(root / 'settings.json')


def require_file(path):
    path = Path(path).resolve()
    if not path.is_file():
        raise ValueError(f'File not found: {path}')
    return path


def stage_game(cfg, directory, baseline, cache=None, use_cache=True):
    game = directory / 'game'
    game.mkdir()
    copy_fixture(Path(cfg['instance']) / 'saves/NVIDIA RTX Demo', game / 'saves/atmosphere-fixture')
    cache = Path(cache).resolve(strict=True) if cache else baseline / 'game' / CACHE
    if use_cache and cache.is_dir():
        copy_fixture(cache, game / CACHE, exclude_lock=False)
    launch = read_json(baseline / 'launch.json')
    suite = read_json(baseline / 'suite.json')
    launch['directory'] = str(game)
    suite.update(descriptor=str(directory / 'launch.json'), directory=str(directory), runDirectory=str(game))
    return launch, suite


def discard_vm(launch, names):
    prefixes = tuple(f'-D{name}='.lower() for name in names) + ('-xx:startflightrecording',)
    launch['vm'] = [option for option in launch['vm'] if not option.lower().startswith(prefixes)]


def gpu_diagnostics(launch, directory):
    launch['environmentOverrides'].update(RTR_RTXPT_GPU_TIMING='1', RTR_RTXPT_GPU_PROFILE=str(directory / 'gpu-stages.csv'),
                                          RTR_RTXPT_GPU_PROFILE_STRIDE='4')
    launch['vm'].extend(('-Dmcvulkanrt.componentTiming=true', f'-Dmcvulkanrt.componentTimingFile={directory / "components.csv"}',
                         '-Dmcvulkanrt.nativeSlowFrames=true', '-Dmcvulkanrt.nativeSlowFrameMillis=1000',
                         f'-Dmcvulkanrt.nativeSlowFrameDirectory={directory / "native"}'))


def elevated_vtune(cfg):
    from capture_windows import require_elevated_vtune
    require_elevated_vtune()
    return require_file(cfg['vtune'])


def find_game(directory, gate):
    from capture_windows import process_paths
    owner_file, log_file = directory / 'native-launch-owner.json', directory / 'client.log'
    if not (owner_file.is_file() and log_file.is_file()):
        return None
    log = log_file.read_text(encoding='utf-8-sig', errors='replace')
    if not re.search(r'jfr,startup|Loading Minecraft', log, re.I) or (gate and not re.search(r'BENCHMARK_READY: view=stop-\d+', log)):
        return None
    owner = read_json(owner_file)
    host = Path(owner['host']).resolve()
    matches = [p.pid for p, path in process_paths('rtrenderer_jvm_host.exe', int(owner['processId'])) if path.resolve() == host]
    return matches[0] if len(matches) == 1 else None


def run_recording(cfg, directory, vtune, jfr, *, gate=False, validate=None, setup=None):
    error = target = collector = runner = None
    flags = subprocess.CREATE_NO_WINDOW
    with (directory / 'collector.log').open('w', encoding='utf-8', buffering=1) as transcript, ExitStack() as stack:
        def log(message):
            print(message)
            print(message, file=transcript)

        def start(command, stem):
            stdout = stack.enter_context((directory / f'{stem}.stdout.log').open('wb'))
            stderr = stack.enter_context((directory / f'{stem}.stderr.log').open('wb'))
            child = subprocess.Popen(command, stdout=stdout, stderr=stderr, creationflags=flags, cwd=cfg['repo'])

            def stop():
                if child.poll() is None:
                    child.kill()
                    child.wait(timeout=10)

            stack.callback(stop)
            return child

        try:
            if setup:
                vtune = setup()
            if vtune:
                log(f'Elevated profiling wrapper PID={os.getpid()}')
            runner = start(tool_command('start_acceptance_suite.py', '--descriptor', directory / 'launch.json',
                                        '--timeout-seconds', 300), 'acceptance')
            if vtune:
                deadline = time.monotonic() + (240 if gate else 100)
                while time.monotonic() < deadline and runner.poll() is None:
                    target = find_game(directory, gate)
                    if target is not None:
                        log(f'Attaching elevated VTune to game PID={target} at {now()}')
                        collector = start([str(vtune), '-collect', 'hotspots', '-knob', 'sampling-mode=sw',
                                           '-target-pid', str(target), '-data-limit=0', '-result-dir', str(directory / 'vtune')], 'vtune')
                        if gate:
                            wait_for_collection(vtune, collector, directory, log)
                        break
                    time.sleep(0.25)
                if collector is None:
                    raise RuntimeError('VTune did not attach to the game before the deadline.')
            if (code := runner.wait(timeout=315)) != 0:
                raise RuntimeError(f'Game runner exited with code {code}.')
            if collector and (code := collector.wait(timeout=150)) != 0:
                raise RuntimeError(f'VTune exited with code {code}.')
            require_file(directory / jfr)
            if validate:
                validate()
            if collector:
                log('VTune collection completed.')
            log(f'Capture completed: {directory}')
        except Exception as exc:
            error = str(exc)
            log(error)
        finally:
            write_json(directory / 'result.json', dict(error=error, targetPid=target,
                                                        collectorPid=collector.pid if collector else None,
                                                        endedUtc=now()))
    return int(error is not None)


def wait_for_collection(vtune, collector, directory, log):
    deadline = time.monotonic() + 20
    while time.monotonic() < deadline:
        if collector.poll() is not None:
            raise RuntimeError(f'VTune exited before the steady sample started (exit {collector.returncode}).')
        result = directory / 'vtune'
        if result.is_dir():
            try:
                status = subprocess.run([vtune, '-command', 'status', '-result-dir', result],
                                        stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                        creationflags=subprocess.CREATE_NO_WINDOW,
                                        timeout=max(0.1, deadline - time.monotonic()))
            except subprocess.TimeoutExpired:
                break
            if status.returncode == 0:
                log(f'VTune status confirmed at {now()}: {status.stdout.decode("utf-8", errors="replace").strip()}')
                (directory / 'vtune-ready.marker').write_text(now(), encoding='utf-8')
                log(f'VTune collection active; steady measurement released at {now()}')
                return
        time.sleep(0.5)
    raise RuntimeError('VTune did not report an active collection within 20 seconds.')


def profile(root, variant):
    parser = argparse.ArgumentParser(description='Record fixed RTX Demo views.')
    dielectric = variant == 'dielectric'
    if dielectric:
        parser.add_argument('--mode', required=True, type=run_name)
        parser.add_argument('--jar', type=Path)
        parser.add_argument('--runtime-bin', type=Path)
        for switch in ('sparse-direct-visibility', 'visibility-trace', 'cache-audit', 'gl-timing', 'vtune'):
            parser.add_argument('--' + switch, action='store_true')
        parser.add_argument('--warm-cache-from', type=Path)
        parser.add_argument('--route')
        parser.add_argument('--render-distance', type=bounded(int, 2, 32), default=12)
        parser.add_argument('--seconds', type=bounded(int, 1, 60), default=12)
    else:
        parser.add_argument('--mode', required=True, type=str.lower, choices=('pilot', 'full'))
    args = parser.parse_args()
    cfg = settings(root)
    if dielectric:
        if args.sparse_direct_visibility and not args.jar:
            raise ValueError('Select a mod JAR with sparse direct visibility support.')
        if args.visibility_trace and not args.sparse_direct_visibility:
            raise ValueError('Visibility tracing requires sparse direct visibility.')
        if args.jar:
            args.jar = require_file(args.jar)
    directory = root / args.mode
    directory.mkdir()
    gate = dielectric and args.vtune

    def setup():
        vtune = elevated_vtune(cfg) if gate or not dielectric else None
        launch, suite = stage_game(cfg, directory, Path(cfg['baseline']),
                                   args.warm_cache_from if dielectric else None, variant != 'original')
        names = ['mcvulkanrt.captureSteadySeconds', 'mcvulkanrt.captureRoute', 'mcvulkanrt.benchmarkOutput']
        if dielectric:
            names += ['mcvulkanrt.captureProfilerReadyFile', 'mcvulkanrt.sparseDirectVisibility']
            if args.jar:
                names.append('fabric.addMods')
            if args.runtime_bin:
                names.append('top.ceroxe.rt.rtxpt.runtime')
        elif variant == 'sparse':
            names.append('fabric.addMods')
        discard_vm(launch, names)
        vm = launch['vm']
        if dielectric:
            if args.runtime_bin:
                runtime = args.runtime_bin.resolve()
                require_file(runtime / 'rtrenderer_rtxpt.dll')
                vm.append(f'-Dtop.ceroxe.rt.rtxpt.runtime={runtime}')
            if args.jar:
                vm.append(f'-Dfabric.addMods={args.jar}')
            if args.sparse_direct_visibility:
                vm.append('-Dmcvulkanrt.sparseDirectVisibility=true')
            if args.cache_audit:
                vm.append('-Dmcvulkanrt.cacheAudit=true')
            if args.gl_timing:
                vm.extend(('-Dmcvulkanrt.glFrameTimeline=true', '-Dmcvulkanrt.glShadowPassTiming=true'))
            vm.append(f'-Dmcvulkanrt.benchmarkRenderDistance={args.render_distance}')
        elif variant == 'sparse':
            vm.extend((f'-Dfabric.addMods={root / JAR}', '-Dmcvulkanrt.sparseDirectVisibility=true'))
        poses = list(VIEWS.values())
        capture_route = args.route if dielectric and args.route else route(poses[0])
        full = args.mode.lower() == 'full'
        if full:
            capture_route += ';' + ';'.join(map(route, poses[1:]))
        seconds = args.seconds if dielectric else (12 if full else 5)
        vm.extend((f'-Dmcvulkanrt.captureRoute={capture_route}', f'-Dmcvulkanrt.captureSteadySeconds={seconds}',
                   f'-Dmcvulkanrt.benchmarkOutput={directory / "benchmark"}',
                   f'-XX:StartFlightRecording=name=fixed_views,settings=profile,disk=true,dumponexit=true,filename={directory / "fixed-views.jfr"}'))
        if gate:
            vm.append(f'-Dmcvulkanrt.captureProfilerReadyFile={directory / "vtune-ready.marker"}')
        if variant != 'original':
            gpu_diagnostics(launch, directory)
        if dielectric and args.visibility_trace:
            launch['environmentOverrides']['RTR_RTXPT_VISIBILITY_TRACE'] = '1'
        write_json(directory / 'launch.json', launch)
        write_json(directory / 'suite.json', suite)
        return vtune

    def validate():
        if dielectric:
            require_file(directory / 'gpu-stages.csv')

    return run_recording(cfg, directory, None, 'fixed-views.jfr', gate=gate, validate=validate, setup=setup)


def run_name(value):
    if not re.fullmatch(r'[a-zA-Z0-9][a-zA-Z0-9-]*', value):
        raise argparse.ArgumentTypeError('expected letters, digits and hyphens, starting with a letter or digit')
    return value


def probe(root):
    parser = argparse.ArgumentParser(description='Record a settled-view dielectric refinement probe.')
    parser.add_argument('--view', required=True, choices=VIEWS)
    args = parser.parse_args()
    cfg = settings(root)
    baseline = root.parent / 'rtx-demo-profile-retry-20261210-125514/full'
    index = list(VIEWS).index(args.view)
    points_file = root / f'stop-{index}-points.json'
    points = read_json(points_file)['points']
    if not points:
        raise ValueError(f'No refinement probe point for {args.view}')
    directory = root / 'runs' / f'{datetime.now():%Y%m%d-%H%M%S}-{args.view}'
    directory.mkdir(parents=True)
    launch, suite = stage_game(cfg, directory, baseline)
    marker = directory / 'probe-ready'
    mods = directory / 'mods'
    mods.mkdir()
    discard_vm(launch, ('fabric.addMods', 'fabric.modsFolder', 'top.ceroxe.rt.rtxpt.runtime',
                        'mcvulkanrt.captureRoute', 'mcvulkanrt.captureSteadySeconds',
                        'mcvulkanrt.captureDielectricProbeReadyFile', 'mcvulkanrt.benchmarkOutput'))
    launch['vm'].extend((f'-Dfabric.addMods={root / JAR}', f'-Dfabric.modsFolder={mods}',
                         f'-Dtop.ceroxe.rt.rtxpt.runtime={root / "runtime/bin"}', '-Dmcvulkanrt.captureFrames=1',
                         '-Dmcvulkanrt.captureWorldStages=true', '-Dmcvulkanrt.captureSteadySeconds=12',
                         f'-Dmcvulkanrt.captureDielectricProbeReadyFile={marker}', f'-Dmcvulkanrt.benchmarkOutput={directory / "benchmark"}',
                         f'-XX:StartFlightRecording=name=dielectric_probe,settings=profile,disk=true,dumponexit=true,filename={directory / "probe.jfr"}',
                         f'-Dmcvulkanrt.captureRoute={route(VIEWS[args.view])}'))
    launch['environmentOverrides'].update(RTR_DIELECTRIC_PROBE_MOTION=','.join(map(str, [*points[0]['world'][:3], 0, 1])),
                                          RTR_DIELECTRIC_PROBE_VIEWPORT='1', RTR_DIELECTRIC_PROBE_READY_FILE=str(marker))
    gpu_diagnostics(launch, directory)
    write_json(directory / 'launch.json', launch)
    write_json(directory / 'suite.json', suite)
    vtune = elevated_vtune(cfg)

    def validate():
        require_file(marker)
        log = directory / 'client.log'
        if 'D3D12 compute pipeline cache: loaded=1, invalidated=0' not in log.read_text(encoding='utf-8-sig', errors='replace'):
            raise RuntimeError('Driver rejected the inherited compute PSO library; later probes must use the fixed baseline cache.')
        run_tool('DielectricRayWork.py', 'analyze', log, points_file, directory / 'ray-work.json', cwd=cfg['repo'])

    return run_recording(cfg, directory, vtune, 'probe.jfr', validate=validate)


def profile_cli(root, variant):
    cli(lambda: profile(root, variant))


def probe_cli(root):
    cli(lambda: probe(root))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('mode', choices=('original', 'retry', 'sparse', 'dielectric', 'probe'))
    args, remaining = parser.parse_known_args()
    variant = args.mode
    root = REPO / {'original': 'build/acceptance/rtx-demo-profile-20261210-123115',
                   'retry': 'build/acceptance/rtx-demo-profile-retry-20261210-125514',
                   'sparse': 'build/acceptance/rtx-demo-sparse-direct-20261210-131444',
                   'dielectric': 'build/acceptance/rtx-demo-dielectric-work',
                   'probe': 'build/acceptance/rtx-demo-dielectric-work'}[variant]
    sys.argv[1:] = remaining
    cli(lambda: probe(root) if variant == 'probe' else profile(root, variant))


if __name__ == '__main__':
    import sys
    main()
