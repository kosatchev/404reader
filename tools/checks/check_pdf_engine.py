#!/usr/bin/env python3
"""Exercise desktop PDFium on independent fixtures. Android JNI acceptance is separate."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from release_config import CHECKS
from pathlib import Path
from contextlib import closing
import json,time
import pypdfium2 as pdfium
ROOT=Path(__file__).resolve().parents[2]
OUT=ROOT/CHECKS;OUT.mkdir(exist_ok=True)
checks=[]
def check(name,action):
 start=time.monotonic();action();checks.append({'name':name,'status':'passed','seconds':round(time.monotonic()-start,3)})
def expect(test):
 assert test
file=ROOT/'testdata/pdf/reader.pdf'
with pdfium.PdfDocument(file) as doc:
 check('four_pages',lambda:expect(len(doc)==4))
 check('outline',lambda:expect(len(list(doc.get_toc()))>=4))
 check('metadata',lambda:expect(doc.get_metadata_dict()['Title']=='404reader PDF fixture'))
 def find_count(query):
  count=0
  for page in doc:
   with closing(page.get_textpage()) as text:
    search=text.search(query)
    while search.get_next() is not None:count+=1
    search.close()
   page.close()
  return count
 check('whole_document_search',lambda:expect(find_count('needle')==4))
 check('cyrillic_search',lambda:expect(find_count('Кириллица')==1))
 with closing(doc[0]) as page:
  with closing(page.get_textpage()) as text:
   check('unicode_copy',lambda:expect('ёжик' in text.get_text_range()))
   result=text.search('needle');start,length=result.get_next();result.close()
   check('highlight_bounds',lambda:expect(text.count_rects(start,length)>0))
  def render():
   bitmap=page.render(scale=1.5);image=bitmap.to_pil();expect(image.getbbox() is not None);image.save(ROOT/'art/pdf-host-preview.png');bitmap.close()
  check('render_text_page',render)
 with closing(doc[2]) as page:check('rotated_page',lambda:expect(page.get_rotation()==90))
 with closing(doc[3]) as page:
  with closing(page.get_textpage()) as text:check('scan_has_no_searchable_text',lambda:expect(text.count_chars()==0))
  def render_scan():
   b=page.render();expect(b.width>0 and b.height>0);b.close()
  check('scan_render',render_scan)
def protected():
 with pdfium.PdfDocument(ROOT/'testdata/pdf/password.pdf',password='reader404') as doc:expect(len(doc)==4)
check('password_correct',protected)
def reject(name,password=None):
 try:
  with pdfium.PdfDocument(ROOT/'testdata/pdf'/name,password=password):pass
 except pdfium.PdfiumError:return
 raise AssertionError('Expected rejection: '+name)
check('password_incorrect',lambda:reject('password.pdf','wrong'))
check('corrupt_file',lambda:reject('broken.pdf'))
def large():
 with pdfium.PdfDocument(ROOT/'testdata/pdf/large.pdf') as doc:
  expect(len(doc)==300);count=0
  for page in doc:
   with closing(page.get_textpage()) as text:
    search=text.search('needle')
    while search.get_next() is not None:count+=1
    search.close()
   page.close()
  expect(count==300)
check('large_document_search',large)
report={'engine':'desktop PDFium through pypdfium2','pdfiumVersion':str(pdfium.PDFIUM_INFO),'pypdfiumVersion':str(pdfium.PYPDFIUM_INFO),'androidJNI':'not_executed','ocr':False,'checks':checks}
(OUT/'pdf-engine-host.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
print(json.dumps(report,ensure_ascii=False,indent=2))
