#!/usr/bin/env python3
"""Exercise the actual C decoder, including upstream golden reconstructed parts."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from release_config import CHECKS
from pathlib import Path
import argparse, hashlib, json, os, struct, subprocess, zipfile
ROOT=Path(__file__).resolve().parents[2]
def main():
 p=argparse.ArgumentParser();p.add_argument('--sanitize',action='store_true');args=p.parse_args()
 build=ROOT/('.cache/mobi-asan' if args.sanitize else '.cache/mobi-host')
 flags=['-DCMAKE_C_FLAGS=-fsanitize=address,undefined -fno-omit-frame-pointer','-DCMAKE_EXE_LINKER_FLAGS=-fsanitize=address,undefined','-DCMAKE_SHARED_LINKER_FLAGS=-fsanitize=address,undefined'] if args.sanitize else []
 subprocess.run(['cmake','-S',str(ROOT/'app/src/main/cpp'),'-B',str(build),'-G','Ninja','-DCMAKE_BUILD_TYPE=Debug']+flags,check=True,stdout=subprocess.DEVNULL)
 subprocess.run(['cmake','--build',str(build),'--parallel','2'],check=True,stdout=subprocess.DEVNULL)
 output=ROOT/'testdata/kindle/decoded';output.mkdir(exist_ok=True)
 checks=[];env=os.environ.copy();env['ASAN_OPTIONS']='detect_leaks=1:abort_on_error=1';env['UBSAN_OPTIONS']='halt_on_error=1:print_stacktrace=1'
 def decode(path,expected=0,name=None):
  target=output/(name or (path.stem+'.epub'))
  result=subprocess.run([str(build/'mobi_convert'),str(path),str(target)],capture_output=True,text=True,timeout=95,env=env)
  assert result.returncode==expected,(path.name,result.returncode,result.stdout,result.stderr)
  info=json.loads(result.stdout);assert info['status']==expected and info['peakBytes']<=256*1024*1024
  if expected==0:
   with zipfile.ZipFile(target)as z:
    assert z.testzip()is None and z.namelist()[0]=='mimetype'
    assert z.read('mimetype')==b'application/epub+zip'
    assert b'<spine' in z.read('OEBPS/content.opf')
  else:target.unlink(missing_ok=True)
  checks.append({'name':path.name,'status':'passed','decoderStatus':expected,'peakBytes':info['peakBytes']})
  return target
 for name,code in [('reader.mobi',0),('palmdoc.mobi',0),('cp1252.mobi',0),('drm.mobi',2),('fixed.azw3',4),('broken.azw3',1),('limit.mobi',3),('offsets.mobi',1)]:decode(ROOT/'testdata/kindle'/name,code)
 upstream=ROOT/'third_party/libmobi/tests'
 for name in ['sample-ncx','sample-unicode-uncompressed','sample-unicode-huffdic','sample-cp1252','sample-obfuscated-fonts','sample-multimedia','sample-dict-fileversion4','sample-dict-infl2']:
  source=upstream/'samples'/(name+'.mobi');converted=decode(source)
  golden=upstream/'md5'/(hashlib.md5(source.read_bytes()).hexdigest()+'_markup.md5')
  compared=0
  with zipfile.ZipFile(converted)as z:
   expected=dict((line.split()[1],line.split()[0])for line in golden.read_text().splitlines())
   for member in z.namelist():
    leaf=Path(member).name
    if leaf.endswith(('.opf','.ncx')) or leaf not in expected:continue
    assert hashlib.md5(z.read(member)).hexdigest()==expected[leaf],(name,leaf)
    compared+=1
  assert compared>0;checks[-1]['comparedMembers']=compared
  if name in ['sample-dict-fileversion4','sample-dict-infl2']:converted.unlink()
 decode(upstream/'samples/sample-drm-v1.mobi',2);decode(upstream/'samples/sample-drm_pidLTKULBB^5V-v2.mobi',2)
 decode(upstream/'samples/sample-invalid-indx.fail',1)
 # Truncated record table, truncated MOBI header, reversed offsets, overflowing text length.
 source=(ROOT/'testdata/kindle/reader.mobi').read_bytes();tmp=ROOT/'.cache/mobi-malformed.mobi'
 for length in [0,1,60,77,78,90,97,100,150,300]:
  tmp.write_bytes(source[:length]);decode(tmp,1,'truncated.epub');checks[-1]['name']='truncated-'+str(length)
 tmp.unlink(missing_ok=True)
 result={'engine':'libmobi','commit':'906274205c11944b628da1c553b255acb1af7c55','sanitizers':args.sanitize,'androidJniAcceptance':'not_run','checks':checks}
 out=ROOT/CHECKS;out.mkdir(exist_ok=True);(out/('mobi-engine-asan.json'if args.sanitize else 'mobi-engine-host.json')).write_text(json.dumps(result,indent=2)+'\n')
 print(json.dumps({'checks':len(checks),'comparedUpstreamMembers':sum(c.get('comparedMembers',0)for c in checks),'sanitizers':args.sanitize}))
if __name__=='__main__':main()
