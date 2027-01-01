"""Exercise ZIM package checks without an Android SDK or downloaded data."""
import io
from pathlib import Path
import struct
import sys
import unittest
from unittest.mock import patch
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools/lib'))
from dex_info import dex_types
from zim_package import MIME_TYPES, REQUIRED, check_classes, check_files, verify_zim_package


class ZimPackageTest(unittest.TestCase):
    def test_definitions_and_references_are_distinct_across_dex_files(self):
        def dex(defined, referenced):
            # Two string IDs and type IDs, then one class definition for type 0.
            data = bytearray(160)
            data[:8] = b'dex\n035\0'
            struct.pack_into('<IIII', data, 56, 2, 112, 2, 120)
            struct.pack_into('<II', data, 96, 1, 128)
            struct.pack_into('<II', data, 120, 0, 1)
            for i, name in enumerate((defined, referenced)):
                struct.pack_into('<I', data, 112 + 4 * i, len(data))
                data.extend(bytes([len(name)]) + name + b'\0')
            return data

        with ZipFile(io.BytesIO(), 'w') as archive:
            archive.writestr('classes.dex', dex(b'LA;', b'LB;'))
            archive.writestr('classes2.dex', dex(b'LC;', b'LA;'))
            self.assertEqual(dex_types(archive), ({'LA;', 'LC;'}, {'LA;', 'LB;', 'LC;'}))

    def test_search_and_excerpt_classes_must_be_defined(self):
        for name in ('ZimSnippet', 'GlassIndex', 'ZimFullText', 'ZimTerms'):
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, name):
                check_classes(REQUIRED - {'Lapp/reader404/formats/zim/' + name + ';'}, REQUIRED)

    def test_rejects_test_code_including_nested_classes_and_bindings(self):
        for name in ('fixtures/GlassFixture$Block', 'fixtures/ZimFixture', 'ui/ZimSearchStress$run$1',
                     'ui/ZimArchiveAcceptance', 'formats/zim/ZimBenchmark', 'ui/ZimTitleDialogTest'):
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, 'test class'):
                check_classes(REQUIRED | {'Lapp/reader404/' + name + ';'}, REQUIRED)
        with self.assertRaisesRegex(ValueError, 'binding'):
            check_classes(REQUIRED, REQUIRED | {'Lorg/xapian/Database;'})

    def test_detects_renamed_samples_and_named_parts(self):
        for name, data in [('A.ZIM', b''), ('a.zimab', b''), ('idx.glass', b''), ('db.XAPIAN', b''),
                           ('page.bin', b'ZIM\x04...'), ('raw', b'\x0f\rXapian Glass...')]:
            with self.subTest(name=name), ZipFile(io.BytesIO(), 'w') as archive:
                archive.writestr('assets/' + name, data)
                with self.assertRaisesRegex(ValueError, 'ZIM or Glass data'):
                    check_files(archive)

    def test_checks_native_names_dependencies_and_symbols(self):
        with ZipFile(io.BytesIO(), 'w') as archive:
            archive.writestr('lib/arm64-v8a/libxapian.so', b'')
            with self.assertRaisesRegex(ValueError, 'Native Xapian'):
                check_files(archive)
        info = dict(soname=None, needed=['libc.so'], imported=set(), exported=set())
        with ZipFile(io.BytesIO(), 'w') as archive:
            archive.writestr('lib/arm64-v8a/libreader.so', b'')
            archive.writestr('assets/renamed.bin', b'\x7fELF')
            with patch('zim_package.dynamic_info', return_value=info):
                self.assertEqual(check_files(archive), 2)
            for field, value in [('soname', 'libxapian.so'), ('needed', ['libxapian.so.30']),
                                 ('exported', {'_ZN6Xapian'}), ('imported', {'_ZN6Xapian'})]:
                with self.subTest(field=field), patch('zim_package.dynamic_info', return_value={**info, field: value}):
                    with self.assertRaisesRegex(ValueError, 'Native Xapian'):
                        check_files(archive)

    def test_requires_matching_attribution_and_manifest(self):
        notice = (ROOT / 'app/src/main/assets/NOTICE_ZIM.txt').read_bytes()
        manifest = '\n'.join(f'android:mimeType(0x01010026)="{mime}"' for mime in MIME_TYPES)
        for data in (notice, notice + b'changed'):
            with ZipFile(io.BytesIO(), 'w') as archive:
                archive.writestr('assets/NOTICE_ZIM.txt', data)
                if data != notice:
                    with self.assertRaisesRegex(ValueError, 'notice differs'):
                        verify_zim_package(ROOT, archive, manifest, REQUIRED, REQUIRED)
                else:
                    self.assertEqual(verify_zim_package(ROOT, archive, manifest, REQUIRED, REQUIRED), 0)
                    with self.assertRaisesRegex(ValueError, 'open-with'):
                        other = manifest.replace('mimeType', 'label', 1)
                        verify_zim_package(ROOT, archive, other, REQUIRED, REQUIRED)
