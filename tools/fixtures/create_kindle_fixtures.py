#!/usr/bin/env python3
"""Small independently authored MOBI7 fixtures; upstream KF8/huff samples stay vendored."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from pathlib import Path
import struct
ROOT=Path(__file__).resolve().parents[2]; OUT=ROOT/'testdata/kindle';OUT.mkdir(exist_ok=True)
def u32(n):return struct.pack('>I',n)
def literal(data):
    out=bytearray()
    for i in range(0,len(data),8):
        b=data[i:i+8];out.append(len(b));out.extend(b)
    return bytes(out)
def make(name,encoding='utf-8',compression=1,drm=0,fixed=False):
    title='Kindle Контроль' if encoding=='utf-8' else 'Kindle café';author='Иван Читатель' if encoding=='utf-8' else 'René Reader'
    text='Москва, ёжик, KINDLE606. 😀' if encoding=='utf-8' else 'Résumé, café, naïve, KINDLE606.'
    html=('<html><head><meta charset="'+('utf-8' if encoding=='utf-8' else 'windows-1252')+'"><title>'+title+'</title></head><body><h1>1</h1><p>'+text+'</p><img recindex="00001"/><p><a filepos="0000000000">Next</a></p><mbp:pagebreak/><h2 id="second">2</h2><p>Second KINDLE606.</p><script>window.bad=1</script></body></html>').encode(encoding)
    offset=html.index(b'<h2');html=html.replace(b'0000000000',f'{offset:010}'.encode())
    chunks=[html[i:i+4096] for i in range(0,len(html),4096)]
    records=[(100,author.encode(encoding)),(503,title.encode(encoding)),(201,u32(0)),(524,b'ru' if encoding=='utf-8'else b'en')]
    if fixed:records.append((122,b'true'))
    exthbody=b''.join(u32(tag)+u32(len(data)+8)+data for tag,data in records)
    exth=b'EXTH'+u32(12+len(exthbody))+u32(len(records))+exthbody
    header=bytearray(248);struct.pack_into('>HHIHHHH',header,0,compression,0,len(html),len(chunks),4096,drm,0)
    header[16:20]=b'MOBI'
    fields={20:232,24:2,28:65001 if encoding=='utf-8' else 1252,32:404606,36:6,80:len(chunks)+1,84:248+len(exth),88:len(title.encode(encoding)),92:25,104:6,108:len(chunks)+1,116:0,124:0,128:64,172:0,176:0,180:0,196:1,204:0,212:0,228:0}
    for at in list(range(40,80,4))+[112,120,164,168,200,208,224,244]:fields[at]=0xffffffff
    for at,n in fields.items():struct.pack_into('>I',header,at,n)
    struct.pack_into('>HH',header,192,1,len(chunks));struct.pack_into('>H',header,242,0)
    record0=bytes(header)+exth+title.encode(encoding)
    records=[record0]+[literal(c)if compression==2 else c for c in chunks]+[(ROOT/'testdata/site/assets/pixel.png').read_bytes()]
    pdb=bytearray(78);pdb[:12]=b'404reader606';pdb[60:68]=b'BOOKMOBI';struct.pack_into('>H',pdb,76,len(records))
    offset=78+len(records)*8+2;table=bytearray()
    for i,record in enumerate(records):table.extend(u32(offset)+u32(i+1));offset+=len(record)
    (OUT/name).write_bytes(bytes(pdb)+table+b'\0\0'+b''.join(records))
make('reader.mobi');make('palmdoc.mobi',compression=2);make('cp1252.mobi',encoding='cp1252');make('drm.mobi',drm=2);make('fixed.azw3',fixed=True)
(OUT/'broken.azw3').write_bytes(b'BOOKMOBI broken')
data=bytearray((OUT/'reader.mobi').read_bytes());record0=struct.unpack_from('>I',data,78)[0];struct.pack_into('>I',data,record0+4,65*1024*1024);(OUT/'limit.mobi').write_bytes(data)
data=bytearray((OUT/'reader.mobi').read_bytes());data[86:90]=data[78:82];(OUT/'offsets.mobi').write_bytes(data)
import shutil
for source,name in [('sample-obfuscated-fonts','font.azw3'),('sample-ncx','hybrid.mobi'),('sample-unicode-huffdic','huff.mobi')]:
 shutil.copy2(ROOT/'third_party/libmobi/tests/samples'/(source+'.mobi'),OUT/name)
for name in ['GUST-FONT-LICENSE.txt','LPPL-1.3c.txt']:
 if (ROOT/'third_party/libmobi/tests'/name).exists():shutil.copy2(ROOT/'third_party/libmobi/tests'/name,OUT/name)
print('Kindle fixtures created.')
