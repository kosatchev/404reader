#!/usr/bin/env python3
"""Restore or verify the exact bundled fast/best models recorded in models.json."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from pathlib import Path
import argparse,hashlib,json,urllib.request
ROOT=Path(__file__).resolve().parents[2]
parser=argparse.ArgumentParser();parser.add_argument('--verify',action='store_true');args=parser.parse_args()
manifest=json.loads((ROOT/'app/src/main/assets/ocr/models.json').read_text())
assert {(m['profile'],m['language']) for m in manifest['models']}=={('fast','rus'),('fast','eng'),('best','rus'),('best','eng')}
for model in manifest['models']:
    path=ROOT/'app/src/main/assets'/model['asset']
    valid=path.exists() and path.stat().st_size==model['bytes'] and hashlib.sha256(path.read_bytes()).hexdigest()==model['sha256']
    if not valid:
        if args.verify:raise SystemExit('Missing or changed OCR model: '+model['asset'])
        with urllib.request.urlopen(model['url'],timeout=90) as response:data=response.read()
        assert len(data)==model['bytes'] and hashlib.sha256(data).hexdigest()==model['sha256']
        path.parent.mkdir(parents=True,exist_ok=True);temp=path.with_suffix('.part');temp.write_bytes(data);temp.replace(path)
    print('Verified:',model['profile'],model['language'],model['sha256'])
