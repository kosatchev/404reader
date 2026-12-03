#!/usr/bin/env python3
"""Build, verify and collect 404reader. Requires a full JDK 21 and Android SDK."""
from release_config import CHECKS
from pathlib import Path
import argparse, hashlib, json, os, shutil, subprocess, sys
from release_config import VERSION, VERSION_CODE, APPLICATION_ID, STEM
root=Path(__file__).resolve().parents[1]
os.chdir(root)
parser=argparse.ArgumentParser();parser.add_argument('--offline',action='store_true');parser.add_argument('--checks-only',action='store_true',help='Run tests, lint and debug/test builds without release signing or publishing.');parser.add_argument('--isolated-device-tests',action='store_true',help='Build the separate app.reader404.qa debug package.');parser.add_argument('--low-memory',action='store_true',help='Use smaller heaps and one CPU for shared build machines. All checks still run.');args=parser.parse_args()
env=os.environ.copy()
if not env.get('JAVA_HOME'):
    candidates=[Path('/usr/lib/jvm/java-21-openjdk-amd64')]+list((root/'.cache/jdk21').glob('jdk-*'))
    for candidate in candidates:
        if (candidate/'bin/javac').exists():env['JAVA_HOME']=str(candidate);break
jdk=Path(env.get('JAVA_HOME',''))
if not jdk.is_absolute() or not (jdk/'bin/javac').exists():raise SystemExit('Set JAVA_HOME to a full JDK 21 or newer.')
version=subprocess.run([str(jdk/'bin/javac'),'-version'],capture_output=True,text=True,check=True).stdout
if int(version.split()[1].split('.')[0])<21:raise SystemExit('PDFium 2.0.3 requires JDK 21 or newer to build the app.')
if not (root/'local.properties').exists():
    value=env.get('ANDROID_HOME') or env.get('ANDROID_SDK_ROOT')
    if not value:raise SystemExit('Set ANDROID_HOME or sdk.dir in local.properties first.')
    (root/'local.properties').write_text('sdk.dir='+value.replace('\\','\\\\')+'\n')
sdk=Path(next(line.split('=',1)[1] for line in (root/'local.properties').read_text().splitlines() if line.startswith('sdk.dir=')).replace('\\:',':').replace('\\\\','\\'))
keystore=root/'.signing/404reader.p12'
if not args.checks_only and not keystore.exists():
    raise SystemExit('Release signing key is missing: restore the existing .signing/404reader.p12. No key is generated automatically.')
if not args.checks_only and not (root/'.signing/signing.properties').exists() and not all(env.get('READER_SIGNING_'+name) for name in ['STOREPASSWORD','KEYPASSWORD','KEYALIAS']):
    raise SystemExit('Provide ignored .signing/signing.properties or READER_SIGNING_STOREPASSWORD / KEYPASSWORD / KEYALIAS.')
subprocess.run([sys.executable,str(root/'tools/fetch_ocr_models.py'),'--verify'],check=True)
subprocess.run([sys.executable,str(root/'tools/fetch_markdown_assets.py'),'--verify'],check=True)
# Fresh processes bound compiler, test worker and dex/lint native memory separately.
base=['./gradlew','--no-daemon','--max-workers=1','-Pkotlin.compiler.execution.strategy=in-process','-PtestForkEvery=2']
if args.offline:base.append('--offline')
if args.isolated_device_tests:base.append('-PisolatedDeviceTest=true')
phases=[
    (512,[':app:compileDebugUnitTestJavaWithJavac',':app:compileDebugAndroidTestJavaWithJavac']),
    (384,[':app:testDebugUnitTest']),
    (512,[':app:compileReleaseJavaWithJavac']),
    (768 if args.low_memory else 1024,[':app:lintDebug']),
    (768 if args.low_memory else 1024,[':app:lintRelease']),
    (768 if args.low_memory else 1024,[':app:assembleRelease']),
    (768 if args.low_memory else 1024,[':app:assembleDebug',':app:assembleDebugAndroidTest',':app:writeRuntimeDependencies']),
]
if args.checks_only:
    phases=[phase for phase in phases if ':app:assembleRelease' not in phase[1]]
for memory,tasks in phases:
    vm=f'-Xmx{memory}m -XX:+UseSerialGC -XX:ActiveProcessorCount={1 if args.low_memory else 2}'
    if args.low_memory and memory>=640: vm+=' -XX:NewRatio=8 -XX:MaxMetaspaceSize=320m -XX:ReservedCodeCacheSize=64m -XX:MaxDirectMemorySize=64m'
    subprocess.run(base+['-Dorg.gradle.jvmargs='+vm]+tasks,check=True,env=env)

if args.checks_only:
    print('Checks complete. Reports: app/build/reports; debug/test APKs: app/build/outputs/apk. Device tests were not run.')
    raise SystemExit(0)

meta=json.loads((root/'app/build/outputs/apk/release/output-metadata.json').read_text());element=meta['elements'][0]
assert meta['applicationId']==APPLICATION_ID and element['versionName']==VERSION and element['versionCode']==VERSION_CODE
out=root/'releases';out.mkdir(exist_ok=True);apk=out/(STEM+'.apk')
shutil.copy2(root/'app/build/outputs/apk/release'/element['outputFile'],apk)
signature=subprocess.run([str(sdk/'build-tools/36.0.0/apksigner'),'verify','--verbose','--print-certs',str(apk)],check=True,env=env,capture_output=True,text=True)
(out/(STEM+'-signature.txt')).write_text(signature.stdout)
sha=hashlib.sha256(apk.read_bytes()).hexdigest();(out/'SHA256SUMS').write_text(sha+'  '+apk.name+'\n')
checks=root/CHECKS;checks.mkdir(exist_ok=True)
for p in (root/'app/build/test-results/testDebugUnitTest').glob('TEST-*.xml'):shutil.copy2(p,checks/p.name)
for variant in ['debug','release']:
    p=root/('app/build/reports/lint-results-'+variant+'.xml');shutil.copy2(p,checks/p.name)
shutil.copy2(root/'app/build/reports/runtime-dependencies.txt',checks/'runtime-dependencies.txt')
verified=subprocess.run([sys.executable,str(root/'tools/verify_apk.py')],env=env,capture_output=True,text=True)
(checks/'apk-verification.log').write_text(verified.stdout+verified.stderr);verified.check_returncode()
subprocess.run([sys.executable,str(root/'tools/collect_checks.py')],check=True,env=env)
print(apk);print('SHA-256 '+sha)
