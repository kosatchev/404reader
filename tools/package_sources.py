#!/usr/bin/env python3
"""Package reviewable sources without SDK, caches or private signing keys."""
from pathlib import Path
import os
import subprocess
from datetime import datetime, timezone
import argparse
import hashlib,zipfile
from release_config import STEM
root=Path(__file__).resolve().parents[1]
patterns=['.gitignore', 'README.md', 'README_RU.md', 'LICENSE', 'NOTICE', 'build.gradle', 'settings.gradle', 'gradle.properties', 'gradlew', 'gradlew.bat', 'gradle/wrapper/**/*', 'app/build.gradle', 'app/src/**/*', 'third_party/**/*', 'art/**/*', 'docs/**/*', 'testdata/**/*', 'tools/*.py', 'tools/*.lua', 'tools/*.txt', 'tools/probes/**/*']
patterns += ['.github/workflows/*.yml', 'tools/*.gradle', 'tools/tests/test_release_ci.py']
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

paths=set()
for pattern in patterns:paths.update(p for p in root.glob(pattern) if p.is_file() and '__pycache__' not in p.parts)
paths={p for p in paths if include_source(p.relative_to(root))}
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--output-dir', type=Path, default=root/'releases')
args=parser.parse_args()
out=args.output_dir.resolve();out.mkdir(parents=True,exist_ok=True);archive=out/(STEM+'-sources.zip')
with zipfile.ZipFile(archive,'w',compression=zipfile.ZIP_DEFLATED,compresslevel=9) as z:
    for p in sorted(paths):
        name=STEM+'/'+p.relative_to(root).as_posix();info=zipfile.ZipInfo(name,date_time=archive_date(root));info.create_system=3;info.external_attr=(0o100000|(p.stat().st_mode&0o777))<<16;info.compress_type=zipfile.ZIP_DEFLATED;z.writestr(info,p.read_bytes())
with zipfile.ZipFile(archive) as z:
    assert z.testzip() is None
    required=['LICENSE','NOTICE','docs/RELEASE_0.18.0_RU.md','app/src/test/java/app/reader404/WebNavigationTest.java','app/src/main/java/app/reader404/ui/ListFilter.java','app/src/main/java/app/reader404/ui/HistoryList.java','app/src/test/java/app/reader404/ListFilterTest.java','docs/RELEASE_0.17.0_RU.md','app/src/main/java/app/reader404/library/ReadingBookmark.java','app/src/main/java/app/reader404/library/BookmarkStore.java','app/src/main/java/app/reader404/ui/BookmarkController.java','app/src/main/java/app/reader404/ui/BookmarkNavigationDialog.java','app/src/main/java/app/reader404/ui/BookmarkLibrary.java','app/src/test/java/app/reader404/BookmarkTest.java','app/src/test/java/app/reader404/BookmarkActivityTest.java','docs/RELEASE_0.16.0_RU.md','app/src/main/java/app/reader404/ui/ReaderDisplay.java','app/src/main/java/app/reader404/reader/ReadingSwipe.java','app/src/main/java/app/reader404/ui/WrapTransition.java','app/src/test/java/app/reader404/ProgressTest.java','app/src/test/java/app/reader404/ReaderInteractionTest.java','app/src/test/java/app/reader404/ZoomOrderTest.java','docs/RELEASE_0.15.0_RU.md','app/src/main/java/app/reader404/reader/ReadingTheme.java','app/src/main/java/app/reader404/reader/ReadingStyle.java','app/src/main/java/app/reader404/formats/ThemeArchive.java','tools/verify_reading_themes.py','docs/RELEASE_0.14.0_RU.md','app/src/main/java/app/reader404/ui/CodeLayout.java','docs/RELEASE_0.13.0_RU.md','app/src/main/java/app/reader404/formats/MarkdownBook.java','app/src/main/java/app/reader404/formats/MarkdownAssets.java','app/src/main/assets/md/reader.js','app/src/main/assets/md/upstream.json','app/src/main/assets/NOTICE_MARKDOWN.txt','tools/fetch_markdown_assets.py','tools/verify_markdown_host.py','app/src/test/java/app/reader404/MarkdownTest.java','app/src/test/java/app/reader404/MarkdownActivityTest.java','third_party/tuink-markdown/LICENSE','testdata/books/markdown-extended.md','docs/RELEASE_0.13.0_RU.md','app/src/test/java/app/reader404/ComicRuntimeTest.java','app/src/main/java/app/reader404/formats/ComicArchive.java','app/src/main/java/app/reader404/reader/PageZoom.java','app/src/main/java/app/reader404/ui/TextZoomController.java','third_party/junrar/UPSTREAM.txt','third_party/junrar/LICENSE','app/src/main/assets/NOTICE_COMICS.txt','app/src/test/java/app/reader404/ComicTest.java','app/src/test/java/app/reader404/ComicActivityTest.java','app/src/test/java/app/reader404/PageZoomTest.java','app/src/test/java/app/reader404/TextZoomTest.java','testdata/comics/reader4.cbr','testdata/comics/reader5.cbr','testdata/comics/reader.cbz','tools/create_comic_fixtures.py','tools/verify_zoom_layout.py','docs/RELEASE_0.12.0_RU.md','docs/COMICS_ZOOM_BUILD_RU.md','app/src/main/java/app/reader404/formats/RtfBook.java','app/src/main/java/app/reader404/formats/OdtBook.java','app/src/main/java/app/reader404/formats/OfficeDocument.java','third_party/rtfparserkit/UPSTREAM.txt','third_party/rtfparserkit/LICENSE.txt','app/src/main/assets/NOTICE_OFFICE.txt','app/src/test/java/app/reader404/OfficeTest.java','app/src/test/java/app/reader404/OfficeActivityTest.java','tools/create_office_fixtures.py','testdata/office/reader.odt','testdata/office/reader.fodt','testdata/office/reader.rtf','docs/RELEASE_0.11.0_RU.md','docs/OFFICE_BUILD_RU.md','app/src/main/java/app/reader404/formats/WordDoc.java','app/src/main/java/app/reader404/formats/WordDocx.java','app/src/main/java/app/reader404/formats/WordBuilder.java','app/src/main/assets/NOTICE_WORD.txt','app/src/test/java/app/reader404/WordTest.java','app/src/test/java/app/reader404/WordActivityTest.java','app/src/test/java/app/reader404/WordRuntimeTest.java','tools/create_word_fixtures.py','testdata/word/reader.docx','testdata/word/simple.doc','testdata/word/provenance.json','testdata/word/LICENSE-apache-poi.txt','docs/WORD_BUILD_RU.md','docs/RELEASE_0.10.0_RU.md','app/src/main/java/app/reader404/ui/GalleryVideo.java','app/src/main/java/app/reader404/media/VideoCodec.java','app/src/main/java/app/reader404/media/VideoKinds.java','app/src/main/assets/NOTICE_VIDEO.txt','app/src/test/java/app/reader404/GalleryVideoTest.java','app/src/test/java/app/reader404/VideoFormatsTest.java','tools/create_video_fixtures.py','testdata/video/2.mp4','docs/RELEASE_0.9.0_RU.md','app/src/main/java/app/reader404/ui/ImageReaderSession.java','app/src/main/java/app/reader404/ui/GalleryCanvas.java','app/src/main/java/app/reader404/media/ImageSettings.java','app/src/main/java/app/reader404/storage/FileOperations.java','app/src/main/java/app/reader404/storage/DirectoryIndex.java','app/src/main/cpp/images/reader_tiff.c','third_party/libtiff/LICENSE.md','third_party/libjpeg-turbo/LICENSE.md','app/src/main/assets/NOTICE_IMAGES.txt','tools/build_images_native.py','app/src/main/cpp/djvu/djvu_reader.c','app/src/main/java/app/reader404/formats/DjvuEngine.java','app/src/main/java/app/reader404/DjvuDecodeService.java','third_party/djvudec/djvu.c','third_party/djvudec/djvu.h','third_party/djvudec/LICENSE.md','third_party/djvudec/UPSTREAM.txt','app/src/main/assets/NOTICE_DJVU.txt','tools/build_djvu_native.py','tools/verify_djvu_host.py','testdata/djvu/reader.djvu','testdata/djvu/simonovich-provenance.json','app/src/main/cpp/mobi_convert.c','app/src/main/java/app/reader404/MobiDecodeService.java','third_party/libmobi/COPYING','third_party/libmobi/COPYING.GPL-3.0','third_party/libmobi/UPSTREAM.txt','tools/build_mobi_native.py','tools/verify_mobi_host.py','tools/elf_info.py','docs/MOBI_BUILD_RU.md','testdata/kindle/reader.mobi','app/src/main/assets/NOTICE_MOBI.txt','third_party/jchmlib/LICENSE','third_party/jchmlib/UPSTREAM.txt','third_party/jchmlib/src/org/jchmlib/ChmFile.java','app/src/main/java/app/reader404/formats/ChmBook.java','app/src/main/java/app/reader404/formats/BookContent.java','app/src/main/java/app/reader404/ui/BookReaderSession.java','app/src/main/java/app/reader404/formats/EbookBook.java','app/src/main/java/app/reader404/reader/ReaderPosition.java','app/src/main/assets/NOTICE_EBOOKS.txt','testdata/books/reader3.epub','app/src/test/java/app/reader404/EbookTest.java','app/src/test/java/app/reader404/EbookActivityTest.java','app/src/main/java/app/reader404/formats/ChmTextCodec.java','app/src/main/java/app/reader404/ChmReaderSession.java','app/src/main/java/app/reader404/formats/ChmSearchIndex.java','testdata/chm/putty-0.83.chm','testdata/chm/LICENSE-putty.html','app/src/test/java/app/reader404/ChmTest.java','app/src/test/java/app/reader404/ChmActivityTest.java','app/src/main/java/app/reader404/MainActivity.java','app/src/main/java/app/reader404/formats/PdfiumEngine.java','app/src/main/java/app/reader404/ui/PdfReaderSession.java','app/src/main/AndroidManifest.xml','gradle/wrapper/gradle-wrapper.jar','app/src/test/java/app/reader404/PdfReaderTest.java','testdata/pdf/reader.pdf','tools/requirements-pdf-tests.txt','art/icon.svg','app/src/main/res/mipmap-anydpi/ic_launcher.xml','app/src/main/java/app/reader404/formats/OcrPdfEngine.java','app/src/main/java/app/reader404/formats/TesseractRecognizer.java','app/src/main/assets/ocr/models.json','app/src/main/assets/ocr/fast/tessdata/rus.traineddata','app/src/main/assets/ocr/fast/tessdata/eng.traineddata','app/src/main/assets/ocr/best/tessdata/rus.traineddata','app/src/main/assets/ocr/best/tessdata/eng.traineddata']
    assert {STEM+'/'+path for path in required}.issubset(set(z.namelist()))
    assert not any('/.signing/' in n or '/.cache/' in n or n.endswith('/local.properties') for n in z.namelist())
items=[out/(STEM+'.apk'),archive]
items=[p for p in items if p.is_file()]
(out/'SHA256SUMS').write_text(''.join(hashlib.sha256(p.read_bytes()).hexdigest()+'  '+p.name+'\n' for p in items))
print(archive);print('Files:',len(paths),'Bytes:',archive.stat().st_size)
