#!/usr/bin/env python3
"""Check the bundled fast/best models with desktop libtesseract, independently of Android JNI."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from release_config import CHECKS
from pathlib import Path
from contextlib import closing
import ctypes as C,ctypes.util,hashlib,json,time
import pypdfium2 as pdfium
ROOT=Path(__file__).resolve().parents[2]
LIB=C.CDLL(ctypes.util.find_library('tesseract'))
LEPT=C.CDLL(ctypes.util.find_library('lept'))
def function(lib,name,result,args):
 fn=getattr(lib,name);fn.restype=result;fn.argtypes=args;return fn
ptr=C.c_void_p;integer=C.c_int;text=C.c_char_p
version=function(LIB,'TessVersion',text,[])().decode()
create=function(LIB,'TessBaseAPICreate',ptr,[])
init=function(LIB,'TessBaseAPIInit2',integer,[ptr,text,text,integer])
set_mode=function(LIB,'TessBaseAPISetPageSegMode',None,[ptr,integer])
set_image=function(LIB,'TessBaseAPISetImage2',None,[ptr,ptr])
set_variable=function(LIB,'TessBaseAPISetVariable',integer,[ptr,text,text])
recognize=function(LIB,'TessBaseAPIRecognize',integer,[ptr,ptr])
get_text=function(LIB,'TessBaseAPIGetUTF8Text',ptr,[ptr])
free_text=function(LIB,'TessDeleteText',None,[ptr])
get_iterator=function(LIB,'TessBaseAPIGetIterator',ptr,[ptr])
page_iterator=function(LIB,'TessResultIteratorGetPageIterator',ptr,[ptr])
word_text=function(LIB,'TessResultIteratorGetUTF8Text',ptr,[ptr,integer])
box=function(LIB,'TessPageIteratorBoundingBox',integer,[ptr,integer,C.POINTER(integer),C.POINTER(integer),C.POINTER(integer),C.POINTER(integer)])
next_word=function(LIB,'TessPageIteratorNext',integer,[ptr,integer])
free_iterator=function(LIB,'TessResultIteratorDelete',None,[ptr])
clear=function(LIB,'TessBaseAPIClear',None,[ptr])
close=function(LIB,'TessBaseAPIDelete',None,[ptr])
pix_read=function(LEPT,'pixRead',ptr,[text])
pix_destroy=function(LEPT,'pixDestroy',None,[C.POINTER(ptr)])
def string(value):
 if not value:return ''
 try:return C.string_at(value).decode('utf-8')
 finally:free_text(value)
manifest=json.loads((ROOT/'app/src/main/assets/ocr/models.json').read_text())
for item in manifest['models']:
 data=(ROOT/'app/src/main/assets'/item['asset']).read_bytes();assert hashlib.sha256(data).hexdigest()==item['sha256']
checks=[]
def check(name,condition):
 assert condition,name
 checks.append({'name':name,'status':'passed'})
preview=ROOT/'.cache/ocr-host';preview.mkdir(exist_ok=True)
with pdfium.PdfDocument(ROOT/'testdata/pdf/ocr-mixed.pdf') as doc:
 with closing(doc[0]) as page:
  with closing(page.get_textpage()) as tp:check('scan_has_no_native_text',tp.count_chars()==0)
  scale=min(300/72,4000/max(page.get_width(),page.get_height()),(8000000/(page.get_width()*page.get_height()))**.5)
  raster=page.render(scale=scale);image=raster.to_pil();image.save(preview/'scan.png');width,height=image.size;raster.close()
 with closing(doc[1]) as page:
  with closing(page.get_textpage()) as tp:check('mixed_pdf_native_text','NATIVE404' in tp.get_text_range())
results={}
for profile in ['fast','best']:
 started=time.monotonic();api=create();pix=ptr()
 try:
  check(profile+'_models_init',init(api,str(ROOT/'app/src/main/assets/ocr'/profile/'tessdata').encode(),b'rus+eng',1)==0)
  set_mode(api,3);set_variable(api,b'user_defined_dpi',b'300');pix=ptr(pix_read(str(preview/'scan.png').encode()));assert pix.value
  set_image(api,pix);check(profile+'_recognize',recognize(api,None)==0);recognized=string(get_text(api))
  check(profile+'_russian','Москва' in recognized)
  check(profile+'_english','ORCHID404' in recognized)
  it=get_iterator(api);words=[]
  if it:
   try:
    pi=page_iterator(it)
    while True:
     value=string(word_text(it,3));left,top,right,bottom=integer(),integer(),integer(),integer()
     if value and box(pi,3,C.byref(left),C.byref(top),C.byref(right),C.byref(bottom)):
      bounds=[left.value/width,top.value/height,right.value/width,bottom.value/height];assert 0<=bounds[0]<bounds[2]<=1 and 0<=bounds[1]<bounds[3]<=1
      words.append({'text':value,'bounds':bounds})
     if not next_word(pi,3):break
   finally:free_iterator(it)
  check(profile+'_word_coordinates',len(words)>10)
  results[profile]={'seconds':round(time.monotonic()-started,3),'text':recognized,'words':words}
 finally:
  close(api)
  if pix.value:pix_destroy(C.byref(pix))
report={'engine':'desktop libtesseract via C API','version':version,'languages':'rus+eng','profiles':['fast','best'],'modelsVerified':True,'androidJNI':'not_executed','checks':checks,'results':results}
out=ROOT/CHECKS/'ocr-engine-host.json';out.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
print(json.dumps({'version':version,'checks':len(checks),'profiles':{p:{'seconds':r['seconds'],'words':len(r['words']),'text':r['text']} for p,r in results.items()}},ensure_ascii=False,indent=2))
