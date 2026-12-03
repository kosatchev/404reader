#!/usr/bin/env python3
"""Original comics. ZIP generation needs Pillow; optional --rar uses a separately installed packager."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from pathlib import Path
from zipfile import ZipFile,ZIP_DEFLATED,ZIP_STORED
from PIL import Image,ImageDraw
import argparse,subprocess,json,hashlib,struct
R=Path(__file__).resolve().parents[2];O=R/'testdata/comics';P=O/'pages';P.mkdir(parents=True,exist_ok=True)
p=argparse.ArgumentParser();p.add_argument('--rar');args=p.parse_args()
for n,size,color in [(1,(320,2400),(232,244,250)),(2,(640,800),(245,225,210)),(11,(1200,600),(225,241,220))]:
 im=Image.new('RGB',size,color);d=ImageDraw.Draw(im);d.rectangle((30,30,size[0]-30,size[1]-30),outline=(20,70,100),width=4);d.text((45,55),f'PAGE {n} / ORIGINAL GEOMETRY CASE',fill=(0,0,0));im.save(P/f'{n}.png')
paths=['pages/1.png','pages/11.png','pages/2.png']
def zipfile(name,names,extra=None,compression=ZIP_DEFLATED):
 with ZipFile(O/name,'w',compression)as z:
  for n in names:z.writestr(n,(O/n).read_bytes())
  z.writestr('ComicInfo.xml','<ComicInfo><Title>Geometry of reading</Title><Writer>404reader test corpus</Writer></ComicInfo>')
  for n,data in (extra or {}).items():z.writestr(n,data)
zipfile('reader.cbz',paths);zipfile('traversal.cbz',paths,{'../escape.png':b'no'})
zipfile('empty.cbz',[])
zipfile('crc.cbz',paths,compression=ZIP_STORED);f=O/'crc.cbz';data=bytearray(f.read_bytes());name,extra=struct.unpack_from('<HH',data,26);start=30+name+extra;data[start+80]^=0x55;f.write_bytes(data)
with ZipFile(O/'many.cbz','w',ZIP_DEFLATED)as z:
 for i in range(70):z.writestr(f'{i+1}.png',(P/'2.png').read_bytes())
(O/'header-limit.cbz').write_bytes(struct.pack('<IHHHHIIH',0x06054b50,0,0,25001,25001,0,0,0))
if args.rar:
 rar=str(Path(args.rar).resolve())
 for v,solid,name in [(4,False,'reader4'),(5,False,'reader5'),(4,True,'solid4'),(5,True,'solid5')]:
  target=O/(name+'.cbr');target.unlink(missing_ok=True)
  subprocess.run([rar,'a','-idq',f'-ma{v}','-m3','-s' if solid else '-s-',str(target),*paths],cwd=O,check=True)
 target=O/'password.cbr';target.unlink(missing_ok=True);subprocess.run([rar,'a','-idq','-ma5','-hpsecret',str(target),*paths],cwd=O,check=True)
records=[dict(file=f.name,bytes=f.stat().st_size,sha256=hashlib.sha256(f.read_bytes()).hexdigest())for f in O.iterdir()if f.suffix in ('.cbz','.cbr')]
(O/'provenance.json').write_text(json.dumps({'author':'Original independently generated fixtures, tools/fixtures/create_comic_fixtures.py','rarPackager':'RAR 6.24 for Linux, separately obtained; not redistributed with source or APK','rarEngine':'Junrar 8.1.2','files':records},indent=2))
print('Comic fixtures',len(records))
