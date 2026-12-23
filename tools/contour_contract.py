"""Adapt the two mismatched 8.0.0 contour consumers at player packaging time."""
import argparse
import ctypes as c
import hashlib
import os
from pathlib import Path
import re
import subprocess
import uuid
import zipfile


# These producers write signed distance and an unpacked world normal, even
# with DIRECT_SHADOW_CONTOURS. Only the corresponding consumer may be adapted.
PAIRS = {
    'ApertureContour': ('d95f41b4ff416fe44a20ff284dd7a8b10f00a8f3845a2966180d45b0569170ed',
                        'ApertureLighting', '6244265e9bd31c4ab3c976bb5baacfad22cf5041d598b6a0dea7611ef7775970'),
    'SingleGroupPenumbra': ('72cade10ac2d3c979b9a9b08d6740eb42a12a0d184efdba1c566e44784dd4944',
                            'SingleGroupLighting', '827610c7589b21ecb9244d75e811e9138b82d4b3c6097fe62af8997abde3bb4e'),
}


def signed_distance(text):
    # Only the four halo loads use this flag. Leave owner classification,
    # local sources, alpha coverage, and all original ray queries intact.
    pattern = r'(?m)^(  %(\d+) = and i32 %\d+, )256\n  %(\d+) = icmp ne i32 %\2, 0$'
    candidates = [m for m in re.finditer(pattern, text)
                  if len(re.findall(r' = and i1 %' + m[3] + r', %\d+', text)) == 4]
    if len(candidates) != 1:
        raise ValueError('Expected exactly one four-load packed evidence decoder')
    m = candidates[0]
    if len(re.findall(r'%' + m[3] + r'\b', text)) != 5:
        raise ValueError('Decoder predicate also controls unrelated work')
    pos = m.end(1)
    return text[:pos] + '0' + text[pos+3:]


def assemble(tool, text):
    # DXC exposes its assembly and validation entry points through COM only.
    ptr, uint, status = c.c_void_p, c.c_uint32, c.c_int32
    dll = c.WinDLL(str(tool / 'dxcompiler.dll'))

    def check(hr):
        if hr < 0:
            raise RuntimeError(f'DXC HRESULT {hr & 0xffffffff:#x}')

    def create(cls, iid):
        obj = ptr()
        check(dll.DxcCreateInstance(uuid.UUID(cls).bytes_le, uuid.UUID(iid).bytes_le, c.byref(obj)))
        return obj

    def call(obj, slot, *args):
        address = c.cast(obj, c.POINTER(c.POINTER(ptr)))[0][slot]
        fn = c.WINFUNCTYPE(status, ptr, *(t for t, _ in args))(address)
        check(fn(obj, *(v for _, v in args)))

    def result(operation):
        code = status()
        call(operation, 3, (ptr, c.byref(code)))
        check(code.value)
        blob = ptr()
        call(operation, 4, (ptr, c.byref(blob)))
        return blob

    lib = create('6245d6af-66e0-48fd-80b4-4d271796748c', 'e5204dc7-d18c-4c3c-bdfb-851673980fe7')
    assembler = create('d728db68-f903-4f80-94cd-dccf76ec7151', '091f7a26-1c1f-4948-904b-e6e3a8a771d5')
    validator = create('8ca3e215-f728-4cf3-8cdd-88af917587a1', 'a6e82bd2-1fd7-4826-9811-2857e797f49a')
    data = text.encode('utf-8')
    source, operation, validation = ptr(), ptr(), ptr()
    call(lib, 7, (ptr, data), (uint, len(data)), (uint, 65001), (ptr, c.byref(source)))
    call(assembler, 3, (ptr, source), (ptr, c.byref(operation)))
    blob = result(operation)
    call(validator, 3, (ptr, blob), (uint, 1), (ptr, c.byref(validation)))
    result(validation)
    vt = c.cast(blob, c.POINTER(c.POINTER(ptr)))[0]
    return c.string_at(c.WINFUNCTYPE(ptr, ptr)(vt[3])(blob), c.WINFUNCTYPE(c.c_size_t, ptr)(vt[4])(blob))


def adapt(tool, name, src, dest):
    if src.resolve() == dest.resolve() or hashlib.sha256(src.read_bytes()).hexdigest() != PAIRS[name][0]:
        raise ValueError('Unexpected contour input or in-place output')

    def disassemble(path):
        text = subprocess.check_output([tool / 'dxc.exe', '-dumpbin', path]).decode('utf-8')
        return '\n'.join(line for line in text[text.index('target datalayout'):].splitlines() if line) + '\n'

    text = signed_distance(disassemble(src))
    with os.add_dll_directory(str(tool)):
        dest.write_bytes(assemble(tool, text))
    if disassemble(dest) != text:
        raise ValueError('Unexpected changes in the validated shader')


def prepare(tool, jar, work):
    work.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(jar) as archive, archive.open('META-INF/native/windows-x86_64/rtxpt-runtime.zip') as stream, zipfile.ZipFile(stream) as runtime:
        for name, (consumer, producer, expected) in PAIRS.items():
            key = 'bin/AdapterShaders/app/ProcessingPasses/Rtr'
            data = runtime.read(key + name + '.bin')
            target = work / ('Rtr' + name + '.bin')
            if hashlib.sha256(data).hexdigest() != consumer:
                target.write_bytes(data)
                continue
            if hashlib.sha256(runtime.read(key + producer + '.bin')).hexdigest() != expected:
                raise ValueError('Recheck the directional evidence contract for ' + producer)
            src = work / (name + '.dxil')
            src.write_bytes(data)
            adapt(tool, name, src, target)
            print(name, 'signed-distance evidence', hashlib.sha256(target.read_bytes()).hexdigest())


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('tool', type=Path)
    parser.add_argument('jar', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    prepare(args.tool.resolve(), args.jar, args.output)
