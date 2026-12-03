"""Shared Gradle verification plan and report export for local and CI builds."""
from pathlib import Path
import shutil
import json


def verification_phases(root, low_memory=False):
    """The same checks apply to source tags; optional tasks follow their build contract."""
    runtime = ':app:writeRuntimeDependencies'
    build = (Path(root) / 'app/build.gradle').read_text()
    assembly = [':app:assembleDebug', ':app:assembleDebugAndroidTest']
    if 'writeRuntimeDependencies' in build:
        assembly.append(runtime)
    lint_heap = 768 if low_memory else 1024
    return [
        (512, [':app:compileDebugUnitTestJavaWithJavac', ':app:compileDebugAndroidTestJavaWithJavac']),
        (384, [':app:testDebugUnitTest']),
        (512, [':app:compileReleaseJavaWithJavac']),
        (lint_heap, [':app:lintDebug']),
        (lint_heap, [':app:lintRelease']),
        (lint_heap, assembly),
    ]


def jvm_options(memory, low_memory=False):
    value = f'-Xmx{memory}m -XX:+UseSerialGC -XX:ActiveProcessorCount={1 if low_memory else 2}'
    if low_memory and memory >= 640:
        value += ' -XX:NewRatio=8 -XX:MaxMetaspaceSize=320m -XX:ReservedCodeCacheSize=64m -XX:MaxDirectMemorySize=64m'
    return value


def collect_reports(root, version):
    root = Path(root)
    target = root / 'artifacts/reports' / version
    target.mkdir(parents=True, exist_ok=True)
    results = root / 'app/build/test-results/testDebugUnitTest'
    for report in results.glob('TEST-*.xml'):
        shutil.copy2(report, target / report.name)
    for name in ['lint-results-debug.xml', 'lint-results-release.xml', 'runtime-dependencies.txt']:
        report = root / 'app/build/reports' / name
        if report.is_file():
            shutil.copy2(report, target / name)
    return target


def export_qa(root, version):
    root = Path(root)
    metadata = json.loads((root / 'app/build/outputs/apk/debug/output-metadata.json').read_text())
    category = 'qa' if metadata['applicationId'].endswith('.qa') else 'debug'
    target = root / 'artifacts' / category / version
    target.mkdir(parents=True, exist_ok=True)
    for relative in ['debug/app-debug.apk', 'androidTest/debug/app-debug-androidTest.apk']:
        source = root / 'app/build/outputs/apk' / relative
        if source.is_file():
            shutil.copy2(source, target / source.name)
    return target
