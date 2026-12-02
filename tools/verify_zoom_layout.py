#!/usr/bin/env python3
"""Exercise the shipped reflow/CHM CSS and position JS in desktop Chromium, without running Android."""
from pathlib import Path
import argparse,html,json,re,subprocess,tempfile,textwrap
ROOT=Path(__file__).resolve().parents[1]
def java_string(source,name):
    return ''.join(json.loads(t) for t in re.findall(r'"(?:\\.|[^"\\])*"',re.search(r'\b'+name+r'\s*=\s*((?:"(?:\\.|[^"\\])*"\s*\+?\s*)+);',source).group(1)))
def main():
    p=argparse.ArgumentParser();p.add_argument('--browser',type=Path,required=True);a=p.parse_args()
    source=(ROOT/'app/src/main/java/app/reader404/formats/ChmLayout.java').read_text()
    css=re.findall(r'return\s*((?:"(?:\\.|[^"\\])*"\s*\+?\s*)+);',source)
    adapt=''.join(json.loads(t)for t in re.findall(r'"(?:\\.|[^"\\])*"',css[-1]));fit_css=''.join(json.loads(t)for t in re.findall(r'"(?:\\.|[^"\\])*"',css[1]))
    fit_js=textwrap.dedent(re.search(r'FIT\s*=\s*"""(.*?)"""',source,re.S).group(1))
    text=(ROOT/'app/src/main/java/app/reader404/ui/TextZoomController.java').read_text()
    reflow,capture,restore=[java_string(text,n)for n in ['REFLOW','CAPTURE','RESTORE']]
    table='<table style="width:1200px;table-layout:fixed"><tbody>'+''.join('<tr><td style="width:600px;height:60px">Путь к звёздам</td><td style="width:600px">'+('ОченьДлинноеСловоБезПробелов'*3)+'</td></tr>'for _ in range(30))+'</tbody></table>'
    prose=''.join('<p data-reader-anchor="p'+str(i)+'">'+('Читаем книгу и сохраняем место при изменении размера текста. '*20)+'</p>'for i in range(30))
    checks=[]
    with tempfile.TemporaryDirectory(prefix='reader404-layout-')as tmp:
        tmp=Path(tmp)
        def run(name,style,content,script):
            path=tmp/(name+'.html');path.write_text('<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><style>html{font-size:16px}body{margin:8px}'+style+'</style><body>'+content+'<pre id="result"></pre><script>'+script+'</script>',encoding='utf-8')
            command=[str(a.browser.resolve()),'--no-sandbox','--disable-gpu','--disable-background-networking','--no-proxy-server','--host-resolver-rules=MAP * 0.0.0.0','--window-size=390,844','--force-device-scale-factor=1','--virtual-time-budget=2000','--run-all-compositor-stages-before-draw','--user-data-dir='+str(tmp/'profile'),'--dump-dom',path.as_uri()]
            r=subprocess.run(command,capture_output=True,text=True,timeout=25,check=True)
            m=re.search(r'<pre id="result">(.*?)</pre>',r.stdout,re.S)
            assert m,(name,r.stdout[-2000:],r.stderr[-500:]);result=json.loads(html.unescape(m.group(1)))
            assert result['ok'],(name,result)
            checks.append({'name':name,'status':'passed','measurements':result})
        run('fixed-chm-shrinks-without-horizontal-scroll-or-empty-tail',fit_css,table,fit_js+'''setTimeout(function(){var v=document.documentElement.clientWidth,w=document.getElementById('readerFixedLayout'),r=w.getBoundingClientRect(),h=document.documentElement.scrollHeight;document.getElementById('result').textContent=JSON.stringify({ok:r.width<=v+1&&h<=Math.max(innerHeight,r.height)+5,width:r.width,viewport:v,height:r.height,scrollHeight:h})},500)''')
        run('adapted-chm-table-wraps-at-phone-width',adapt,table,'''setTimeout(function(){var d=document.documentElement;document.getElementById('result').textContent=JSON.stringify({ok:d.scrollWidth<=d.clientWidth+1,width:d.scrollWidth,viewport:d.clientWidth})},500)''')
        run('text-wraps-and-retains-paragraph-position-at-larger-font',reflow,prose,'''
          setTimeout(function(){document.querySelector('[data-reader-anchor="p12"]').scrollIntoView();'''+capture+''';var before=window.__readerTextZoom.node;document.documentElement.style.fontSize='32px';'''+restore+''';setTimeout(function(){var after=document.elementFromPoint(innerWidth*.5,12),d=document.documentElement;after=after.closest('[data-reader-anchor]')||after;document.getElementById('result').textContent=JSON.stringify({ok:before===after&&d.scrollWidth<=d.clientWidth+1,before:before.getAttribute('data-reader-anchor'),after:after.getAttribute('data-reader-anchor'),width:d.scrollWidth,viewport:d.clientWidth})},250)},200)''')
    receipt={'browser':subprocess.check_output([str(a.browser.resolve()),'--version'],text=True).strip(),'environment':'desktop headless Chromium, not Android WebView','checks':checks}
    out=ROOT/'releases/checks/zoom-layout-host.json';out.write_text(json.dumps(receipt,ensure_ascii=False,indent=2)+'\n');print(json.dumps(receipt,ensure_ascii=False))
if __name__=='__main__':main()
