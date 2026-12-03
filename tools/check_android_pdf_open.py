#!/usr/bin/env python3
"""Check release PDFium in Android Runtime without installing or launching the UI."""
from release_config import CHECKS
from pathlib import Path
import argparse, hashlib, json, os, shlex, subprocess, tempfile, zipfile
from release_config import STEM, VERSION_CODE

root=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--serial',required=True,help='Explicit adb device or emulator serial')
parser.add_argument('--adb',type=Path)
parser.add_argument('--viewport',action='store_true',help='Also test native PDF view pixels, cropping and gestures')
args=parser.parse_args()
sdk=Path(next(x.split('=',1)[1] for x in (root/'local.properties').read_text().splitlines() if x.startswith('sdk.dir=')))
adb=[str(args.adb or sdk/'platform-tools/adb'),'-s',args.serial]
apk=root/'releases'/(STEM+'.apk')
meta=json.loads((root/CHECKS/'apk-verification.json').read_text())
assert hashlib.sha256(apk.read_bytes()).hexdigest()==meta['sha256']
abi=subprocess.run(adb+['shell','getprop','ro.product.cpu.abi'],capture_output=True,text=True,check=True,timeout=30).stdout.strip()
api=subprocess.run(adb+['shell','getprop','ro.build.version.sdk'],capture_output=True,text=True,check=True,timeout=30).stdout.strip()
assert abi in {'x86','x86_64','arm64-v8a','armeabi-v7a'},abi
candidates=[Path(os.environ.get('JAVA_HOME','/missing'))]+list((root/'.cache/jdk21').glob('jdk-*'))
jdk=next((p for p in candidates if (p/'bin/javac').exists()),None)
if jdk is None:raise SystemExit('Set JAVA_HOME to the full JDK used for the build.')
platform=next((p for p in [sdk/'platforms/android-37.0/android.jar',sdk/'platforms/android-37/android.jar'] if p.exists()),None)
if platform is None:raise SystemExit('Android SDK 37 is required.')
classes=root/'app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes'
if not classes.exists():raise SystemExit('Build the app first with tools/build_release.py.')
env=os.environ.copy();env['JAVA_HOME']=str(jdk)
env['JAVA_OPTS']='-Xmx256m -XX:ActiveProcessorCount=2'
remote='/data/local/tmp/reader404-pdf-probe'
with tempfile.TemporaryDirectory(prefix='reader404-pdf-') as temp:
    work=Path(temp)
    sources=[root/'tools/probes/PdfOpenProbe.java']
    if args.viewport:sources.append(root/'tools/probes/PdfViewportProbe.java')
    subprocess.run([str(jdk/'bin/javac'),'-J-Xmx256m','--release','17','-cp',str(platform)+os.pathsep+str(classes),'-d',str(work)]+[str(p) for p in sources],check=True)
    subprocess.run([str(sdk/'build-tools/36.0.0/d8'),'--min-api','26','--lib',str(platform),'--output',str(work/'probe.jar'),]+[str(p) for p in work.rglob('*.class')],env=env,check=True)
    libs=work/'lib';libs.mkdir()
    with zipfile.ZipFile(apk) as z:
        for name in ['libpdfium.so','libpdfiumandroid.so']:(libs/name).write_bytes(z.read('lib/'+abi+'/'+name))
    subprocess.run(adb+['shell','mkdir','-p',remote+'/lib'],check=True,timeout=30)
    for local,destination in [(apk,'app.apk'),(work/'probe.jar','probe.jar'),(root/'testdata/pdf/reader.pdf','reader.pdf')]+[(p,'lib/'+p.name) for p in libs.iterdir()]:
        subprocess.run(adb+['push','-Z',str(local),remote+'/'+destination],check=True,timeout=300)
    command='CLASSPATH='+shlex.quote(remote+'/app.apk:'+remote+'/probe.jar')+' LD_LIBRARY_PATH='+shlex.quote(remote+'/lib')+' app_process -Djava.library.path='+shlex.quote(remote+'/lib')+' /system/bin app.reader404.PdfOpenProbe '+shlex.quote(remote+'/lib')+' '+shlex.quote(remote+'/reader.pdf')
    run=subprocess.run(adb+['shell',command],capture_output=True,text=True,timeout=180)
output=run.stdout+run.stderr
print(output)
out=root/CHECKS;out.mkdir(exist_ok=True)
(out/'android-pdf-engine.txt').write_text(output)
checks=[{'name':name,'status':'passed' if needle in output and run.returncode==0 else 'failed'} for name,needle in [('open_four_pages','Pages 4'),('extract_cyrillic','ёжик'),('native_text_search','Search 1'),('render_page','Rendered 420x600')]]
report={'versionCode':VERSION_CODE,'apkSha256':meta['sha256'],'environment':'Android emulator' if args.serial.startswith('emulator-') else 'Android adb device','api':int(api),'abi':abi,'method':'app_process with release APK classes and its extracted native libraries','uiTested':False,'ocrTested':False,'checks':checks}
(out/'android-pdf-engine.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
assert run.returncode==0 and 'PDF OPEN PASSED' in output and all(c['status']=='passed' for c in checks),'Android PDF engine check failed'

if args.viewport:
    command='CLASSPATH='+shlex.quote(remote+'/app.apk:'+remote+'/probe.jar')+' LD_LIBRARY_PATH='+shlex.quote(remote+'/lib')+' app_process -Djava.library.path='+shlex.quote(remote+'/lib')+' /system/bin app.reader404.PdfViewportProbe '+shlex.quote(remote+'/lib')+' '+shlex.quote(remote+'/reader.pdf')+' '+shlex.quote(remote+'/app.apk')+' '+shlex.quote(remote)
    run=subprocess.run(adb+['shell',command],capture_output=True,text=True,timeout=300)
    output=run.stdout+run.stderr
    print(output)
    (out/'android-pdf-viewport.txt').write_text(output)
    names=['native_initial_pixels','zoom_keeps_rendered_pixels','four_sided_individual_crops','cropped_continuous_has_no_gaps','paged_shows_one_page','pinch_enters_configured_grid','thumbnail_returns_to_reading']
    report={'versionCode':VERSION_CODE,'apkSha256':meta['sha256'],'api':int(api),'abi':abi,'environment':'Android emulator' if args.serial.startswith('emulator-') else 'Android adb device','method':'Headless Android PdfCanvas with release PDFium, real pixels and ScaleGestureDetector','fullActivityUiTested':False,'ocrTested':False,'checks':[{'name':name,'status':'passed' if ('PASS '+name) in output and run.returncode==0 else 'failed'} for name in names]}
    (out/'android-pdf-viewport.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    assert run.returncode==0 and 'PDF VIEWPORT PASSED' in output and all(c['status']=='passed' for c in report['checks']),'Android PDF viewport check failed'
    for name in ['pdf-page.png','pdf-zoom.png','pdf-cropped.png','pdf-scroll.png','pdf-grid.png']:
        subprocess.run(adb+['pull',remote+'/'+name,str(out/name)],check=True,timeout=60)
