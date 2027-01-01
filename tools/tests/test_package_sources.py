"""Source packages must work without local evidence and private inputs."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from package_sources import create_archive, verify_archive, include_source
from release_config import STEM


class SourcePackagingTest(unittest.TestCase):
    def test_clean_sources_include_build_inputs_but_never_local_files(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            keep = [
                'README.md', 'docs/BUILDING.md', 'LICENSE', 'NOTICE', 'app/src/main/assets/NOTICE_READER.txt', 'gradlew', 'gradle/wrapper/gradle-wrapper.jar',
                'app/src/main/assets/ocr/fast/tessdata/rus.traineddata',
                'third_party/libtiff/LICENSE.md', 'testdata/book.pdf',
                'tools/tests/test_example.py', '.github/workflows/android.yml',
                'fastlane/metadata/android/en-US/full_description.txt',
                'fastlane/metadata/android/ru-RU/full_description.txt',
                'fastlane/metadata/android/en-US/images/icon.png',
                'fastlane/metadata/android/ru-RU/images/phoneScreenshots/1.png',
            ]
            exclude = [
                'testdata/book.ZIM', 'testdata/book.zimaa', 'testdata/index.glass', 'testdata/index.xapian',
                'local/plans/private.md', 'local/notes/session.md', 'local/audits/commits.json',
                'AGENTS.md', '.codex/config.toml', '.signing/reader.p12',
                'releases/checks/summary.json', 'docs/MIGRATION_JOURNAL_RU.md',
                'art/pdf-host-preview.png', 'tools/__pycache__/tool.pyc',
                'tools/.agents/notes.md', 'tools/AGENTS.md',
                'third_party/libmobi/.github/workflows/build.yml',
                'third_party/libmobi/.travis.yml',
                'third_party/libtiff/doc/html-prebuilt/index.html',
            ]
            for name in ['local/plans/private.md', 'local/audits/commits.json']:
                self.assertFalse(include_source(Path(name)))
            for name in keep + exclude:
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(name)
            (root / 'app/src/main/assets/NOTICE_READER.txt').write_bytes(
                (root / 'NOTICE').read_bytes() + b'\n' + (root / 'LICENSE').read_bytes())
            (root / 'gradlew').chmod(0o755)
            archive = root / 'output.zip'
            self.assertEqual(len(keep), create_archive(root, archive))
            with zipfile.ZipFile(archive) as source:
                names = set(source.namelist())
                self.assertEqual({STEM + '/' + p for p in keep} | {STEM + '/SOURCE_MANIFEST.json'}, names)
                self.assertEqual(0o755, (source.getinfo(STEM + '/gradlew').external_attr >> 16) & 0o777)
                manifest = json.loads(source.read(STEM + '/SOURCE_MANIFEST.json'))
                entry = next(x for x in manifest['files'] if x['path'] == 'README.md')
                self.assertEqual(hashlib.sha256(b'README.md').hexdigest(), entry['sha256'])

    def test_archive_verification_detects_changed_source_bytes(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / 'README.md').write_text('original')
            original, changed = root / 'original.zip', root / 'changed.zip'
            create_archive(root, original)
            with zipfile.ZipFile(original) as source, zipfile.ZipFile(changed, 'w') as output:
                for entry in source.infolist():
                    output.writestr(entry, b'changed' if entry.filename.endswith('/README.md') else source.read(entry))
            with self.assertRaisesRegex(ValueError, 'checksum mismatch'):
                verify_archive(changed)

    def test_packaging_rejects_a_renamed_zim_or_glass_sample(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / 'testdata').mkdir()
            for header in (b'ZIM\x04', b'\x0f\rXapian Glass'):
                (root / 'testdata/sample.bin').write_bytes(header)
                with self.assertRaisesRegex(ValueError, 'ZIM or Glass data'):
                    create_archive(root, root / 'sources.zip')

    def test_packaging_rejects_a_stale_application_license_notice(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / 'LICENSE').write_text('current license')
            (root / 'NOTICE').write_text('current attribution')
            asset = root / 'app/src/main/assets/NOTICE_READER.txt'
            asset.parent.mkdir(parents=True)
            asset.write_text('old attribution')
            with self.assertRaisesRegex(ValueError, 'license notice differs'):
                create_archive(root, root / 'sources.zip')
