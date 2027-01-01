#!/usr/bin/env python3
"""Package buildable sources independently of local reports and signing inputs."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent / 'lib'))
import argparse
import hashlib
import json
from pathlib import Path
import os
import subprocess
from datetime import datetime, timezone
import zipfile

from release_config import STEM, VERSION
from build_info import build_file
from zim_package import KERNEL_CLASSES, SAMPLE_HEADERS, SAMPLE_NAME

ROOT = Path(__file__).resolve().parents[1]
SOURCE_FILES = (
    '.gitignore', 'README.md', 'README_RU.md', 'LICENSE', 'NOTICE', 'build.gradle', 'settings.gradle', 'build.gradle.kts', 'settings.gradle.kts',
    'gradle.properties', 'gradlew', 'gradlew.bat', 'app/build.gradle', 'app/build.gradle.kts',
)
SOURCE_DIRS = (
    '.github/workflows', '.github/actions', 'gradle', 'app/src', 'third_party',
    'art', 'docs', 'testdata', 'tools', 'fastlane',
)
LOCAL_PARTS = {
    '.git', '.agents', '.codex', '.claude', '.cursor', '.gemini',
    '.opencode', '.cache', '.gradle', '.kotlin', '.signing', '__pycache__',
}
AGENT_FILES = {'AGENTS.md', 'CLAUDE.md', 'CODEX.md', 'GEMINI.md', 'SKILL.md'}


def include_source(path):
    parts = path.parts
    if parts and parts[0] == 'local':
        return False
    if LOCAL_PARTS.intersection(parts) or path.name in AGENT_FILES:
        return False
    if SAMPLE_NAME.search(path.name):
        return False
    if path.suffix in {'.pyc', '.pyo', '.log', '.jks', '.keystore', '.p12'}:
        return False
    if path.name == 'local.properties' or path.name == '.env' or path.name.startswith('.env.'):
        return False
    if path.as_posix() in {'art/pdf-host-preview.png', 'docs/MIGRATION_JOURNAL_RU.md'}:
        return False
    if parts[0] == 'third_party':
        if '.github' in parts or path.name == '.travis.yml':
            return False
        if path.is_relative_to('third_party/libtiff/doc/html-prebuilt'):
            return False
    return True


def source_paths(root):
    candidates = {root / name for name in SOURCE_FILES if (root / name).is_file()}
    for name in SOURCE_DIRS:
        candidates.update(path for path in (root / name).rglob('*') if path.is_file())
    return sorted(path for path in candidates if include_source(path.relative_to(root)))



def archive_date(root):
    """Use source time; standalone exports can set SOURCE_DATE_EPOCH explicitly."""
    epoch = os.environ.get('SOURCE_DATE_EPOCH')
    if epoch is None:
        try:
            top = subprocess.check_output(
                ['git', '-C', str(root), 'rev-parse', '--show-toplevel'],
                stderr=subprocess.DEVNULL, text=True).strip()
            if Path(top).resolve() != root.resolve():
                raise ValueError('Not the source checkout')
            epoch = subprocess.check_output(
                ['git', '-C', str(root), 'log', '-1', '--format=%ct'], text=True).strip()
        except (OSError, ValueError, subprocess.CalledProcessError):
            epoch = '315532800'  # ZIP epoch for an export without Git metadata.
    return datetime.fromtimestamp(max(315532800, int(epoch)), timezone.utc).timetuple()[:6]

def create_archive(root, archive):
    paths = source_paths(root)
    inventory = []
    archive.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(archive, 'w', compression=zipfile.ZIP_DEFLATED, compresslevel=9) as output:
        for path in paths:
            data = path.read_bytes()
            relative = path.relative_to(root).as_posix()
            mode = path.stat().st_mode & 0o777
            info = zipfile.ZipInfo(STEM + '/' + relative, date_time=archive_date(root))
            info.create_system = 3
            info.external_attr = (0o100000 | mode) << 16
            info.compress_type = zipfile.ZIP_DEFLATED
            output.writestr(info, data)
            inventory.append({'path': relative, 'sha256': hashlib.sha256(data).hexdigest(), 'mode': mode})
        manifest = json.dumps({'project': STEM, 'files': inventory}, ensure_ascii=False, indent=2) + '\n'
        info = zipfile.ZipInfo(STEM + '/SOURCE_MANIFEST.json', date_time=archive_date(root))
        info.create_system = 3
        info.external_attr = 0o100644 << 16
        info.compress_type = zipfile.ZIP_DEFLATED
        output.writestr(info, manifest.encode('utf-8'))
    verify_archive(archive)
    return len(paths)


def verify_archive(archive):
    with zipfile.ZipFile(archive) as source:
        if source.testzip() is not None:
            raise ValueError('Damaged source archive')
        manifest = json.loads(source.read(STEM + '/SOURCE_MANIFEST.json'))
        expected = {STEM + '/SOURCE_MANIFEST.json'}
        for entry in manifest['files']:
            name = STEM + '/' + entry['path']
            expected.add(name)
            data = source.read(name)
            if SAMPLE_NAME.search(name) or data.startswith(SAMPLE_HEADERS):
                raise ValueError('ZIM or Glass data in source archive: ' + entry['path'])
            if hashlib.sha256(data).hexdigest() != entry['sha256']:
                raise ValueError('Source checksum mismatch: ' + entry['path'])
        if set(source.namelist()) != expected:
            raise ValueError('Source archive contains files outside its manifest')
        application_notice = STEM + '/app/src/main/assets/NOTICE_READER.txt'
        if application_notice in expected:
            legal_text = source.read(STEM + '/NOTICE') + b'\n' + source.read(STEM + '/LICENSE')
            if source.read(application_notice) != legal_text:
                raise ValueError('Application license notice differs from LICENSE/NOTICE')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output-dir', type=Path, default=ROOT / 'artifacts' / VERSION)
    args = parser.parse_args()
    out = args.output_dir.resolve()
    required = [
        'README.md', 'README_RU.md', 'LICENSE', 'NOTICE', 'app/src/main/assets/NOTICE_READER.txt',
        'docs/ARCHITECTURE_RU.md', build_file(ROOT).relative_to(ROOT).as_posix(),
        'app/src/main/AndroidManifest.xml', 'gradlew',
        'gradle/wrapper/gradle-wrapper.jar', 'tools/build_release.py',
        'tools/checks/verify_apk.py', 'tools/checks/check_rars_java.py', 'tools/checks/check_zim_java.py',
        'tools/checks/check_zim_package.py', 'tools/lib/zim_package.py', 'tools/lib/dex_info.py',
        'tools/lib/elf_info.py', 'tools/tests/test_zim_package.py',
        'app/src/main/assets/NOTICE_ZIM.txt', 'tools/package_sources.py',
        'app/src/main/kotlin/app/reader404/formats/ZimDocument.kt',
        'app/src/main/kotlin/app/reader404/formats/ZimCatalog.kt',
        'app/src/main/kotlin/app/reader404/formats/ZimSite.kt',
        'app/src/main/kotlin/app/reader404/ui/ZimReaderSession.kt',
        'app/src/main/kotlin/app/reader404/ui/ZimTitleDialog.kt',
        'app/src/main/kotlin/app/reader404/storage/SeekableSource.kt',
        'app/src/main/kotlin/app/reader404/storage/ZimFiles.kt',
        'app/src/test/kotlin/app/reader404/reader/ZimDocumentTest.kt',
        'app/src/sharedTest/java/app/reader404/fixtures/ZimFixture.java',
        'app/src/sharedTest/java/app/reader404/fixtures/GlassFixture.java',
        'app/src/test/kotlin/app/reader404/formats/ZimSiteTest.kt',
        'app/src/test/kotlin/app/reader404/ui/ZimReaderSessionTest.kt',
        'app/src/test/kotlin/app/reader404/ui/ZimTitleDialogTest.kt',
        'app/src/androidTest/java/app/reader404/ui/ZimAcceptance.kt',
        'app/src/androidTest/java/app/reader404/ui/ZimArchiveAcceptance.kt',
        'app/src/androidTest/java/app/reader404/ui/ZimSearchStress.kt',
        'tools/lib/android_environment.py', 'tools/env.sh',
    ]
    required += ['app/src/main/assets/ocr/' + profile + '/tessdata/' + language + '.traineddata'
                 for profile in ['fast', 'best'] for language in ['rus', 'eng']]
    required += [f'third_party/zim-java/src/app/reader404/formats/zim/{name}.java' for name in KERNEL_CLASSES]
    required += ['third_party/' + path for path in [
        'jchmlib/LICENSE', 'rars-java/LICENSE', 'rars-java/UPSTREAM.txt',
        'rars-java/upstream-manifest.json', 'rars-java/src/app/reader404/formats/rar/RarArchive.java',
        'rars-java/test/app/reader404/formats/rar/RarKernelTest.java', 'rars-java/testdata/provenance.json',
        'zim-java/LICENSE', 'zim-java/UPSTREAM.txt', 'zim-java/README.md', 'zim-java/upstream-manifest.json',
        'zim-java/unzstd/LICENSE', 'zim-java/unzstd/NOTICE', 'zim-java/unzstd/upstream-manifest.json',
        'zim-java/xz-java/COPYING', 'zim-java/xz-java/0BSD.txt', 'zim-java/xz-java/upstream-manifest.json',
        'zim-java/src/com/qyntrax/unzstd/ZstdFrameDecompressor.java',
        'zim-java/src/org/tukaani/xz/SingleXZInputStream.java',
        'zim-java/src/org/tukaani/xz/lz/LZDecoder.java',
        'zim-java/test/app/reader404/formats/zim/ZimBenchmark.java',
        'zim-java/test/app/reader404/formats/zim/ZimKernelTest.java',
        'zim-java/test/app/reader404/formats/zim/ZimFullTextTest.java',
        'zim-java/test/app/reader404/formats/zim/ZimTitlesTest.java',
        'zim-java/test/app/reader404/formats/zim/ZimRangeTest.java',
        'zim-java/test/app/reader404/formats/zim/ZimVolumesTest.java',
        'zim-java/test/app/reader404/formats/zim/ZimZstdTest.java',
        'zim-java/test/app/reader404/formats/zim/ZimXzTest.java',
        'libmobi/COPYING', 'djvudec/LICENSE.md',
        'libtiff/LICENSE.md', 'libjpeg-turbo/LICENSE.md', 'rtfparserkit/LICENSE.txt',
        'tuink-markdown/LICENSE',
    ]]
    included = {path.relative_to(ROOT).as_posix() for path in source_paths(ROOT)}
    missing = sorted(set(required) - included)
    if missing:
        raise SystemExit('Required sources are missing: ' + ', '.join(missing))
    archive = out / (STEM + '-sources.zip')
    count = create_archive(ROOT, archive)
    # Packaging sources does not require an APK, reports, a private key or an SDK.
    # Checksums cover an accompanying APK only when it exists in the output folder.
    items = [path for path in [out / (STEM + '.apk'), archive] if path.is_file()]
    (out / 'SHA256SUMS').write_text(''.join(
        hashlib.sha256(path.read_bytes()).hexdigest() + '  ' + path.name + '\n' for path in items))
    print(archive)
    print('Files:', count, 'Bytes:', archive.stat().st_size)


if __name__ == '__main__':
    main()
