"""Build an isolated grass acceptance renderer from a verified player JAR and two compiled shaders."""
import argparse
import hashlib
from pathlib import Path
import shutil
import tempfile
from zipfile import ZipFile

PREFIX = 'META-INF/native/windows-x86_64/'
ARCHIVE = 'rtxpt-runtime.zip'
MANIFEST = 'rtxpt-runtime.files.sha256'
DIGEST = 'rtxpt-runtime.sha256'
SHADERS = {'bin/AdapterShaders/app/ProcessingPasses/' + n + '.bin'
           for n in ('RtrSunPenumbra', 'RtrApertureContour')}
BASE_RUNTIME = '06d3f0052ec3b5c10cf3dbb090f21b41a82bf58a650c98be0879df757359db20'


def package(base, shader_root, destination):
    root = Path(__file__).resolve().parents[1] / 'build/acceptance'
    if not destination.resolve().is_relative_to(root) or destination.exists():
        raise ValueError('Use a fresh output directory under build/acceptance')
    replacements = {name: (shader_root / name).read_bytes() for name in SHADERS}
    if not all(blob.startswith(b'DXBC') for blob in replacements.values()):
        raise ValueError('Expected two single-entry DXIL containers')
    destination.mkdir(parents=True)
    with tempfile.TemporaryDirectory(dir=destination) as temp, ZipFile(base) as jar:
        tmp = Path(temp)
        with jar.open(PREFIX + ARCHIVE) as stream:
            if hashlib.file_digest(stream, 'sha256').hexdigest() != BASE_RUNTIME:
                raise ValueError('Base runtime does not match the captured F3 control')
        expected = {line.split('  ', 1)[1]: line[:64] for line in jar.read(PREFIX + MANIFEST).decode('ascii').splitlines()}
        actual = {}
        with jar.open(PREFIX + ARCHIVE) as stream, ZipFile(stream) as source, ZipFile(tmp / ARCHIVE, 'x') as out:
            for info in source.infolist():
                name = info.filename
                data = source.read(info)
                if not info.is_dir():
                    if name in actual or hashlib.sha256(data).hexdigest() != expected[name]:
                        raise ValueError(f'Invalid source file: {name}')
                    data = replacements.get(name, data)
                    actual[name] = hashlib.sha256(data).hexdigest()
                out.writestr(info, data)
        if expected.keys() != actual.keys() or {n for n in actual if actual[n] != expected[n]} != SHADERS:
            raise ValueError('Expected exactly two changed payloads')
        with (tmp / ARCHIVE).open('rb') as f:
            digest = hashlib.file_digest(f, 'sha256').hexdigest()
        with ZipFile(tmp / base.name, 'x') as out:
            for info in jar.infolist():
                if info.filename == PREFIX + ARCHIVE:
                    with out.open(info, 'w') as writer, (tmp / ARCHIVE).open('rb') as reader:
                        shutil.copyfileobj(reader, writer)
                elif info.filename == PREFIX + MANIFEST:
                    out.writestr(info, ''.join(sorted(f'{h}  {n}\n' for n, h in actual.items())).encode('ascii'))
                elif info.filename == PREFIX + DIGEST:
                    out.writestr(info, (digest + '\n').encode('ascii'))
                else:
                    out.writestr(info, jar.read(info))
        (tmp / base.name).rename(destination / base.name)
    print(f'{destination / base.name}: runtime={digest}, verified={len(actual)}, changed=2')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('base', 'shader_root', 'destination'):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    package(args.base, args.shader_root, args.destination)
