"""Read-only API/Maven audit; write evidence only into the MC project."""
import hashlib
import json
import shutil
import zipfile
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
API = Path('<local-root>/code/APIs/RTRendererAPI')
MAVEN = Path('D:/.m2/repository/top/ceroxe/rt')
OUT = ROOT / 'build/api-714-audit'
OUT.mkdir(parents=True, exist_ok=True)
manifest_path = API / 'docs/quality/data/high-framerate-release.json'
manifest = json.loads(manifest_path.read_text(encoding='utf-8-sig'))
assert manifest['version'] == '7.1.4'
checks = []

def digest(stream):
    return hashlib.file_digest(stream, 'sha256').hexdigest()

for artifact in manifest['finalPackaging']['artifacts']:
    module = artifact['module']
    path = MAVEN / module / '7.1.4' / artifact['file']
    with path.open('rb') as stream:
        actual = digest(stream)
    checks.append(dict(kind='maven-local', path=str(path), expected=artifact['sha256'], actual=actual,
                       passed=actual == artifact['sha256'] and path.stat().st_size == artifact['bytes']))
    sources = path.with_name(f'{module}-7.1.4-sources.jar')
    compared = 0
    with zipfile.ZipFile(sources) as archive:
        for entry in archive.infolist():
            if not entry.filename.endswith('.java'):
                continue
            source = API / module / 'src/main/java' / entry.filename
            assert source.is_file(), source
            published = archive.read(entry).decode('utf-8-sig').replace(chr(13) + chr(10), chr(10))
            current = source.read_text(encoding='utf-8-sig').replace(chr(13) + chr(10), chr(10))
            assert published == current, source
            compared += 1
    checks.append(dict(kind='published-java-sources', module=module, compared=compared, passed=True))

runtime = OUT / 'identity-runtime.zip'
assert not runtime.exists(), 'Do not overwrite an earlier audit runtime'
try:
    with zipfile.ZipFile(MAVEN / 'renderer-rtxpt/7.1.4/renderer-rtxpt-7.1.4.jar') as jar:
        entry = jar.getinfo('META-INF/native/windows-x86_64/rtxpt-runtime.zip')
        with jar.open(entry) as source, runtime.open('xb') as target:
            shutil.copyfileobj(source, target, 1024 * 1024)
    with runtime.open('rb') as stream:
        actual = digest(stream)
    checks.append(dict(kind='runtime-zip', expected=manifest['finalPackaging']['runtimeZipSha256'], actual=actual,
                       passed=actual == manifest['finalPackaging']['runtimeZipSha256']))
    with zipfile.ZipFile(runtime) as archive:
        for name, expected in manifest['finalPackaging']['runtimeFilesSha256'].items():
            with archive.open(name) as stream:
                actual = digest(stream)
            checks.append(dict(kind='runtime-file', path=name, expected=expected, actual=actual, passed=actual == expected))
        names = archive.namelist()
        checks.append(dict(kind='removed-experiments',
                           passed=not any('Concurrent' in name or 'PackedOrder' in name for name in names)))
finally:
    if runtime.exists():
        runtime.unlink()

result = dict(version='7.1.4', createdUtc=datetime.now(timezone.utc).isoformat(),
              scope='Independent source and published artifact audit; API and Maven Local remain read-only.',
              checks=checks, passed=all(check['passed'] for check in checks),
              performanceEvidenceIsFinalBinaryRun=False,
              performanceNative=manifest['performanceEvidence']['measuredRuntime']['native'],
              finalNative=manifest['finalPackaging']['runtimeFilesSha256']['rtrenderer_rtxpt.dll'])
(Path(__file__).parent / 'file-identity.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + chr(10), encoding='utf-8')
print(json.dumps(result, ensure_ascii=False, indent=2))
assert result['passed'], 'Release identity mismatch'
