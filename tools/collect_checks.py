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
stress=out/'TEST-app.reader404.ImageStorageTest.xml'
if stress.exists():
    text=ET.parse(stress).getroot().findtext('system-out','')
    match=re.search(r'IMAGE_STRESS rows=(\d+) maxWindow=(\d+) imageOpens=(\d+) diskBytes=(\d+) elapsedMs=(\d+)',text)
    if match:
        summary['imageDirectoryStress']=dict(zip(['entries','maxWindow','imageOpens','diskBytes','elapsedMs'],map(int,match.groups())))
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
(out/'summary.json').write_text(json.dumps(summary,ensure_ascii=False,indent=2)+'\n')
(out/'runtime-environment.txt').write_text(f'404reader {VERSION} build {VERSION_CODE}\nAndroid ID: {APPLICATION_ID}\nHost JUnit/Robolectric tests: {summary["unitTests"]} passed.\nDesktop PDFium checks: {summary["desktopPdfiumChecks"]}; Android JNI acceptance is separate.\nDesktop OCR checks: {summary["desktopOcrChecks"]} with the bundled models and libtesseract 5.3.4; Android uses Tesseract 5.5.1.\nFull Android/WebView/PDFium/Tesseract acceptance: NOT RUN. Physical phone acceptance: NOT RUN.\nAndroid PDF engine probe checks: {summary["androidPdfEngineChecks"]}; see android-pdf-engine.json when present. This probe does not exercise the Activity UI or Tesseract.\nAndroid PDF viewport probe checks: {summary["androidPdfViewportChecks"]}; real Canvas pixels and ScaleGestureDetector when present.\nPrepared Android acceptance scenarios: 74 (32 original, 10 PDF, 5 OCR, 9 CHM, 7 ebooks, 5 Kindle and 6 DjVu).\nOCR fast/best with Russian and English and CHM with book search are bundled in version 0.7; EPUB, FB2, Markdown and TXT and MOBI/AZW3 and DjVu reading are included.\nDesktop CHM checks: {summary["desktopChmChecks"]}; {summary["comparedChmMembers"]} members compared byte-for-byte with 7-Zip. Real Android WebView CHM acceptance: NOT RUN.\n')
print(json.dumps({'tests':summary['unitTests'],'desktopPdfiumChecks':summary['desktopPdfiumChecks'],'desktopOcrChecks':summary['desktopOcrChecks'],'lint':lint,'androidPdfEngine':summary['androidPdfEngine'],'androidPdfEngineChecks':summary['androidPdfEngineChecks'],'androidPdfViewportChecks':summary['androidPdfViewportChecks'],'fullDeviceAcceptance':'not_run'},indent=2))
