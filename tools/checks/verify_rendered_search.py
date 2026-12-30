#!/usr/bin/env python3
"""Compare streamed rendered index text with independently loaded reading documents."""
import argparse
import html
import json
from pathlib import Path
import re
import subprocess
import tempfile


def main():
    root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--browser', type=Path, required=True)
    parser.add_argument('--fixtures', type=Path, default=root / 'app/build/reports/rendered-search/fixtures.json')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    cases = json.loads(args.fixtures.read_text())
    cases += [
        {'name': 'pasted-nonbreaking-space', 'html': '<p>alpha beta</p>', 'text': 'alpha beta', 'query': 'alpha\u00a0beta', 'resources': {}},
        {'name': 'hidden-inline-joins-visible-word', 'html': '<p>al<span style="display:none">hidden</span>pha</p>', 'text': 'alpha', 'query': 'alpha', 'resources': {}},
        {'name': 'display-contents', 'html': '<p><span style="display:contents">needle</span> visible</p>', 'text': 'needle visible', 'query': 'needle', 'resources': {}},
        {'name': 'unicode-lowercase-expansion', 'html': '<p>İstanbul</p>', 'text': 'İstanbul', 'query': 'i', 'resources': {}},
        {'name': 'lazy-markdown-code', 'html': '<body class="reader-md"><section class="md-block" data-md-kind="code"><div class="md-view"><pre><code>alpha beta</code></pre></div><textarea class="md-raw" hidden>\u2060alpha beta</textarea><div class="md-toolbar">beta Expand</div></section></body>', 'text': 'alpha beta', 'query': 'beta', 'resources': {}, 'trim': True},
    ]
    assets = root / 'app/src/main/assets/reader'
    engine = (assets / 'find.js').read_text()
    pages = (assets / 'pages.js').read_text()
    scroll = (assets / 'scroll.js').read_text()
    results = []
    with tempfile.TemporaryDirectory(prefix='404-rendered-search-') as temporary:
        temporary = Path(temporary)
        for case in cases:
            directory = temporary / case['name']; directory.mkdir()
            for name, content in case['resources'].items():
                resource = directory / name.lstrip('/'); resource.parent.mkdir(parents=True, exist_ok=True); resource.write_text(content)
            chapter = directory / 'chapter.html'; chapter.write_text(case['html'])
            for mode in ('chapter', 'paged', 'scroll'):
                for width in (390, 900):
                    source = chapter.as_uri()
                    if mode == 'scroll':
                        config = {'chapters': [{'path': '/chapter.html', 'url': source, 'label': 'chapter', 'weight': 1000}], 'index': 0, 'position': {'path': '/chapter.html'}, 'frameCss': ''}
                        flow = directory / 'scroll.html'
                        flow.write_text('<!doctype html><style>html,body{margin:0}iframe{width:100%;border:0;display:block}section{margin:0}</style><div id="before"></div><main id="chapters"></main><div id="after"></div><script>readerScrollConfig=' + json.dumps(config) + ';' + scroll + '</script>')
                        source = flow.as_uri()
                    test = r'''
const checks=[],errors=[],wait=ms=>new Promise(r=>setTimeout(r,ms));
function check(ok,name,detail){checks.push({ok:!!ok,name,detail});if(!ok)throw Error(name)}
addEventListener('error',event=>errors.push(String(event.error||event.message)));
async function prepare(frame){
  await new Promise(resolve=>{frame.onload=resolve;frame.src=SOURCE});
  const win=frame.contentWindow;
  win.requestAnimationFrame=cb=>win.setTimeout(()=>cb(win.performance.now()),16);win.cancelAnimationFrame=win.clearTimeout;
  if(MODE==='paged')win.eval(PAGES);
  if(MODE==='scroll')for(let n=0;n<100 && !win.ReaderScroll.findDocument('/chapter.html');n++)await wait(10);
  win.eval(ENGINE);return win;
}
addEventListener('load',async()=>{
try{
  const index=await prepare(document.getElementById('index'));
  const reader=await prepare(document.getElementById('reader'));
  let indexed='',done=false,error='';
  const channel=new MessageChannel();
  await new Promise(resolve=>{
    channel.port1.onmessage=event=>{
      const item=JSON.parse(event.data);
      if(item.chunk)indexed+=item.chunk;
      if(item.done || item.error){done=!!item.done;error=item.error||'';resolve()}
    };
    index.ReaderTextFind.exportText('test-token','/chapter.html');
    index.postMessage('test-token','*',[channel.port2]);
  });
  channel.port1.close();
  check(done && !error,'stream finishes without truncation',{done,error});
  check(indexed===EXPECTED,'browser-computed index has expected text',{indexed,expected:EXPECTED});
  const doc=MODE==='scroll'?reader.ReaderScroll.findDocument('/chapter.html'):reader.document;
  if(TRIM)doc.querySelector('.md-view').textContent='…';
  const actual=MODE==='scroll'?(()=>{reader.ReaderTextFind.show('/chapter.html',QUERY,0,'#805000');return reader.ReaderTextFind.count('/chapter.html',QUERY)})():reader.ReaderTextFind.query(QUERY,'#805000');
  const needle=QUERY.trim().replace(/\s+/g,' ').toLowerCase();let expected=0,at=0,folded=indexed.toLowerCase();
  while((at=folded.indexOf(needle,at))>=0){expected++;at+=needle.length}
  check(actual.total===expected,'live search and streamed index agree',{actual,expected});
  for(let ordinal=0;ordinal<expected;ordinal++)check(reader.ReaderTextFind.show('/chapter.html',QUERY,ordinal,'#805000').shown,'every indexed match can be revealed',{ordinal});
  if(expected){await wait(60);const canvas=reader.document.documentElement.querySelector(':scope>canvas[aria-hidden="true"]');check(canvas&&canvas.getContext('2d').getImageData(0,0,canvas.width,canvas.height).data.some((v,n)=>n%4===3&&v>0),'match has a visible highlight')}
}catch(e){errors.push(String(e))}
finally{const node=document.createElement('pre');node.id='result';node.textContent=JSON.stringify({checks,errors});document.body.appendChild(node)}
});
'''
                    values = {'SOURCE': source, 'MODE': mode, 'PAGES': pages, 'ENGINE': engine, 'EXPECTED': case.get('modeTexts', {}).get(mode, case.get('texts', {}).get(str(width), case['text'])), 'QUERY': case['query'], 'TRIM': case.get('trim', False)}
                    # Substitute identifiers in one pass: script text is never reprocessed as a placeholder.
                    test = re.sub(r'\b(SOURCE|MODE|PAGES|ENGINE|EXPECTED|QUERY|TRIM)\b', lambda m: json.dumps(values[m.group()], ensure_ascii=True), test)
                    page = directory / (mode + str(width) + '.html')
                    page.write_text('<!doctype html><style>iframe{border:0;width:' + str(width) + 'px;height:844px;position:absolute;left:0;top:0}#index{left:10000px}</style><iframe id="index"></iframe><iframe id="reader"></iframe><script>' + test.replace('</script', r'<\/script') + '</script>')
                    run = subprocess.run([str(args.browser.resolve()), '--no-sandbox', '--disable-gpu', '--allow-file-access-from-files', '--disable-background-networking', '--no-proxy-server', '--host-resolver-rules=MAP * 0.0.0.0', '--window-size=' + str(width) + ',844', '--virtual-time-budget=6000', '--user-data-dir=' + str(directory / ('profile-' + mode + str(width))), '--dump-dom', page.as_uri()], capture_output=True, text=True, timeout=30)
                    match = re.search(r'<pre id="result">(.*?)</pre>', run.stdout, re.S)
                    data = json.loads(html.unescape(match.group(1))) if match else {'checks': [], 'errors': [run.stderr[-900:]]}
                    ok = run.returncode == 0 and bool(data['checks']) and not data['errors'] and all(c['ok'] for c in data['checks'])
                    result = {'name': case['name'], 'mode': mode, 'width': width, 'ok': ok, **data}
                    results.append(result)
                    print(json.dumps({'name': case['name'], 'mode': mode, 'width': width, 'ok': ok, 'errors': data['errors']}))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps({'environment': 'Desktop Chromium; independent index and reader frames, actual streamed extraction, not Android power/performance QA', 'cases': results}, indent=2) + '\n')
    if not all(case['ok'] for case in results):
        raise SystemExit(1)


if __name__ == '__main__':
    main()
