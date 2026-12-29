"""Shared Gradle verification plan and report export for local and CI builds."""
from pathlib import Path
import shutil
import json
import build_info as bi


def verification_phases(root, low_memory=False):
    """The same checks apply to source tags; optional tasks follow their build contract."""
    if bi.bootstrap(root) is not None:
        info = bi.load(root)
        phases = []
        memory = 768 if low_memory else 1024
        for row in bi.variants(info, 'debug'):
            title = row['name'][0].upper() + row['name'][1:]
            compile_tests = [':app:compile' + title + 'UnitTestJavaWithJavac']
            if row['androidTestTask']:
                compile_tests.append(':app:compile' + title + 'AndroidTestJavaWithJavac')
            phases += [(memory, compile_tests)]
            if row['unitTestTask']:
                phases += [(384, [row['unitTestTask']])]
            phases += [(memory, [row['lintTask']])]
        for row in bi.variants(info, 'release'):
            phases += [(memory, row['compileTasks']), (memory, [row['lintTask']])]
        for row in bi.variants(info, 'debug'):
            tasks = [row['assembleTask']]
            if row['androidTestTask']:
                tasks.append(row['androidTestTask'])
            if info.get('runtimeDependenciesTask'):
                tasks.append(info['runtimeDependenciesTask'])
            phases += [(memory, tasks)]
        return phases
    runtime = ':app:writeRuntimeDependencies'
    build = bi.build_file(root).read_text()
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


def jvm_options(memory, low_memory=False, tasks=()):
    value = f'-Xmx{memory}m -XX:+UseSerialGC -XX:ActiveProcessorCount={1 if low_memory else 2}'
    compiling = any(str(task).rsplit(':', 1)[-1].startswith('compile') for task in tasks)
    # Compiler phases need the JVM's normal metadata and generated-code caches.
    if low_memory and memory >= 640 and not compiling:
        value += ' -XX:NewRatio=8 -XX:MaxMetaspaceSize=320m -XX:ReservedCodeCacheSize=64m -XX:MaxDirectMemorySize=64m'
    return value


def collect_reports(root, version, artifacts=None):
    root = Path(root)
    target = Path(artifacts or root / 'artifacts') / 'reports' / bi.bundle_name(version)
    target.mkdir(parents=True, exist_ok=True)
    results = root / 'app/build/test-results/testDebugUnitTest'
    for report in results.glob('TEST-*.xml'):
        shutil.copy2(report, target / report.name)
    for name in ['lint-results-debug.xml', 'lint-results-release.xml', 'runtime-dependencies.txt']:
        report = root / 'app/build/reports' / name
        if report.is_file():
            shutil.copy2(report, target / name)
    for module, directory in [('rars-java', 'rar-kernel'), ('zim-java', 'zim-kernel')]:
        if not (root / 'third_party' / module / 'src').is_dir():
            continue
        for name in ('result.json', 'stdout.txt', 'stderr.txt'):
            report = root / 'app/build/reports' / directory / name
            if report.is_file():
                (target / directory).mkdir(exist_ok=True)
                shutil.copy2(report, target / directory / name)
    return target


def export_qa(root, version, artifacts=None):
    root = Path(root)
    if bi.bootstrap(root) is not None:
        result = None
        for row in bi.variants(bi.load(root), 'debug'):
            directory = root / row['apkDirectory']
            metadata = json.loads((directory / 'output-metadata.json').read_text())
            category = 'qa' if metadata['applicationId'].endswith('.qa') else 'debug'
            result = Path(artifacts or root / 'artifacts') / category / bi.bundle_name(version)
            result.mkdir(parents=True, exist_ok=True)
            for element in metadata['elements']:
                shutil.copy2(directory / element['outputFile'], result / element['outputFile'])
            suffix = directory.relative_to(root / 'app/build/outputs/apk')
            test = root / 'app/build/outputs/apk/androidTest' / suffix
            if (test / 'output-metadata.json').is_file():
                for element in json.loads((test / 'output-metadata.json').read_text())['elements']:
                    shutil.copy2(test / element['outputFile'], result / element['outputFile'])
        return result
    metadata = json.loads((root / 'app/build/outputs/apk/debug/output-metadata.json').read_text())
    category = 'qa' if metadata['applicationId'].endswith('.qa') else 'debug'
    target = Path(artifacts or root / 'artifacts') / category / bi.bundle_name(version)
    target.mkdir(parents=True, exist_ok=True)
    for relative in ['debug/app-debug.apk', 'androidTest/debug/app-debug-androidTest.apk']:
        source = root / 'app/build/outputs/apk' / relative
        if source.is_file():
            shutil.copy2(source, target / source.name)
    return target
