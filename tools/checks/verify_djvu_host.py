#!/usr/bin/env python3
"""Real C decoder vs DjVuLibre reference pixels, Unicode text, zones, NAVM and bounds."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from release_config import CHECKS
from pathlib import Path
import argparse,hashlib,json,os,subprocess
from PIL import Image
ROOT=Path(__file__).resolve().parents[2]
def main():
 p=argparse.ArgumentParser();p.add_argument('--sanitize',action='store_true');args=p.parse_args()
 build=ROOT/('.cache/djvu-asan'if args.sanitize else '.cache/djvu-host');work=ROOT/'.cache/djvu-verify';work.mkdir(exist_ok=True)
 fixtures=ROOT/'testdata/djvu';decoded=fixtures/'decoded';decoded.mkdir(exist_ok=True)
 flags=['-DCMAKE_C_FLAGS=-fsanitize=address,undefined -fno-omit-frame-pointer','-DCMAKE_SHARED_LINKER_FLAGS=-fsanitize=address,undefined','-DCMAKE_EXE_LINKER_FLAGS=-fsanitize=address,undefined']if args.sanitize else []
 for cmd in [['cmake','-S',str(ROOT/'app/src/main/cpp/djvu'),'-B',str(build),'-G','Ninja','-DCMAKE_BUILD_TYPE=Debug']+flags,['cmake','--build',str(build),'--parallel','2']]:subprocess.run(cmd,check=True,stdout=subprocess.DEVNULL)
 env=os.environ.copy();env['ASAN_OPTIONS']='detect_leaks=1:abort_on_error=1';env['UBSAN_OPTIONS']='halt_on_error=1:print_stacktrace=1'
 checks=[];bin=ROOT/'.cache/djvu-tools/extracted/usr/bin'
 def probe(source,operation,*params,expected=0,target=None):
  out=target or work/'result';r=subprocess.run([str(build/'djvu_probe'),str(source),str(out),operation,*map(str,params)],capture_output=True,text=True,env=env,timeout=95)
  assert r.returncode==expected,(source,operation,params,r.returncode,r.stdout,r.stderr)
  return out
 def passed(name,**extra):checks.append({'name':name,'status':'passed',**extra})
 source=fixtures/'reader.djvu'
 info=json.loads(probe(source,'info').read_bytes());assert [a[:2] for a in info['sizes']]==[[512,768],[512,768],[768,512]];assert all(36<=a[2]<=4800 for a in info['sizes'])
 assert info['outline']==[['Начало',0,0],['Цветная страница',1,1],['Поворот',2,0]]
 (decoded/'info.json').write_text(json.dumps(info,ensure_ascii=False),encoding='utf-8');passed('bundled-pages-NAVM-INFO-rotation')
 for page,(width,height,dpi)in enumerate(info['sizes']):
  data=probe(source,'render',page,width,height,0,0,width,height).read_bytes();image=Image.frombytes('RGBA',(width,height),data)
  ref=work/('oracle-'+str(page)+'.ppm');subprocess.run([str(bin/'ddjvu'),'-format=ppm','-page='+str(page+1),str(source),str(ref)],check=True,capture_output=True)
  oracle=Image.open(ref).convert('RGB');assert oracle.size==image.size
  assert oracle.tobytes()==image.convert('RGB').tobytes(),('reference pixels',page)
  (decoded/('page'+str(page)+'.rgba')).write_bytes(data)
  passed('page-'+str(page)+'-pixels-match-DjVuLibre',pixels=width*height,sha256=hashlib.sha256(data).hexdigest())
  meta=json.loads(probe(source,'text',page).read_bytes());(decoded/('page'+str(page)+'.json')).write_text(json.dumps(meta,ensure_ascii=False),encoding='utf-8')
  native=meta['text'];oracle_text=subprocess.run([str(bin/'djvutxt'),'-page='+str(page+1),str(source)],check=True,capture_output=True).stdout.decode('utf-8')
  assert native.rstrip('\n\f')==oracle_text.rstrip('\n\f'),(native,oracle_text)
  if page!=1:
   assert 'Москва ёжик 😀 DJVU707' in native and len(meta['zones'])==7
   for word in meta['zones']:
    start,length,*box=word;assert native.encode()[start:start+length].decode().strip()
    l,t,r,b=box;crop=image.crop((round(l*width),round(t*height),round(r*width),round(b*height))).convert('L')
    assert min(crop.getdata())<100,('zone misses glyphs',page,word)
  else:assert native==''and meta['zones']==[]
  passed('page-'+str(page)+'-text-zones-and-orientation')
 assert len(json.loads((decoded/'page0.json').read_bytes())['links'])==2;passed('internal-and-http-links')
 # At zoom, every tile must match the same rectangle in a full render (no seams/disappearing pixels).
 for page in [0,1,2]:
  w,h=(768,1152)if page<2 else (1152,768)
  full=Image.frombytes('RGBA',(w,h),probe(source,'render',page,w,h,0,0,w,h).read_bytes())
  tile=probe(source,'render',page,w,h,123,199,256,128).read_bytes();assert tile==full.crop((123,199,379,327)).tobytes();passed('zoom-tile-'+str(page))
 for file,code in [('broken.djvu',1),('limit.djvu',2),('indirect/index.djvu',3)]:probe(fixtures/file,'info',expected=code);passed('reject-'+file)
 for file in ['mono.djvu','color.djvu','rotated.djvu']:probe(fixtures/file,'info');passed('single-'+file)
 probe(source,'exercise');passed('repeated-page-cache-eviction-and-release')
 data=source.read_bytes();bad=work/'truncated.djvu'
 for length in [0,8,16,24,40,90]:bad.write_bytes(data[:length]);probe(bad,'info',expected=1);passed('truncated-'+str(length))
 # A real Cyrillic book with shared Djbz/INCL and TXTz, independently marked PD.
 corpus=fixtures/'cyrillic_simonovich_co2.djvu'
 assert hashlib.sha256(corpus.read_bytes()).hexdigest()=='596258ef4c283fc33be1e0f77a5778378a5a95220b09776d0fdd05d1744d14ad'
 real=json.loads(probe(corpus,'info').read_bytes());assert len(real['sizes'])==12;passed('shared-dictionary-book-12-pages')
 for page,(width,height,dpi)in enumerate(real['sizes']):
  rgba=probe(corpus,'render',page,width,height,0,0,width,height).read_bytes()
  image=Image.frombytes('RGBA',(width,height),rgba).convert('RGB')
  ref=work/'real.ppm';subprocess.run([str(bin/'ddjvu'),'-format=ppm','-page='+str(page+1),str(corpus),str(ref)],check=True,capture_output=True)
  assert image.tobytes()==Image.open(ref).convert('RGB').tobytes(),('shared dictionary pixel mismatch',page)
  native=json.loads(probe(corpus,'text',page).read_bytes())['text']
  oracle=subprocess.run([str(bin/'djvutxt'),'-page='+str(page+1),str(corpus)],check=True,capture_output=True).stdout.decode('utf-8')
  assert native.split()==oracle.split(),('shared dictionary text mismatch',page)
  passed('real-Cyrillic-shared-dictionary-page-'+str(page),pixels=width*height)
 result={'engine':'djvudec','commit':'b97d8c7d39a8aa8bffa766f0813e48135e7434e9','sanitizers':args.sanitize,'reference':'DjVuLibre 3.5.28 (host tools only)','androidJniAcceptance':'not_run','checks':checks}
 out=ROOT/CHECKS;out.mkdir(exist_ok=True);(out/('djvu-engine-asan.json'if args.sanitize else 'djvu-engine-host.json')).write_text(json.dumps(result,indent=2)+'\n')
 print(json.dumps({'checks':len(checks),'sanitizers':args.sanitize,'referencePixels':sum(c.get('pixels',0)for c in checks)}))
if __name__=='__main__':main()
