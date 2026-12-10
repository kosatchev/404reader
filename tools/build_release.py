#!/usr/bin/env python3
"""Build, verify and collect 404reader. Requires a full JDK 21 and Android SDK."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent / 'lib'))
from release_config import CHECKS
import build_info as bi
from android_environment import build_environment
from local_signing import signing_environment
from build_workflow import verification_phases, jvm_options, collect_reports, export_qa
from pathlib import Path
import argparse, hashlib, json, os, shutil, subprocess, sys
from release_config import VERSION, VERSION_CODE, APPLICATION_ID, STEM
root=Path(__file__).resolve().parents[1]
os.chdir(root)
parser=argparse.ArgumentParser();parser.add_argument('--offline',action='store_true');parser.add_argument('--checks-only',action='store_true',help='Run tests, lint and debug/test builds without release signing or publishing.');parser.add_argument('--isolated-device-tests',action='store_true',help='Build the separate app.reader404.qa debug package.');parser.add_argument('--low-memory',action='store_true',help='Use smaller heaps and one CPU for shared build machines. All checks still run.');parser.add_argument('--variant', default='all', help='all, a flavor, or a full Gradle variant name');args=parser.parse_args()
os.environ['ANDROID_BUILD_VARIANT']=bi.selection(args.variant)
artifact_root=Path(os.environ.get('READER_ARTIFACTS_DIR',str(root/'artifacts'))).resolve()
if not args.checks_only and (artifact_root/bi.bundle_name(VERSION)).exists():
    raise SystemExit('Release output already exists; preserve it or select another READER_ARTIFACTS_DIR before building.')
jdk,sdk,env=build_environment(root)
env=signing_environment(env)
os.environ.update(env)
version=subprocess.run([str(jdk/'bin/javac'),'-version'],capture_output=True,text=True,check=True).stdout
if int(version.split()[1].split('.')[0])<21:raise SystemExit('Set JAVA_HOME to a full JDK 21 or newer.')
if not (root/'local.properties').exists():
    (root/'local.properties').write_text('sdk.dir='+str(sdk).replace('\\','\\\\')+'\n')
print('JDK:',jdk,'SDK:',sdk,'NDK:',env['ANDROID_NDK_HOME'],flush=True)
keystore=Path(env['READER_SIGNING_STOREFILE'])
if not args.checks_only and not keystore.exists():
    raise SystemExit('Release signing key is missing: provide the existing READER_SIGNING_STOREFILE. No key is generated automatically.')
if not args.checks_only and not Path(env['READER_SIGNING_PROPERTIES']).is_file() and not all(env.get('READER_SIGNING_'+name) for name in ['STOREPASSWORD','KEYPASSWORD','KEYALIAS']):
    raise SystemExit('Provide external READER_SIGNING_PROPERTIES or READER_SIGNING_STOREPASSWORD / KEYPASSWORD / KEYALIAS.')
subprocess.run([sys.executable,str(root/'tools/assets/fetch_ocr_models.py'),'--verify'],check=True)
subprocess.run([sys.executable,str(root/'tools/assets/fetch_markdown_assets.py'),'--verify'],check=True)
# Fresh processes bound compiler, test worker and dex/lint native memory separately.
base=['./gradlew','--no-daemon','--max-workers=1','-Pkotlin.compiler.execution.strategy=in-process','-PtestForkEvery=2',
      '--init-script',str(root/'tools/gradle/repositories.init.gradle'),
      '--init-script',str(root/'tools/gradle/lint-policy.init.gradle')]
if args.offline:base.append('--offline')
if args.isolated_device_tests:base.append('-PisolatedDeviceTest=true')
subprocess.run(base+['-Dorg.gradle.jvmargs='+jvm_options(512,args.low_memory),':app:writeBuildInfo'],check=True,env=env)
phases=verification_phases(root, low_memory=args.low_memory)
for memory,tasks in phases:
    vm=jvm_options(memory, low_memory=args.low_memory, tasks=tasks)
    subprocess.run(base+['-Dorg.gradle.jvmargs='+vm]+tasks,check=True,env=env)

reports=collect_reports(root, VERSION, artifact_root)
qa=export_qa(root, VERSION, artifact_root)
if args.checks_only:
    print('Checks complete. QA APKs:', qa, 'Reports:', reports, 'Device tests were not run.')
    raise SystemExit(0)
for row in bi.variants(bi.load(root),'release'):
    subprocess.run(base+['-Dorg.gradle.jvmargs='+jvm_options(768 if args.low_memory else 1024,args.low_memory),row['assembleTask']],check=True,env=env)
from release_ci import collect, finish
from package_sources import create_archive
for row in bi.variants(bi.load(root),'release'):
    collect(root, chosen=row)
def working_sources(output, checkout):
    archive=output/(STEM+'-sources.zip')
    create_archive(checkout, archive)
    return archive
dirty=subprocess.check_output(['git','status','--porcelain','--untracked-files=all'],cwd=root,text=True).strip()
finish(root, source_packager=working_sources if dirty else None)
subprocess.run([sys.executable,str(root/'tools/checks/collect_checks.py')],check=True,env=env)
print('Ready bundle:', artifact_root/bi.bundle_name(VERSION))
