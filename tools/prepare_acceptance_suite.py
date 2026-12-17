"""Prepare a fresh acceptance run and its Gradle launch descriptor."""

import argparse
from datetime import datetime, timezone
import json
import math
import os
from pathlib import Path
import re
import shutil
import sys

from acceptance_preparation import SMOKE_SUITES, SUITES, prepare_acceptance
from invoke_bounded_build import REPOSITORY, full_path
from invoke_prepared_rtxpt_client import MOD_PREFIX, matching_options, sha256
from script_support import configure_utf8, copy_fixture, read_json, write_json

WATER_ROUTES = ('ocean', 'ocean-up', 'ocean-floor', 'ocean-top', 'ocean-far-top', 'pool-top', 'pool-top-open',
                'pool-shadow-top', 'pool-flow', 'pool-up', 'pool-up-night', 'pool-up-angle', 'pool-up-critical',
                'pool-up-critical-night', 'pool-up-open', 'pool-up-layered', 'pool-floor', 'pool-reload',
                'pool-waterlogged', 'pool-side')
WATER_MOTIONS = ('live', 'camera', 'waves', 'combined')
POSE = re.compile(r'^\s*-?\d+(?:\.\d+)?(?:\s+-?\d+(?:\.\d+)?){4}\s*$')


def full_arg(value):
    return full_path(value)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def fixture_file(path, description):
    full = full_arg(path)
    require((full / 'level.dat').is_file(), f'{description} must contain level.dat')
    return full


def discovered_host(visible):
    host_root = Path(os.environ.get('LOCALAPPDATA', '')) / 'RTRendererAPI' / 'RTXPT'
    if not host_root.is_dir():
        return None
    candidates = []
    for candidate in host_root.rglob('rtrenderer_jvm_host.exe'):
        if visible or (candidate.parent / 'D3D12' / 'D3D12Core.dll').is_file():
            candidates.append(candidate)
    return max(candidates, key=lambda path: path.stat().st_mtime_ns, default=None)


def fixture_hash(path):
    return sha256(path).upper()


def probe_motion(value):
    try:
        x, y, z, start, count = value.split(',')
        if (all(math.isfinite(float(v)) for v in (x, y, z)) and int(start) >= 0 and 1 <= int(count) <= 64):
            return f'{float(x)},{float(y)},{float(z)},{int(start)},{int(count)}'
    except ValueError:
        pass
    raise argparse.ArgumentTypeError('expected x,y,z,start,count with a nonnegative start and 1..64 frames')


def add_arguments():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument('--suite', choices=SUITES, default='HiddenCombinedStress')
    parser.add_argument('--fixture-mods', nargs='+')
    parser.add_argument('--fixture-slab', default='minecraft:quartz_slab')
    parser.add_argument('--output-directory', default='')
    parser.add_argument('--width', type=int)
    parser.add_argument('--height', type=int)
    parser.add_argument('--render-distance', type=int, default=12)
    parser.add_argument('--shadow-scale', type=int, default=3)
    parser.add_argument('--heap', default='6g')
    parser.add_argument('--jvm-host', default='')
    parser.add_argument('--rtxpt-runtime', default='')
    parser.add_argument('--gradle-executable', default='')
    parser.add_argument('--init-script', default='')
    parser.add_argument('--frame-delivery-probe', default='')
    parser.add_argument('--frame-generation-sdk', default='')
    for name in ('disable-frame-generation', 'rain-shadows', 'debug-specular-plane', 'water-sweep-static-occluders',
                 'vanilla-water', 'water-sweep-timing', 'water-sweep-skip-optical-diffuse', 'plan-only'):
        parser.add_argument('--' + name, action='store_true')
    parser.add_argument('--dielectric-probe-scene', choices=('clear', 'dyed'))
    parser.add_argument('--dielectric-probe-motion', type=probe_motion, metavar='X,Y,Z,START,COUNT',
                        help='Read back a fixed world point for 1..64 frames in this hidden run only')
    parser.add_argument('--dielectric-stage-output', default='')
    parser.add_argument('--dielectric-stage-phases', default='')
    parser.add_argument('--water-sweep-route', choices=WATER_ROUTES, default='ocean')
    parser.add_argument('--water-sweep-save')
    parser.add_argument('--composition-save')
    parser.add_argument('--composition-pose')
    parser.add_argument('--composition-route')
    parser.add_argument('--composition-steady-seconds', type=int, default=0)
    parser.add_argument('--composition-frames', type=int)
    parser.add_argument('--combined-stress-save')
    parser.add_argument('--water-sweep-motion', choices=WATER_MOTIONS, default='live')
    parser.add_argument('--water-sweep-steady-timing-cycles', type=int, default=0)
    parser.add_argument('--memory-limit-gb', type=float, default=0)
    return parser


def validate(args):
    default_width, default_height = {'LampFaces': (1280, 960), 'WindowedManual': (1600, 900),
                                     'HiddenCombinedStress': (2560, 1494)}.get(args.suite, (2560, 1600))
    args.width = default_width if args.width is None else args.width
    args.height = default_height if args.height is None else args.height
    composition_requested = (args.composition_save or args.composition_pose or args.composition_route or
                             args.composition_frames is not None)
    if args.composition_frames is None:
        args.composition_frames = 1
    require(640 <= args.width <= 7680, 'Width must be 640..7680')
    require(480 <= args.height <= 4320, 'Height must be 480..4320')
    require(2 <= args.render_distance <= 32, 'RenderDistance must be 2..32')
    require(1 <= args.shadow_scale <= 5, 'ShadowScale must be 1..5')
    require(re.fullmatch(r'[1-9][0-9]*[mMgG]', args.heap), 'Heap must match [1-9][0-9]*[mMgG]')
    require(0 <= args.composition_steady_seconds <= 60 and 1 <= args.composition_frames <= 120,
            'Composition timing must be 0..60 seconds and 1..120 frames')
    require(0 <= args.water_sweep_steady_timing_cycles <= 32, 'WaterSweep timing cycles must be 0..32')
    require(0 <= args.memory_limit_gb <= 1024 and (args.memory_limit_gb == 0 or args.memory_limit_gb >= 1),
            'Memory limit must be 0 (unlimited) or 1..1024 GB')
    visible = args.suite in ('WindowedManual', 'WindowedCombinedStress')
    require(not (args.debug_specular_plane and visible), 'The reflection diagnostic is only available in hidden suites')
    require(not (visible and (args.dielectric_probe_scene or args.dielectric_probe_motion)),
            'The fixed dielectric probe is only available in hidden suites')
    require(not args.vanilla_water or args.suite in ('WaterSweep', 'WaterfallFaces'), 'VanillaWater requires WaterSweep or WaterfallFaces')
    require(not args.disable_frame_generation or visible, 'Frame generation can only be disabled for a visible suite')
    require(not args.water_sweep_timing or args.suite == 'WaterSweep', 'WaterSweepTiming requires the hidden WaterSweep suite')
    require(not args.water_sweep_steady_timing_cycles or args.water_sweep_timing,
            'Steady timing cycles require WaterSweepTiming')
    require(not args.water_sweep_skip_optical_diffuse or args.suite in ('WaterSweep', 'VanillaWaterSmoke'),
            'WaterSweepSkipOpticalDiffuse requires WaterSweep or VanillaWaterSmoke')
    if composition_requested:
        require(args.suite == 'CinematicAtmosphere' and args.composition_pose and args.composition_save and
                POSE.fullmatch(args.composition_pose),
                'Composition capture requires CinematicAtmosphere, CompositionPose and a CompositionSave with level.dat')
        args.composition_save = fixture_file(args.composition_save, 'CompositionSave')
    if args.suite == 'WaterSweep':
        require(args.water_sweep_save, 'WaterSweep requires the path to the 1122 fixture save')
        args.water_sweep_save = fixture_file(args.water_sweep_save, 'WaterSweep source must be a closed fixture save')
    if args.suite == 'HiddenCombinedStress' and not args.combined_stress_save:
        instance = os.environ.get('MCVULKANRT_ACCEPTANCE_DIRECTORY')
        require(instance, 'Set MCVULKANRT_ACCEPTANCE_DIRECTORY or pass --combined-stress-save <closed 新的世界 save>')
        args.combined_stress_save = full_arg(instance) / 'saves' / '新的世界'
    if args.combined_stress_save:
        require(args.suite == 'HiddenCombinedStress', 'CombinedStressSave requires HiddenCombinedStress')
        args.combined_stress_save = fixture_file(args.combined_stress_save, 'CombinedStressSave')
    return visible


def prepare(args):
    visible = validate(args)
    repository = REPOSITORY
    runtime = full_arg(args.rtxpt_runtime) if args.rtxpt_runtime else None
    host = args.jvm_host or (str(runtime / 'rtrenderer_jvm_host.exe') if runtime else os.environ.get('RTR_JVM_HOST', ''))
    if not host:
        host = discovered_host(visible)
    require(host, 'Specify a native JVM launcher with --jvm-host, RTR_JVM_HOST, or --rtxpt-runtime <bin directory>')
    host = full_path(host)
    gradle = full_arg(args.gradle_executable) if args.gradle_executable else repository / 'gradlew.bat'
    require(gradle.is_file(), 'Gradle executable is missing')
    manual = os.environ.get('MCVULKANRT_ACCEPTANCE_DIRECTORY', '')
    if manual:
        manual = full_path(manual)
    if visible and not manual:
        raise ValueError('Set MCVULKANRT_ACCEPTANCE_DIRECTORY to the Minecraft 26.2 acceptance instance directory')
    output = full_arg(args.output_directory) if args.output_directory else repository / 'build' / 'acceptance' / (
        ('lamp-face' if args.suite == 'LampFaces' else args.suite.lower()) + '-' +
        datetime.now(timezone.utc).strftime('%Y%m%d-%H%M%S-%f')[:-3])
    if manual and (output == manual or manual in output.parents):
        raise ValueError('Use an OutputDirectory outside the Minecraft instance')
    run_directory = manual if visible else output / 'game'
    if visible and not all((run_directory / item).is_file() for item in ('26.2-RT-TEST.json', '26.2-RT-TEST.jar')):
        raise ValueError(f'The configured Minecraft acceptance instance is missing its 26.2-RT-TEST profile: {run_directory}')
    if not visible:
        from start_acceptance_suite import assert_hidden_host
        assert_hidden_host(host, run_directory, runtime)
    elif not host.is_file():
        raise ValueError(f'Native JVM host is missing: {host}')
    reports, release = output / 'benchmark', output / 'inspection-finished'
    gradle_args = ['--offline', '--no-daemon', '--no-parallel', '--max-workers=1', '--console=plain', 'prepareAcceptanceClient',
                   '-PacceptanceSuite', '-PrtOnly', f'-PacceptanceRunDirectory={run_directory}', f'-PbenchmarkOutput={reports}',
                   f'-PacceptanceLaunchDescriptor={output / "launch.json"}', f'-PacceptanceJvmHost={host}',
                   f'-PbenchmarkWidth={args.width}', f'-PbenchmarkHeight={args.height}',
                   f'-PbenchmarkRenderDistance={args.render_distance}', f'-PshadowScale={args.shadow_scale}', f'-PacceptanceHeap={args.heap}']
    if args.init_script: gradle_args.extend(('-I', str(full_arg(args.init_script))))
    if args.frame_delivery_probe: gradle_args.append('-PframeDeliveryProbe=' + str(full_arg(args.frame_delivery_probe)))
    if args.frame_generation_sdk:
        sdk = str(full_arg(args.frame_generation_sdk))
        gradle_args.extend(('-PframeGenerationSdkRoot=' + sdk, '-PframeGenerationSdk=' + sdk))
    if args.disable_frame_generation: gradle_args.append('-PframeGeneration=false')
    suite_flags = {
        'HiddenCombinedStress': ('-PcombinedStress', '-PfastFlight', '-PnormalTerrain', '-PcreativeBenchmark'),
        'WindowedCombinedStress': ('-PcombinedStress', '-PvisibleAcceptance', '-PnormalTerrain', '-PcreativeBenchmark'),
        'HiddenFastFlight': ('-PfastFlight', '-PnormalTerrain', '-PcreativeBenchmark'),
        'HiddenRainShadows': ('-PrainShadowsAcceptance', '-PnormalTerrain'),
        'WindowedManual': ('-PvisibleAcceptance', '-PmanualAcceptanceOnly', '-PnormalTerrain', '-PcreativeBenchmark', f'-PacceptanceReleaseFile={release}'),
        'LightingCorrectness': ('-PlightBrightnessTest',),
        **{suite: (f'-P{flag}', '-Pdisabled=true', '-PhideHud=true') for suite, (flag, _) in SMOKE_SUITES.items()},
        'AtmosphericFog': ('-PatmosphericFogTest',), 'CinematicAtmosphere': ('-PcinematicAtmosphereTest',),
        'OreVeins': ('-PoreVeinTest',), 'OpticalCaustics': ('-PopticalCausticTest',), 'LocalCaustics': ('-PlocalCausticTest',),
        'TorchCorners': ('-PtorchCornerTest',), 'LampFaces': ('-PlampFaceTest',), 'WaterfallFaces': ('-PwaterfallFacesTest', '-PhideHud'),
        'ModelGlass': ('-PtorchCornerTest', f'-PmodelGlassFixtureSlab={args.fixture_slab}'), 'ContentBlocks': ('-PcontentBlocksTest',)}
    gradle_args.extend(suite_flags.get(args.suite, ()))
    if args.rain_shadows:
        require(args.suite == 'WindowedManual', 'RainShadows requires WindowedManual')
        gradle_args.append('-PrainShadowsAcceptance')
    if args.suite == 'VanillaWaterSmoke': gradle_args.extend(('-PvanillaWaterSmoke', '-PvanillaWater'))
    if args.suite == 'WaterSweep': gradle_args.append(f'-PwaterSweepRoute={args.water_sweep_route}')
    if args.combined_stress_save: gradle_args.append('-PcombinedStressSavedWorld')
    if args.composition_save:
        gradle_args.extend(('-PcaptureWorldStages=true', f'-PcapturePose={args.composition_pose}', f'-PcaptureFrames={args.composition_frames}'))
        if args.composition_route: gradle_args.append(f'-PcaptureRoute={args.composition_route}')
        if args.composition_steady_seconds: gradle_args.append(f'-PcaptureSteadySeconds={args.composition_steady_seconds}')
    if args.vanilla_water: gradle_args.append('-PvanillaWater')
    if args.water_sweep_timing: gradle_args.append('-PwaterSweepTiming')
    if args.water_sweep_steady_timing_cycles: gradle_args.append(f'-PwaterSweepSteadyTimingCycles={args.water_sweep_steady_timing_cycles}')
    if args.suite == 'WaterSweep': gradle_args.append(f'-PwaterSweepMotion={args.water_sweep_motion}')
    if args.water_sweep_static_occluders:
        require(args.suite == 'WaterSweep' and not visible and not args.water_sweep_timing,
                'Static occluders require an isolated visual WaterSweep')
        gradle_args.append('-PwaterSweepStaticOccluders=true')
    if args.water_sweep_skip_optical_diffuse: gradle_args.append('-PdisableOpticalDiffuse')
    if args.debug_specular_plane: gradle_args.append('-PdebugSpecularPlane')
    if args.dielectric_probe_scene: gradle_args.append('-PdielectricProbeScene=' + args.dielectric_probe_scene)
    if args.dielectric_stage_output: gradle_args.append('-PdielectricStageOutput=' + str(full_arg(args.dielectric_stage_output)))
    if args.dielectric_stage_phases: gradle_args.append('-PdielectricStagePhases=' + args.dielectric_stage_phases)
    if runtime: gradle_args.append('-PacceptanceRtxptRuntime=' + str(runtime))
    plan = dict(schema=1, suite=args.suite, descriptor=str(output / 'launch.json'), directory=str(output),
                runDirectory=str(run_directory), reports=str(reports), releaseFile=str(release), width=args.width,
                height=args.height, renderDistance=args.render_distance, shadowScale=args.shadow_scale,
                windowVisible=visible, clientStarted=False, heap=args.heap, gradleArguments=gradle_args)
    if args.combined_stress_save:
        plan['combinedStressSave'] = str(args.combined_stress_save)
    if args.dielectric_probe_motion:
        plan['environmentOverrides'] = {'RTR_DIELECTRIC_PROBE_MOTION': args.dielectric_probe_motion}
    if args.plan_only:
        print(json.dumps(plan, ensure_ascii=False, indent=2))
        return 0
    fixture_jars = [full_arg(path) for path in (args.fixture_mods or [])]
    if any(not path.is_file() for path in fixture_jars):
        raise ValueError('A FixtureMods path does not exist')
    prepare_acceptance(plan, repository, gradle, args.memory_limit_gb, output / 'prepare-memory.csv')
    if args.dielectric_probe_motion:
        launch = read_json(plan['descriptor'])
        launch.setdefault('environmentOverrides', {}).update(plan['environmentOverrides'])
        write_json(plan['descriptor'], launch)
    mods = output / 'mods'
    if fixture_jars:
        mods.mkdir(exist_ok=True)
        for jar in fixture_jars:
            shutil.copy2(jar, mods / jar.name)
    if args.combined_stress_save:
        world = run_directory / 'saves' / 'combined-stress-fixture'
        copy_fixture(args.combined_stress_save, world)
        launch = read_json(plan['descriptor'])
        mod_flags = matching_options(launch['vm'], MOD_PREFIX)
        require(len(mod_flags) == 1, 'Combined stress requires exactly one packaged MCVulkanRT artifact')
        fixture = dict(route='new-world-combined-stress', vanillaWater=False,
                       levelDatSha256=fixture_hash(world / 'level.dat'), modJarSha256=fixture_hash(full_path(mod_flags[0], run_directory)),
                       jvmHostSha256=launch['hostSha256'])
        if runtime: fixture['rtxptDllSha256'] = fixture_hash(runtime / 'rtrenderer_rtxpt.dll')
        write_json(output / 'combined-stress-fixture.json', fixture)
    if args.suite == 'WaterSweep':
        saves = run_directory / 'saves'; saves.mkdir(parents=True, exist_ok=True)
        world = saves / 'water-sweep'
        copy_fixture(args.water_sweep_save, world, exclude_entities=args.water_sweep_static_occluders)
        saved_level = saves / 'water-sweep' / 'level.dat'
        require(saved_level.is_file(), 'WaterSweep fixture copy is missing level.dat')
        launch = read_json(plan['descriptor'])
        mod_flags = matching_options(launch['vm'], MOD_PREFIX)
        require(len(mod_flags) == 1, 'WaterSweep requires exactly one packaged MCVulkanRT artifact')
        mod_jar = full_path(mod_flags[0], run_directory)
        fixture = dict(route=args.water_sweep_route, vanillaWater=args.vanilla_water,
                       timingOnly=args.water_sweep_timing, motion=args.water_sweep_motion,
                       skipOpticalDiffuse=args.water_sweep_skip_optical_diffuse,
                       staticOccluders=args.water_sweep_static_occluders, levelDatSha256=fixture_hash(saved_level),
                       modJarSha256=fixture_hash(mod_jar), jvmHostSha256=launch['hostSha256'])
        if runtime:
            fixture['rtxptDllSha256'] = fixture_hash(runtime / 'rtrenderer_rtxpt.dll')
            for stage in ('Deposit', 'Resolve'):
                shader = runtime / f'AdapterShaders/app/ProcessingPasses/RtrNativeFlux{stage}.bin'
                fixture[f'flux{stage}ShaderSha256'] = fixture_hash(shader)
        write_json(output / 'water-fixture.json', fixture)
    options = run_directory / 'options.txt'
    if args.suite in ('CinematicAtmosphere', 'LampFaces', 'OreVeins'):
        source = args.composition_save or full_path(os.environ.get('MCVULKANRT_ACCEPTANCE_DIRECTORY', '')) / 'saves' / '1122'
        require((source / 'level.dat').is_file(), f'{args.suite} requires the 1122 acceptance save')
        save_name = 'lamp-face-1122' if args.suite == 'LampFaces' else 'atmosphere-fixture'
        copy_fixture(source, run_directory / 'saves' / save_name)
    lines = options.read_text(encoding='utf-8-sig').splitlines() if options.is_file() else []
    matches = [re.fullmatch(r'maxAnisotropyBit:([1-3])', line) for line in lines]
    value = int(next((m.group(1) for m in reversed(matches) if m), '1'))
    lines = [line for line in lines if not line.startswith('maxAnisotropyBit:')] + [f'maxAnisotropyBit:{value}']
    options.write_text('\n'.join(lines) + '\n', encoding='utf-8')
    print(f'ACCEPTANCE_PREPARED suite={args.suite} clientStarted=false descriptor={plan["descriptor"]}')
    return 0


def main():
    configure_utf8()
    try:
        return prepare(add_arguments().parse_args())
    except (ValueError, OSError, RuntimeError) as exc:
        print(f'Prepare acceptance: {exc}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
