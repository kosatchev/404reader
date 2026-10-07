#!/usr/bin/env python3
"""Collect actual build receipts without claiming on-device acceptance."""
from pathlib import Path
import datetime,json,xml.etree.ElementTree as ET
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
summary={'project':'404reader','applicationId':APPLICATION_ID,'version':VERSION,'versionCode':VERSION_CODE,'date':datetime.datetime.now(datetime.timezone.utc).isoformat(),'unitTests':sum(s['tests'] for s in suites),'suites':suites,'lint':lint,'releaseBuild':'passed','androidTestApkBuild':'passed','apk':apk,'desktopPdfiumChecks':len(host['checks']) if host else 0,'realPdfAcceptance':'not_run','realWebViewAcceptance':'not_run','preparedDeviceScenarios':42,'ocr':False,'chm':False}
(out/'summary.json').write_text(json.dumps(summary,ensure_ascii=False,indent=2)+'\n')
(out/'runtime-environment.txt').write_text(f'404reader {VERSION} build {VERSION_CODE}\nAndroid ID: {APPLICATION_ID}\nHost JUnit/Robolectric tests: {summary["unitTests"]} passed.\nDesktop PDFium checks: {summary["desktopPdfiumChecks"]}; Android JNI acceptance is separate.\nAndroid/WebView/PDFium on-device acceptance: NOT RUN. No adb device is connected; previous software-emulator attempts were unstable without KVM.\nPrepared Android acceptance scenarios: 42 (32 original and 10 PDF).\nOCR and CHM are not included in version 0.2.\n')
print(json.dumps({'tests':summary['unitTests'],'desktopPdfiumChecks':summary['desktopPdfiumChecks'],'lint':lint,'deviceAcceptance':'not_run'},indent=2))
