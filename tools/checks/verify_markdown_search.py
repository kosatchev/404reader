#!/usr/bin/env python3
"""Exercise real Markdown lazy rendering and search navigation in each reading layout."""
import argparse
import html
import json
from pathlib import Path
import re
import subprocess
import tempfile


DRIVER = r'''
const checks=[],errors=[],wait=ms=>new Promise(r=>setTimeout(r,ms));
const clock=win=>{win.requestAnimationFrame=f=>win.setTimeout(()=>f(win.performance.now()),16);win.cancelAnimationFrame=win.clearTimeout};
function check(ok,name,detail){checks.push({ok:!!ok,name,detail});if(!ok)throw Error(name)}
addEventListener('error',e=>errors.push(String(e.error||e.message)));
addEventListener('load',async()=>{
try{
 const frame=document.querySelector('iframe');
 await new Promise(resolve=>{frame.onload=resolve;frame.src=SOURCE});
 const win=frame.contentWindow;clock(win);
 if(MODE==='paged')win.eval(PAGES);
 let doc;
 for(let n=0;n<200;n++){
  doc=MODE==='scroll'?win.ReaderScroll.findDocument('/chapter.html'):win.document;
  if(doc&&doc.defaultView.ReaderMd)break;
  await wait(10);
 }
 check(!!doc&&!!doc.defaultView.ReaderMd,'actual Markdown runtime loaded');clock(doc.defaultView);
 win.eval(FINDER);
 const range=(text,ordinal=0)=>{
  let node,walker=doc.createTreeWalker(doc.body,NodeFilter.SHOW_TEXT);
  while((node=walker.nextNode())){
   if(node.parentElement.closest('.md-raw,.md-toolbar,script,style'))continue;
   let at=0;
   while((at=node.data.indexOf(text,at))>=0){
    if(ordinal--===0){const r=doc.createRange();r.setStart(node,at);r.setEnd(node,at+text.length);return r}
    at+=text.length;
   }
  }
 };
 const visible=(text,ordinal=0)=>{
  const r=range(text,ordinal);if(!r)return false;
  const box=r.getBoundingClientRect(),offset=doc.defaultView.frameElement===frame?{left:0,top:0}:doc.defaultView.frameElement.getBoundingClientRect();
  return box.width>0&&box.height>0&&box.left+offset.left>=-1&&box.right+offset.left<=win.innerWidth+1&&
    box.top+offset.top>=-1&&box.bottom+offset.top<=win.innerHeight+1;
 };
 const query=text=>MODE==='scroll'?win.ReaderTextFind.show('/chapter.html',text,0,'#805000'):win.ReaderTextFind.query(text,'#805000');
 const selected=async(text,ordinal=0)=>{
  for(let n=0;n<150&&(!visible(text,ordinal)||doc.defaultView.ReaderMd.stats().retained!==0);n++)await wait(20);
  check(visible(text,ordinal),'selected text is inside both viewport axes',{text,ordinal,y:win.scrollY});
  await wait(80);
  const canvas=win.document.documentElement.querySelector(':scope>canvas[aria-hidden="true"]');
  check(canvas&&canvas.getContext('2d').getImageData(0,0,canvas.width,canvas.height).data.some((v,i)=>i%4===3&&v>0),'visible accent highlight',
    {visibleAfterFrame:visible(text,ordinal),y:win.scrollY,canvas:canvas&&[canvas.width,canvas.height],stats:doc.defaultView.ReaderMd.stats()});
 };
 if(CASE==='far-first-and-next'){
  query('FAR_MATCH');await selected('FAR_MATCH');win.ReaderTextFind.next(true);await selected('FAR_MATCH',1);
  if(MODE==='paged'){
   win.ReaderPages.go(0);await wait(150);check(win.ReaderPages.state().page===0,'explicit page command cancels automatic following');
  }else if(MODE==='scroll'){
   win.ReaderScroll.go({path:'/chapter.html',ratio:0});await wait(150);check(win.scrollY===0,'explicit chapter command cancels automatic following');
  }
 }else if(CASE==='horizontal-code'){
  query('HORIZONTAL_MATCH');await selected('HORIZONTAL_MATCH');
 }else if(CASE==='horizontal-table'){
  query('TABLE_MATCH');await selected('TABLE_MATCH');
 }else if(CASE==='next-before-render-completes'){
  query('FAR_MATCH');win.ReaderTextFind.next(true);await selected('FAR_MATCH',1);
 }else if(CASE==='replace-before-render-completes'){
  query('FAR_MATCH');query('START_MATCH');await selected('START_MATCH');await wait(150);
  check(visible('START_MATCH'),'old render cannot move the new selection');
 }else{
  const y=win.scrollY,page=win.ReaderPages?.state().page;
  query('FAR_MATCH');
  if(CASE==='input-before-render-completes')win.dispatchEvent(new win.WheelEvent('wheel'));
  else win.ReaderTextFind.clear();
  await wait(200);
  check(win.scrollY===y&&win.ReaderPages?.state().page===page,'cancelled reveal cannot move the document');
  if(CASE==='clear-before-render-completes')check(!win.document.documentElement.querySelector(':scope>canvas[aria-hidden="true"]'),'clearing removes highlights');
 }
 await wait(100);
 if(MODE==='paged'){
  const viewport=doc.getElementById('reader-page-viewport');
  check(viewport.scrollLeft===0&&viewport.scrollTop===0,'pager viewport is controlled only by page projection');
 }
 const stats=doc.defaultView.ReaderMd.stats();
 check(stats.retained===0,'navigation releases all block leases',stats);
 check(stats.cacheBytes<=4194304&&stats.cacheEntries<=32&&stats.live<=48,'Markdown cache stays bounded',stats);
}catch(error){errors.push(String(error.stack||error))}
finally{const p=document.createElement('pre');p.id='result';p.textContent=JSON.stringify({checks,errors});document.body.appendChild(p)}
});
'''


def main():
    root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--browser', type=Path, required=True)
    parser.add_argument('--fixture', type=Path, default=root / 'app/build/reports/rendered-search/markdown-navigation.html')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    markup = args.fixture.read_text().replace('https://markdown.reader404.invalid/', (root / 'app/src/main/assets/md').as_uri() + '/')
    assets = root / 'app/src/main/assets/reader'
    finder = (assets / 'find.js').read_text()
    pages = (assets / 'pages.js').read_text()
    scroll = (assets / 'scroll.js').read_text()
    results = []
    with tempfile.TemporaryDirectory(prefix='404-markdown-search-') as directory:
        directory = Path(directory)
        chapter = directory / 'chapter.html'; chapter.write_text(markup)
        config = {'chapters': [{'path': '/chapter.html', 'url': chapter.as_uri(), 'label': 'chapter', 'weight': 20000}],
                  'index': 0, 'position': {'path': '/chapter.html'}, 'frameCss': ''}
        flow = directory / 'scroll.html'
        flow.write_text('<!doctype html><style>html,body{margin:0}iframe{width:100%;border:0;display:block}section{margin:0}</style>'
                        '<div id="before"></div><main id="chapters"></main><div id="after"></div><script>readerScrollConfig='
                        + json.dumps(config) + ';' + scroll + '</script>')
        for mode in ('chapter', 'paged', 'scroll'):
            for width in (390, 900):
                for case in ('far-first-and-next', 'horizontal-code', 'horizontal-table', 'next-before-render-completes',
                             'replace-before-render-completes', 'clear-before-render-completes', 'input-before-render-completes'):
                    values = {'SOURCE': (flow if mode == 'scroll' else chapter).as_uri(), 'MODE': mode,
                              'PAGES': pages, 'FINDER': finder, 'CASE': case}
                    script = re.sub(r'\b(SOURCE|MODE|PAGES|FINDER|CASE)\b', lambda m: json.dumps(values[m.group()]), DRIVER)
                    page = directory / 'test.html'
                    page.write_text('<!doctype html><style>iframe{position:absolute;left:0;top:0;width:' + str(width)
                                    + 'px;height:844px;border:0}</style><iframe></iframe><script>' + script.replace('</script', r'<\/script') + '</script>')
                    run = subprocess.run([str(args.browser.resolve()), '--no-sandbox', '--disable-gpu', '--allow-file-access-from-files',
                                          '--disable-background-networking', '--no-proxy-server', '--host-resolver-rules=MAP * 0.0.0.0',
                                          '--window-size=' + str(width) + ',844', '--virtual-time-budget=7000', '--dump-dom', page.as_uri()],
                                         capture_output=True, text=True, timeout=30)
                    match = re.search(r'<pre id="result">(.*?)</pre>', run.stdout, re.S)
                    data = json.loads(html.unescape(match.group(1))) if match else {'checks': [], 'errors': [run.stderr[-1000:]]}
                    ok = run.returncode == 0 and bool(data['checks']) and not data['errors'] and all(c['ok'] for c in data['checks'])
                    results.append({'name': case, 'mode': mode, 'width': width, 'ok': ok, **data})
                    print(json.dumps({'name': case, 'mode': mode, 'width': width, 'ok': ok}), flush=True)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps({'environment': 'Desktop Chromium; actual MarkdownBook markup, packaged Markdown runtime and reader layouts',
                                     'cases': results}, indent=2) + '\n')
    if not all(case['ok'] for case in results):
        raise SystemExit(1)


if __name__ == '__main__':
    main()
