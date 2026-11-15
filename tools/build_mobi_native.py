#!/usr/bin/env python3
"""Build the DRM-disabled libmobi and JNI bridge for all supported Android ABIs."""
from pathlib import Path
import argparse, os, shutil, subprocess
ROOT = Path(__file__).resolve().parents[1]
NDK_VERSION = '28.2.13676358'
ABIS = ('arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64')

def main():
    p = argparse.ArgumentParser(); p.add_argument('--sdk', type=Path); args = p.parse_args()
    ndk = Path(os.environ['ANDROID_NDK_HOME']) if os.environ.get('ANDROID_NDK_HOME') else (args.sdk or Path(os.environ.get('ANDROID_HOME', '.cache/sdk'))) / 'ndk' / NDK_VERSION
    ndk = ndk.resolve()
    if not (ndk / 'build/cmake/android.toolchain.cmake').is_file():
        raise SystemExit('Install Android NDK ' + NDK_VERSION + ' under SDK/ndk or set ANDROID_NDK_HOME.')
    if ('Pkg.Revision = ' + NDK_VERSION) not in (ndk / 'source.properties').read_text():
        raise SystemExit('Expected NDK ' + NDK_VERSION)
    for abi in ABIS:
        build = ROOT / 'app/build/mobi' / abi
        command = ['cmake', '-S', str(ROOT/'app/src/main/cpp'), '-B', str(build), '-G', 'Ninja',
            '-DCMAKE_BUILD_TYPE=Release', '-DCMAKE_TOOLCHAIN_FILE=' + str(ndk/'build/cmake/android.toolchain.cmake'),
            '-DANDROID_ABI='+abi, '-DANDROID_PLATFORM=android-26', '-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON']
        for step in (command, ['cmake', '--build', str(build), '--parallel', '2']):
            result = subprocess.run(step, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
            if result.returncode:
                print(result.stdout); raise SystemExit(result.returncode)
        target = ROOT / 'app/build/generated/mobi/jniLibs' / abi; target.mkdir(parents=True, exist_ok=True)
        for name in ('libmobi.so', 'libreader_mobi.so'):
            shutil.copy2(build/name, target/name)
        print('Kindle decoder: ' + abi)

if __name__ == '__main__': main()
