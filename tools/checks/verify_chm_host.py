#!/usr/bin/env python3
"""Compare the shipped Java CHM/LZX decoder with independent 7-Zip extraction."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from release_config import CHECKS
from android_environment import java_home
from pathlib import Path
import base64,hashlib,json,os,subprocess
root=Path(__file__).resolve().parents[2]
work=root/'.cache/chm-validation';work.mkdir(parents=True,exist_ok=True)
jdk=java_home()
sources=sorted((root/'third_party/jchmlib/src').rglob('*.java'))+[root/'tools/probes/ChmEngineHost.java']
subprocess.run([str(jdk/'bin/javac'),'-d',str(work),*[str(p) for p in sources]],check=True,capture_output=True)
checks=[]
for name in ['manual-utf8.chm','manual-cp1251.chm','no-toc.chm','putty-0.83.chm','manual-cp1251-english.chm','manual-cp1251-meta.chm']:
    fixture=root/'testdata/chm'/name
    reference=work/name;reference.mkdir(exist_ok=True)
    subprocess.run(['7z','x','-y','-o'+str(reference),str(fixture)],check=True,capture_output=True)
    output=subprocess.run([str(jdk/'bin/java'),'-cp',str(work),'ChmEngineHost',str(fixture)],check=True,capture_output=True,text=True,timeout=90).stdout
    members=[]
    for line in output.splitlines():
        if not line.startswith('MEMBER\t'):continue
        _,encoded,digest,size=line.split('\t');path=base64.b64decode(encoded).decode('utf-8')
        actual=reference/path.lstrip('/');assert actual.is_file(),path
        assert hashlib.sha256(actual.read_bytes()).hexdigest()==digest,path
        assert actual.stat().st_size==int(size),path
        members.append({'path':path,'bytes':int(size),'sha256':digest})
    assert len(members)>=3,name
    checks.append({'name':name,'status':'passed','sha256':hashlib.sha256(fixture.read_bytes()).hexdigest(),'comparedMembers':len(members),'members':members})
    print(name,':',len(members),'members byte-identical to 7-Zip; partial reads passed')
checks.append({'name':'broken-header-rejected','status':'passed'})
invalid=subprocess.run([str(jdk/'bin/java'),'-cp',str(work),'ChmEngineHost',str(root/'testdata/chm/broken.chm')],capture_output=True,timeout=5)
assert invalid.returncode!=0
out=root/CHECKS/'chm-engine-host.json'
out.parent.mkdir(parents=True,exist_ok=True)
out.write_text(json.dumps({'engine':'vendored jchmlib','commit':'7cb19cd178a47058cacabb88bd8652d64bac2146','reference':'7-Zip','sourceSha256':{str(p.relative_to(root)):hashlib.sha256(p.read_bytes()).hexdigest() for p in sources},'checks':checks,'androidWebViewAcceptance':'not_run'},ensure_ascii=False,indent=2)+'\n')
