#!/usr/bin/env python3
"""Rebuild the TIFF reader, libtiff and JPEG dependency for all four Android ABIs."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from android_environment import native_cmake_flags, native_environment, sdk_home
import argparse,shutil,subprocess
ROOT=Path(__file__).resolve().parents[2]
ABIS=('arm64-v8a','armeabi-v7a','x86','x86_64')
def run(cmd, env):
    p=subprocess.run([str(x) for x in cmd],stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,env=env)
    if p.returncode: print(p.stdout);raise SystemExit(p.returncode)
def main():
    p=argparse.ArgumentParser();p.add_argument('--sdk',type=Path);a=p.parse_args()
    ndk,env=native_environment(sdk_home(ROOT,explicit=a.sdk))
    c_flags = native_cmake_flags(ROOT, ndk)
    for abi in ABIS:
        base=ROOT/'app/build/images'/abi;prefix=base/'install';base.mkdir(parents=True,exist_ok=True)
        common=[c_flags,'-DCMAKE_BUILD_TYPE=Release','-DCMAKE_TOOLCHAIN_FILE='+str(ndk/'build/cmake/android.toolchain.cmake'),'-DANDROID_ABI='+abi,'-DANDROID_PLATFORM=android-26','-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON','-DCMAKE_POSITION_INDEPENDENT_CODE=ON','-DCMAKE_INSTALL_PREFIX='+str(prefix),'-DCMAKE_INSTALL_LIBDIR=lib']
        # Override libjpeg-turbo's date-based build label, including in an existing CMake cache.
        packages=[('jpeg',ROOT/'third_party/libjpeg-turbo',['-DBUILD:STRING=404reader','-DENABLE_SHARED=OFF','-DENABLE_STATIC=ON','-DWITH_TURBOJPEG=OFF','-DWITH_TOOLS=OFF','-DWITH_TESTS=OFF','-DWITH_SIMD=OFF']),
          ('tiff',ROOT/'third_party/libtiff',['-DBUILD_SHARED_LIBS=OFF','-Dtiff-tools=OFF','-Dtiff-tests=OFF','-Dtiff-contrib=OFF','-Dtiff-docs=OFF','-Dtiff-install=ON','-Djbig=OFF','-Dlzma=OFF','-Dzstd=OFF','-Dwebp=OFF','-Dlibdeflate=OFF','-Dlerc=OFF','-Djpeg=ON','-Djpeg12=OFF','-Dold-jpeg=ON','-Djpeg-prefer-standard=ON']),
          ('reader',ROOT/'app/src/main/cpp/images',[])]
        for name,source,extra in packages:
            build=base/name
            run(['cmake','-S',source,'-B',build,'-G','Ninja',*common,'-DCMAKE_PREFIX_PATH='+str(prefix),'-Dlibjpeg-turbo_DIR='+str(prefix/'lib/cmake/libjpeg-turbo'),'-DTIFF_DIR='+str(prefix/'lib/cmake/tiff'),'-DJPEG_LIBRARY='+str(prefix/'lib/libjpeg.a'),'-DJPEG_INCLUDE_DIR='+str(prefix/'include'),*extra],env)
            run(['cmake','--build',build,'--parallel','2'],env)
            if name!='reader':run(['cmake','--install',build],env)
        out=ROOT/'app/build/generated/images/jniLibs'/abi;out.mkdir(parents=True,exist_ok=True)
        shutil.copy2(base/'reader/libreader_tiff.so',out/'libreader_tiff.so')
        print('TIFF decoder: '+abi,flush=True)
if __name__=='__main__':main()
