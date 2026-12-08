#!/usr/bin/env python3
"""Exercise CSS text boundaries, disclosure navigation and changing HTML with real reader scripts."""
import argparse
import html
import json
from pathlib import Path
import re
import subprocess
import tempfile


FIXTURES = {
    'css-flow': '<p><span style="display:block">north</span><span style="display:block">south</span></p>'
                '<div style="display:inline">al</div><div style="display:inline">pha</div>'
                '<p>be<span style="display:contents">ta</span></p>',
    'details-target': '<details id="outer"><summary>Outer</summary><details id="inner"><summary>Inner</summary>'
                      '<p id="target">needle hidden</p></details></details>'
                      '<details id="unrelated"><summary>Other</summary><p>unrelated</p></details>',
    'details-summary': '<details id="outer"><summary><span id="target">needle</span> summary</summary>'
                       '<p>needle hidden</p></details>',
    'dynamic-replacement': '<p id="target">needle original</p><p>needle stable</p>',
    'dynamic-shortening': '<p id="target">long prefix before needle</p>',
    'dynamic-zero': '<p id="target">empty</p>',
    'dynamic-css': '<style>.off{display:none}</style><p id="target" class="off">needle hidden</p><p>needle stable</p>',
    'dynamic-stylesheet': '<style id="rules">.target{display:none}</style><p class="target">needle hidden</p><p>needle stable</p>',
    'stable-index': '<p>needle first</p><p>needle second</p>',
    'idle': '<p id="target">needle original</p>',
}

DRIVER = r'''
const checks=[],errors=[],wait=ms=>new Promise(r=>setTimeout(r,ms));
function check(ok,name,detail){checks.push({ok:!!ok,name,detail});if(!ok)throw Error(name)}
addEventListener('error',event=>errors.push(String(event.error||event.message)));
addEventListener('load',async()=>{
try{
 const frame=document.querySelector('iframe');
 await new Promise(resolve=>{frame.onload=resolve;frame.src=SOURCE});
 const win=frame.contentWindow;
 let frames=0;
 win.requestAnimationFrame=f=>win.setTimeout(()=>{frames++;f(win.performance.now())},16);win.cancelAnimationFrame=win.clearTimeout;
 if(MODE==='paged')win.eval(PAGES);
 let doc=MODE==='scroll'?win.ReaderScroll.findDocument('/chapter.html'):win.document;
 for(let i=0;i<100&&!doc;i++){await wait(10);doc=win.ReaderScroll.findDocument('/chapter.html')}
 check(!!doc,'reading document is ready');
 let scans=0,resizes=0;
 doc.defaultView.addEventListener('resize',()=>resizes++);
 const walker=doc.createTreeWalker.bind(doc);
 doc.createTreeWalker=(node,mask,...args)=>{if(mask&NodeFilter.SHOW_ELEMENT)scans++;return walker(node,mask,...args)};
 win.eval(FINDER);
 const query=text=>MODE==='scroll'?win.ReaderTextFind.show('/chapter.html',text,0,'#805000'):win.ReaderTextFind.query(text,'#805000');
 const pixels=()=>{
  const canvas=win.document.documentElement.querySelector(':scope>canvas[aria-hidden="true"]');
  return canvas?canvas.getContext('2d').getImageData(0,0,canvas.width,canvas.height).data.filter((v,i)=>i%4===3&&v>0).length:0;
 };
 const painted=async()=>{await wait(100);check(pixels()>0,'current matches have a visible accent highlight')};
 if(CASE==='css-flow'){
  for(const text of ['north south','alpha','beta']){
   check(query(text).total===1,'CSS flow preserves word boundaries: '+text);await painted();
  }
 }else if(CASE==='details-target'){
  check(query('needle').total===1,'collapsed content is searchable');await painted();
  check(doc.getElementById('outer').open&&doc.getElementById('inner').open,'all required ancestor disclosures open');
  check(!doc.getElementById('unrelated').open,'unrelated disclosure stays closed');
  check(doc.getElementById('target').checkVisibility({contentVisibilityAuto:true}),'selected text is actually rendered');
 }else if(CASE==='details-summary'){
  check(query('needle').total===2,'summary and content have distinct occurrences');await painted();
  check(!doc.getElementById('outer').open,'searching the visible summary does not expand its content');
  const range=doc.createRange();range.selectNodeContents(doc.getElementById('target'));
  const r=range.getBoundingClientRect(),offset=MODE==='scroll'?doc.defaultView.frameElement.getBoundingClientRect():{left:0,top:0};
  const c=win.document.documentElement.querySelector(':scope>canvas[aria-hidden="true"]'),data=c.getContext('2d').getImageData(0,0,c.width,c.height).data;
  const sx=c.width/win.innerWidth,sy=c.height/win.innerHeight;
  let outside=0;
  for(let y=0;y<c.height;y++)for(let x=0;x<c.width;x++)if(data[(y*c.width+x)*4+3]&&
    (x/sx<r.left+offset.left-2||x/sx>r.right+offset.left+2||y/sy<r.top+offset.top-2||y/sy>r.bottom+offset.top+2))outside++;
  check(outside===0,'closed nonselected matches cannot paint phantom highlights',{outside});
  check(win.ReaderTextFind.next(true).current===2,'Next selects the hidden occurrence');await painted();
  check(doc.getElementById('outer').open,'Next expands the selected occurrence');
 }else if(CASE==='dynamic-replacement'){
  check(query('needle').total===2,'initial match count');await painted();
  doc.getElementById('target').textContent='needle refreshed needle extra';
  const result=win.ReaderTextFind.next(true);
  check(result.current===2&&result.total===3,'Next immediately uses the new nodes and count',result);await painted();
 }else if(CASE==='dynamic-shortening'){
  query('needle');await painted();doc.getElementById('target').firstChild.data='needle';
  check(win.ReaderTextFind.next(true).total===1,'shortened text is reindexed before constructing a range');await painted();
 }else if(CASE==='dynamic-zero'){
  check(query('needle').total===0,'initial zero matches');
  doc.getElementById('target').textContent='needle first needle second';
  let result=win.ReaderTextFind.next(false);
  check(result.current===2&&result.total===2,'backward Next finds newly inserted matches',result);await painted();
  doc.getElementById('target').textContent='empty';result=win.ReaderTextFind.next(true);
  check(result.current===0&&result.total===0,'removed matches disappear from the counter',result);
  await wait(100);check(pixels()===0,'removed matches leave no stale highlight');
 }else if(CASE==='dynamic-css'||CASE==='dynamic-stylesheet'){
  check(query('needle').total===1,'hidden text is omitted initially');await painted();
  if(CASE==='dynamic-css')doc.getElementById('target').classList.remove('off');
  else doc.getElementById('rules').textContent='.target{display:block}';
  const result=win.ReaderTextFind.next(true);
  check(result.current===1&&result.total===2,'CSS changes refresh the index and retain the existing selection before advancing',result);await painted();
 }else if(CASE==='stable-index'){
  query('needle');await painted();const before=scans,initialResizes=resizes;
  for(let i=0;i<10;i++)win.ReaderTextFind.next(true);
  await wait(100);
  if(MODE==='paged'){win.ReaderPages.go(0);await wait(100)}
  check(scans<=before+resizes-initialResizes,'unchanged content and page translations reuse the index; each resized viewport can reindex once',{before,scans,resizedViewports:resizes-initialResizes});
 }else{
  query('needle');await wait(1800);const before=scans,at=frames;
  for(let i=0;i<20;i++)doc.getElementById('target').textContent='needle update '+i;
  await wait(400);
  check(scans<=before+1,'a burst of DOM changes is not reindexed repeatedly',{before,scans});
  const settled=frames;await wait(400);
  check(frames===settled,'invalidation does not start a permanent animation or polling loop',{at,settled,frames});
  win.ReaderTextFind.clear();const closed=scans;
  doc.getElementById('target').textContent='needle after close';await wait(200);
  check(scans===closed&&!win.document.documentElement.querySelector(':scope>canvas[aria-hidden="true"]'),'closing search releases observation and highlights');
 }
}catch(error){errors.push(String(error.stack||error))}
finally{const p=document.createElement('pre');p.id='result';p.textContent=JSON.stringify({checks,errors});document.body.appendChild(p)}
});
'''


def main():
    root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--browser', type=Path, required=True)
    parser.add_argument('--finder', type=Path, default=root / 'app/src/main/assets/reader/find.js')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    assets = root / 'app/src/main/assets/reader'
    finder, pages, scroll = args.finder.read_text(), (assets / 'pages.js').read_text(), (assets / 'scroll.js').read_text()
    results = []
    with tempfile.TemporaryDirectory(prefix='404-search-updates-') as temporary:
        directory = Path(temporary)
        for name, markup in FIXTURES.items():
            chapter = directory / 'chapter.html'
            chapter.write_text('<!doctype html><meta charset="utf-8">' + markup)
            for mode in ('chapter', 'paged', 'scroll'):
                source = chapter.as_uri()
                if mode == 'scroll':
                    config = {'chapters': [{'path': '/chapter.html', 'url': source, 'label': 'chapter', 'weight': 1000}],
                              'index': 0, 'position': {'path': '/chapter.html'}, 'frameCss': ''}
                    host = directory / 'scroll.html'
                    host.write_text('<!doctype html><style>html,body{margin:0}iframe{width:100%;border:0;display:block}</style>'
                                    '<div id="before"></div><main id="chapters"></main><div id="after"></div><script>readerScrollConfig='
                                    + json.dumps(config) + ';' + scroll + '</script>')
                    source = host.as_uri()
                for width in (390, 900):
                    values = {'SOURCE': source, 'MODE': mode, 'PAGES': pages, 'FINDER': finder, 'CASE': name}
                    script = re.sub(r'\b(SOURCE|MODE|PAGES|FINDER|CASE)\b', lambda m: json.dumps(values[m.group()]), DRIVER)
                    page = directory / 'test.html'
                    page.write_text('<!doctype html><style>iframe{position:absolute;left:0;top:0;width:' + str(width)
                                    + 'px;height:844px;border:0}</style><iframe></iframe><script>'
                                    + script.replace('</script', r'<\/script') + '</script>')
                    run = subprocess.run([str(args.browser.resolve()), '--no-sandbox', '--disable-gpu', '--allow-file-access-from-files',
                                          '--disable-background-networking', '--no-proxy-server', '--host-resolver-rules=MAP * 0.0.0.0',
                                          '--window-size=' + str(width) + ',844', '--virtual-time-budget=7000', '--dump-dom', page.as_uri()],
                                         capture_output=True, text=True, timeout=30)
                    match = re.search(r'<pre id="result">(.*?)</pre>', run.stdout, re.S)
                    data = json.loads(html.unescape(match.group(1))) if match else {'checks': [], 'errors': [run.stderr[-1000:]]}
                    ok = run.returncode == 0 and bool(data['checks']) and not data['errors'] and all(c['ok'] for c in data['checks'])
                    results.append({'name': name, 'mode': mode, 'width': width, 'ok': ok, **data})
                    print(json.dumps({'name': name, 'mode': mode, 'width': width, 'ok': ok, 'errors': data['errors']}), flush=True)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps({'environment': 'Desktop Chromium, actual reader scripts; not Android device or power measurements',
                                      'cases': results}, indent=2) + '\n')
    if not all(case['ok'] for case in results):
        raise SystemExit(1)


if __name__ == '__main__':
    main()
