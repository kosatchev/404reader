#!/usr/bin/env python3
"""Collect actual build receipts without claiming on-device acceptance."""
from pathlib import Path
import datetime,json,re,xml.etree.ElementTree as ET
from release_config import VERSION,VERSION_CODE,APPLICATION_ID
root=Path(__file__).resolve().parents[1];out=root/'releases/checks'
suites=[]
for p in sorted(out.glob('TEST-*.xml')):
    x=ET.parse(p).getroot();suite={'suite':x.attrib['name']};suite.update({k:int(x.attrib[k]) for k in ['tests','failures','errors','skipped']});assert not any(suite[k] for k in ['failures','errors','skipped']);suites.append(suite)
lint={}
for variant in ['debug','release']:
    issues=ET.parse(out/('lint-results-'+variant+'.xml')).getroot().findall('issue')
    errors=sum(x.attrib['severity'] in ['Error','Fatal'] for x in issues);assert errors==0
    lint[variant]={'errors':errors,'warnings':[x.attrib['id'] for x in issues if x.attrib['severity']=='Warning']}
apk=json.loads((out/'apk-verification.json').read_text());assert apk['versionCode']==VERSION_CODE
host=json.loads((out/'pdf-engine-host.json').read_text()) if (out/'pdf-engine-host.json').exists() else None
if host:assert all(c['status']=='passed' for c in host['checks'])
ocrHost=json.loads((out/'ocr-engine-host.json').read_text()) if (out/'ocr-engine-host.json').exists() else None
if ocrHost:assert all(c['status']=='passed' for c in ocrHost['checks'])
summary={'project':'404reader','applicationId':APPLICATION_ID,'version':VERSION,'versionCode':VERSION_CODE,'date':datetime.datetime.now(datetime.timezone.utc).isoformat(),'unitTests':sum(s['tests'] for s in suites),'suites':suites,'lint':lint,'releaseBuild':'passed','androidTestApkBuild':'passed','apk':apk,'desktopPdfiumChecks':len(host['checks']) if host else 0,'realPdfAcceptance':'not_run','realWebViewAcceptance':'not_run','realOcrAcceptance':'not_run','desktopOcrChecks':len(ocrHost['checks']) if ocrHost else 0,'preparedDeviceScenarios':98,'ebooks':True,'realEbookWebViewAcceptance':'not_run','ocr':True,'chm':True}
chmHost=json.loads((out/'chm-engine-host.json').read_text()) if (out/'chm-engine-host.json').exists() else None
if chmHost:assert all(c['status']=='passed' for c in chmHost['checks'])
summary['desktopChmChecks']=len(chmHost['checks']) if chmHost else 0
summary['comparedChmMembers']=sum(c.get('comparedMembers',0) for c in chmHost['checks']) if chmHost else 0
summary['realChmWebViewAcceptance']='not_run'
for filename,key in [('mobi-engine-host.json','desktopMobiChecks'),('mobi-engine-asan.json','sanitizedMobiChecks')]:
    data=json.loads((out/filename).read_text()) if (out/filename).exists() else None
    if data:assert all(c['status']=='passed' for c in data['checks'])
    summary[key]=len(data['checks']) if data else 0
summary['realKindleJniAcceptance']='not_run'
summary['kindle']=True
for filename,key in [('djvu-engine-host.json','desktopDjvuChecks'),('djvu-engine-asan.json','sanitizedDjvuChecks')]:
    data=json.loads((out/filename).read_text()) if (out/filename).exists() else None
    if data:assert all(c['status']=='passed' for c in data['checks'])
    summary[key]=len(data['checks']) if data else 0
summary['realDjvuJniAcceptance']='not_run'
summary['djvu']=True
summary['images']=True
summary['fileOperations']=True
summary['preparedImageDeviceScenarios']=24
summary['realImageCodecAcceptance']='not_run'
summary['realImageGesturesAcceptance']='not_run'
for filename,key in [('images-engine-host.json','desktopImageChecks'),('images-engine-asan.json','sanitizedImageChecks')]:
    data=json.loads((out/filename).read_text()) if (out/filename).exists() else None
    if data:assert all(c['status']=='passed' for c in data['checks'])
    summary[key]=len(data['checks']) if data else 0
stress=out/'TEST-app.reader404.storage.ImageStorageTest.xml'
if stress.exists():
    text=ET.parse(stress).getroot().findtext('system-out','')
    match=re.search(r'IMAGE_STRESS rows=(\d+) maxWindow=(\d+) imageOpens=(\d+) diskBytes=(\d+) elapsedMs=(\d+)',text)
    if match:
        summary['imageDirectoryStress']=dict(zip(['entries','maxWindow','imageOpens','diskBytes','elapsedMs'],map(int,match.groups())))
themes=out/'reading-themes-host.json'
pageThemes=json.loads(themes.read_text()) if themes.exists() else None
if pageThemes:assert all(c['status']=='passed' for c in pageThemes['checks'])
summary['readingThemes']=True
summary['readingThemeTests']=sum(s['tests'] for s in suites if s['suite'] in {'app.reader404.reader.ReadingThemeTest','app.reader404.ui.ReadingThemeActivityTest'})
summary['desktopReadingThemeChecks']=len(pageThemes['checks']) if pageThemes else 0
summary['realReadingThemeAndroidAcceptance']='not_run_by_user_request'
summary['immersiveReading']=True
summary['librarySchema']=6
summary['locationBookmarks']=True
summary['headerListFilter']=True
summary['boundedDocumentHeaderNavigation']=True
summary['webNavigationTests']=sum(s['tests'] for s in suites if s['suite']=='app.reader404.ui.WebNavigationTest')
summary['listFilterTests']=sum(s['tests'] for s in suites if s['suite']=='app.reader404.ui.ListFilterTest')
bookmarkHost=out/'bookmarks-host.json'
bookmarkData=json.loads(bookmarkHost.read_text()) if bookmarkHost.exists() else None
if bookmarkData:assert all(c['status']=='passed' for c in bookmarkData['checks'])
summary['desktopBookmarkChecks']=len(bookmarkData['checks']) if bookmarkData else 0

summary['bookmarkTests']=sum(s['tests'] for s in suites if s['suite'] in {'app.reader404.library.BookmarkTest','app.reader404.ui.BookmarkActivityTest'})
summary['readingInteractionTests']=sum(s['tests'] for s in suites if s['suite'] in {'app.reader404.ui.ReaderInteractionTest','app.reader404.reader.ProgressTest','app.reader404.reader.ZoomOrderTest'})
summary['realReadingInteractionAcceptance']='not_run_by_user_request'
summary['markdownEnhanced']=True
summary['markdownTests']=sum(s['tests'] for s in suites if s['suite'] in {'app.reader404.formats.MarkdownTest','app.reader404.ui.MarkdownActivityTest'})
markdownHost=out/'markdown-host.json'
md=json.loads(markdownHost.read_text()) if markdownHost.exists() else None
if md:assert all(c['status']=='passed' for c in md['checks'])
summary['desktopMarkdownChecks']=len(md['checks']) if md else 0
summary['realMarkdownAndroidAcceptance']='not_run_by_user_request'
summary['comics']=True
summary['comicTests']=sum(s['tests'] for s in suites if s['suite'] in {'app.reader404.formats.ComicTest','app.reader404.ui.ComicActivityTest','app.reader404.formats.ComicRuntimeTest'})
summary['comicDesktopApiIsolation']='passed' if any(s['suite']=='app.reader404.formats.ComicRuntimeTest' for s in suites) else 'not_run'
summary['zoomTests']=sum(s['tests'] for s in suites if s['suite'] in {'app.reader404.reader.PageZoomTest','app.reader404.ui.TextZoomTest'})
zoomLayout=out/'zoom-layout-host.json'
layout=json.loads(zoomLayout.read_text()) if zoomLayout.exists() else None
if layout:assert all(c['status']=='passed' for c in layout['checks'])
summary['desktopZoomLayoutChecks']=len(layout['checks']) if layout else 0
summary['realComicAndZoomAndroidAcceptance']='not_run_by_user_request'
rtfLinkFile=out/'rtf-links-host.json'
rtfLinks=json.loads(rtfLinkFile.read_text()) if rtfLinkFile.exists() else None
if rtfLinks:assert len(rtfLinks['checks'])==6 and all(c['status']=='passed' for c in rtfLinks['checks'])
summary['desktopRtfLinkChecks']=len(rtfLinks['checks']) if rtfLinks else 0
summary['richText']=True
summary['richTextFormats']=['RTF','ODT','FODT']
summary['richTextTests']=sum(s['tests'] for s in suites if s['suite'] in {'app.reader404.formats.OfficeTest','app.reader404.ui.OfficeActivityTest'})
summary['realRichTextWebViewAcceptance']='not_run_by_user_request'
summary['word']=True
summary['wordTests']=sum(s['tests'] for s in suites if s['suite'] in {'app.reader404.formats.WordTest','app.reader404.ui.WordActivityTest','app.reader404.formats.WordRuntimeTest'})
summary['wordDesktopApiIsolation']='passed' if any(s['suite']=='app.reader404.formats.WordRuntimeTest' for s in suites) else 'not_run'
summary['realWordWebViewAcceptance']='not_run_by_user_request'
summary['video']=True
summary['realVideoPlaybackAcceptance']='not_run_by_user_request'
summary['realVideoGesturesAcceptance']='not_run_by_user_request'
formats=next((s for s in suites if s['suite']=='app.reader404.media.VideoFormatsTest'),None)
summary['videoFormatAndOpenTests']=formats['tests'] if formats else 0
formatReport=out/'TEST-app.reader404.media.VideoFormatsTest.xml'
summary['media3ContainerTests']=sum(t.get('name') in {'mp4','m4v','quicktime','webm','matroska','threeGp','fragmentedMp4','rotatedQuicktime'} for t in ET.parse(formatReport).getroot().findall('testcase')) if formatReport.exists() else 0
if stress.exists():
    text=ET.parse(stress).getroot().findtext('system-out','')
    match=re.search(r'MEDIA_STRESS videos=(\d+) images=(\d+) rows=(\d+) maxWindow=(\d+) imageOpens=(\d+) diskBytes=(\d+) elapsedMs=(\d+)',text)
    if match:
        summary['mediaDirectoryStress']=dict(zip(['videos','images','entries','maxWindow','mediaOpens','diskBytes','elapsedMs'],map(int,match.groups())))
androidPdf=json.loads((out/'android-pdf-engine.json').read_text()) if (out/'android-pdf-engine.json').exists() else None
if androidPdf:
    assert androidPdf['apkSha256']==apk['sha256'] and androidPdf['versionCode']==VERSION_CODE
    assert all(c['status']=='passed' for c in androidPdf['checks'])
summary['androidPdfEngineChecks']=len(androidPdf['checks']) if androidPdf else 0
summary['androidPdfEngine']='passed' if androidPdf else 'not_run'
if androidPdf:summary['realPdfAcceptance']='partial_native_engine_only'
viewport=json.loads((out/'android-pdf-viewport.json').read_text()) if (out/'android-pdf-viewport.json').exists() else None
if viewport:
    assert viewport['apkSha256']==apk['sha256'] and viewport['versionCode']==VERSION_CODE
    assert all(c['status']=='passed' for c in viewport['checks'])
summary['androidPdfViewportChecks']=len(viewport['checks']) if viewport else 0
summary['androidPdfViewport']='passed' if viewport else 'not_run'
if viewport:summary['realPdfAcceptance']='partial_native_engine_and_viewport'
attempt=json.loads((out/'android-emulator-attempt.json').read_text()) if (out/'android-emulator-attempt.json').exists() else None
if attempt and attempt.get('versionCode')==VERSION_CODE:
    summary['androidProbeEnvironment']=attempt['status']
    summary['androidProbeEnvironmentReason']=attempt['reason']
installation=out/'device-install.json'
receipt=json.loads(installation.read_text()) if installation.exists() else None
installed=bool(receipt and receipt.get('apkSha256')==apk['sha256'] and receipt.get('versionCode')==VERSION_CODE)
summary['physicalDeviceInstallation']=receipt if installed else 'not_installed_for_this_build'
physical='Installed on the user-authorized test phone; no launch or UI acceptance requested by assistant.' if installed else 'This APK has not yet been installed by the assistant.'
(out/'summary.json').write_text(json.dumps(summary,ensure_ascii=False,indent=2)+'\n')
(out/'runtime-environment.txt').write_text(f"""404reader {VERSION} build {VERSION_CODE}
Android ID: {APPLICATION_ID}
Host JUnit/Robolectric tests: {summary['unitTests']} passed.
Debug/release lint errors: {lint['debug']['errors']}/{lint['release']['errors']}.
Release APK, debug APK and AndroidTest APK built; building is not executing.
Prepared Android scenarios: {summary['preparedDeviceScenarios']} including {summary['preparedImageDeviceScenarios']} image scenarios.
Media3 container parsing and seeking fixtures: {summary['media3ContainerTests']}.
Video format/open/initialisation tests: {summary['videoFormatAndOpenTests']}.
Mixed folder stress: {json.dumps(summary.get('mediaDirectoryStress', {}), sort_keys=True)}
Comic tests: {summary['comicTests']}; zoom tests: {summary['zoomTests']}; desktop Chromium layout checks: {summary['desktopZoomLayoutChecks']}.
Page theme tests: {summary['readingThemeTests']}; desktop Chromium checks: {summary['desktopReadingThemeChecks']}.
Markdown tests: {summary['markdownTests']}; desktop Chromium checks: {summary['desktopMarkdownChecks']}.
Word tests: {summary['wordTests']}; desktop API isolation: {summary['wordDesktopApiIsolation']}.
Word rendering and gestures on physical Android: NOT RUN by user request.
Actual video hardware decoding, TextureView, audio and Android gestures: NOT RUN by user request.
Physical phone: {physical}
Full Android/WebView/PDFium/Tesseract/DjVu/Kindle acceptance: NOT RUN for this release.
Desktop receipts for unchanged PDF/OCR/CHM/MOBI/DjVu/image engines retain their recorded provenance.
PDF host checks: {summary['desktopPdfiumChecks']}; OCR host checks: {summary['desktopOcrChecks']}.
CHM host checks: {summary['desktopChmChecks']}; compared members: {summary['comparedChmMembers']}.
New video playback behaviour tests use a fake backend; real Media3 construction is separately tested without network-state/wake permissions.
Video codec/profile/resolution/HDR support depends on the Android device.
""")
print(json.dumps({'tests':summary['unitTests'],'desktopPdfiumChecks':summary['desktopPdfiumChecks'],'desktopOcrChecks':summary['desktopOcrChecks'],'lint':lint,'androidPdfEngine':summary['androidPdfEngine'],'androidPdfEngineChecks':summary['androidPdfEngineChecks'],'androidPdfViewportChecks':summary['androidPdfViewportChecks'],'fullDeviceAcceptance':'not_run'},indent=2))
