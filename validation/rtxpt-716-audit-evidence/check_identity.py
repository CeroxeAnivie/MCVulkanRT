"""Read-only audit of published 7.1.6; evidence is written only into the MC project."""
import hashlib
import json
import shutil
import subprocess
import zipfile
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
API = Path('<local-root>/code/APIs/RTRendererAPI')
MAVEN = Path('D:/.m2/repository/top/ceroxe/rt')
OUT = ROOT / 'build/api-716-audit'
OUT.mkdir(parents=True, exist_ok=True)
manifest_path = API / 'docs/quality/data/resource-architecture-716-release.json'
manifest = json.loads(manifest_path.read_text(encoding='utf-8-sig'))
assert manifest['version'] == '7.1.6'
checks = []

for name, expected in manifest['finalProductionSourceSha256'].items():
    path = API / name
    actual = hashlib.sha256(path.read_bytes()).hexdigest()
    checks.append(dict(kind='production-source', path=name, expected=expected,
                       actual=actual, passed=actual == expected))

with zipfile.ZipFile(MAVEN / 'renderer-api/7.1.5/renderer-api-7.1.5.jar') as before, \
        zipfile.ZipFile(MAVEN / 'renderer-api/7.1.6/renderer-api-7.1.6.jar') as after:
    old_classes = {n for n in before.namelist() if n.endswith('.class')}
    new_classes = {n for n in after.namelist() if n.endswith('.class')}
    checks.append(dict(kind='public-api-class-identity', compared=len(old_classes),
                       passed=old_classes == new_classes and all(before.read(n) == after.read(n) for n in old_classes)))

def digest(stream):
    return hashlib.file_digest(stream, 'sha256').hexdigest()

for artifact in manifest['artifacts']:
    path = MAVEN / artifact['module'] / '7.1.6' / artifact['file']
    with path.open('rb') as stream:
        actual = digest(stream)
    checks.append(dict(kind='maven-local', path=str(path), expected=artifact['sha256'], actual=actual,
                       passed=actual == artifact['sha256'] and path.stat().st_size == artifact['bytes']))
    if artifact['file'].endswith('-sources.jar'):
        compared = 0
        with zipfile.ZipFile(path) as archive:
            for entry in archive.infolist():
                if not entry.filename.endswith('.java'):
                    continue
                source = API / artifact['module'] / 'src/main/java' / entry.filename
                published = archive.read(entry).decode('utf-8-sig').replace('\r\n', '\n')
                current = source.read_text(encoding='utf-8-sig').replace('\r\n', '\n')
                assert published == current, source
                compared += 1
        checks.append(dict(kind='published-java-sources', module=artifact['module'], compared=compared, passed=True))

runtime = OUT / 'identity-runtime.zip'
assert not runtime.exists(), 'Do not overwrite an earlier extracted audit runtime'
try:
    with zipfile.ZipFile(MAVEN / 'renderer-rtxpt/7.1.6/renderer-rtxpt-7.1.6.jar') as jar:
        with jar.open('META-INF/native/windows-x86_64/rtxpt-runtime.zip') as source, runtime.open('xb') as target:
            shutil.copyfileobj(source, target, 1024 * 1024)
    with runtime.open('rb') as stream:
        actual = digest(stream)
    checks.append(dict(kind='runtime-zip', expected=manifest['runtimeZipSha256'], actual=actual,
                       passed=actual == manifest['runtimeZipSha256']))
    with zipfile.ZipFile(runtime) as archive:
        for name, expected in manifest['packagedRuntimeFilesSha256'].items():
            with archive.open(name) as stream:
                actual = digest(stream)
            checks.append(dict(kind='runtime-file', path=name, expected=expected, actual=actual, passed=actual == expected))
        checks.append(dict(kind='removed-experiments', passed=not any('Concurrent' in name or 'PackedOrder' in name for name in archive.namelist())))
finally:
    if runtime.exists():
        runtime.unlink()

result = dict(version='7.1.6', createdUtc=datetime.now(timezone.utc).isoformat(),
              apiHead=subprocess.check_output(['git','-C',str(API),'rev-parse','HEAD'],text=True).strip(),
              apiStatus=subprocess.check_output(['git','-C',str(API),'status','--short'],text=True).strip(),
              manifestSha256=hashlib.sha256(manifest_path.read_bytes()).hexdigest(),
              checks=checks, passed=all(check['passed'] for check in checks),
              publisherFinalPerformanceWindows=manifest['performancePassed'],
              finalNative=manifest['packagedRuntimeFilesSha256']['rtrenderer_rtxpt.dll'])
(Path(__file__).parent / 'file-identity.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print(json.dumps({k:v for k,v in result.items() if k!='checks'}, ensure_ascii=False, indent=2))
print('Identity checks:',len(checks))
assert result['passed'], 'Release identity mismatch'
