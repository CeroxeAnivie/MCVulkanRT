"""Build and decode a bounded, overflow-checked photon trace for grass captures."""
import hashlib
import io
import json
import struct
import subprocess
import zipfile
from pathlib import Path

import numpy as np

NATIVE = 'META-INF/native/windows-x86_64/'
DIRECT = 'bin/AdapterShaders/app/ProcessingPasses/RtrSingleGroupLighting.bin'
ENTRY = 'RtrSingleGroupLighting.hlsl'
KEY = b'RTR_ANALYTIC_LIGHTS=1 RTR_LIGHT_GROUP_CAPACITY=1 RTR_MAX_COMPOSITION=2 RTR_WORK_STATISTICS=0'
TRACE_CELL_CAPACITY = 4096
EVENTS = {1:'pixel', 2:'camera_direction', 3:'receiver_ids', 4:'receiver_position', 5:'normal',
          17:'light', 18:'incoming', 19:'origin', 20:'direction', 21:'candidate_hit', 23:'coverage',
          24:'accepted_material', 27:'visibility', 28:'lighting', 50:'center_partial_grass_coverage',
          51:'subdivide_upper_range', 52:'child_index_visibility_unresolved', 53:'child_result',
          54:'source_support_mode_extent', 62:'texel_xy_alpha', 63:'alpha_cutoff_pass',
           64:'footprint_low_xy_span', 65:'footprint_high_xy_resolved', 66:'texel_fraction_xy_point_mask',
           67:'interior_minimum_alpha_cutoff', 68:'alpha_low_x_y', 69:'alpha_high_cutoff',
           70:'strip_alpha', 71:'strip_area_weights', 72:'area_16x16', 73:'area_32x32',
           74:'material_uv_policy',75:'material_texture_domain_cutoff',76:'opacity_factors',
           77:'opacity_result_source_masked',78:'candidate_geometry_barycentrics',
           79:'candidate_order_frontface_type',80:'shadow_sample_index_filter_flags',
           81:'shadow_ray_range',82:'shadow_query_status_partial_coverage',
           83:'shadow_center_visibility',84:'local_lighting',85:'dynamic_lighting',86:'receiver_baseline_state',
           87:'gain_before_output_clamp',88:'directional_visibility_sky_block',89:'receiver_visibility_fog_weight',
           55:'receiver_candidate_ids',56:'receiver_candidate_bary_frontface',57:'receiver_candidate_order_role_range',
           58:'receiver_committed_instance_geometry',59:'receiver_committed_primitive_t_bary',
           110:'candidate_vertex0_local_bits_0',111:'candidate_vertex0_local_bits_1',112:'candidate_vertex0_local_bits_2',113:'candidate_vertex0_local_bits_3',
           114:'candidate_vertex1_local_bits_0',115:'candidate_vertex1_local_bits_1',116:'candidate_vertex1_local_bits_2',117:'candidate_vertex1_local_bits_3',
           118:'candidate_vertex2_local_bits_0',119:'candidate_vertex2_local_bits_1',120:'candidate_vertex2_local_bits_2',121:'candidate_vertex2_local_bits_3',
           93:'candidate_vertex0_world',94:'candidate_vertex1_world',95:'candidate_vertex2_world',
           105:'candidate_vertex0_uv',106:'candidate_vertex1_uv',107:'candidate_vertex2_uv',
           102:'instance_transform_row0',103:'instance_transform_row1',104:'instance_transform_row2',108:'instance_transform_translation',
           122:'geometry_index_buffers',123:'geometry_position_offset_bytes_0_2',
           124:'geometry_position_offset_byte3_index_offset_bytes_0_1',125:'geometry_index_offset_bytes_2_3_numIndices',
           126:'geometry_triangle_vertex_indices',99:'direct_gain'}


def shader_variant(container, replacement=None):
    if not container.startswith(b'NVSP'):
        raise ValueError('Expected a direct-light shader permutation container')
    pos = 4
    result = bytearray(container[:pos])
    matches = []
    while pos < len(container):
        nk, nv = struct.unpack_from('<II', container, pos)
        pos += 8
        key, blob = container[pos:pos+nk], container[pos+nk:pos+nk+nv]
        pos += nk + nv
        if key == KEY:
            matches.append(blob)
            if replacement is not None:
                blob = replacement
        result.extend(struct.pack('<II', len(key), len(blob)) + key + blob)
    if pos != len(container) or len(matches) != 1:
        raise ValueError('Direct-light permutation missing, duplicated or truncated')
    return matches[0] if replacement is None else bytes(result)


def photon_variant(container, pixel, window, area_reference, grid=(854,498), capacity=TRACE_CELL_CAPACITY):
    if not container.startswith(b'NVSP'):
        raise ValueError('Expected a direct-light shader permutation container')
    expected=set(KEY.decode().split()) | {f'RTR_PHOTON_X={pixel[0]}',f'RTR_PHOTON_Y={pixel[1]}',
        f'RTR_PHOTON_WIDTH={window[0]}',f'RTR_PHOTON_HEIGHT={window[1]}',
        f'RTR_PHOTON_TRACE_WIDTH={grid[0]}',f'RTR_PHOTON_GRID_WIDTH={grid[0]}',f'RTR_PHOTON_GRID_HEIGHT={grid[1]}',
        f'RTR_PHOTON_CELL_CAPACITY={capacity}'}
    if area_reference: expected.add('RTR_PHOTON_AREA_REFERENCE=1')
    pos=4;matches=[]
    while pos<len(container):
        nk,nv=struct.unpack_from('<II',container,pos);pos+=8
        key=container[pos:pos+nk].decode('ascii');blob=container[pos+nk:pos+nk+nv];pos+=nk+nv
        macros=set(key.split())
        if expected.issubset(macros):matches.append(blob)
    if pos!=len(container) or len(matches)!=1:
        raise ValueError(f'Expected one instrumented photon permutation, found {len(matches)}')
    return matches[0]


def build_probe(api, base, work, pixel, window=(1,1), area_reference=False, grid=(854,498), runtime_file=None, capacity=TRACE_CELL_CAPACITY, reference_local=False):
    x, y = pixel
    w,h = window
    if not (1 <= w*h <= 32 and min(w,h)>0 and 0 <= x <= grid[0]-w and y <= grid[1]-h and capacity>=3 and y*grid[0]>=w*h*capacity):
        raise ValueError(f'Choose a {grid[0]}×{grid[1]} shadow pixel outside the event reservation')
    work.mkdir(parents=True)
    src = api/'renderer-rtxpt-adapter/src/main/cpp'
    sdk = api/'build/upstream-rtxpt/source'
    includes = [src] + [sdk/p for p in ('Rtxpt/Shaders', 'Rtxpt/ProcessingPasses', 'Rtxpt', 'External/Donut/include', 'External/Nrd/Shaders', 'External/Rtxdi/Include', 'External')]
    command = [api/'build/toolchain/dxc-1.10.2611/bin/x64/dxc.exe', '-T', 'cs_6_9', '-E', 'main', '-HV', '2021', '-Zpr', '-Qstrip_debug', '-D', 'TARGET_D3D12', '-D', 'ENABLE_DEBUG_PRINT']
    for include in includes:
        command.extend(['-I', include])
    for define in KEY.decode().split():
        command.extend(['-D', define])

    def make_container(name, photon):
        config=work/(name+'.cfg')
        options=' -T cs -E main -o app/ProcessingPasses -D RTR_LIGHT_GROUP_CAPACITY=1 '
        options+='-D RTR_ANALYTIC_LIGHTS=1 -D RTR_WORK_STATISTICS=0 -D RTR_MAX_COMPOSITION=2'
        if photon:
            options+=f' -D RTR_PHOTON_X={x} -D RTR_PHOTON_Y={y} -D RTR_PHOTON_WIDTH={w} -D RTR_PHOTON_HEIGHT={h}'
            options+=f' -D RTR_PHOTON_TRACE_WIDTH={grid[0]} -D RTR_PHOTON_GRID_WIDTH={grid[0]} -D RTR_PHOTON_GRID_HEIGHT={grid[1]}'
            options+=f' -D RTR_PHOTON_CELL_CAPACITY={capacity}'
            if area_reference: options+=' -D RTR_PHOTON_AREA_REFERENCE=1'
            if reference_local: options+=' -D RTR_PHOTON_REFERENCE_LOCAL=1'
        config.write_text('"'+str((src/ENTRY).resolve()).replace('\\','/')+'"'+options+'\n',encoding='utf-8')
        args=[api/'build/upstream-rtxpt/source/bin/ShaderMake.exe','--config',config,
              '--out',work/name,'--platform','DXIL','--binaryBlob','--outputExt','.bin',
              '--compiler',api/'build/toolchain/dxc-1.10.2611/bin/x64/dxc.exe',
              '--shaderModel','6_9','--compilerOptions=-Qstrip_debug','--hlsl2021','--matrixRowMajor',
              '--jobs','1','--retryCount','0','--project','AdapterShaders','-D','TARGET_D3D12','-D','ENABLE_DEBUG_PRINT']
        for include in includes: args.extend(['-I',include])
        subprocess.run([str(v) for v in args],check=True,cwd=src)
        return (work/name/'app/ProcessingPasses'/Path(DIRECT).name).read_bytes()
    runtime_file=runtime_file or (api/'build/upstream-rtxpt/runtime/rtxpt_v.1.9.0_binaries'/DIRECT)
    if not runtime_file.is_file(): raise FileNotFoundError(f'Active runtime shader is missing: {runtime_file}')
    packed=runtime_file.read_bytes()
    if runtime_file.name!=Path(DIRECT).name: raise ValueError(f'Wrong shader target: {runtime_file}')
    shader_variant(packed)
    ordinary=make_container('ordinary',False)
    # The active source runtime can contain adapter changes newer than Maven
    # Local. We retain its NVSP container and replace only the selected KEY;
    # ordinary variants and all non-photon permutations remain byte-identical.
    ordinary_blob=shader_variant(ordinary)
    if not ordinary_blob:
        raise ValueError('Selected source produced an empty ordinary permutation.')
    trace=make_container('photon',True)
    trace_blob=photon_variant(trace,(x,y),(w,h),area_reference,grid,capacity)
    if trace_blob == shader_variant(ordinary):
        raise ValueError('Selected source did not compile photon instrumentation for the requested pixel.')
    runtime_file.write_bytes(shader_variant(packed,trace_blob))
    if shader_variant(runtime_file.read_bytes())!=trace_blob: raise ValueError('Probe installation failed')
    return runtime_file,packed


def decode(folder, pixel, window=(1,1), frames=7, plane_extent=(854,498)):
    x,y = pixel
    captured = []
    for i in range(frames):
        path = folder/'game/world-stages'/f'frame-{i}'/'01a-direct-gain.f32'
        with path.open('rb') as stream:
            width,height,channels = struct.unpack('<3i',stream.read(12))
        if (width,height,channels)!=(*plane_extent,4) or path.stat().st_size!=12+width*height*channels*4:
            raise ValueError(f'Invalid direct-light plane in {path}')
        plane = np.memmap(path,'<f4','r',12,(height,width,channels))
        cells = []
        for dy in range(window[1]):
            for dx in range(window[0]):
                cx,cy=x+dx,y+dy
                cell=dy*window[0]+dx
                first=cell*TRACE_CELL_CAPACITY
                row=plane.reshape(-1,4)[first:first+TRACE_CELL_CAPACITY]
                ends=np.flatnonzero(row[:,3]==99)
                overflow=np.flatnonzero(row[:ends[0]+1,3]==98) if len(ends) else []
                if list(row[0])!=[cx,cy,1,1] or not len(ends):
                    raise ValueError(f'Frame {i} incomplete trace at {(cx,cy)}')
                if len(overflow):
                    marker=row[overflow[0]].tolist()
                    raise ValueError(f'Frame {i} trace overflow at {(cx,cy)}: dropped={marker[0]} next_event={marker[1]}')
                gain_matches_plane=bool(np.array_equal(row[ends[0],:3],plane[cy,cx,:3]))
                if not gain_matches_plane: raise ValueError(f'Frame {i} direct gain mismatch at {(cx,cy)}')
                cells.append({'cell':[cx,cy], 'gainMatchesDirectPlane':gain_matches_plane,
                    'directPlane':plane[cy,cx,:3].tolist(),
                    'events':[{'event':EVENTS.get(int(v[3]),int(v[3])),'value':v[:3].tolist()} for v in row[:ends[0]+1]]})
        captured.append({'frame':i,'events':cells[0]['events']} if len(cells)==1 else {'frame':i,'cells':cells})
    out = folder/'photon-events.json'
    out.write_text(json.dumps({'pixel':pixel,'frames':captured},indent=2)+'\n',encoding='utf-8')
    return out
