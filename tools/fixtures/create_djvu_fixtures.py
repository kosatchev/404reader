#!/usr/bin/env python3
"""Independently authored DjVu images, text zones, links, NAVM and INFO rotations."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from pathlib import Path
import os, subprocess, shutil
from PIL import Image,ImageDraw,ImageFont
ROOT=Path(__file__).resolve().parents[2];OUT=ROOT/'testdata/djvu';OUT.mkdir(exist_ok=True)
WORK=ROOT/'.cache/djvu-fixtures';WORK.mkdir(exist_ok=True)
BIN=Path(os.environ.get('DJVU_TOOLS',ROOT/'.cache/djvu-tools/extracted/usr/bin'))
def run(tool,*args): subprocess.run([str(BIN/tool),*map(str,args)],check=True,capture_output=True)
font=ImageFont.truetype('/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf',26)
im=Image.new('1',(512,768),1);draw=ImageDraw.Draw(im)
draw.text((30,55),'Москва ёжик 😀 DJVU707',font=font,fill=0)
draw.text((30,125),'Search and copy',font=font,fill=0)
draw.rectangle((30,210,180,330),outline=0,width=5)
im.save(WORK/'mono.pbm');run('cjb2','-dpi','150',WORK/'mono.pbm',OUT/'mono.djvu')
text='''(page 0 0 512 768
 (line 30 665 485 715 (word 30 665 140 715 "Москва") (word 145 665 220 715 "ёжик") (word 225 665 260 715 "😀") (word 270 665 485 715 "DJVU707"))
 (line 30 595 320 645 (word 30 595 140 645 "Search") (word 145 595 200 645 "and") (word 205 595 320 645 "copy")))'''
(WORK/'text.txt').write_text(text,encoding='utf-8');run('djvused',OUT/'mono.djvu','-s','-e','select 1; set-txt '+str(WORK/'text.txt'))
color=Image.new('RGB',(512,768),'white');d=ImageDraw.Draw(color);d.rectangle((30,40,200,180),fill=(210,30,45));d.rectangle((250,40,470,180),fill=(20,150,55));d.text((30,240),'Color DJVU707',font=font,fill=(15,35,200));color.save(WORK/'color.ppm');run('c44','-dpi','150',WORK/'color.ppm',OUT/'color.djvu')
shutil.copy2(OUT/'mono.djvu',OUT/'rotated.djvu');run('djvused',OUT/'rotated.djvu','-s','-e','select 1; set-rotation 1')
run('djvm','-c',OUT/'reader.djvu',OUT/'mono.djvu',OUT/'color.djvu',OUT/'rotated.djvu')
(WORK/'toc.txt').write_text('(bookmarks ("Начало" "#1" ("Цветная страница" "#2")) ("Поворот" "#3"))',encoding='utf-8')
(WORK/'links.txt').write_text('(maparea "#2" "Вторая страница" (rect 30 665 110 50) (border #0000ff))\n(maparea "https://example.org" "Ссылка" (rect 270 665 190 50) (border #0000ff))',encoding='utf-8')
run('djvused',OUT/'reader.djvu','-s','-e','set-outline '+str(WORK/'toc.txt')+'; select 1; set-ant '+str(WORK/'links.txt'))
indirect=OUT/'indirect';indirect.mkdir(exist_ok=True);run('djvmcvt','-i',OUT/'reader.djvu',indirect,'index.djvu')
(OUT/'broken.djvu').write_bytes(b'AT&TFORM\0\0\0\0DJVUbad')
data=bytearray((OUT/'mono.djvu').read_bytes());offset=data.index(b'INFO')+8;data[offset:offset+2]=b'\xff\xff';(OUT/'limit.djvu').write_bytes(data)
print('DjVu fixtures created with DjVuLibre tools (not linked into the app).')
