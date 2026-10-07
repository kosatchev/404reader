#!/usr/bin/env python3
"""Check the packaged release identity, minimum SDK, permissions and fixture isolation."""
from pathlib import Path
import hashlib,json,re,subprocess,zipfile
from release_config import VERSION, VERSION_CODE, STEM
root=Path(__file__).resolve().parents[1]
apk=root/'releases'/(STEM+'.apk')
sdk_value=next(x.split('=',1)[1] for x in (root/'local.properties').read_text().splitlines() if x.startswith('sdk.dir='))
sdk=Path(sdk_value.replace('\\:',':').replace('\\\\','\\'))
aapt=sdk/'build-tools/36.0.0/aapt2'
badging=subprocess.run([str(aapt),'dump','badging',str(apk)],capture_output=True,text=True,check=True).stdout
for text in ["name='app.reader404'", f"versionCode='{VERSION_CODE}'", f"versionName='{VERSION}'", "minSdkVersion:'26'", "targetSdkVersion:'35'"]:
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
    assert 'assets/NOTICE_PDF.txt' in z.namelist()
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
            native.append({'file':name,'bits':64 if is64 else 32,'loadAlignments':alignments})
    assert len(native)==8,native
    assert {item['file'].split('/')[1] for item in native}=={'arm64-v8a','armeabi-v7a','x86','x86_64'}
    (root/'releases/checks/native-libraries.json').write_text(json.dumps(native,indent=2)+'\n')
    assert not any(name.startswith(('assets/site/','assets/archives/','assets/pdf/')) for name in z.namelist())
    assert not any(b'FixtureProvider' in z.read(name) for name in z.namelist() if name.endswith('.dex'))
alignment=subprocess.run([str(sdk/'build-tools/36.0.0/zipalign'),'-c','-P','16','4',str(apk)],capture_output=True,text=True,check=True)
sha=hashlib.sha256(apk.read_bytes()).hexdigest()
expected=(root/'releases/SHA256SUMS').read_text().splitlines()[0].split()[0]
assert expected==sha
out=root/'releases/checks';out.mkdir(parents=True,exist_ok=True)
(out/'apk-badging.txt').write_text(badging)
(out/'apk-manifest.txt').write_text(manifest)
signerTool=sdk/'build-tools/36.0.0/apksigner'
currentSigner=subprocess.run([str(signerTool),'verify','--print-certs',str(apk)],capture_output=True,text=True,check=True).stdout
currentDigest=re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',currentSigner).group(1)
previous=root/'releases/404reader-0.1-r4.apk'
sameSigner=None
if previous.exists():
    oldSigner=subprocess.run([str(signerTool),'verify','--print-certs',str(previous)],capture_output=True,text=True,check=True).stdout
    sameSigner=currentDigest==re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)',oldSigner).group(1)
    assert sameSigner,'Signing identity changed from 0.1'
result={'applicationId' :'app.reader404','versionName':VERSION,'versionCode':VERSION_CODE,'minSdk':26,'targetSdk':35,'debuggable':False,'permissions':permissions,'testProviderPresent':False,'testAssetsPresent':False,'adaptiveIcon':True,'monochromeIcon':True,'native64BitPageAlignment':16384,'nativeLibraries':len(native),'ocrIncluded':False,'sameSignerAs0_1':sameSigner,'sizeBytes':apk.stat().st_size,'sha256':sha}
(out/'apk-verification.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')
print(json.dumps(result,ensure_ascii=False,indent=2))
