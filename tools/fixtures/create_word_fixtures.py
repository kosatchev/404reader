#!/usr/bin/env python3
"""Generate original bounded DOCX fixtures; no Microsoft Office installation needed."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED
import base64
root=Path(__file__).resolve().parents[2];out=root/'testdata/word';out.mkdir(exist_ok=True)
ns='xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" xmlns:v="urn:schemas-microsoft-com:vml" xmlns:m="http://schemas.openxmlformats.org/officeDocument/2006/math"'
body='''<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Глава первая</w:t></w:r></w:p>
<w:p><w:r><w:t xml:space="preserve">Москва, ёжик ORCHIDWORD101. </w:t></w:r><w:r><w:rPr><w:b/><w:i/><w:u w:val="single"/></w:rPr><w:t>Жирный курсив</w:t></w:r><w:r><w:rPr><w:strike/></w:rPr><w:t>Зачёркнутый</w:t></w:r></w:p>
<w:p><w:r><w:t xml:space="preserve">Начало  </w:t><w:tab/><w:t>после таба</w:t><w:br/><w:t>новая строка</w:t></w:r></w:p>
<w:p><w:hyperlink w:anchor="second"><w:r><w:t>Ко второй главе</w:t></w:r></w:hyperlink><w:hyperlink r:id="external"><w:r><w:t>Внешняя ссылка</w:t></w:r></w:hyperlink><w:hyperlink r:id="unsafe"><w:r><w:t>Обычный текст</w:t></w:r></w:hyperlink></w:p>
<w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr><w:r><w:t>Пункт один</w:t></w:r></w:p>
<w:p><w:pPr><w:numPr><w:ilvl w:val="1"/><w:numId w:val="1"/></w:numPr></w:pPr><w:r><w:t>Вложенный пункт</w:t></w:r></w:p>
<w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr><w:r><w:t>Пункт два</w:t></w:r></w:p>
<w:tbl><w:tr><w:trPr><w:tblHeader/></w:trPr><w:tc><w:p><w:r><w:t>Имя</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>Значение</w:t></w:r></w:p></w:tc></w:tr>
<w:tr><w:tc><w:tcPr><w:vMerge w:val="restart"/></w:tcPr><w:p><w:r><w:t>Две строки</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>Ячейка один</w:t></w:r></w:p><w:tbl><w:tr><w:tc><w:p><w:r><w:t>Вложенная таблица</w:t></w:r></w:p></w:tc></w:tr></w:tbl></w:tc></w:tr>
<w:tr><w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p/></w:tc><w:tc><w:p><w:r><w:t>Ячейка два</w:t></w:r></w:p></w:tc></w:tr>
<w:tr><w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr><w:p><w:r><w:t>Объединение колонок</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
<w:p><w:r><w:drawing><wp:inline><wp:extent cx="952500" cy="952500"/><wp:docPr id="1" descr="Контрольная картинка"/><a:graphic><a:graphicData><a:blip r:embed="picture"/></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>
<w:p><w:r><w:t>Примечание</w:t><w:footnoteReference w:id="1"/><w:t>и концевая сноска</w:t><w:endnoteReference w:id="2"/></w:r></w:p>
<w:p><w:r><w:rPr><w:vanish/></w:rPr><w:t>HIDDENWORD</w:t></w:r><w:del><w:r><w:delText>DELETEDWORD</w:delText></w:r></w:del><w:ins><w:r><w:t>INSERTEDWORD</w:t></w:r></w:ins></w:p>
<w:p><m:oMath><m:f><m:num><m:r><m:t>1</m:t></m:r></m:num><m:den><m:r><m:t>x</m:t></m:r></m:den></m:f><m:sSup><m:e><m:r><m:t>x</m:t></m:r></m:e><m:sup><m:r><m:t>2</m:t></m:r></m:sup></m:sSup></m:oMath></w:p>
<w:p><w:r><w:pict><v:shape><v:textbox><w:txbxContent><w:p><w:r><w:t>TEXTBOX101</w:t></w:r></w:p></w:txbxContent></v:textbox></v:shape></w:pict></w:r></w:p>
<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:bookmarkStart w:id="1" w:name="second"/><w:r><w:t>Вторая глава</w:t></w:r><w:bookmarkEnd w:id="1"/></w:p>
<w:p><w:r><w:t>Конец документа ORCHIDWORD202</w:t></w:r></w:p>'''
rels='''<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="styles" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
<Relationship Id="numbering" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering" Target="numbering.xml"/>
<Relationship Id="picture" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/pixel.png"/>
<Relationship Id="external" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink" Target="https://example.com/word" TargetMode="External"/>
<Relationship Id="unsafe" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink" Target="javascript:alert(1)" TargetMode="External"/>
<Relationship Id="foot" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footnotes" Target="footnotes.xml"/>
<Relationship Id="end" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/endnotes" Target="endnotes.xml"/>
</Relationships>'''
styles=f'''<w:styles {ns}><w:style w:type="paragraph" w:styleId="Normal" w:default="1"><w:rPr><w:sz w:val="24"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Heading1"><w:basedOn w:val="Normal"/><w:pPr><w:outlineLvl w:val="0"/></w:pPr><w:rPr><w:b/></w:rPr></w:style></w:styles>'''
numbering=f'''<w:numbering {ns}><w:abstractNum w:abstractNumId="0"><w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/></w:lvl><w:lvl w:ilvl="1"><w:start w:val="1"/><w:numFmt w:val="bullet"/></w:lvl></w:abstractNum><w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num></w:numbering>'''
rootrels='''<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="main" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/><Relationship Id="props" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/></Relationships>'''
contenttypes='''<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="xml" ContentType="application/xml"/><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="png" ContentType="image/png"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>'''
for part, kind in [('styles','styles'),('numbering','numbering'),('footnotes','footnotes'),('endnotes','endnotes')]:
 contenttypes=contenttypes.replace('</Types>',f'<Override PartName="/word/{part}.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.{kind}+xml"/></Types>')
contenttypes=contenttypes.replace('</Types>','<Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/></Types>')
core='''<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Word Контроль</dc:title><dc:creator>Иван Читатель</dc:creator></cp:coreProperties>'''
parts={'[Content_Types].xml':contenttypes,'_rels/.rels':rootrels,'word/document.xml':f'<w:document {ns}><w:body>{body}</w:body></w:document>','word/_rels/document.xml.rels':rels,'word/styles.xml':styles,'word/numbering.xml':numbering,'docProps/core.xml':core,'word/footnotes.xml':f'<w:footnotes {ns}><w:footnote w:id="1"><w:p><w:r><w:footnoteRef/><w:t>Текст сноски FOOTNOTE101</w:t></w:r></w:p></w:footnote></w:footnotes>','word/endnotes.xml':f'<w:endnotes {ns}><w:endnote w:id="2"><w:p><w:r><w:t>Концевая сноска ENDNOTE202</w:t></w:r></w:p></w:endnote></w:endnotes>','word/media/pixel.png':(root/'testdata/books/assets/pixel.png').read_bytes()}
def write(name, data):
 with ZipFile(out/name,'w',ZIP_DEFLATED) as z:
  for path, value in data.items():z.writestr(path,value.encode('utf-8') if isinstance(value,str) else value)
write('reader.docx',parts)
utf=dict(parts);utf['word/document.xml']=('<?xml version="1.0" encoding="UTF-16"?>'+parts['word/document.xml']).encode('utf-16');write('utf16.docx',utf)
long=dict(parts);long['word/document.xml']=f'<w:document {ns}><w:body>'+''.join(f'<w:p><w:r><w:t>Абзац {i}: '+('текст '*80)+f'END{i}</w:t></w:r></w:p>' for i in range(1000))+'</w:body></w:document>';write('large.docx',long)
traversal=dict(parts);traversal['../escape.txt']='must not escape';write('traversal.docx',traversal)
empty=dict(parts);empty['word/document.xml']=f'<w:document {ns}><w:body><w:p/></w:body></w:document>';write('empty.docx',empty)
missing=dict(parts);del missing['word/document.xml'];write('missing-main.docx',missing)
dtd=dict(parts);dtd['word/document.xml']='<!DOCTYPE doc [<!ENTITY secret SYSTEM "file:///etc/passwd">]>'+parts['word/document.xml'];write('entity.docx',dtd)
strict={k:(v.replace('http://schemas.openxmlformats.org/wordprocessingml/2006/main','http://purl.oclc.org/ooxml/wordprocessingml/main').replace('http://schemas.openxmlformats.org/officeDocument/2006/relationships','http://purl.oclc.org/ooxml/officeDocument/relationships') if isinstance(v,str) else v) for k,v in parts.items()};write('strict.docx',strict)
(out/'README.txt').write_text('reader/utf16/large/empty/strict/traversal/entity/missing-main DOCX: original generated fixtures, tools/fixtures/create_word_fixtures.py.\nThe DOC files and four Word-created DOCX samples come from Apache POI REL_5_5_1 under Apache-2.0; see provenance.json and LICENSE/NOTICE files.\nThese samples are not included in the release APK.\n',encoding='utf-8')
print('Generated 8 original DOCX fixtures.')
