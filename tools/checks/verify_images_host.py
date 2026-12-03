#!/usr/bin/env python3
"""Exercise the real TIFF C reader and compare pixels with independent Pillow output."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from release_config import CHECKS
from pathlib import Path
import argparse,hashlib,json,os,subprocess,tempfile
from PIL import Image
ROOT=Path(__file__).resolve().parents[2]
p=argparse.ArgumentParser();p.add_argument('--asan',action='store_true');args=p.parse_args()
base=ROOT/('.cache/images-host-asan' if args.asan else '.cache/images-host');prefix=base/'install';base.mkdir(parents=True,exist_ok=True)
def run(cmd,**kw):
 r=subprocess.run([str(v) for v in cmd],capture_output=True,text=True,**kw)
 if r.returncode:raise RuntimeError(str(cmd)+'\n'+r.stdout+r.stderr)
 return r
flags='-fsanitize=address,undefined -fno-omit-frame-pointer -O1' if args.asan else '-O2'
common=['-DCMAKE_BUILD_TYPE=Release','-DCMAKE_POSITION_INDEPENDENT_CODE=ON','-DCMAKE_INSTALL_PREFIX='+str(prefix),'-DCMAKE_INSTALL_LIBDIR=lib','-DCMAKE_C_FLAGS='+flags,'-DCMAKE_CXX_FLAGS='+flags]
for name,source,extra in [
 ('jpeg',ROOT/'third_party/libjpeg-turbo',['-DENABLE_SHARED=OFF','-DWITH_TURBOJPEG=OFF','-DWITH_TOOLS=OFF','-DWITH_TESTS=OFF','-DWITH_SIMD=OFF']),
 ('tiff',ROOT/'third_party/libtiff',['-DBUILD_SHARED_LIBS=OFF','-Dtiff-tools=OFF','-Dtiff-tests=OFF','-Dtiff-contrib=OFF','-Dtiff-docs=OFF','-Dtiff-install=ON','-Djpeg-prefer-standard=ON','-DJPEG_LIBRARY='+str(prefix/'lib/libjpeg.a'),'-DJPEG_INCLUDE_DIR='+str(prefix/'include'),'-Djbig=OFF','-Dlzma=OFF','-Dzstd=OFF','-Dwebp=OFF','-Dlibdeflate=OFF','-Dlerc=OFF','-Dold-jpeg=ON'])]:
 run(['cmake','-S',source,'-B',base/name,'-G','Ninja',*common,*extra]);run(['cmake','--build',base/name,'--parallel','2']);run(['cmake','--install',base/name])
probe=base/'images_probe'
run(['cc',*flags.split(),'-I'+str(ROOT/'app/src/main/cpp/images'),'-I'+str(prefix/'include'),ROOT/'tools/probes/images_probe.c',ROOT/'app/src/main/cpp/images/reader_tiff.c',prefix/'lib/libtiff.a',prefix/'lib/libjpeg.a','-lz','-lm','-o',probe])
checks=[];compared=0
with tempfile.TemporaryDirectory() as scratch:
 scratch=Path(scratch)
 for fixture in sorted((ROOT/'testdata/images').glob('*.tif*')):
  w,h,o=map(int,run([probe,fixture]).stdout.split());reference=Image.open(fixture)
  # TIFF orientation is applied in Java, so compare the raw decoder coordinate system here.
  orientation=reference.tag_v2.get(274,1)
  reference=reference.convert('RGBA')
  if orientation!=1:
   inverse={2:Image.Transpose.FLIP_LEFT_RIGHT,3:Image.Transpose.ROTATE_180,4:Image.Transpose.FLIP_TOP_BOTTOM,5:Image.Transpose.TRANSPOSE,6:Image.Transpose.ROTATE_90,7:Image.Transpose.TRANSVERSE,8:Image.Transpose.ROTATE_270}[orientation]
   reference=reference.transpose(inverse)
  assert reference.size==(w,h),(fixture.name,reference.size,(w,h))
  for ow,oh in ([(w,h)] if w<=3072 and h<=3072 and w*h<=2000000 else [])+[(73,119)]:
   target=scratch/'pixels.rgba';run([probe,fixture,target,ow,oh]);actual=target.read_bytes();expected=bytearray(ow*oh*4)
   px=reference.load()
   for y in range(oh):
    for x in range(ow):
     r,g,b,a=px[x*w//ow,y*h//oh];at=(y*ow+x)*4
     # LibTIFF's RGBA API returns associated alpha.
     expected[at:at+4]=bytes(((r*a+127)//255,(g*a+127)//255,(b*a+127)//255,a))
   diff=max(abs(a-b) for a,b in zip(actual,expected));assert len(actual)==len(expected) and diff<=2,(fixture.name,ow,oh,diff)
   compared+=ow*oh;checks.append({'name':fixture.name+f':{ow}x{oh}','status':'passed','maxChannelDifference':diff,'pixels':ow*oh})
 for name,data in [('truncated',b'II*\x00\x08\x00'),('invalid',b'not a tiff')]:
  file=scratch/name;file.write_bytes(data);r=subprocess.run([str(probe),str(file)],capture_output=True);assert r.returncode==4;checks.append({'name':name,'status':'passed'})
 fixture=ROOT/'testdata/images/20-raw.tiff'
 for w,h in [(0,10),(4000,4000),(3072,3072)]:
  r=subprocess.run([str(probe),str(fixture),str(scratch/'reject'),str(w),str(h)],capture_output=True);assert r.returncode in (4,5);checks.append({'name':f'budget:{w}x{h}','status':'passed'})
result={'engine':'libtiff 4.7.2 + libjpeg-turbo 3.2.1','sanitized':args.asan,'comparedPixels':compared,'checks':checks,'deviceAcceptance':'not_run'}
out=ROOT/CHECKS;out.mkdir(parents=True,exist_ok=True);(out/('images-engine-asan.json' if args.asan else 'images-engine-host.json')).write_text(json.dumps(result,indent=2)+'\n')
print(json.dumps({'checks':len(checks),'pixels':compared,'asan':args.asan}))
