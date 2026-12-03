"""Source packages must work without local evidence and private inputs."""
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from package_sources import create_archive, verify_archive
from release_config import STEM


class SourcePackagingTest(unittest.TestCase):
    def test_clean_sources_include_build_inputs_but_never_local_files(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            keep = [
                'README.md', 'gradlew', 'gradle/wrapper/gradle-wrapper.jar',
                'app/src/main/assets/ocr/fast/tessdata/rus.traineddata',
                'third_party/libtiff/LICENSE.md', 'testdata/book.pdf',
                'tools/tests/test_example.py', '.github/workflows/android.yml',
            ]
            exclude = [
                'AGENTS.md', '.codex/config.toml', '.signing/reader.p12',
                'releases/checks/summary.json', 'docs/MIGRATION_JOURNAL_RU.md',
                'art/pdf-host-preview.png', 'tools/__pycache__/tool.pyc',
                'tools/.agents/notes.md', 'tools/AGENTS.md',
                'third_party/libmobi/.github/workflows/build.yml',
                'third_party/libmobi/.travis.yml',
                'third_party/libtiff/doc/html-prebuilt/index.html',
            ]
            for name in keep + exclude:
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(name)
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
