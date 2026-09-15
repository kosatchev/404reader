#!/usr/bin/env python3
"""Check the packaged release identity, minimum SDK, permissions and fixture isolation."""
from pathlib import Path
import hashlib,json,re,subprocess,zipfile
root=Path(__file__).resolve().parents[1]
apk=root/'releases/404reader-0.1.apk'
sdk_value=next(x.split('=',1)[1] for x in (root/'local.properties').read_text().splitlines() if x.startswith('sdk.dir='))
sdk=Path(sdk_value.replace('\\:',':').replace('\\\\','\\'))
aapt=sdk/'build-tools/36.0.0/aapt2'
badging=subprocess.run([str(aapt),'dump','badging',str(apk)],capture_output=True,text=True,check=True).stdout
for text in ["name='app.reader404'", "versionCode='4'", "versionName='0.1'", "minSdkVersion:'26'", "targetSdkVersion:'35'"]:
    assert text in badging,text
assert 'application-debuggable' not in badging
assert "application-label:'404reader'" in badging
assert "application-label-ru:'404reader'" in badging
assert "launchable-activity: name='app.reader404.MainActivity'" in badging
permissions=re.findall(r"uses-permission: name='([^']+)'",badging)
assert permissions==['android.permission.INTERNET'],permissions
manifest=subprocess.run([str(aapt),'dump','xmltree',str(apk),'--file','AndroidManifest.xml'],capture_output=True,text=True,check=True).stdout
assert 'FixtureProvider' not in manifest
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
    assert not any(name.startswith(('assets/site/','assets/archives/')) for name in z.namelist())
    assert not any(b'FixtureProvider' in z.read(name) for name in z.namelist() if name.endswith('.dex'))
sha=hashlib.sha256(apk.read_bytes()).hexdigest()
expected=(root/'releases/SHA256SUMS').read_text().splitlines()[0].split()[0]
assert expected==sha
out=root/'releases/checks';out.mkdir(parents=True,exist_ok=True)
(out/'apk-badging.txt').write_text(badging)
(out/'apk-manifest.txt').write_text(manifest)
result={'applicationId':'app.reader404','versionName':'0.1','versionCode':4,'minSdk':26,'targetSdk':35,'debuggable':False,'permissions':permissions,'testProviderPresent':False,'testAssetsPresent':False,'adaptiveIcon':True,'monochromeIcon':True,'sizeBytes':apk.stat().st_size,'sha256':sha}
(out/'apk-verification.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')
print(json.dumps(result,ensure_ascii=False,indent=2))
