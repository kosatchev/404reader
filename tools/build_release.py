#!/usr/bin/env python3
"""Build, verify and collect 404reader 0.1. Requires a full JDK 17 and Android SDK."""
from pathlib import Path
import argparse, hashlib, json, os, shutil, subprocess, sys

root = Path(__file__).resolve().parents[1]
os.chdir(root)
parser = argparse.ArgumentParser()
parser.add_argument('--offline', action='store_true')
args = parser.parse_args()
env = os.environ.copy()
if not env.get('JAVA_HOME') and Path('/usr/lib/jvm/java-17-openjdk-amd64/bin/javac').exists():
    env['JAVA_HOME'] = '/usr/lib/jvm/java-17-openjdk-amd64'
jdk = Path(env.get('JAVA_HOME', ''))
keytool = str(jdk / 'bin/keytool') if jdk.is_absolute() else 'keytool'
if not (root / 'local.properties').exists():
    sdk_env = env.get('ANDROID_HOME') or env.get('ANDROID_SDK_ROOT')
    if not sdk_env:
        raise SystemExit('Set ANDROID_HOME or sdk.dir in local.properties first.')
    (root / 'local.properties').write_text('sdk.dir=' + sdk_env.replace('\\', '\\\\') + '\n')
sdk_line = next((x.split('=', 1)[1] for x in (root / 'local.properties').read_text().splitlines() if x.startswith('sdk.dir=')), '')
sdk = Path(sdk_line.replace('\\:', ':').replace('\\\\', '\\'))
keystore = root / '.signing/404reader.p12'
if not keystore.exists():
    keystore.parent.mkdir(exist_ok=True)
    subprocess.run([keytool, '-genkeypair', '-keystore', str(keystore), '-storetype', 'PKCS12',
        '-storepass:env','READER_SIGNING_STOREPASSWORD', '-keypass:env','READER_SIGNING_KEYPASSWORD', '-alias', 'reader404',
        '-keyalg', 'RSA', '-keysize', '3072', '-validity', '10000', '-dname',
        'CN=404reader local build,O=404reader'], check=True, env=env)
keystore.parent.chmod(0o700)
keystore.chmod(0o600)
command = ['./gradlew', '--no-daemon', '--max-workers=1']
if args.offline:
    command.append('--offline')
command += [':app:testDebugUnitTest', ':app:lintDebug', ':app:lintRelease', ':app:assembleRelease']
subprocess.run(command, check=True, env=env)
meta = json.loads((root / 'app/build/outputs/apk/release/output-metadata.json').read_text())
assert meta['applicationId'] == 'app.reader404'
assert meta['elements'][0]['versionName'] == '0.1'
source = root / 'app/build/outputs/apk/release' / meta['elements'][0]['outputFile']
out = root / 'releases'
out.mkdir(exist_ok=True)
apk = out / '404reader-0.1.apk'
shutil.copy2(source, apk)
verification = subprocess.run([str(sdk / 'build-tools/36.0.0/apksigner'), 'verify', '--verbose', '--print-certs', str(apk)], check=True, env=env, capture_output=True, text=True)
(out / '404reader-0.1-signature.txt').write_text(verification.stdout)
sha = hashlib.sha256(apk.read_bytes()).hexdigest()
(out / 'SHA256SUMS').write_text(sha + '  ' + apk.name + '\n')
checks = out / 'checks'
checks.mkdir(exist_ok=True)
for report_path in [root / 'app/build/test-results/testDebugUnitTest/TEST-app.reader404.CoreTest.xml', root / 'app/build/test-results/testDebugUnitTest/TEST-app.reader404.ActivityTest.xml', root / 'app/build/reports/lint-results-debug.xml', root / 'app/build/reports/lint-results-release.xml']:
    shutil.copy2(report_path, checks / report_path.name)
verified = subprocess.run([sys.executable, str(root / 'tools/verify_apk.py')], env=env, capture_output=True, text=True)
(checks / 'apk-verification.log').write_text(verified.stdout + verified.stderr)
verified.check_returncode()
shutil.copy2(apk, out / '404reader-0.1-r4.apk')
print(str(apk))
print('SHA-256 ' + sha)
