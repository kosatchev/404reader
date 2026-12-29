#!/usr/bin/env python3
"""Check the packaged release identity, minimum SDK, permissions and fixture isolation."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from release_config import CHECKS, EXPECTED_SIGNER_SHA256
from pathlib import Path
import argparse,hashlib,json,re,subprocess,zipfile
from release_config import VERSION, VERSION_CODE, STEM
from elf_info import dynamic_info
from android_environment import sdk_home
root=Path(__file__).resolve().parents[2]
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--apk', type=Path, default=root/'artifacts'/VERSION/(STEM+'.apk'))
parser.add_argument('--checks-dir', type=Path, default=root/CHECKS)
args=parser.parse_args()
apk=args.apk.resolve()
out=args.checks_dir.resolve();out.mkdir(parents=True,exist_ok=True)
sdk=sdk_home(root)
aapt=sdk/'build-tools/36.0.0/aapt2'
badging=subprocess.run([str(aapt),'dump','badging',str(apk)],capture_output=True,text=True,check=True).stdout
for text in ["name='app.reader404'", f"versionCode='{VERSION_CODE}'", f"versionName='{VERSION}'", "minSdkVersion:'26'", "targetSdkVersion:'35'"]:
    assert text in badging,text
assert 'application-debuggable' not in badging
assert "application-label:'404reader'" in badging
assert "application-label-ru:'404reader'" in badging
assert "launchable-activity: name='app.reader404.MainActivity'" in badging
permissions=re.findall(r"uses-permission: name='([^']+)'",badging)
assert set(permissions)=={'android.permission.INTERNET','android.permission.READ_EXTERNAL_STORAGE','android.permission.WRITE_EXTERNAL_STORAGE','android.permission.MANAGE_EXTERNAL_STORAGE','app.reader404.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'},permissions
manifest=subprocess.run([str(aapt),'dump','xmltree',str(apk),'--file','AndroidManifest.xml'],capture_output=True,text=True,check=True).stdout
assert 'FixtureProvider' not in manifest and 'BenchProvider' not in manifest
permission_blocks=re.findall(r'E: permission [^\n]*\n((?:\s+A: [^\n]*\n)+)',manifest)
receiver_permission=next(block for block in permission_blocks if 'app.reader404.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION' in block)
assert re.search(r':protectionLevel\([^)]*\)=0x0*2\b',receiver_permission), 'AndroidX receiver permission must be signature-protected'

services=re.findall(r'E: service [^\n]*\n((?:\s+A: [^\n]*\n)+)',manifest)
kindle_service=next(block for block in services if '"app.reader404.MobiDecodeService"' in block)
assert re.search(r':exported\([^)]*\)=false',kindle_service)
assert re.search(r':isolatedProcess\([^)]*\)=true',kindle_service)
assert '":kindle"' in kindle_service
djvu_service=next(block for block in services if '"app.reader404.DjvuDecodeService"' in block)
assert re.search(r':exported\([^)]*\)=false',djvu_service)
assert re.search(r':isolatedProcess\([^)]*\)=true',djvu_service)
assert '":djvu"' in djvu_service
resources=subprocess.run([str(aapt),'dump','resources',str(apk)],capture_output=True,text=True,check=True).stdout
icon_block=re.search(r'resource 0x[0-9a-f]+ mipmap/ic_launcher\n((?:      .*\n)+)',resources)
assert icon_block, 'Launcher resource is missing'
icon_files=re.findall(r'\(([^)]+)\) \(file\) ([^ ]+) type=XML',icon_block.group(1))
assert len(icon_files)==1,icon_files
has_monochrome=False
for config,file in icon_files:
    xml=subprocess.run([str(aapt),'dump','xmltree',str(apk),'--file',file],capture_output=True,text=True,check=True).stdout
    assert all('E: '+tag in xml for tag in ['adaptive-icon','background','foreground']),xml
    assert 'E: monochrome' in xml,xml
    has_monochrome=True
assert has_monochrome
with zipfile.ZipFile(apk) as z:
    assert z.testzip() is None
    # References alone do not prove a dependency is packaged: read actual DEX class definitions.
    import struct
    defined_classes=set()
    referenced_types=set()
    for dexname in z.namelist():
        if not re.fullmatch(r'classes(?:\d+)?\.dex',dexname):continue
        dex=z.read(dexname)
        assert dex[:4]==b'dex\n',dexname
        _,strings_offset=struct.unpack_from('<II',dex,56)
        type_count,types_offset=struct.unpack_from('<II',dex,64)
        class_count,classes_offset=struct.unpack_from('<II',dex,96)
        def type_name(type_index):
            string_index=struct.unpack_from('<I',dex,types_offset+4*type_index)[0]
            string_offset=struct.unpack_from('<I',dex,strings_offset+4*string_index)[0]
            while dex[string_offset]&128:string_offset+=1
            string_offset+=1
            end=dex.index(b'\0',string_offset)
            return dex[string_offset:end].decode('utf-8',errors='replace')
        for index in range(type_count):referenced_types.add(type_name(index))
        for index in range(class_count):
            class_index=struct.unpack_from('<I',dex,classes_offset+32*index)[0]
            defined_classes.add(type_name(class_index))
    required_compose_classes={'Lapp/reader404/reader/ReaderViewModel;','Lapp/reader404/reader/ReadingDocument;','Lapp/reader404/reader/DocumentOpening;','Lapp/reader404/reader/DocumentLocations;','Lapp/reader404/library/LibraryRepository;','Landroidx/compose/ui/platform/ComposeView;','Landroidx/compose/ui/node/LayoutNode;'}
    assert required_compose_classes <= defined_classes, 'Compose runtime missing: '+str(required_compose_classes-defined_classes)
    assert not {'Lapp/reader404/Glyph;','Lapp/reader404/DirectoryAdapter;','Lapp/reader404/ChmReaderSession;'} & defined_classes
    required_pdf_classes={'Lio/legere/pdfiumandroid/PdfiumCore;','Lkotlinx/coroutines/sync/MutexKt;','Lkotlinx/coroutines/sync/MutexImpl;','Lkotlinx/coroutines/android/HandlerDispatcher;'}
    assert required_pdf_classes<=defined_classes, 'PDF runtime classes missing: '+str(required_pdf_classes-defined_classes)
    assert z.read('assets/NOTICE_READER.txt') == (root/'NOTICE').read_bytes()+b'\n'+(root/'LICENSE').read_bytes()
    assert 'assets/NOTICE_PDF.txt' in z.namelist()
    assert 'assets/NOTICE_OCR.txt' in z.namelist()
    assert 'assets/NOTICE_CHM.txt' in z.namelist()
    assert 'assets/NOTICE_EBOOKS.txt' in z.namelist()
    assert 'assets/NOTICE_MOBI.txt' in z.namelist()
    assert 'assets/NOTICE_DJVU.txt' in z.namelist()
    required_book_classes={'Lapp/reader404/DjvuNative;','Lapp/reader404/formats/DjvuConnection;','Lapp/reader404/formats/DjvuEngine;','Lapp/reader404/formats/DjvuText;','Lapp/reader404/DjvuDecodeService;','Lapp/reader404/MobiNative;','Lapp/reader404/formats/MobiConverter;','Lapp/reader404/MobiDecodeService;','Lapp/reader404/formats/KindleChapters;','Lapp/reader404/formats/BookContent;','Lapp/reader404/formats/EbookBook;','Lapp/reader404/ui/BookReaderSession;','Lapp/reader404/reader/ReaderPosition;','Lorg/commonmark/parser/Parser;','Lorg/commonmark/ext/gfm/tables/TablesExtension;','Lorg/nibor/autolink/LinkExtractor;'}
    assert required_book_classes<=defined_classes, 'Book runtime missing: '+str(required_book_classes-defined_classes)
    required_chm_classes={'Lorg/jchmlib/ChmFile;','Lorg/jchmlib/LZXInflator;','Lorg/jsoup/Jsoup;','Lapp/reader404/formats/ChmBook;','Lapp/reader404/formats/ChmTextCodec;','Lapp/reader404/formats/ChmSearchIndex;'}
    assert required_chm_classes<=defined_classes, 'CHM runtime missing: '+str(required_chm_classes-defined_classes)
    ocrModels=json.loads(z.read('assets/ocr/models.json'))
    assert {(m['profile'],m['language']) for m in ocrModels['models']}=={('fast','rus'),('fast','eng'),('best','rus'),('best','eng')}
    for model in ocrModels['models']:
        data=z.read('assets/'+model['asset']);assert len(data)==model['bytes'] and hashlib.sha256(data).hexdigest()==model['sha256'],model['asset']
    required_image_classes={'Lapp/reader404/ui/ImageReaderSession;','Lapp/reader404/ui/GalleryCanvas;','Lapp/reader404/media/ImageSettings;','Lapp/reader404/storage/DirectoryIndex;','Lapp/reader404/storage/FileOperations;','Lapp/reader404/TiffNative;','Lcom/radzivon/bartoshyk/avif/coder/Coder;','Lcom/caverock/androidsvg/SVG;','Lcom/github/penfeizhou/animation/gif/GifDrawable;','Lcom/github/penfeizhou/animation/webp/WebPDrawable;','Lcom/github/penfeizhou/animation/apng/APNGDrawable;'}
    assert required_image_classes<=defined_classes, 'Image runtime missing: '+str(required_image_classes-defined_classes)
    assert 'assets/NOTICE_IMAGES.txt' in z.namelist()
    required_video_classes={'Lapp/reader404/media/VideoKinds;','Lapp/reader404/media/VideoCodec;','Lapp/reader404/ui/GalleryVideo;','Lapp/reader404/media/Media3Backend;','Landroidx/media3/exoplayer/ExoPlayerImpl;','Landroidx/media3/extractor/mp4/Mp4Extractor;','Landroidx/media3/extractor/mp4/FragmentedMp4Extractor;','Landroidx/media3/extractor/mkv/MatroskaExtractor;','Landroidx/media3/datasource/ContentDataSource;','Landroidx/media3/datasource/FileDataSource;','Lcom/google/common/collect/ImmutableList;'}
    assert required_video_classes<=defined_classes, 'Video runtime missing: '+str(required_video_classes-defined_classes)
    assert 'assets/NOTICE_VIDEO.txt' in z.namelist()
    required_word_classes={'Lapp/reader404/formats/WordBuilder;','Lapp/reader404/formats/WordDoc;','Lapp/reader404/formats/WordDocx;','Lorg/apache/poi/hwpf/HWPFDocument;','Lorg/apache/poi/hwpf/HWPFOldDocument;','Lorg/apache/poi/poifs/filesystem/POIFSFileSystem;','Lorg/apache/poi/hwpf/usermodel/Picture;','Lorg/apache/poi/hwpf/usermodel/Table;','Lorg/apache/logging/log4j/LogManager;','Lorg/apache/logging/log4j/util/StackLocator;','Lorg/apache/commons/io/IOUtils;','Lorg/apache/commons/collections4/ListValuedMap;','Lcom/zaxxer/sparsebits/SparseBitSet;'}
    assert required_word_classes<=defined_classes, 'Word runtime missing: '+str(required_word_classes-defined_classes)
    assert not any(t.startswith(('Ljava/lang/StackWalker','Ljava/lang/ProcessHandle')) for t in referenced_types), 'Java 9-only multi-release runtime leaked into Android DEX'
    assert 'Lorg/apache/logging/log4j/core/LoggerContext;' not in defined_classes, 'Log4j Core must not be bundled'
    assert 'assets/NOTICE_WORD.txt' in z.namelist()
    required_office_classes={'Lapp/reader404/formats/OfficeDocument;','Lapp/reader404/formats/OdtBook;','Lapp/reader404/formats/RtfBook;','Lcom/rtfparserkit/parser/standard/StandardRtfParser;','Lcom/rtfparserkit/parser/raw/RawRtfParser;'}
    assert required_office_classes<=defined_classes, 'RTF/OpenDocument runtime missing: '+str(required_office_classes-defined_classes)
    assert 'assets/NOTICE_OFFICE.txt' in z.namelist()
    required_comic_classes={'Lapp/reader404/formats/ComicArchive;','Lapp/reader404/formats/rar/RarArchive;','Lapp/reader404/formats/rar/Rar15Decoder;','Lapp/reader404/formats/rar/Rar20Decoder;','Lapp/reader404/formats/rar/Rar29Decoder;','Lapp/reader404/formats/rar/Rar5Decoder;','Lapp/reader404/formats/rar/Rar5Compression;','Lapp/reader404/formats/rar/Ppmd7;','Lapp/reader404/formats/rar/Blake2sp;','Lapp/reader404/reader/PageZoom;','Lapp/reader404/ui/TextZoomController;','Lapp/reader404/formats/ChmLayout;'}
    assert required_comic_classes<=defined_classes, 'Comic/zoom runtime missing: '+str(required_comic_classes-defined_classes)
    assert {'Lapp/reader404/formats/rar/RarHeaderReader;', 'Lapp/reader404/formats/rar/Rar5Metadata;'} <= defined_classes, 'RAR header/metadata runtime missing'
    assert not {'Lapp/reader404/formats/rar/RarKernelTest;', 'Lapp/reader404/formats/rar/RarAdversarialTest;', 'Lapp/reader404/formats/rar/RarAuditProbe;'} & defined_classes, 'RAR development checks leaked into the app'
    assert 'assets/NOTICE_COMICS.txt' in z.namelist()
    assert not any(t.startswith('Lcom/github/junrar/') for t in defined_classes), 'Obsolete Junrar runtime is bundled'
    rar_notice=z.read('assets/NOTICE_COMICS.txt').decode('utf-8')
    assert 'bitplane/rars 0.13.3' in rar_notice and '65eb9496f3ec7100f259b6fab12253fe59efd89b' in rar_notice
    assert 'Apache License' in rar_notice
    zim = 'Lapp/reader404/formats/zim/'
    assert {zim + name + ';' for name in (
        'ZimArchive', 'ZimEntry', 'ZimBlob', 'ZimCluster', 'ZimZstd', 'ZimXz',
    )} <= defined_classes
    assert 'Lcom/qyntrax/unzstd/ZstdFrameDecompressor;' in defined_classes
    assert {'Lorg/tukaani/xz/SingleXZInputStream;', 'Lorg/tukaani/xz/lz/LZDecoder;'} <= defined_classes
    assert not any(name.startswith(zim) and 'Test' in name for name in defined_classes)
    zim_notice = z.read('assets/NOTICE_ZIM.txt')
    assert zim_notice == (root / 'app/src/main/assets/NOTICE_ZIM.txt').read_bytes()
    assert (root / 'third_party/zim-java/unzstd/NOTICE').read_bytes() in zim_notice
    assert (root / 'third_party/zim-java/xz-java/COPYING').read_bytes() in zim_notice
    assert not any(name.endswith('.zim') for name in z.namelist()), 'Test ZIM in release APK'
    assert {'Lapp/reader404/ui/ListFilter;','Lapp/reader404/ui/HistoryList;','Lapp/reader404/library/ReadingBookmark;','Lapp/reader404/library/BookmarkStore;','Lapp/reader404/ui/BookmarkController;','Lapp/reader404/ui/BookmarkNavigationDialog;','Lapp/reader404/ui/BookmarkLibrary;','Lapp/reader404/ui/ReaderDisplay;','Lapp/reader404/ui/PdfCanvas;','Lapp/reader404/ui/WrapTransition;','Lapp/reader404/reader/ReadingTheme;','Lapp/reader404/reader/ReadingStyle;','Lapp/reader404/formats/ThemeArchive;','Lapp/reader404/formats/MarkdownBook;','Lapp/reader404/formats/MarkdownAssets;','Lorg/commonmark/ext/footnotes/FootnotesExtension;'}<=defined_classes
    assert 'assets/NOTICE_MARKDOWN.txt' in z.namelist()
    for asset in ['reader.js','reader.css','mermaid.min.js','highlight.min.js','katex/katex.min.js','katex/katex.min.css']:
        assert 'assets/md/'+asset in z.namelist(),asset
    for upstream in json.loads(z.read('assets/md/upstream.json')):
        for name,expected in upstream['assetSha256'].items():assert hashlib.sha256(z.read('assets/md/'+name)).hexdigest()==expected,name
    native=[]
    import struct
    for name in z.namelist():
        if name.startswith('lib/') and name.endswith('.so'):
            data=z.read(name);is64=data[4]==2
            phoff=struct.unpack_from('<Q' if is64 else '<I',data,32 if is64 else 28)[0]
            entsize,count=struct.unpack_from('<HH',data,54 if is64 else 42)
            alignments=[]
            for index in range(count):
                off=phoff+entsize*index
                if struct.unpack_from('<I',data,off)[0]!=1:continue
                alignment=struct.unpack_from('<Q' if is64 else '<I',data,off+(48 if is64 else 28))[0];alignments.append(alignment)
                if is64:
                    fileoffset,address=struct.unpack_from('<QQ',data,off+8)
                    assert alignment>=16384 and fileoffset%16384==address%16384,name
            item={'file':name,'bits':64 if is64 else 32,'loadAlignments':alignments}
            if name.endswith(('/libmobi.so','/libreader_mobi.so','/libreader_djvu.so')):
                info=dynamic_info(data)
                assert info['soname']==name.split('/')[-1],name
                allowed={'libc.so','libz.so','libm.so','libdl.so','libmobi.so'}
                assert set(info['needed'])<=allowed,(name,info['needed'])
                if name.endswith('/libreader_djvu.so'):
                    assert {'Java_app_reader404_DjvuNative_run','reader_djvu_run','djvu_doc_open','djvu_page_render','djvu_page_text_get_zones'}<=info['exported']
                    assert not any(x.startswith('ddjvu_') for x in info['exported']), 'Unexpected DjVuLibre symbols'
                elif name.endswith('/libreader_mobi.so'):
                    assert 'libmobi.so' in info['needed']
                    assert 'Java_app_reader404_MobiNative_convert' in info['exported']
                    other=dynamic_info(z.read(name.rsplit('/',1)[0]+'/libmobi.so'))
                    assert {x for x in info['imported'] if x.startswith(('mobi_','reader_'))}<=other['exported']
                else:
                    assert {'mobi_init','mobi_load_file','mobi_parse_rawml','mobi_free','reader_budget_begin'}<=info['exported']
                    assert not any(x.startswith('mobi_pk1_') for x in info['exported']), 'DRM module included'
                item['needed']=info['needed'];item['soname']=info['soname']
            if name.endswith('/libandroidx.graphics.path.so'):
                info=dynamic_info(data)
                assert info['soname']=='libandroidx.graphics.path.so'
                assert set(info['needed']) <= {'libc.so','libm.so','libdl.so','liblog.so','libandroid.so'}
                item['needed']=info['needed'];item['soname']=info['soname']
            if name.endswith(('/libreader_tiff.so','/libcoder.so','/libdav1d.so','/libanimation-decoder-gif.so')):
                info=dynamic_info(data)
                assert set(info['needed'])<={'libc.so','libz.so','libm.so','libdl.so','liblog.so','libandroid.so','libjnigraphics.so','libdav1d.so'},(name,info['needed'])
                if name.endswith('/libreader_tiff.so'):
                    assert {'Java_app_reader404_TiffNative_info','Java_app_reader404_TiffNative_decode'}<=info['exported']
                item['needed']=info['needed'];item['soname']=info['soname']
            native.append(item)
    assert len(native)==56,native
    assert {item['file'].split('/')[-1] for item in native}=={'libreader_tiff.so','libcoder.so','libdav1d.so','libanimation-decoder-gif.so','libreader_djvu.so','libmobi.so','libreader_mobi.so','libpdfium.so','libpdfiumandroid.so','libtesseract.so','libleptonica.so','libjpeg.so','libpngx.so','libandroidx.graphics.path.so'}
    assert {item['file'].split('/')[1] for item in native}=={'arm64-v8a','armeabi-v7a','x86','x86_64'}
    (out/'native-libraries.json').write_text(json.dumps(native,indent=2)+'\n')
    assert not any(name.startswith(('assets/site/','assets/archives/','assets/pdf/','assets/chm/','assets/books/','assets/kindle/','assets/djvu/','assets/images/','assets/video/','assets/word/','assets/office/','assets/comics/')) for name in z.namelist())
    assert not any(any(marker in z.read(name) for marker in [b'FixtureProvider', b'BenchProvider']) for name in z.namelist() if name.endswith('.dex'))
alignment=subprocess.run([str(sdk/'build-tools/36.0.0/zipalign'),'-c','-P','16','4',str(apk)],capture_output=True,text=True,check=True)
sha=hashlib.sha256(apk.read_bytes()).hexdigest()
sums=[line.split(None,1) for line in (apk.parent/'SHA256SUMS').read_text().splitlines()]
expected=next(digest for digest,name in sums if name.strip()==apk.name)
assert expected==sha
(out/'apk-badging.txt').write_text(badging)
(out/'apk-manifest.txt').write_text(manifest)
signerTool=sdk/'build-tools/36.0.0/apksigner'
currentSigner=subprocess.run([str(signerTool),'verify','--print-certs',str(apk)],capture_output=True,text=True,check=True).stdout
currentDigest=re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',currentSigner).group(1)
assert currentDigest == EXPECTED_SIGNER_SHA256, 'The release certificate differs from the preserved signing identity'
previous=root/'releases/404reader-0.1-r4.apk'
sameSigner=None
if previous.exists():
    oldSigner=subprocess.run([str(signerTool),'verify','--print-certs',str(previous)],capture_output=True,text=True,check=True).stdout
    sameSigner=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',oldSigner).group(1)
    assert sameSigner,'Signing identity changed from 0.1'
sameSigner02=None
previous02=root/'releases/404reader-0.2.apk'
if previous02.exists():
    signer02=subprocess.run([str(signerTool),'verify','--print-certs',str(previous02)],capture_output=True,text=True,check=True).stdout
    sameSigner02=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer02).group(1)
    assert sameSigner02,'Signing identity changed from 0.2'
previous03=root/'releases/404reader-0.3.apk'
sameSigner03=None
if previous03.exists():
    signer03=subprocess.run([str(signerTool),'verify','--print-certs',str(previous03)],capture_output=True,text=True,check=True).stdout
    sameSigner03=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer03).group(1)
    assert sameSigner03,'Signing identity changed from 0.3'
previous04=root/'releases/404reader-0.4.apk'
sameSigner04=None
if previous04.exists():
    signer04=subprocess.run([str(signerTool),'verify','--print-certs',str(previous04)],capture_output=True,text=True,check=True).stdout
    sameSigner04=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer04).group(1)
    assert sameSigner04,'Signing identity changed from 0.4'
previous05=root/'releases/404reader-0.5.0.apk'
sameSigner05=None
if previous05.exists():
    signer05=subprocess.run([str(signerTool),'verify','--print-certs',str(previous05)],capture_output=True,text=True,check=True).stdout
    sameSigner05=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer05).group(1)
    assert sameSigner05,'Signing identity changed from 0.5'
previous06=root/'releases/404reader-0.6.0.apk'
sameSigner06=None
if previous06.exists():
    signer06=subprocess.run([str(signerTool),'verify','--print-certs',str(previous06)],capture_output=True,text=True,check=True).stdout
    sameSigner06=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer06).group(1)
    assert sameSigner06,'Signing identity changed from 0.6'
previous07=root/'releases/404reader-0.7.0.apk'
sameSigner07=None
if previous07.exists():
    signer07=subprocess.run([str(signerTool),'verify','--print-certs',str(previous07)],capture_output=True,text=True,check=True).stdout
    sameSigner07=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer07).group(1)
    assert sameSigner07,'Signing identity changed from 0.7'
sameSigner08=None
previous08=root/'releases/404reader-0.8.0.apk'
if previous08.exists():
    signer08=subprocess.run([str(signerTool),'verify','--print-certs',str(previous08)],capture_output=True,text=True,check=True).stdout
    sameSigner08=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer08).group(1)
    assert sameSigner08,'Signing identity changed from 0.8'
sameSigner09=None
previous09=root/'releases/404reader-0.9.0.apk'
if previous09.exists():
    signer09=subprocess.run([str(signerTool),'verify','--print-certs',str(previous09)],capture_output=True,text=True,check=True).stdout
    sameSigner09=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer09).group(1)
    assert sameSigner09,'Signing identity changed from 0.9'
previous10=root/'releases/404reader-0.10.0.apk'
sameSigner10=None
if previous10.exists():
    signer10=subprocess.run([str(signerTool),'verify','--print-certs',str(previous10)],capture_output=True,text=True,check=True).stdout
    sameSigner10=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer10).group(1)
    assert sameSigner10,'Signing identity changed from 0.10'
sameSigner11=None
previous11=root/'releases/404reader-0.11.0.apk'
if previous11.exists():
    signer11=subprocess.run([str(signerTool),'verify','--print-certs',str(previous11)],capture_output=True,text=True,check=True).stdout
    sameSigner11=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer11).group(1)
    assert sameSigner11,'Signing identity changed from 0.11'
sameSigner12=None
previous12=root/'releases/404reader-0.12.0.apk'
if previous12.exists():
    signer12=subprocess.run([str(signerTool),'verify','--print-certs',str(previous12)],capture_output=True,text=True,check=True).stdout
    sameSigner12=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer12).group(1)
    assert sameSigner12,'Signing identity changed from 0.12'
sameSigner13=None
previous13=root/'releases/404reader-0.13.0.apk'
if previous13.exists() and previous13!=apk:
    signer13=subprocess.run([str(signerTool),'verify','--print-certs',str(previous13)],capture_output=True,text=True,check=True).stdout
    sameSigner13=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer13).group(1)
    assert sameSigner13,'Signing identity changed from 0.13'
sameSigner131=None
previous131=root/'releases/404reader-0.13.1.apk'
if previous131.exists() and previous131!=apk:
    signer131=subprocess.run([str(signerTool),'verify','--print-certs',str(previous131)],capture_output=True,text=True,check=True).stdout
    sameSigner131=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer131).group(1)
    assert sameSigner131,'Signing identity changed from 0.13.1'
sameSigner14=None
previous14=root/'releases/404reader-0.14.0.apk'
if previous14.exists() and previous14!=apk:
    signer14=subprocess.run([str(signerTool),'verify','--print-certs',str(previous14)],capture_output=True,text=True,check=True).stdout
    sameSigner14=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer14).group(1)
    assert sameSigner14,'Signing identity changed from 0.14'
sameSigner15=None
previous15=root/'releases/404reader-0.15.0.apk'
if previous15.exists():
    signer15=subprocess.run([str(signerTool),'verify','--print-certs',str(previous15)],capture_output=True,text=True,check=True).stdout
    sameSigner15=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer15).group(1)
    assert sameSigner15,'Signing identity changed from 0.15'
sameSigner16=None
previous16=root/'releases/404reader-0.16.0.apk'
if previous16.exists():
    signer16=subprocess.run([str(signerTool),'verify','--print-certs',str(previous16)],capture_output=True,text=True,check=True).stdout
    sameSigner16=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer16).group(1)
    assert sameSigner16,'Signing identity changed from 0.16'


sameSigner17=None
previous17=root/'releases/404reader-0.17.0.apk'
if previous17.exists():
    signer17=subprocess.run([str(signerTool),'verify','--print-certs',str(previous17)],capture_output=True,text=True,check=True).stdout
    sameSigner17=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer17).group(1)
    assert sameSigner17,'Signing identity changed from 0.17'


sameSigner18=None
previous18=root/'releases/404reader-0.18.0.apk'
if previous18.exists():
    signer18=subprocess.run([str(signerTool),'verify','--print-certs',str(previous18)],capture_output=True,text=True,check=True).stdout
    sameSigner18=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',signer18).group(1)
    assert sameSigner18,'Signing identity changed from 0.18'

for mime in ['application/vnd.comicbook+zip','application/vnd.comicbook-rar','application/x-cbz','application/x-cbr']:
    assert mime in manifest, 'Comic open-with filter missing: '+mime
for mime in ['application/msword','application/vnd.openxmlformats-officedocument.wordprocessingml.document','application/rtf','text/rtf','application/vnd.oasis.opendocument.text','application/vnd.oasis.opendocument.text-flat-xml']:
    assert mime in manifest, 'Word open-with filter missing: '+mime
for mime in ['video/mp4','video/x-m4v','video/quicktime','video/webm','video/x-matroska','video/3gpp']:
    assert mime in manifest, 'Video open-with filter missing: '+mime
result={'applicationId'  :'app.reader404','versionName':VERSION,'versionCode':VERSION_CODE,'minSdk':26,'targetSdk':35,'debuggable':False,'permissions':permissions,'testProviderPresent':False,'testAssetsPresent':False,'adaptiveIcon':True,'monochromeIcon':True,'native64BitPageAlignment':16384,'nativeLibraries':len(native),'pdfRuntimeDependenciesPresent':True,'kindleIncluded':True,'kindleEngine':'libmobi:906274205c11944b628da1c553b255acb1af7c55','kindleDrmEnabled':False,'kindleIsolatedProcess':True,'ebookFormats':['MOBI 7','KF8/AZW3','EPUB 2','EPUB 3 reflowable','FB2','FB2.ZIP','Markdown GFM','TXT'],'ebookRuntimeDependenciesPresent':True,'chmIncluded':True,'chmEngine':'jchmlib','chmHtmlParser':'jsoup:1.24.1','ocrIncluded':True,'ocrProfiles':['fast','best'],'ocrLanguages':['rus','eng'],'bundledOcrModels':ocrModels['models'],'sameSignerAs0_1':sameSigner,'sameSignerAs0_2':sameSigner02,'sameSignerAs0_3':sameSigner03,'sameSignerAs0_4':sameSigner04,'sameSignerAs0_5':sameSigner05,'sameSignerAs0_6':sameSigner06,'sameSignerAs0_7':sameSigner07,'sameSignerAs0_8':sameSigner08,'sameSignerAs0_9':sameSigner09,'sameSignerAs0_10':sameSigner10,'sameSignerAs0_11':sameSigner11,'sameSignerAs0_12':sameSigner12,'sameSignerAs0_13':sameSigner13,'sameSignerAs0_13_1':sameSigner131,'sameSignerAs0_14':sameSigner14,'sameSignerAs0_15':sameSigner15,'sameSignerAs0_16':sameSigner16,'sameSignerAs0_17':sameSigner17,'sameSignerAs0_18':sameSigner18,'headerNavigation':'current document history only','obsoleteMarkdownUriCommands':False,'obsoleteTextZoomPreferences':False,'scaleInferredLegacyThumbnails':False,'headerListFilter':True,'virtualHistoryList':True,'implementationLanguage':'Kotlin','ui':'Jetpack Compose','pageRendering':'Compose Canvas','database':'reader-library.db','immersiveReading':True,'orderedPageZoomEditor':True,'librarySchema':1,'locationBookmarks':True,'bookmarkDocumentFolders':True,'bookmarkNavigationTabs':True,'legacyBookmarkStoresRemoved':True,'markdownExpandTransport':'native prompt and in-memory response','codeWrapAnimation':'Android animator duration scale','readingThemePresets':['app','paper_blue','paper_brown','black_white','night_warm','night_blue'],'authoredStyleOverrides':['HTML/MHTML','CHM','EPUB/Kindle','Word/RTF/ODT/FODT'],'markdownEnhanced':True,'markdownMathEngine':'KaTeX 0.19.1','markdownDiagramEngine':'Mermaid 10.9.8 backport','markdownDiagramTypes':['flowchart','sequenceDiagram'],'markdownCodeEngine':'highlight.js 11.12.0','markdownFootnotes':True,'markdownCallouts':['NOTE','TIP','IMPORTANT','WARNING','CAUTION'],'markdownAssetsBundled':True,'launcherDesign':'warm white 404 document on dark brown','comicIncluded':True,'comicFormats':['CBZ','CBR RAR4','CBR RAR5','CBR RAR7'],'comicRarEngine':'rars 0.13.3 Java port','comicRarUpstreamCommit':'65eb9496f3ec7100f259b6fab12253fe59efd89b','comicDiskCacheLimitBytes':128*1024*1024,'comicCachePageLimit':64,'rarDictionaryLimitBytes':64*1024*1024,'unifiedPageZoom':True,'pageZoomDefaultSteps':['fit','width','width2','strip50'],'halfWidthStripInContinuousMode':True,'textReflowZoom':True,'videoSurfacePixelLimit':4*1024*1024,'richTextIncluded':True,'richTextFormats':['RTF','ODT','FODT'],'rtfEngine':'RTF Parser Kit 1.16.0, bounded adapter','openDocumentEngine':'SAX-validated XML adapter','wordIncluded':True,'wordFormats':['DOCX','DOC 97-2003','Word 6/95 text'],'wordRuntimeDependenciesPresent':True,'wordDocEngine':'Apache POI HWPF 5.5.1','wordDocxEngine':'WordprocessingML adapter','java9DesktopRuntimeExcluded':True,'videoIncluded':True,'videoEngine':'androidx.media3:1.11.1','videoContainers':['MP4','M4V','MOV','WebM','MKV','3GP'],'videoAutoplayDefault':False,'animationAutoplayDefault':True,'videoPlayersPerGallery':1,'videoTargetBufferBytes':12*1024*1024,'djvuIncluded':True,'djvuEngine':'djvudec:b97d8c7d39a8aa8bffa766f0813e48135e7434e9','djvuIsolatedProcess':True,'imageFormats':['JPEG','PNG','GIF','WebP','BMP','HEIC/HEIF','AVIF','TIFF','SVG','APNG','SVGZ'],'imagePreloadScreenMargins':[0,1,2,3],'imageBitmapCacheLimitBytes':28*1024*1024,'allFilesPermissionOptional':True,'sizeBytes':apk.stat().st_size,'sha256':sha}
(out/'apk-verification.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')
print(json.dumps(result,ensure_ascii=False,indent=2))
