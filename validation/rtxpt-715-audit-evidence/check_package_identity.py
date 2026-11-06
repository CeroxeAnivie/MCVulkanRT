"""Read the completed MC package and stream-verify its audited renderer JARs."""
import hashlib
import json
import shutil
import tempfile
from datetime import datetime, timezone
from pathlib import Path, PureWindowsPath
import xml.etree.ElementTree as ET
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent


def digest(stream):
    value = hashlib.sha256()
    while chunk := stream.read(1024 * 1024):
        value.update(chunk)
    return value.hexdigest()


def file_digest(path):
    with path.open('rb') as stream:
        return digest(stream)


identity = json.loads((HERE / 'file-identity.json').read_text(encoding='utf-8-sig'))
package = ROOT / 'build/libs/mcvulkanrt-1.0.0.jar'
sources = ROOT / 'build/libs/mcvulkanrt-1.0.0-sources.jar'
log = (ROOT / 'build/api-715-audit/package.log').read_text(encoding='utf-8-sig')
assert 'BUILD SUCCESSFUL' in log and '> Task :verifyRendererRuntime' in log
assert not list(package.parent.glob('mcvulkanrt-1.0.0*.tmp'))
expected = {PureWindowsPath(row['path']).name: row
            for row in identity['checks'] if row['kind'] == 'maven-local' and PureWindowsPath(row['path']).name in {f'{m}-7.1.5.jar' for m in ('renderer-api','renderer-core','renderer-nvidia','renderer-rtxpt')}}
assert len(expected) == 4
result = {'createdUtc': datetime.now(timezone.utc).isoformat(), 'version': '7.1.5',
          'scope': 'Completed MC package; streaming SHA256; read-only audited API artifacts',
          'package': str(package), 'packageBytes': package.stat().st_size,
          'packageSha256': file_digest(package), 'sources': str(sources),
          'sourcesSha256': file_digest(sources), 'nestedChecks': []}
with zipfile.ZipFile(package) as archive:
    manifest = json.loads(archive.read('fabric.mod.json'))
    declared = {row['file'] for row in manifest.get('jars', [])}
    for name, source in expected.items():
        wanted = source['actual']
        original = Path(source['path'])
        assert file_digest(original) == wanted
        matches = [item for item in archive.namelist() if item.rsplit('/', 1)[-1] == name]
        assert len(matches) == 1, (name, matches)
        item = matches[0]
        assert item in declared, item
        with archive.open(item) as stream:
            actual = digest(stream)
        # Fabric Loom processIncludeJars adds fabric.mod.json to plain Maven JARs.
        # Verify every original entry; do not mistake metadata injection for an identical archive.
        with tempfile.SpooledTemporaryFile(max_size=8 * 1024 * 1024) as nested:
            with archive.open(item) as stream:
                shutil.copyfileobj(stream, nested, 1024 * 1024)
            nested.seek(0)
            with zipfile.ZipFile(nested) as included, zipfile.ZipFile(original) as maven:
                old_names = set(maven.namelist())
                new_names = set(included.namelist())
                assert old_names <= new_names, (item, old_names - new_names)
                added = sorted(new_names - old_names)
                assert set(added) <= {'fabric.mod.json'}, (item, added)
                for entry in old_names:
                    with maven.open(entry) as before, included.open(entry) as after:
                        assert digest(before) == digest(after), (item, entry)
                metadata = json.loads(included.read('fabric.mod.json'))
                assert metadata['version'] == '7.1.5', metadata
        result['nestedChecks'].append({'entry': item, 'mavenSha256': wanted,
                                      'includedSha256': actual, 'addedEntries': added,
                                      'originalEntriesVerified': len(old_names),
                                      'fabricVersion': metadata['version'],
                                      'declared': True, 'passed': True})
    properties = archive.read('mcvulkanrt-renderer.properties').decode('utf-8-sig')
    assert '7.1.5' in properties and '7.1.3' not in properties
    result['rendererProperties'] = properties
    result['modId'] = manifest['id']
    result['modVersion'] = manifest['version']
totals = dict(tests=0, failures=0, errors=0, skipped=0)
for xml in (ROOT / 'build/test-results/test').glob('TEST-*.xml'):
    suite = ET.parse(xml).getroot()
    for key in totals:
        totals[key] += int(suite.get(key, '0'))
assert totals['tests'] == 72 and totals['failures'] == totals['errors'] == 0, totals
result['cpuTests'] = totals
result['passed'] = True
(HERE / 'package-identity.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print(json.dumps(result, ensure_ascii=False, indent=2))
