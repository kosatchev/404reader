#!/usr/bin/env python3
"""Original RTF/ODT/FODT cases: structure, encodings, links, binary payloads and bounds."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED, ZIP_STORED
import base64
ROOT=Path(__file__).resolve().parents[2];OUT=ROOT/'testdata/office';OUT.mkdir(exist_ok=True)
image=(ROOT/'testdata/books/assets/pixel.png').read_bytes()
ns='''xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0" xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0" xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0" xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0" xmlns:xlink="http://www.w3.org/1999/xlink" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:meta="urn:oasis:names:tc:opendocument:xmlns:meta:1.0"'''
styles='''<office:styles><style:style style:name="Strong" style:family="text"><style:text-properties fo:font-weight="bold" fo:font-style="italic"/></style:style><style:style style:name="Derived" style:family="text" style:parent-style-name="Strong"><style:text-properties style:text-underline-style="solid"/></style:style><style:style style:name="Centered" style:family="paragraph"><style:paragraph-properties fo:text-align="center"/></style:style><text:list-style style:name="Ordered"><text:list-level-style-number text:level="1" style:num-format="1" text:start-value="3"/><text:list-level-style-bullet text:level="2" text:bullet-char="•"/></text:list-style></office:styles>'''
body='''<text:h text:outline-level="1">Первая глава</text:h><text:p text:style-name="Centered">Москва, ёжик 😊 ODT101. <text:span text:style-name="Derived">Выделенный текст</text:span><text:s text:c="3"/>Пробелы<text:tab/>Таб<text:line-break/>Новая строка.</text:p>
<text:p><text:a xlink:href="#second">Вторая глава</text:a> <text:a xlink:href="https://example.org/odt">Ссылка</text:a><text:a xlink:href="javascript:alert(1)">Небезопасная</text:a></text:p>
<text:list text:style-name="Ordered"><text:list-item><text:p>Пункт три</text:p><text:list><text:list-item><text:p>Вложенный пункт</text:p></text:list-item></text:list></text:list-item><text:list-item><text:p>Пункт четыре</text:p></text:list-item></text:list>
<table:table><table:table-header-rows><table:table-row><table:table-cell><text:p>Название</text:p></table:table-cell><table:table-cell><text:p>Описание</text:p></table:table-cell></table:table-row></table:table-header-rows><table:table-row><table:table-cell table:number-columns-spanned="2"><text:p>Объединено</text:p></table:table-cell><table:covered-table-cell/></table:table-row><table:table-row table:number-rows-repeated="2"><table:table-cell table:number-columns-repeated="2"><text:p>Повтор</text:p></table:table-cell></table:table-row></table:table>
<text:p><draw:frame draw:name="Иллюстрация"><draw:image xlink:href="Pictures/pixel.png"/></draw:frame></text:p>
<text:p>Сноска<text:note text:id="ft1"><text:note-citation>1</text:note-citation><text:note-body><text:p>Примечание ODTNOTE101</text:p></text:note-body></text:note>.</text:p>
<text:h text:outline-level="1"><text:bookmark text:name="second"/>Вторая глава</text:h><text:p>Конец ODT202.</text:p>'''
meta='<office:meta><dc:title>OpenDocument Проверка</dc:title><meta:initial-creator>Русский Автор</meta:initial-creator></office:meta>'
def pack(name,content,extra=None):
 manifest=f'''<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0"><manifest:file-entry manifest:full-path="/" manifest:media-type="application/vnd.oasis.opendocument.text"/><manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/><manifest:file-entry manifest:full-path="Pictures/pixel.png" manifest:media-type="image/png"/></manifest:manifest>'''
 parts={'mimetype':b'application/vnd.oasis.opendocument.text','content.xml':content,'styles.xml':f'<office:document-styles {ns}>{styles}</office:document-styles>','meta.xml':f'<office:document-meta {ns}>{meta}</office:document-meta>','META-INF/manifest.xml':manifest,'Pictures/pixel.png':image};parts.update(extra or {})
 with ZipFile(OUT/name,'w',ZIP_DEFLATED) as z:
  for p,v in parts.items():z.writestr(p,v.encode() if isinstance(v,str) else v,compress_type=ZIP_STORED if p=='mimetype' else ZIP_DEFLATED)
content=f'<office:document-content {ns}><office:body><office:text>{body}</office:text></office:body></office:document-content>'
pack('reader.odt',content)
flatbody=body.replace('<draw:image xlink:href="Pictures/pixel.png"/>','<draw:image draw:mime-type="image/png"><office:binary-data>'+base64.b64encode(image).decode()+'</office:binary-data></draw:image>')
flat=f'<office:document {ns} office:mimetype="application/vnd.oasis.opendocument.text">{meta}{styles}<office:body><office:text>{flatbody}</office:text></office:body></office:document>'
(OUT/'reader.fodt').write_text(flat,encoding='utf-8');(OUT/'utf16.fodt').write_bytes(('<?xml version="1.0" encoding="UTF-16"?>'+flat).encode('utf-16'))
(OUT/'aliases.fodt').write_text(flat.replace('office:','o:').replace('xmlns:office=','xmlns:o=').replace('text:','t:').replace('xmlns:text=','xmlns:t='),encoding='utf-8')
pack('traversal.odt',content,{'../escape':'no'})
pack('password.odt','encrypted',{'META-INF/manifest.xml':'<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0"><manifest:file-entry manifest:full-path="content.xml"><manifest:encryption-data/></manifest:file-entry></manifest:manifest>'})
(OUT/'entity.fodt').write_text('<!DOCTYPE office:document [<!ENTITY x SYSTEM "file:///etc/passwd">]>'+flat,encoding='utf-8')
(OUT/'broken.fodt').write_text(flat[:-45],encoding='utf-8')
(OUT/'repeats.fodt').write_text(flat.replace('number-rows-repeated="2"','number-rows-repeated="2147483647"'),encoding='utf-8')
(OUT/'spreadsheet.fodt').write_text(flat.replace('<office:text>','<office:spreadsheet>').replace('</office:text>','</office:spreadsheet>'),encoding='utf-8')
(OUT/'external.fodt').write_text(flat.replace('<office:binary-data>'+base64.b64encode(image).decode()+'</office:binary-data>','').replace('<draw:image draw:mime-type="image/png">','<draw:image xlink:href="https://example.org/remote.png">'),encoding='utf-8')
(OUT/'large.fodt').write_text(f'<office:document {ns}><office:body><office:text>'+''.join(f'<text:p>Абзац {i} '+('Содержательное чтение. '*10)+f'ODTEND{i}</text:p>' for i in range(800))+'</office:text></office:body></office:document>',encoding='utf-8')
def rtf(s):
 result=''
 for c in s:
  n=ord(c)
  if n>127:
   for i in range(0,len(c.encode('utf-16-le')),2):
    u=int.from_bytes(c.encode('utf-16-le')[i:i+2],'little');result+='\\u'+str(u if u<32768 else u-65536)+'?'
  elif c in '\\{}':result+='\\'+c
  else:result+=c
 return result
sample=r'{\rtf1\ansi\ansicpg1251\uc1{\fonttbl{\f0\fnil\fcharset204 Arial;}}{\info{\title '+rtf('RTF Проверка')+r'}{\author '+rtf('Русский Автор')+r'}}{\stylesheet{\s1\outlinelevel0 Heading 1;}}'+r'{\*\listtable{\list{\listlevel\levelnfc23\levelstartat1}\listid7}}{\*\listoverridetable{\listoverride\listid7\ls1}}'+r'\pard\s1 '+rtf('Первая глава')+r'\par\pard '+rtf('Москва, ёжик 😊 RTF101. ')+r'{\b\i '+rtf('Выделенный текст')+r'} {\ul '+rtf('Подчёркнуто')+r'}{\v HIDDENRTF}{\deleted DELETEDRTF}{\*\unknownfuture HIDDENGROUP}'+r'\par\pard\ls1 '+rtf('Пункт один')+r'\par\pard\ls1 '+rtf('Пункт два')+r'\par\pard{\field{\*\fldinst HYPERLINK "https://example.org/rtf"}{\fldrslt '+rtf('Внешняя ссылка')+r'}}{\field{\*\fldinst HYPERLINK \\l "second"}{\fldrslt '+rtf('Ко второй главе')+r'}}\par'+r'\trowd\cellx2000\cellx4000\intbl '+rtf('Ячейка один')+r'\cell '+rtf('Ячейка два')+r'\cell\row\trowd\cellx2000\cellx4000\intbl '+rtf('Строка два')+r'\cell '+rtf('Значение')+r'\cell\row\pard '+r'{\pict\pngblip '+image.hex()+r'} '+rtf('Примечание')+r'{\footnote '+rtf('Текст сноски RTFNOTE101')+r'}\par\pard\outlinelevel0{\*\bkmkstart second}'+rtf('Вторая глава')+r'\par\pard '+rtf('Конец RTF202.')+r'\par}'
(OUT/'reader.rtf').write_bytes(sample.encode('ascii'))
(OUT/'cp1251.rtf').write_bytes(b'{\\rtf1\\ansi\\ansicpg1251 '+ 'Привет, ёжик. '.encode('cp1251')+''.join("\\'%02x"%b for b in 'Кириллица'.encode('cp1251')).encode()+b'}')
(OUT/'cp932.rtf').write_bytes(b'{\\rtf1\\ansi\\ansicpg932 '+''.join("\\'%02x"%b for b in '日本語'.encode('cp932')).encode()+b'}')
(OUT/'binary.rtf').write_bytes(b'{\\rtf1 before {\\pict\\pngblip\\bin'+str(len(image)).encode()+b' '+image+b'} after}')
(OUT/'large.rtf').write_text('{\\rtf1\\uc1 '+''.join(rtf('Русский абзац '+str(i)+' 😊 ')+r'\par ' for i in range(4000))+'RTFEND3999}',encoding='ascii')
for name,data in [('broken.rtf',sample[:-2].encode()),('bin-limit.rtf',b'{\\rtf1{\\pict\\bin2147483647 x}}'),('deep.rtf',b'{\\rtf1 '+b'{'*70+b'x'+b'}'*70+b'}'),('not-rtf.rtf',b'plain text'),('empty.rtf',b'{\\rtf1}')]: (OUT/name).write_bytes(data)
(OUT/'README.txt').write_text('Original fixtures created by tools/fixtures/create_office_fixtures.py. Unicode, legacy encodings, links, headings, list styles, notes, tables, embedded hex/binary pictures, limits and malformed inputs. Not included in the release APK. Real upstream samples, if present, are listed in provenance.json.\n')
print('Created original RTF/OpenDocument fixtures')
