#!/usr/bin/env python3
"""Restore or verify the exact packaged offline Markdown engines; no npm/node runtime is needed."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from pathlib import Path
import argparse,hashlib,io,json,tarfile,urllib.request
ROOT=Path(__file__).resolve().parents[2];OUT=ROOT/'app/src/main/assets/md'
def main():
 p=argparse.ArgumentParser();p.add_argument('--verify',action='store_true');a=p.parse_args()
 for record in json.loads((OUT/'upstream.json').read_text()):
  if not a.verify:
   assert record['source'].startswith('https://registry.npmjs.org/')
   with urllib.request.urlopen(record['source'],timeout=45)as r:data=r.read(32*1024*1024+1)
   assert hashlib.sha256(data).hexdigest()==record['sha256'],record['package']
   with tarfile.open(fileobj=io.BytesIO(data),mode='r:gz')as archive:
    for name in record['files']:
     assert '..'not in Path(name).parts and not name.startswith('/')
     relative='dist/'+name.removeprefix('katex/')if record['package']=='katex'else 'dist/'+name if record['package']=='mermaid'else name
     f=OUT/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_bytes(archive.extractfile('package/'+relative).read())
  for name,expected in record['assetSha256'].items():assert hashlib.sha256((OUT/name).read_bytes()).hexdigest()==expected,name
  print('Verified',record['package'],record['version'],len(record['files']),'assets')
if __name__=='__main__':main()
