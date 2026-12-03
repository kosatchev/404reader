#!/usr/bin/env python3
"""Create independent scanned and mixed PDF pages for local OCR acceptance."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from pathlib import Path
from PIL import Image,ImageDraw,ImageFont
from reportlab.pdfgen import canvas
from reportlab.lib.utils import ImageReader
ROOT=Path(__file__).resolve().parents[2]
font='/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf'
image=Image.new('RGB',(1800,2547),'white');draw=ImageDraw.Draw(image)
heading=ImageFont.truetype(font,72);body=ImageFont.truetype(font,54)
draw.text((120,150),'404reader — проверка OCR',font=heading,fill='black')
lines=['Русский текст: Москва, книга, поиск.','English text: offline reader.','Ключевое слово: АБРИКОС','Search token: ORCHID404','Числа: 12345']
for line,value in enumerate(lines):draw.text((120,360+line*145),value,font=body,fill='black')
draw.rectangle((110,1200,1680,1430),outline='#5263ab',width=5);draw.text((150,1270),'Локальное распознавание текста',font=body,fill='black')
out=ROOT/'testdata/pdf/ocr-mixed.pdf';c=canvas.Canvas(str(out),pagesize=(595,842),invariant=1,pageCompression=1);c.setTitle('404reader local OCR acceptance')
c.drawImage(ImageReader(image),0,0,width=595,height=842);c.showPage();c.setFont('Helvetica',20);c.drawString(60,700,'NATIVE404: existing selectable text');c.showPage();c.drawImage(ImageReader(image),0,0,width=595,height=842);c.showPage();c.save()
print(out)
