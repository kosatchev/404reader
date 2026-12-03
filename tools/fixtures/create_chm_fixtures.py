#!/usr/bin/env python3
"""Create independent CHM fixtures, including a real LZX section with uncompressed LZX frames."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from pathlib import Path
import struct,uuid
ROOT=Path(__file__).resolve().parents[2]
OUT=ROOT/'testdata/chm';OUT.mkdir(exist_ok=True)
def cword(n):
    parts=[n&127];n>>=7
    while n:parts.append((n&127)|128);n>>=7
    return bytes(reversed(parts))
def lzx_frame(data):
    data=data.ljust(32768,b'\0')
    bits='0'+'011'+f'{len(data):024b}'
    bits=bits.ljust((len(bits)+15)//16*16,'0')
    return b''.join(struct.pack('<H',int(bits[i:i+16],2)) for i in range(0,len(bits),16))+struct.pack('<III',1,1,1)+data

def create(name,encoding='utf-8',compressed=True,toc=True,lcid=None,declaration=None,title='Контрольная книга 404',grouped_toc=False):
    texts={
      '/index.htm':'<html><head><title>Начало книги 404</title><link rel="stylesheet" href="Assets/style.css"></head><body><h1>Русская книга</h1><p>Москва, ёжик, начало. ORCHID404.</p><a href="chapters/Глава%20два.htm#term">Вторая глава</a><img src="Assets/pixel.png"></body></html>',
      '/chapters/Глава два.htm':'<html><head><title>Вторая глава</title></head><body><h1>Вторая глава</h1><p id="term">Москва и поиск CHM. ORCHID404 ORCHID404.</p><a href="../index.htm">Начало</a><a href="ms-its:manual.chm::/index.htm">Legacy</a><a href="../chapters/Глава%20два.htm#term">Якорь</a></body></html>',
      '/Assets/style.css':'body { color: #233047; background: #fff; }',
    }
    if toc:
      texts['/contents.hhc']='<ul><li><object type="text/sitemap"><param name="Name" value="Начало"><param name="Local" value="index.htm"></object><ul><li><object type="text/sitemap"><param name="Name" value="Вторая глава"><param name="Local" value="chapters/Глава%20два.htm#term"></object></ul></ul>'
      texts['/index.hhk']='<ul><li><object type="text/sitemap"><param name="Name" value="Москва"><param name="Local" value="chapters/Глава%20два.htm#term"></object></ul>'
    if toc and grouped_toc:
      texts['/contents.hhc']='<ul><li><object type="text/sitemap"><param name="Name" value="Часть I"></object></li></ul>'+texts['/contents.hhc']
    if declaration:
      for path in texts:
        if path.endswith(('.htm','.hhc','.hhk')):
          texts[path]=f'<meta http-equiv="Content-Type" content="text/html; charset={declaration}">'+texts[path]
    files={path:text.encode(encoding) for path,text in texts.items()}
    files['/Assets/pixel.png']=(ROOT/'testdata/site/assets/pixel.png').read_bytes()
    system=struct.pack('<I',3)
    # LCID is deliberately after the strings, as in many existing books.
    for kind,text in [(0,'contents.hhc' if toc else ''),(1,'index.hhk' if toc else ''),(2,'index.htm'),(3,title)]:
      data=text.encode(encoding)+b'\0';system+=struct.pack('<HH',kind,len(data))+data
    system+=struct.pack('<HHIIIII',4,20,lcid if lcid is not None else (0x419 if encoding=='cp1251' else 0x409),0,0,0,0)
    section0=bytearray();section1=bytearray();entries=[]
    def add(path,data,space):
      section=section1 if space else section0
      entries.append((path,space,len(section),len(data)));section.extend(data)
    add('/#SYSTEM',system,0)
    section_names=['Uncompressed','MSCompressed'] if compressed else ['Uncompressed']
    names=b''.join(struct.pack('<H',len(n))+(n+'\0').encode('utf-16le') for n in section_names)
    add('::DataSpace/NameList',struct.pack('<HH',(4+len(names))//2,len(section_names))+names,0)
    for path,data in sorted(files.items()):add(path,data,1 if compressed else 0)
    if compressed:
      assert len(section1)<32768
      frame=lzx_frame(bytes(section1))
      base='::DataSpace/Storage/MSCompressed/'
      add(base+'Content',frame,0)
      add(base+'Transform/List','{7FC28940-9D31-11D0-9B27-00A0C91E9C7C}'.encode('utf-16le'),0)
      add(base+'ControlData',struct.pack('<I4sIIII',5,b'LZXC',2,2,2,1),0)
      add(base+'SpanInfo',struct.pack('<Q',len(section1)),0)
      add(base+'Transform/{7FC28940-9D31-11D0-9B27-00A0C91E9C7C}/InstanceData/ResetTable',struct.pack('<IIIIQQQQ',2,1,8,40,len(section1),len(frame),32768,0),0)
    listing=b''.join(cword(len(path.encode()))+path.encode()+cword(space)+cword(offset)+cword(size) for path,space,offset,size in sorted(entries))
    block_len=4096;free=block_len-20-len(listing);assert free>=2
    pmgl=struct.pack('<4sIiii',b'PMGL',free,0,-1,-1)+listing+bytes(free-2)+struct.pack('<H',len(entries))
    itsp=struct.pack('<4sIIIIIIiiiII',b'ITSP',1,84,10,4096,2,1,-1,0,0,-1&0xffffffff,1)+struct.pack('<I',0x419)+bytes(32)
    assert len(itsp)==84
    directory=itsp+pmgl
    file_len=96+24+len(directory)+len(section0)
    header=struct.pack('<4sIIIII',b'ITSF',3,96,1,0,0x419)+uuid.UUID('7c01fd10-7baa-11d0-9e0c-00a0c922e6ec').bytes_le+uuid.UUID('7c01fd11-7baa-11d0-9e0c-00a0c922e6ec').bytes_le+struct.pack('<QQQQQ',96,24,120,len(directory),120+len(directory))
    (OUT/name).write_bytes(header+struct.pack('<IIQII',0x1fe,0,file_len,0,0)+directory+section0)
for name,encoding,compressed,toc in [('manual-utf8.chm','utf-8',True,True),('manual-cp1251.chm','cp1251',True,True),('no-toc.chm','utf-8',False,False)]:create(name,encoding,compressed,toc)
create('manual-cp1251-english.chm',encoding='cp1251',lcid=0x409)
create('manual-cp1251-meta.chm',encoding='cp1251',lcid=0x409,declaration='windows-1251',title='Manual')
(OUT/'broken.chm').write_bytes(b'ITSF'+b'\0'*96)
create('grouped-contents.chm',grouped_toc=True)
print('Created 7 independent CHM fixtures.')
