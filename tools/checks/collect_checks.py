#!/usr/bin/env python3
"""Collect current evidence, keeping host, QA and release checks distinct."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from pathlib import Path
import datetime, hashlib, json, xml.etree.ElementTree as ET
from release_config import VERSION, VERSION_CODE, APPLICATION_ID, CHECKS
root = Path(__file__).resolve().parents[2]
out = root / CHECKS
suites = []
for path in sorted(out.glob('TEST-*.xml')):
    report = ET.parse(path).getroot()
    suite = {'suite': report.attrib['name']}
    suite.update({key: int(report.attrib.get(key, 0)) for key in ['tests','failures','errors','skipped']})
    assert not any(suite[key] for key in ['failures','errors','skipped']), suite
    suites.append(suite)
assert suites, 'No current unit receipts'
lint = {}
for variant in ['debug','release']:
    issues = ET.parse(out / f'lint-results-{variant}.xml').getroot().findall('issue')
    errors = [issue.attrib['id'] for issue in issues if issue.attrib['severity'] in ['Error','Fatal']]
    assert not errors, (variant, errors)
    lint[variant] = {'errors': 0, 'warnings': [issue.attrib['id'] for issue in issues if issue.attrib['severity'] == 'Warning']}
apk = json.loads((out / 'apk-verification.json').read_text())
assert (apk['versionName'], apk['versionCode']) == (VERSION, VERSION_CODE)
host = {}
for filename in ['reading-themes-host.json','zoom-layout-host.json','markdown-host.json','bookmarks-host.json','rtf-links-host.json']:
    path = out / filename
    if not path.exists(): continue
    data = json.loads(path.read_text())
    assert all(check['status'] == 'passed' for check in data['checks']), filename
    host[filename] = {'checks': len(data['checks']), 'sha256': hashlib.sha256(path.read_bytes()).hexdigest(), 'environment': data.get('environment', 'desktop Chromium')}
qa = []
for path in sorted(out.glob('qa-*.json')):
    data = json.loads(path.read_text())
    assert data['versionCode'] == VERSION_CODE and data['status'] == 'passed', path
    qa.append(data)
installation = out / 'device-install.json'
installed = json.loads(installation.read_text()) if installation.exists() else None
if installed:
    assert installed['versionCode'] == VERSION_CODE and installed['apkSha256'] == apk['sha256']
performance = out / 'performance-comparison.json'
summary = {
    'project': '404reader', 'applicationId': APPLICATION_ID, 'version': VERSION, 'versionCode': VERSION_CODE,
    'date': datetime.datetime.now(datetime.timezone.utc).isoformat(),
    'unitTests': sum(suite['tests'] for suite in suites), 'suites': suites, 'lint': lint,
    'apk': apk, 'architecture': {'language': 'Kotlin', 'ui': 'Jetpack Compose', 'pageRendering': 'Compose Canvas', 'database': 'reader-library.db', 'schema': 1},
    'desktopWebChecks': host, 'physicalQaSuites': qa,
    'releaseInstallation': installed or 'not_run_for_this_apk',
    'releasePerformance': json.loads(performance.read_text()) if performance.exists() else 'not_run',
    'evidenceBoundary': 'QA uses a separate package and bundled fixtures; its APK hashes are recorded. Release installation and measurements are separate evidence.'
}
for module, kind in [('rars-java', 'rar'), ('zim-java', 'zim')]:
    kernel = out / f'{kind}-kernel/result.json'
    if (root / 'third_party' / module / 'src').is_dir() and kernel.is_file():
        receipt = json.loads(kernel.read_text())
        result = {key: receipt[key] for key in ('passed', 'upstreamCommit', 'jvmHeapMiB', 'java')}
        for key in ('unzstdCommit', 'xzCommit'):
            if key in receipt:
                result[key] = receipt[key]
        result['receiptSha256'] = hashlib.sha256(kernel.read_bytes()).hexdigest()
        summary[kind + 'JavaKernel'] = result
(out / 'summary.json').write_text(json.dumps(summary, ensure_ascii=False, indent=2) + '\n')
(out / 'runtime-environment.txt').write_text(
    f'404reader {VERSION} ({VERSION_CODE})\n'
    f'Unit/Robolectric/Compose tests: {summary["unitTests"]} passed.\n'
    f'Lint debug/release: zero errors; warning IDs retained in summary.json.\n'
    f'Physical QA suites: {len(qa)}; details and exact viewer/test hashes in qa-*.json.\n'
    'QA evidence is separate from the signed release APK and release performance.\n'
    'Hardware video format/profile support depends on the Android device.\n'
    'Historical native-engine host reports are in versioned baseline archives.\n'
)
print(json.dumps({'tests': summary['unitTests'], 'lint': lint, 'qaSuites': len(qa), 'desktopWebChecks': host}, ensure_ascii=False))
