#!/usr/bin/env python3
"""Run explicitly selected suites in the isolated QA package, preserving user app data."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from pathlib import Path
import argparse, datetime, hashlib, json, re, subprocess
from release_config import VERSION, VERSION_CODE, CHECKS
ROOT=Path(__file__).resolve().parents[2]
p=argparse.ArgumentParser();p.add_argument('--adb',type=Path,required=True);p.add_argument('--serial',required=True);p.add_argument('--suites',nargs='+',required=True);p.add_argument('--read-existing-log',action='store_true');p.add_argument('--viewer-apk',type=Path,default=ROOT/'app/build/outputs/apk/debug/app-debug.apk');p.add_argument('--test-apk',type=Path,default=ROOT/'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk');a=p.parse_args()
allowed={'markdown-search','rendered-search-ui','rendered-search','portable-data','file-dialogs','spreads','format-settings','media-playback','reader-navigation','text-pages','page-colors','document-menu','reading-flow','workspace','reader-compose','lifecycle','chrome','folders','markdown','books','chm','pdf','djvu','images','kindle','comics','office','fullscreen','native'}
allowed.update({'format-switch', 'rendered-search-resume', 'webview-handoff', 'zim-recovery', 'zim', 'zim-split', 'chm-layout'})
assert set(a.suites)<=allowed
adb=[str(a.adb.resolve()),'-s',a.serial]
def shell(*command):return subprocess.check_output([*adb,'shell',*command],text=True).strip()
viewer=a.viewer_apk;test=a.test_apk
hashes={'viewerApkSha256':hashlib.sha256(viewer.read_bytes()).hexdigest(),'testApkSha256':hashlib.sha256(test.read_bytes()).hexdigest()}
for package,expected in [('app.reader404.qa',hashes['viewerApkSha256']),('app.reader404.qa.test',hashes['testApkSha256'])]:
    installed=shell('pm','path',package).splitlines()[0].removeprefix('package:')
    assert shell('sha256sum',installed).split()[0]==expected,package+' does not match the built APK'
out=ROOT/CHECKS;out.mkdir(parents=True,exist_ok=True)
for suite in a.suites:
    logPath=out/('qa-'+suite+'.txt')
    if a.read_existing_log:
        log=logPath.read_text()
        commandSucceeded=True
    else:
        result=subprocess.run([*adb,'shell','am','instrument','-w','-r','-e','suite',suite,'app.reader404.qa.test/app.reader404.AcceptanceRunner'],capture_output=True,text=True,timeout=360)
        log=result.stdout+result.stderr
        logPath.write_text(log)
        commandSucceeded=result.returncode==0
    success=commandSucceeded and re.search(r'INSTRUMENTATION_CODE:\s*-1\b',log) and not re.search(r'\bFAIL\b|INSTRUMENTATION_FAILED|shortMsg=',log)
    if not success:
        (out/('qa-'+suite+'.json')).write_text(json.dumps({'status':'failed','suite':suite,'versionCode':VERSION_CODE,**hashes},indent=2)+'\n')
    assert success,(suite,log[-5000:])
    checks={int(number):name for number,name in re.findall(r'(?:^|stream=)PASS (\d+) ([^\n]+)',log,re.M)}
    assert checks and sorted(checks)==list(range(1,max(checks)+1)),suite
    receipt={'status':'passed','suite':suite,'version':VERSION,'versionCode':VERSION_CODE,'serial':a.serial,'model':shell('getprop','ro.product.model'),'android':shell('getprop','ro.build.version.release'),'date':datetime.datetime.now(datetime.timezone.utc).isoformat(),**hashes,'checks':[{'name':checks[i],'status':'passed'} for i in sorted(checks)],'package':'app.reader404.qa','mainApplicationCleared':False}
    (out/('qa-'+suite+'.json')).write_text(json.dumps(receipt,ensure_ascii=False,indent=2)+'\n')
    print(suite,len(checks),'passed',flush=True)
