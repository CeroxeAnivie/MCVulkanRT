"""Compare hidden glass sweeps, joining native ray records to the presented world pixel.

Default: archival probes (coarse path + actual atlas). --shader-ab requires the same
native pair/source, distinct compiled fragments, and viewport probes on both sides.
"""

import argparse
from collections import defaultdict
import csv
from importlib import import_module
import json
from pathlib import Path
import re

import numpy as np

from glass_optics import WORLD, display8, eligible, resolve
from visual_replay import floor, load_replay, pair_replays, read_json

comparison = import_module('Compare-VisualReplay')
WINDOW = range(164, 171)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def field(line, key):
    m = re.search(r'(?:^|\s)' + re.escape(key) + r'=(\[[^\]]*\]|[^\s]+)', line)
    if not m:
        raise ValueError(f'missing {key} in {line[:160]}')
    return m[1]


def vector(line, key):
    return json.loads(field(line, key))


def xy(line, key):
    return tuple(map(int, field(line, key).split(',')))


def only(rows, label):
    require(len(rows) == 1, f'{label}: expected one record, found {len(rows)}')
    return rows[0]


def scene_log(directory, replay):
    with (directory/'benchmark/glass-scene.csv').open(encoding='utf-8-sig', newline='') as stream:
        rows = list(csv.DictReader(stream))
    require(len(rows) == len(replay.capture.sequences), 'scene record count differs from camera')
    signatures = []
    for f, (row, seq) in enumerate(zip(rows, replay.capture.sequences, strict=True)):
        require((int(row['frame']), int(row['cameraSequence']), int(row['timeNanos'])) ==
                (f, seq, f*1_000_000_000//60), f'scene/camera/clock mismatch at frame {f}')
        require(row['localReceivers'] and row['opticalSections'], f'empty scene at {f}')
        signatures.append((row['localReceivers'], row['opticalSections']))
    return signatures


def trace_rows(rows, revision, pixel, extent, eye):
    header = only([r for r in rows if ' count=' in r], 'native header')
    records = [r for r in rows if ' slot=' in r]
    require((int(field(header, 'revision')), xy2(header, 'x', 'y'), xy2(header, 'width', 'height')) ==
            (revision, pixel, extent), 'native launch revision, pixel or extent differs')
    require(field(header, 'overflow') == '0' and int(field(header, 'count')) == len(records), 'incomplete native trace')
    events = []
    for slot, r in enumerate(records):
        require(int(field(r, 'slot')) == slot, 'native slot gap or duplicate')
        values = [float(field(r, f'f{k}')) for k in range(4)]
        require(np.isfinite(values).all(), 'nonfinite native transport')
        events.append((field(r, 'name'), [int(field(r, f'i{k}')) for k in range(3)], values))
    require(len(events) >= 3 and [e[0] for e in events[:2]] == ['launch-origin', 'launch-direction']
            and events[-1][0] == 'signal', 'missing launch or signal')
    origin, direction = events[:2]
    require(tuple(origin[1][:2]) == pixel and tuple(direction[1][:2]) == extent and
            np.allclose(origin[2][:3], eye, rtol=0, atol=1e-4), 'native launch differs from paired camera')
    hits = [e for e in events if e[0] == 'hit']
    face = None
    if hits:
        hit = np.array(origin[2][:3]) + np.array(direction[2][:3])*hits[0][2][0]
        normal = next((e[2][:3] for e in events if e[0] == 'normal'), None)
        face = {'world': hit.tolist(), 'normal': normal, 'onYellowPositiveX': normal == [1., 0., 0.] and
                bool(abs(hit[0]-WORLD[0]) < .002 and 66 <= hit[1] <= 67 and 254 <= hit[2] <= 255)}
    signal = events[-1][2]
    power = {0: np.ones(3)}
    attenuation = {}
    contributions = np.zeros(3)
    for name, (path, depth, detail), values in events:
        rgb = np.array(values[:3])
        if name == 'fresnel':
            r, t = values[:2]
            require(min(r, t) >= 0 and abs(r+t-1) < 1e-5 and (not detail or t == 0), 'invalid Fresnel/TIR')
        elif name == 'segment-transmittance':
            require(np.all((rgb >= 0) & (rgb <= 1)), 'invalid Beer transmittance')
            attenuation[path] = rgb
        elif name == 'segment-power':
            require(path in power and path in attenuation and np.allclose(power[path]*attenuation.pop(path), rgb,
                    rtol=2e-5, atol=1e-6), 'segment throughput mismatch')
            power[path] = rgb
        elif name in ('path-choice', 'resume-branch'):
            power[path] = rgb
        elif name in ('terminal-contribution', 'escape-contribution'):
            contributions += rgb
    residual = float(np.max(np.abs(contributions-signal[:3]))) if signal[3] > 0 else None
    if residual is not None and not any(e[0] == 'medium-continuation' for e in events):
        require(np.allclose(contributions, signal[:3], rtol=2e-5, atol=1e-6), 'branch sum differs from native signal')
    return {'face': face, 'signal': signal, 'branchSumResidual': residual, 'events': events}


def xy2(line, x, y):
    return int(field(line, x)), int(field(line, y))


def index_log(directory):
    native, mc = defaultdict(list), defaultdict(lambda: defaultdict(list))
    for line in (directory/'client.log').read_text(encoding='utf-8', errors='replace').splitlines():
        if 'MC_DIELECTRIC_PROBE stage=' in line and ' cameraSequence=' in line:
            mc[int(field(line, 'cameraSequence'))][field(line, 'stage')].append(line)
        elif 'RTXPT_DIELECTRIC_' in line and ' sequence=' in line:
            tag = 'viewport' if 'RTXPT_DIELECTRIC_VIEWPORT_PROBE ' in line else 'coarse'
            native[int(field(line, 'sequence')), tag].append(line)
    return mc, native


def inspect_frame(f, replay, mc, native, need_viewport):
    capture = replay.capture
    vw, vh, cx, cy = replay.viewport
    seq = capture.sequences[f]
    stages = mc[seq]
    coord = only(stages['coordinates'], f'coordinates frame {f}')
    require(field(coord, 'phase') == f'glass-{f}', 'phase mismatch')
    sequence = int(field(coord, 'sequence'))
    rev = int(field(coord, 'revision'))
    def stage(name):
        row = only(stages[name], f'{name} frame {f}')
        require(int(field(row, 'sequence')) == sequence, f'{name}: mixed native publication')
        return row
    require(field(stage('complete'), 'readbackOk') == 'true', 'incomplete MC readback')
    pixel = xy(coord, 'nativePixelTopLeft')
    size = tuple(map(int, field(coord, 'signalExtent').split('x')))
    require(field(coord, 'nativeExtent') == f'{vw}x{vh}', 'probe framebuffer differs')
    pose, projection = capture.pose[f], capture.projection[f]
    uv = (floor.project(WORLD[None, :], pose, projection, vw, vh)[0]+.5)/[vw, vh]
    require(np.allclose(uv, [float(v) for v in field(coord, 'uv').split(',')], atol=1e-9, rtol=0)
            and tuple((uv*[vw,vh]).astype(int)) == pixel, 'probe is not at the selected world point')
    coarse = xy(coord, 'signalPixelTopLeft')
    require(coarse == tuple((uv*size).astype(int)), 'coarse launch coordinate mismatch')
    path = trace_rows(native[sequence, 'coarse'], rev, coarse, size, pose[:3, 3])
    output = only([r for r in native[sequence, 'coarse'] if 'PROBE output ' in r], 'world-point trace')
    require(field(output, 'status') == 'ok' and field(output, 'overflow') == '0' and
            np.array_equal([float(field(output, 'world'+c)) for c in 'XYZ'], WORLD), 'wrong probe target')
    loaded = stage('loaded')
    taps = {(int(x),int(y)): json.loads(v) for x,y,v in re.findall(r'(\d+),(\d+):(\[[^\]]+\])', loaded)}
    require(np.allclose(path['signal'], taps[coarse], atol=1e-6, rtol=2e-5), 'coarse signal != imported texel')
    ref = stage('refinement')
    cell = xy(ref, 'coarseCell')
    pointer = float(field(ref, 'pointer'))
    require(cell == tuple(((2*np.array(pixel)+1)*size//(2*np.array([vw,vh]))).tolist()) and
            pixel == xy(ref, 'nativePixelTopLeft'), 'refinement cell or pixel differs')
    exact = vector(ref, 'linearRgbSignedHitDistance')
    require(pointer.is_integer() and pointer >= 0 and (pointer > 0) == (exact is not None), 'invalid atlas pointer/payload')
    viewport = None
    if need_viewport or native[sequence, 'viewport']:
        viewport = trace_rows(native[sequence, 'viewport'], rev, pixel, (vw,vh), pose[:3, 3])
        if exact is not None:
            require(np.allclose(viewport['signal'], exact, rtol=2e-5, atol=1e-6), 'viewport trace != admitted atlas ray')
    before, after, accepted = resolve(pixel, (vw,vh), np.array(size), pose, projection, taps, exact)
    interface = stage('interface-after')
    before_draw = stage('interface-before')
    final = stage('world-final')
    require(all(xy(r, 'nativePixelTopLeft') == pixel for r in (before_draw, interface, final)), 'readback pixel mismatch')
    def read8(r):
        return np.rint(255*np.array(vector(r, 'framebufferRgba')[:3])).astype(int).tolist()
    crop_x, crop_y = pixel[0]-cx, pixel[1]-(vh-cy-capture.colors.shape[1])
    require(0 <= crop_x < capture.colors.shape[2] and 0 <= crop_y < capture.colors.shape[1], 'probe outside RGBA crop')
    raw = capture.colors[f, crop_y, crop_x].tolist()
    require(read8(final) == raw, 'world-final differs from captured RGBA at the tracked point')
    return {'frame': f, 'cameraSequence': seq, 'sequence': sequence, 'revision': rev, 'pixel': pixel,
            'coarsePixel': coarse, 'cell': cell, 'eligible': eligible(cell, taps, size), 'pointer': pointer,
            'exact': exact, 'exactMatchesPlane': accepted, 'legacyPredicted8': display8(before),
            'candidatePredicted8': display8(after), 'beforeInterface8': read8(before_draw),
            'interface8': read8(interface), 'coverage': vector(interface, 'coverage'),
            'final8': raw, 'coarseRay': path, 'viewportRay': viewport}


def audit(dirs, shader_ab):
    replays = [load_replay(d, 'glass') for d in dirs]
    pair_replays(*replays)
    scenes = [scene_log(d, r) for d, r in zip(dirs, replays)]
    masks = [a == b for a,b in zip(*scenes, strict=True)]
    require(all(masks[i] for i in WINDOW) and all(len(set(s[i] for i in WINDOW)) == 1 for s in scenes),
            'local receivers or published optics differ within/across the diagnostic window')
    if shader_ab:
        a,b = [read_json(d/'glass-trace-inputs.json') for d in dirs]
        require(a['sourceModSha256'] == b['sourceModSha256'] and a['nativeSha256'] == b['nativeSha256'] and
                all(a['fragmentSha256'][k] != b['fragmentSha256'][k] for k in a['fragmentSha256']),
                'shader A/B requires matching native/source identities and different compiled fragments')
    frames, returns = [], []
    for run, (d,r) in enumerate(zip(dirs, replays)):
        mc,native = index_log(d)
        window = range(149,171) if shader_ab else WINDOW
        run_frames = {i: inspect_frame(i,r,mc,native,shader_ab) for i in window}
        for i,row in run_frames.items():
            # Diagnose the first unexplained stage. Keep pixel differences in the report.
            key = 'candidatePredicted8' if shader_ab and run == 1 else 'legacyPredicted8'
            expected = row[key]
            row['resolveError8'] = (np.subtract(row['interface8'], expected).tolist()
                                    if expected is not None and row['coverage'] == 1 else None)
            row['eligibleWithoutSlot'] = row['eligible'] is True and row['pointer'] == 0
        frames.append(list(run_frames.values()))
        if shader_ab:
            require(np.array_equal(r.capture.pose[151], r.capture.pose[167]) and
                    np.array_equal(r.capture.projection[151], r.capture.projection[167]), 'return view changed')
            out,back = run_frames[151],run_frames[167]
            returns.append({'frames': [151,167], 'sameScene': scenes[run][151] == scenes[run][167],
                            'sameAdmission': (out['pointer'] > 0) == (back['pointer'] > 0),
                            'coarseSignalDelta': np.subtract(back['coarseRay']['signal'],out['coarseRay']['signal']).tolist(),
                            'viewportSignalDelta': np.subtract(back['viewportRay']['signal'],out['viewportRay']['signal']).tolist(),
                            'displayDelta8': np.subtract(back['final8'],out['final8']).tolist()})
    visual = comparison.compare_route(dirs, 'glass', 8)
    stable = {i for i in range(1,len(masks)-1) if all(masks[i-1:i+2]) and scenes[0][i-1] == scenes[0][i] == scenes[0][i+1]}
    rois = {}
    for name,rows in visual['byFrame'].items():
        if name != 'screen':
            rois[name] = comparison.summarize([r for r in rows if r['frame'] in stable])
    return {'directories': list(map(str,dirs)), 'sameSceneFrames': sum(masks), 'stableTripletCenters': sorted(stable),
            'glassRegionsOnStableTriplets': rois, 'raysByRun': frames, 'samePoseReturn': returns,
            'history': 'Same-frame dielectric reconstruction. Terminal local lighting uses primary=false.'}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directories', type=Path, nargs=2)
    parser.add_argument('--shader-ab', action='store_true')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    try:
        report = audit(args.directories, args.shader_ab)
        args.output.write_text(json.dumps(report, allow_nan=False, indent=2)+'\n', encoding='utf-8')
    except (OSError, ValueError, KeyError) as error:
        parser.exit(1, f'Glass audit incomplete: {error}\n')
    print(f"{report['sameSceneFrames']}/208 paired scene signatures; report: {args.output}")
