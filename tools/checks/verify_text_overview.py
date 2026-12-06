#!/usr/bin/env python3
"""Check shipped text overview DOM, bounded previews, gesture reversal and flow restoration."""
from pathlib import Path
import argparse, tempfile, subprocess, json, html, re


def main():
    root=Path(__file__).resolve().parents[2]
    assets=root/'app/src/main/assets/reader'
    version=re.search(r'^app.versionName=(.+)$',(root/'gradle.properties').read_text(),re.M).group(1)
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--browser',type=Path,required=True)
    parser.add_argument('--output',type=Path)
    args=parser.parse_args()
    browser=args.browser.resolve()
    prelude="""/* Deterministic frame clock for headless DOM checks; device tests use real vsync. */window.requestAnimationFrame=callback=>setTimeout(()=>callback(performance.now()),16);window.cancelAnimationFrame=id=>clearTimeout(id);const checks=[], errors=[];addEventListener('error',e=>{if(!String(e.message).startsWith('ResizeObserver loop'))errors.push(String(e.error||e.message))});const wait=ms=>new Promise(r=>setTimeout(r,ms));async function until(test){for(let i=0;i<100;i++){if(test())return;await wait(30)}throw Error('preview readiness timeout')} function check(ok,name,detail){checks.push({name,ok:!!ok,detail});if(!ok)throw Error(name+': '+JSON.stringify(detail));}"""
    test="""
    (async()=>{try{
      await wait(150);
      ReaderPages.setMotion(0,.5);
      if(window.ReaderScroll){ReaderScroll.go({path:'c35',anchor:'20',offset:0,ratio:0});await wait(400);}
      else if(ReaderPages.vertical) document.querySelector('[data-reader-anchor="50"]').scrollIntoView();
      else ReaderPages.go(5);
      const position=ReaderPages.capture(), style=document.documentElement.getAttribute('style');
      check(!!position,'initial logical position',position);
      const count=ReaderPages.state().count;
      ReaderPages.beginOverviewPinch(3,false,180,300);ReaderPages.overviewPinch(.8,3);
      check(ReaderPages.state().overview,'held entry');
      ReaderPages.overviewPinch(0,3);ReaderPages.finishOverviewPinch(0);await wait(100);
      const returned=ReaderPages.capture();
      check(!ReaderPages.state().overview&&returned.anchor===position.anchor&&returned.path===position.path,'cancel preserves text position',{position,returned});
      ReaderPages.beginOverviewPinch(3,false,180,300);ReaderPages.overviewPinch(1,3);ReaderPages.finishOverviewPinch(3);await until(()=>{const a=Array.from(document.querySelectorAll('[data-reader-page]'));return a.length>0&&a.every(e=>e.dataset.previewReady==='true')});
      let cards=Array.from(document.querySelectorAll('[data-reader-page]'));
      check(cards.length>0&&cards.length<=40,'bounded preview window',cards.length);
      check(cards.filter(e=>e.getAttribute('data-preview-ready')==='true').length>0,'previews become ready',cards.map(e=>[e.dataset.readerPage,e.dataset.previewReady,e.textContent.length]));
      check(cards.some(e=>e.textContent.length>50),'previews contain real text',cards.map(e=>e.textContent.length));
      if(window.ReaderScroll){const gallery=cards[0].closest('[data-reader-ui]');gallery.scrollTop+=innerHeight*8;gallery.dispatchEvent(new Event('scroll'));await wait(50);await until(()=>{const a=Array.from(document.querySelectorAll('[data-reader-page]'));return a.length>0&&a.every(e=>e.dataset.previewReady==='true')});check(document.querySelectorAll('[data-reader-page]').length<=40,'scrolled preview budget');cards=Array.from(document.querySelectorAll('[data-reader-page]'));}
      const old=cards.map(e=>[e.dataset.readerPage,e.getBoundingClientRect().left,e.getBoundingClientRect().top]);
      ReaderPages.beginOverviewPinch(3,true,180,300);ReaderPages.overviewPinch(.6,4);
      check(Array.from(document.querySelectorAll('[data-reader-page]')).some(e=>{const o=old.find(a=>a[0]===e.dataset.readerPage),r=e.getBoundingClientRect();return o&&(Math.abs(o[1]-r.left)>1||Math.abs(o[2]-r.top)>1)}),'grid follows pinch',{old,now:Array.from(document.querySelectorAll('[data-reader-page]')).map(e=>[e.dataset.readerPage,e.getBoundingClientRect().left,e.getBoundingClientRect().top]),state:ReaderPages.state()});
      ReaderPages.overviewPinch(0,4);ReaderPages.finishOverviewPinch(3);
      check(ReaderPages.state().columns===3,'cancel restores columns');
      ReaderPages.beginOverviewPinch(3,true,180,300);ReaderPages.overviewPinch(1,4);ReaderPages.finishOverviewPinch(4);await wait(100);
      check(ReaderPages.state().overview&&ReaderPages.state().columns===4,'commit one grid step');
      ReaderPages.beginOverviewPinch(4,true,180,300);ReaderPages.overviewPinch(-1,3);ReaderPages.finishOverviewPinch(3);await wait(100);
      ReaderPages.beginOverviewPinch(3,true,180,300);ReaderPages.overviewPinch(-1,2);ReaderPages.finishOverviewPinch(2);await wait(100);
      ReaderPages.setMotion(80,.5);ReaderPages.beginOverviewPinch(2,true,180,300);ReaderPages.overviewPinch(-1,0);const chosen=ReaderPages.capture();ReaderPages.finishOverviewPinch(0);check(ReaderPages.state().overview,'release settles with the configured duration');await wait(200);
      const final=ReaderPages.capture();
      check(!ReaderPages.state().overview,'return to reading');
      check(final&&final.anchor===chosen.anchor&&final.path===chosen.path,'exit preserves chosen text position',{chosen,final});
      if(ReaderPages.vertical)check(document.documentElement.getAttribute('style')===style,'flow styles restored');
      if(window.ReaderScroll)check(document.querySelectorAll('#chapters iframe').length<=64,'chapter frame budget',document.querySelectorAll('#chapters iframe').length);
    }catch(e){errors.push(String(e));checks.push({name:'failure context',ok:false,detail:{state:ReaderPages.state(),frames:Array.from(document.querySelectorAll('#chapters iframe')).map(f=>({title:f.title,height:f.style.height,ready:f.contentDocument&&f.contentDocument.readyState})),cards:Array.from(document.querySelectorAll('[data-reader-page]')).map(e=>({index:e.dataset.readerPage,ready:e.dataset.previewReady,chars:e.textContent.length,parts:window.ReaderScroll&&ReaderScroll.previewParts(Number(e.dataset.readerPage)*innerHeight,innerHeight)?.map(p=>({url:p.doc.URL,top:p.top,height:p.height}))}))}});}finally{const out=document.createElement('pre');out.id='qa-result';out.textContent=JSON.stringify({ok:checks.length>0&&checks.every(c=>c.ok)&&!errors.length,checks,errors});document.body.appendChild(out);}})();
    """
    with tempfile.TemporaryDirectory(prefix='404-text-host-') as tmp:
     tmp=Path(tmp)
     prose=''.join('<p data-reader-anchor="'+str(i)+'">Paragraph '+str(i)+' '+('Readable content with stable anchors and a bounded preview window. '*20)+'</p>' for i in range(100))
     chapter='<!doctype html><meta charset="utf-8"><style>body{margin:0;font:16px/1.4 sans-serif}</style>'+prose
     (tmp/'chapter.html').write_text(chapter)
     results=[]
     for name in ['paged','vertical','whole-book']:
      content=prose
      initial=''
      if name=='whole-book':
       cfg={'chapters':[{'path':'c'+str(i),'url':(tmp/'chapter.html').as_uri()+'?c='+str(i),'label':'Chapter '+str(i),'weight':10000} for i in range(10000)],'index':0,'position':{'path':'c0','anchor':'0','offset':0,'ratio':0}}
       content='<style>body{margin:0}</style><div id="before"></div><main id="chapters"></main><div id="after"></div>'
       initial='window.readerScrollConfig='+json.dumps(cfg)+';'+(assets/'scroll.js').read_text()+';'
      source=(assets/('pages.js' if name=='paged' else 'continuous-pages.js')).read_text()
      path=tmp/(name+'.html')
      path.write_text('<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><style>body{margin:12px;font:16px/1.4 sans-serif}iframe{width:100%;border:0;display:block}</style><body>'+content+'<script>'+prelude+initial+source+';'+(assets/'page-overview.js').read_text()+';'+test+'</script>')
      cmd=[str(browser),'--no-sandbox','--disable-gpu','--allow-file-access-from-files','--disable-background-networking','--no-proxy-server','--host-resolver-rules=MAP * 0.0.0.0','--window-size=390,844','--force-device-scale-factor=1','--virtual-time-budget=16000','--run-all-compositor-stages-before-draw','--user-data-dir='+str(tmp/('profile-'+name)),'--dump-dom',path.as_uri()]
      result=subprocess.run(cmd,capture_output=True,text=True,timeout=45)
      m=re.search(r'<pre id="qa-result">(.*?)</pre>',result.stdout,re.S)
      data=json.loads(html.unescape(m.group(1))) if m else {'ok':False,'error':result.stderr[-1500:],'tail':result.stdout[-1000:]}
      print(json.dumps({'name':name,'ok':data['ok'],'checks':len(data.get('checks',[])),'errors':data.get('errors',[])},ensure_ascii=False))
      results.append({'name':name,**data})
     out=args.output or root/'artifacts/reports'/version/'text-overview-host.json'
     out.parent.mkdir(parents=True,exist_ok=True)
     out.write_text(json.dumps({'environment':'desktop Chromium DOM with a deterministic 16 ms frame clock, not Android WebView','cases':results},indent=2,ensure_ascii=False)+'\n')
     if not all(r['ok'] for r in results):raise SystemExit(1)


if __name__ == "__main__":
    main()
