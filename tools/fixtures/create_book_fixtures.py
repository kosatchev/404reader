#!/usr/bin/env python3
"""Independent EPUB 2/3, FB2, Markdown and text fixtures. No publisher documents."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from pathlib import Path
import base64,zipfile
root=Path(__file__).resolve().parents[2];out=root/'testdata/books';out.mkdir(exist_ok=True)
pixel=(root/'testdata/site/assets/pixel.png').read_bytes()
fb2='''<?xml version="1.0" encoding="windows-1251"?><FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink"><description><title-info><genre>prose</genre><author><first-name>Иван</first-name><last-name>Читатель</last-name></author><book-title>Контрольная книга</book-title><coverpage><image l:href="#cover"/></coverpage><lang>ru</lang></title-info></description><body><title><p>Книга</p></title><epigraph><p>Пролог перед первой главой.</p></epigraph><section id="first"><title><p>Первая глава</p></title><p>Москва, ёжик, ORCHID505. <a l:href="#note1" type="note">1</a></p><image l:href="#cover"/><section id="inside"><title><p>Вложенный раздел</p></title><p>Продолжение.</p></section></section><section id="second"><title><p>Вторая глава</p></title><p>Москва и поиск ORCHID505.</p><poem><stanza><v>Первая строка</v><v>Вторая строка</v></stanza></poem></section></body><body name="notes"><section id="note1"><title><p>1</p></title><p>Примечание к первой главе.</p></section></body><binary id="cover" content-type="image/png">'''+base64.b64encode(pixel).decode()+'''</binary></FictionBook>'''
(out/'reader.fb2').write_bytes(fb2.encode('cp1251'))
(out/'reader.txt').write_text('Глава 1\n\nМосква, ёжик, ORCHID505.\nВторая строка.\n\n'+('Длинный текст для удобного чтения с переносами строк.\n\n'*2500),encoding='utf-8')
(out/'reader-cp1251.txt').write_bytes('Русская книга\n\nМосква, ёжик. Поиск по главам.'.encode('cp1251'))
(out/'reader.md').write_text('''# Первая глава

Москва, ёжик, ORCHID505. **Жирный** и *курсив*.

[Вторая глава](#вторая-глава) и ![Пиксель](assets/pixel.png).

| Имя | Значение |
| --- | --- |
| Поиск | Есть |

- [x] Прочитано
- [ ] Ещё нет

~~Зачёркнуто~~ https://example.org

```java
int answer = 404;
```

## Вторая глава

Москва и поиск ORCHID505.

<script>window.evil=1</script><img src="assets/pixel.png" onerror="window.evil=2">
''',encoding='utf-8')
(out/'assets').mkdir(exist_ok=True);(out/'assets/pixel.png').write_bytes(pixel)
def archive(name,items):
 with zipfile.ZipFile(out/name,'w') as z:
  for name,data in items.items():
   info=zipfile.ZipInfo(name,(2026,11,29,0,0,0));info.compress_type=zipfile.ZIP_STORED if name=='mimetype' else zipfile.ZIP_DEFLATED;z.writestr(info,data.encode() if isinstance(data,str) else data)
archive('reader.fb2.zip',{'reader.fb2':fb2.encode('cp1251')})
archive('multiple.fb2.zip',{'a.fb2':fb2.encode('cp1251'),'b.fb2':fb2.encode('cp1251')})
for version in [2,3]:
 opf='''<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="'''+('3.0' if version==3 else '2.0')+'''" unique-identifier="uid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>EPUB Контроль</dc:title><dc:creator>Иван Читатель</dc:creator><dc:identifier id="uid">urn:uuid:40400000-0000-0000-0000-000000000005</dc:identifier><meta name="cover" content="cover"/></metadata><manifest><item id="one" href="chapters/глава%201.xhtml" media-type="application/xhtml+xml"/><item id="two" href="chapters/two.xhtml" media-type="application/xhtml+xml"/><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/><item id="cover" href="images/pixel.png" media-type="image/png" properties="cover-image"/></manifest><spine toc="ncx"><itemref idref="two"/><itemref idref="one"/></spine></package>'''
 if version==2:opf=opf.replace(' properties="nav"','').replace(' properties="cover-image"','')
 items={'mimetype':'application/epub+zip','META-INF/container.xml':'<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>','OPS/book.opf':opf,'OPS/nav.xhtml':'<html xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol><li><a href="chapters/two.xhtml">Вторая глава</a><ol><li><a href="chapters/глава%201.xhtml#part">Первая глава</a></li></ol></li></ol></nav></body></html>','OPS/toc.ncx':'<ncx><navMap><navPoint id="one"><navLabel><text>Вторая глава</text></navLabel><content src="chapters/two.xhtml"/><navPoint id="two"><navLabel><text>Первая глава</text></navLabel><content src="chapters/глава%201.xhtml#part"/></navPoint></navPoint></navMap></ncx>','OPS/chapters/two.xhtml':'<html xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Вторая глава</title></head><body><p>Москва, ёжик, ORCHID505.</p><a epub:type="noteref" href="глава%201.xhtml#note">1</a><img src="../images/pixel.png"/></body></html>','OPS/chapters/глава 1.xhtml':'<html><head><title>Первая глава</title></head><body><h1 id="part">Первая глава</h1><p>Москва и поиск ORCHID505.</p><aside id="note" epub:type="footnote">Текст сноски EPUB.</aside></body></html>','OPS/images/pixel.png':pixel}
 archive('reader'+str(version)+'.epub',items)
 if version==3:
  fixed=dict(items);fixed['OPS/book.opf']=opf.replace('</metadata>','<meta property="rendition:layout">pre-paginated</meta></metadata>');archive('fixed.epub',fixed)
  drm=dict(items);drm['META-INF/encryption.xml']='<encryption><EncryptedData><EncryptionMethod Algorithm="http://www.w3.org/2001/04/xmlenc#aes128-cbc"/></EncryptedData></encryption>';archive('drm.epub',drm)
archive('traversal.epub',{'mimetype':'application/epub+zip','../escape':'forbidden'})
(out/'broken.epub').write_bytes(b'PK\x03\x04broken')
(out/'entity.fb2').write_text('<!DOCTYPE FictionBook [<!ENTITY x SYSTEM "file:///etc/passwd">]><FictionBook><body><section><p>&x;</p></section></body></FictionBook>')
import hashlib
font=bytes(i%251 for i in range(1600));uid='urn:uuid:40400000-0000-0000-0000-000000000005';key=hashlib.sha1(uid.encode()).digest();encoded=bytes(b^key[i%len(key)] if i<1040 else b for i,b in enumerate(font))
fonts=dict(items);fonts['OPS/fonts/test.ttf']=encoded;fonts['META-INF/encryption.xml']='<encryption><EncryptedData><EncryptionMethod Algorithm="http://www.idpf.org/2008/embedding"/><CipherData><CipherReference URI="OPS/fonts/test.ttf"/></CipherData></EncryptedData></encryption>';archive('fonts.epub',fonts);(out/'font-original.bin').write_bytes(font)
extensionless={key.replace('two.xhtml','two'):(value.replace('two.xhtml','two') if isinstance(value,str) else value) for key,value in items.items()};archive('extensionless.epub',extensionless)
print('Book fixtures created.')
