"""Rebuild and replay one isolated, hidden CinematicAtmosphere receiver trace on Windows."""
import argparse
import hashlib
import io
from datetime import datetime
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile
from windows_job import run, write_json

REPO = Path(__file__).resolve().parents[1]
TRACE = ('01h-base-gain-weight', '01i-final-gain-path', '01j-four-taps', '01k-support-ring', '01l-anchor')


def load(p):
    return json.loads(p.read_text(encoding='utf-8-sig'))


NATIVE = 'META-INF/native/windows-x86_64/'
GRASS_SHADER = 'bin/AdapterShaders/app/ProcessingPasses/RtrSunPenumbra.bin'
RENDERER_DLL = 'bin/rtrenderer_rtxpt.dll'


def runtime_hashes(renderer):
    # Gradle filters the runtime ZIP and rebuilds its container during packaging.
    # Compare the actual shader and native code, including their extraction manifest.
    manifest = {path: digest for digest, path in (line.split('  ', 1) for line in
                renderer.read(NATIVE + 'rtxpt-runtime.files.sha256').decode('ascii').splitlines() if line)}
    with zipfile.ZipFile(io.BytesIO(renderer.read(NATIVE + 'rtxpt-runtime.zip'))) as runtime:
        hashes = {name: hashlib.sha256(runtime.read(name)).hexdigest() for name in (GRASS_SHADER, 'bin/AdapterShaders/app/ProcessingPasses/RtrNativeDirectLighting.bin', RENDERER_DLL)}
    for name, digest in hashes.items():
        if manifest.get(name) != digest:
            raise ValueError(f'Stale extraction manifest for {name}: expected {digest}, got {manifest.get(name)}')
    return hashes


def verify_renderer_candidate(mod, expected):
    # Check the actual Fabric dependency, not a similarly named file beside the mod.
    nested = json.loads(mod.read('fabric.mod.json')).get('jars', [])
    matches = [entry['file'] for entry in nested if Path(entry['file']).name.startswith('renderer-rtxpt-adapter-')]
    if len(matches) != 1:
        raise ValueError(f'Expected one nested RTXPT renderer, found {matches}')
    with zipfile.ZipFile(io.BytesIO(mod.read(matches[0]))) as renderer:
        actual = runtime_hashes(renderer)
    if actual != expected:
        raise ValueError(f'Prepared renderer differs from candidate: expected {expected}, got {actual}')


def hidden_launch(folder, env, timeout_seconds, runtime_override=None):
    launch = load(folder/'launch.json'); game = (folder/'game').resolve(); host = Path(launch['host']).resolve()
    # Receiver diagnostics measure base frames, including when replaying an old descriptor.
    switches = {'-Dmcvulkanrt.frameGeneration', '-Dmcvulkanrt.baseFramesOnly'}
    vm = [v for v in launch['vm'] if v.split('=', 1)[0] not in switches]
    vm.extend(['-Dmcvulkanrt.frameGeneration=false', '-Dmcvulkanrt.baseFramesOnly=true'])
    if runtime_override is not None:
        vm=[v for v in vm if not v.startswith('-Dtop.ceroxe.rt.rtxpt.runtime=')]
        vm.append('-Dtop.ceroxe.rt.rtxpt.runtime='+str(runtime_override))
    prog = launch['program']; cp = launch['classpath']
    if (launch['schema'] != 1 or Path(launch['directory']).resolve()!=game or game.parent!=folder or
        '-Dfabric.noGui=true' not in vm or any('visibleAcceptance=true' in v or 'visibleMotionDemo=true' in v for v in vm)):
        raise ValueError('Expected isolated hidden client')
    if (not (host.parent/'D3D12/D3D12Core.dll').is_file() or host.is_relative_to(game) or
        hashlib.sha256(host.read_bytes()).hexdigest()!=launch['hostSha256']):
        raise ValueError('Invalid native host or Agility runtime')
    if not Path(launch['jvm']).is_file() or not cp or not all(Path(i).exists() for i in cp):
        raise ValueError('Incomplete JVM or classpath')
    def one_path(prefix):
        vals=[v[len(prefix):] for v in vm if v.startswith(prefix)]
        if len(vals)!=1: raise ValueError(prefix)
        return (game/vals[0]).resolve()
    jar=one_path('-Dfabric.addMods='); cfg=one_path('-Dfabric.dli.config=')
    with zipfile.ZipFile(jar) as z:
        if json.loads(z.read('fabric.mod.json'))['id']!='mcvulkanrt' or not cfg.stat().st_size: raise ValueError('Invalid prepared mod/config')
        expected = load(folder/'suite.json').get('rendererRuntimeFiles')
        if expected is not None:
            verify_renderer_candidate(z, expected)
            write_json(folder/'verified-runtime.json', expected)
    child={k:v for k,v in env.items() if not k.upper().startswith('RTR_JVM_')}
    child.update(launch['environmentOverrides']); child.update(RTR_RTXPT_BACKGROUND_WINDOW='1',RTR_RTXPT_REQUIRE_PRECOMPILED='1',
        RTR_JVM_DLL=launch['jvm'],RTR_JVM_CLASSPATH=os.pathsep.join(cp),RTR_JVM_MAIN=launch['main'])
    for name,values in [('OPTION',vm),('ARG',prog)]:
        child[f'RTR_JVM_{name}_COUNT']=str(len(values)); child.update({f'RTR_JVM_{name}_{i}':v for i,v in enumerate(values)})
    logs = folder
    if (folder/'client.log').exists():
        logs = folder/('retry-' + datetime.now().strftime('%Y%m%d-%H%M%S-%f'))
        logs.mkdir()
    return run([host],cwd=game,env=child,timeout=timeout_seconds,output=logs/'client.log',result_log=logs/'process-result.json',memory_log=logs/'memory.csv')


def capture(template, folder, scale, motion=False, pose=None, renderer_jar=None, timeout_seconds=None, photon=False, region=None, hold_camera=False, frame_count=None, freeze_plant_wind=False, runtime_override=None):
    old=load(template/'suite.json'); flags=load(template/'gradle-arguments.json'); src=Path(old['runDirectory']); game=folder/'game'
    if old['suite']!='CinematicAtmosphere' or old['windowVisible'] or not any(v.startswith('-PcaptureFrames=') for v in flags) or '-PcaptureWorldStages=true' not in flags:
        raise ValueError('Expected single-frame hidden capture template')
    saves=src/'saves'
    save=saves/'atmosphere-fixture'
    if not (save/'level.dat').is_file():
        candidates=[path for path in saves.iterdir() if path.is_dir() and (path/'level.dat').is_file()]
        if len(candidates)!=1: raise ValueError(f'Expected one source world save under {saves}, found {len(candidates)}')
        save=candidates[0]
    if not folder.is_relative_to(REPO/'build/acceptance'): raise ValueError('Output must be a fresh directory under build/acceptance')
    folder.mkdir(parents=True,exist_ok=False)
    flags=[v.replace(str(template),str(folder)) if not v.startswith('-PshadowScale=') else f'-PshadowScale={scale}' for v in flags]
    frames=frame_count if frame_count is not None else (7 if motion else 1)
    old=dict(old,renderDistance=12)
    flags=[v for v in flags if not v.startswith('-PbenchmarkRenderDistance=')] + [f"-PbenchmarkRenderDistance={old['renderDistance']}"]
    if motion or pose is not None:
        old=dict(old,height=1494,width=2560)
        params={'benchmarkHeight':1494,'benchmarkWidth':2560,'captureFrames':frames,'frameGeneration':'false'}
        if pose is not None: params['capturePose']=pose
        flags=[v for v in flags if not any(v.startswith('-P'+k+'=') for k in params)] + [f'-P{k}={v}' for k,v in params.items()]
    for val in ('--offline','prepareAcceptanceClient',f'-PacceptanceRunDirectory={game}',f'-PacceptanceLaunchDescriptor={folder / "launch.json"}'):
        if val not in flags: raise ValueError(f'Missing flag: {val}')
    env=dict(os.environ,PYTHONUTF8='1'); env['JAVA_TOOL_OPTIONS']=(env.get('JAVA_TOOL_OPTIONS','') + (' -Dmcvulkanrt.capturePhotonOnly=true' if photon else ' -Dmcvulkanrt.debugReceiverTrace=true')).strip()
    if region:
        env['JAVA_TOOL_OPTIONS']+=' -Dmcvulkanrt.photonRegion='+','.join(map(str,region))
        write_json(folder/'raster-region.json',dict(x=region[0],y=region[1],width=region[2],height=region[3],origin='top-left',viewport=[2560,1494]))
    if motion: env['JAVA_TOOL_OPTIONS']+=' -Dmcvulkanrt.captureReceiverStrafe=true'
    plan=dict(old,directory=str(folder),runDirectory=str(game),descriptor=str(folder/'launch.json'),reports=str(folder/'benchmark'),releaseFile=str(folder/'inspection-finished'),shadowScale=scale,gradleArguments=flags)
    if renderer_jar is not None:
        renderer_jar = renderer_jar.resolve(strict=True)
        with renderer_jar.open('rb') as stream:
            plan['rendererCandidateSha256'] = hashlib.file_digest(stream, 'sha256').hexdigest()
        with zipfile.ZipFile(renderer_jar) as renderer:
            plan['rendererRuntimeFiles'] = runtime_hashes(renderer)
        flags.append(f'-PrendererCandidateJar={renderer_jar}')
    write_json(folder/'suite.json',plan);write_json(folder/'gradle-arguments.json',flags)
    subprocess.run([str(REPO/'gradlew.bat'),*flags],cwd=REPO,env=env,check=True)
    if hold_camera:
        launch=load(folder/'launch.json')
        launch['vm']=[v for v in launch['vm'] if not v.startswith('-Dmcvulkanrt.captureHoldCamera=')]
        launch['vm'].append('-Dmcvulkanrt.captureHoldCamera=true')
        if freeze_plant_wind:
            launch['vm']=[v for v in launch['vm'] if not v.startswith('-Dmcvulkanrt.freezePlantWind=')]
            launch['vm'].append('-Dmcvulkanrt.freezePlantWind=true')
        write_json(folder/'launch.json',launch)
    shutil.copytree(save,game/'saves/atmosphere-fixture',ignore=shutil.ignore_patterns('session.lock'))
    shutil.copy2(src/'options.txt',game/'options.txt')
    # The seven-frame strafe normally exits in about 52 s, including JVM startup.
    # Bound the whole game process tree if readback or rendering stalls.
    code=hidden_launch(folder,env,timeout_seconds or (75 if motion or pose is not None else 600),runtime_override)
    if code: raise RuntimeError(f'Client exit {code}: {folder}')
    stages=game/'world-stages'
    for index in range(frames):
        frame=stages/f'frame-{index}' if frames>1 else stages
        for name in (TRACE[:3]+('01m-receiver-displacement','02a-albedo-raw') if region else (() if photon else TRACE)):
            path=frame/(name+'.f32')
            with path.open('rb') as f: w,h,c=struct.unpack('<3i',f.read(12))
            if (w,h,c)!=((region[2],region[3],4) if region else (old['width'],old['height'],4)) or path.stat().st_size!=12+w*h*c*4: raise ValueError(f'Incomplete plane: {path}')
        if not (frame/'camera.json').is_file() or not (frame/'13-world-final.png').is_file(): raise ValueError(f'Incomplete frame {index}')
    print(f'RECEIVER_TRACE_PASS scale={scale} stages={stages}',flush=True)


if __name__=='__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--grass', type=Path, metavar='MOD_JAR', help='legacy seven-frame grass replay using a complete mod JAR')
    parser.add_argument('--template', type=Path)
    parser.add_argument('--output', type=Path)
    parser.add_argument('--scale', type=int, choices=range(1, 6), default=3)
    parser.add_argument('--motion', action='store_true')
    parser.add_argument('--pose', help='x y z yaw pitch for the hidden capture')
    parser.add_argument('--renderer-jar', type=Path, help='standalone renderer JAR, including its matching native runtime')
    parser.add_argument('--photon', type=int, nargs=2, metavar=('X','Y'), help='trace one actual coarse pixel in the grass replay and write photon-events.json')
    parser.add_argument('--area-reference', action='store_true', help='compare the actual local-light footprint with 16x16 and 32x32 real shadow samples')
    parser.add_argument('--photon-window', type=int, nargs=2, metavar=('WIDTH','HEIGHT'), help='capture neighboring photon calls together with all seven raster frames')
    parser.add_argument('--hold-camera', action='store_true', help='keep the configured camera position and orientation identical across captured frames')
    parser.add_argument('--frames', type=int, choices=range(1,121), help='number of frames for a fixed-camera photon capture')
    parser.add_argument('--renderer-source', type=Path, default=REPO.parent/'APIs/RTRendererAPI', help='current renderer source checkout containing photon instrumentation; base JAR may be an earlier release')
    a = parser.parse_args()
    if a.area_reference and not a.photon:
        parser.error('--area-reference requires --photon X Y')
    if a.photon_window and not a.photon:
        parser.error('--photon-window requires --photon X Y')
    if a.photon and not a.renderer_jar:
        parser.error('--photon requires --renderer-jar; --grass accepts a complete mod JAR only')
    if a.grass is not None:
        if a.renderer_jar or a.motion or a.scale != 3:
            parser.error('--grass supplies the renderer; use --template, --pose and --output to select a custom capture')
        root = REPO/'build/acceptance'
        if not a.grass.is_file():
            parser.error(f'Candidate renderer does not exist: {a.grass}')
        a.renderer_jar = a.grass
        if a.template is None:
            a.template = root/'world-stage-nvidia-demo-fill50-20261210'
            a.output = a.output or root/('grass-strafe-' + datetime.now().strftime('%Y%m%d-%H%M%S-%f'))
            control = root/'grass-secondary-control-20261211-033615'
            if not a.photon and not (control/'game/world-stages/frame-6/camera.json').is_file():
                parser.error(f'Missing seven-frame grass control: {control}')
            from wide_grass_motion import compare
            a.pose, a.motion = '153.150 100.38969 133.708 -104.9 7.8', True
        elif a.pose is None:
            parser.error('A custom --template with --grass requires --pose')
    elif a.photon and (not a.template or not a.output or not a.pose):
        parser.error('Photon tracing requires --renderer-jar, --template, --pose and --output')
    elif not a.template or not a.output:
        parser.error('Use --grass RENDERER_JAR or supply --template and --output')
    if a.photon:
        from grass_photon import build_probe, decode
        region=None
        if a.photon_window:
            # Allow wind and a one-cell raster neighbourhood beyond each edge.
            x,y=a.photon
            w,h=a.photon_window
            left=max(0,x*2560//854-20);top=max(0,y*1494//498-20)
            right=min(2560,(x+w)*2560//854+21);bottom=min(1494,(y+h)*1494//498+21)
            region=(left,top,right-left,bottom-top)
        with tempfile.TemporaryDirectory(prefix='grass-photon-') as tmp:
            runtime_file, original_shader = build_probe(a.renderer_source.resolve(), a.renderer_jar.resolve(), Path(tmp)/'renderer', a.photon, a.photon_window or (1,1), a.area_reference)
            frames=a.frames or 7
            try:
                capture(a.template.resolve(), a.output.resolve(), 3, True, a.pose, a.renderer_jar, timeout_seconds=420, photon=not a.photon_window, region=region, hold_camera=a.hold_camera, frame_count=frames, freeze_plant_wind=a.hold_camera, runtime_override=runtime_file.parents[3])
            finally:
                runtime_file.write_bytes(original_shader)
            print('PHOTON_TRACE_PASS', decode(a.output.resolve(), a.photon, a.photon_window or (1,1), frames))
        sys.exit(0)
    capture(a.template.resolve(), a.output.resolve(), a.scale, a.motion, a.pose, a.renderer_jar,
            timeout_seconds=420 if a.grass else None)
    if a.grass:
        result = compare(control, a.output.resolve())['transitions']
        if result['eligible'] == 0:
            raise SystemExit('GRASS_BASE_INCONCLUSIVE: no comparable moving-frame pairs')
        print(f"GRASS_BASE_RESULT control={result['control_severe']} candidate={result['candidate_severe']} pairs={result['eligible']}; pre-FG only")
        if result['candidate_severe'] >= result['control_severe']:
            raise SystemExit('GRASS_BASE_REJECT: severe jumps did not decrease')
