"""ZIM content checks shared by source packaging and Android verification."""
import re

from elf_info import dynamic_info

SAMPLE_NAME = re.compile(r'\.(?:zim(?:[a-z]{2})?|glass|xapian)$', re.IGNORECASE)
SAMPLE_HEADERS = (b'ZIM\x04', b'\x0f\rXapian Glass')
MIME_TYPES = ('application/x-zim', 'application/zim', 'application/vnd.zim')
KERNEL = 'Lapp/reader404/formats/zim/'
KERNEL_CLASSES = (
    'ZimArchive', 'ZimEntry', 'ZimBlob', 'ZimCluster', 'ZimZstd', 'ZimXz', 'ZimTitles',
    'GlassIndex', 'ZimFullText', 'ZimTerms', 'ZimSnippet', 'ZimSource', 'ZimVolumes',
    'ZimHeader', 'ZimInput', 'ZimException',
)
REQUIRED = {KERNEL + name + ';' for name in KERNEL_CLASSES} | {
    'Lapp/reader404/formats/ZimDocument;', 'Lapp/reader404/storage/SeekableSource;',
    'Lapp/reader404/storage/ZimFiles;', 'Lapp/reader404/formats/ZimCatalog;',
    'Lapp/reader404/formats/ZimSite;', 'Lapp/reader404/ui/ZimReaderSession;',
    'Lapp/reader404/ui/ZimTitleSearch;', 'Lapp/reader404/ui/ZimTitleDialogKt;',
    'Lcom/qyntrax/unzstd/ZstdFrameDecompressor;',
    'Lorg/tukaani/xz/SingleXZInputStream;', 'Lorg/tukaani/xz/lz/LZDecoder;',
}
TEST_CLASS = re.compile(
    r'Lapp/reader404/(?:fixtures/(?:Glass|Zim)Fixture|ui/Zim(?:Acceptance|ArchiveAcceptance|SearchStress)'
    r'|formats/zim/ZimBenchmark|(?:[^/]+/)*Zim\w*Test)[$;]'
)


def check_classes(defined, referenced):
    missing = REQUIRED - defined
    if missing:
        raise ValueError('Missing ZIM classes: ' + ', '.join(sorted(missing)))
    for name in defined:
        if TEST_CLASS.match(name) or (name.startswith(KERNEL) and 'Test' in name):
            raise ValueError('ZIM test class in application: ' + name)
    for name in referenced:
        if name.lstrip('[').startswith('Lorg/xapian/'):
            raise ValueError('Unexpected Xapian binding: ' + name)


def check_files(apk):
    """Check file headers even for renamed samples, and ELF metadata for each library."""
    header_size = max(map(len, SAMPLE_HEADERS))
    libraries = 0
    for entry in apk.infolist():
        name = entry.filename
        with apk.open(entry) as stream:
            header = stream.read(header_size)
        if SAMPLE_NAME.search(name) or header.startswith(SAMPLE_HEADERS):
            raise ValueError('ZIM or Glass data in application: ' + name)
        if name.lower().endswith('.so') or header.startswith(b'\x7fELF'):
            if 'xapian' in name.lower():
                raise ValueError('Native Xapian library in ' + name)
            info = dynamic_info(apk.read(entry))
            symbols = (info['soname'] or '', *info['needed'], *info['imported'], *info['exported'])
            if any('xapian' in symbol.lower() for symbol in symbols):
                raise ValueError('Native Xapian dependency or symbol in ' + name)
            libraries += 1
    return libraries


def verify_zim_package(root, apk, manifest, defined, referenced):
    check_classes(defined, referenced)
    declared = set(re.findall(r'\bmimeType(?:\([^)]+\))?="([^"]+)"', manifest))
    for mime in MIME_TYPES:
        if mime not in declared:
            raise ValueError('Missing ZIM open-with filter: ' + mime)
    notice = apk.read('assets/NOTICE_ZIM.txt')
    if notice != (root / 'app/src/main/assets/NOTICE_ZIM.txt').read_bytes():
        raise ValueError('Packaged ZIM notice differs from the source')
    for path in ('LICENSE', 'unzstd/NOTICE', 'xz-java/COPYING', 'xz-java/0BSD.txt'):
        if (root / 'third_party/zim-java' / path).read_bytes() not in notice:
            raise ValueError('Missing ZIM attribution: ' + path)
    return check_files(apk)
