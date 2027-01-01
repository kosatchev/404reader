#!/usr/bin/env python3
"""Exercise HTML typography anchors and hidden media using the shipped reader scripts."""
import argparse
import html
import json
from pathlib import Path
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET


ZOOM_TEST = r"""
const target = document.getElementById('p20'), fraction = .35;
scrollTo(0, scrollY + target.getBoundingClientRect().top + fraction * target.getBoundingClientRect().height - 12);
ReaderPages.captureZoom();
for (const size of [28, 8, 20, 16]) {
  document.body.style.fontSize = size + 'px';
  ReaderPages.restoreZoom();
  const rect = target.getBoundingClientRect();
  const error = Math.abs(rect.top + fraction * rect.height - 12);
  check(error <= 1.1, 'same paragraph and offset at ' + size + 'px', {error});
}
ReaderPages.finishZoom();
check(!document.getElementById('reader-page-flow'), 'normal reading keeps its original DOM');
"""

ENERGY_TEST = r"""
const holder = document.getElementById('holder'), img = holder.querySelector('img');
const original = img.getAttribute('src');
await wait(450);
ReaderEnergy.check(); await wait(350);
check(ReaderEnergy.stats().idle, 'hidden animations allow idle', ReaderEnergy.stats());
holder.style.visibility = 'visible'; holder.style.display = 'block';
await wait(450);
check(!ReaderEnergy.stats().idle, 'visible animation keeps the reader active', ReaderEnergy.stats());
check(img.getAttribute('src') === original, 'visible GIF restores its original resource');
if (document.querySelector('.animated'))
  check(ReaderEnergy.stats().pausedAnimations === 0, 'CSS animation resumes');
if (document.querySelector('svg'))
  check(!document.querySelector('svg').animationsPaused(), 'SVG animation resumes');
holder.style.visibility = 'hidden';
await wait(450);
check(ReaderEnergy.stats().idle, 'hiding the content again allows idle', ReaderEnergy.stats());
if (document.querySelector('.animated'))
  check(ReaderEnergy.stats().pausedAnimations > 0, 'hidden CSS animation pauses');
if (document.querySelector('svg'))
  check(document.querySelector('svg').animationsPaused(), 'hidden SVG animation pauses');
"""

FRAME_TEST = r"""
const holder = document.getElementById('holder'), frame = document.querySelector('iframe');
await wait(450);
ReaderEnergy.check(); await wait(350);
check(frame.contentDocument.images[0].complete, 'iframe GIF loaded');
check(ReaderEnergy.stats().documents === 2, 'same-origin child document inspected');
check(ReaderEnergy.stats().idle, 'hidden iframe allows idle', ReaderEnergy.stats());
holder.style.visibility = 'visible'; await wait(450);
check(!ReaderEnergy.stats().idle, 'showing the iframe resumes its GIF', ReaderEnergy.stats());
holder.style.visibility = 'hidden'; await wait(450);
check(ReaderEnergy.stats().idle, 'hiding the iframe again allows idle', ReaderEnergy.stats());
"""


FIND_TEST = r"""
const blocks = [
  ['<p>alpha<br>beta</p>', 'alpha beta', 1],
  ['<p><span>alpha</span><br><span>beta</span></p>', 'alpha beta', 1],
  ['<p><span>alpha</span><br><span>beta</span></p>', 'alphabeta', 0],
  ['<p><span>alpha</span><span>beta</span></p>', 'alphabeta', 1],
  ['<p><span>alpha</span><br style="display:none"><span>beta</span></p>', 'alphabeta', 1],
  ['<p><b>alpha</b><br><br><i>beta</i></p>', 'alpha beta', 1],
  ['<p><span>alpha</span> <span>beta</span></p>', 'alpha beta', 1],
  ['<p><span><b>alpha</b><br></span><span><i>beta</i></span></p>', 'alpha beta', 1],
];
const fixture = document.getElementById('find-fixture');
for (let i = 0; i < blocks.length; i++) {
  ReaderTextFind.clear(); fixture.innerHTML = blocks[i][0];
  const result = ReaderTextFind.query(blocks[i][1], '#805000');
  check(result.total === blocks[i][2], 'search around inline tags and line breaks ' + i, result);
  if (result.total) {
    await wait(60);
    const canvas = document.documentElement.querySelector(':scope>canvas[aria-hidden="true"]');
    check(canvas && canvas.getContext('2d').getImageData(0,0,canvas.width,canvas.height).data.some((v,n)=>n%4===3&&v>0),
      'matching text has visible accent highlights ' + i);
  }
}
ReaderTextFind.clear();
"""


MD_QUEUE_TEST = r"""
const blocks=Array.from(document.querySelectorAll('.md-block'));
window.__powerObserve(blocks.map(target=>({target,isIntersecting:true})));
check(ReaderMd.stats().queued===2,'two automatic blocks wait behind first render');
blocks.slice(1).forEach(block=>block.style.transform='translateY(9000px)');
window.__powerObserve(blocks.slice(1).map(target=>({target,isIntersecting:false})));
window.__powerRelease();
for(let n=0;n<100&&ReaderMd.stats().working;n++) await wait(10);
check(window.__powerRenders===1,'offscreen blocks leave automatic rendering queue');
await ReaderMd.render(blocks[1]);
check(window.__powerRenders===2,'explicit hidden block rendering remains available');
await ReaderMd.renderAll();
check(window.__powerRenders===3,'whole-document explicit rendering still completes');
"""

HEIGHT_INDEX_TEST = r"""
const api=window.__powerHeights, expected=Array(10000).fill(1080);
let seed=19;
for(let n=0;n<300;n++) {
 seed=(seed*1664525+1013904223)>>>0; const index=seed%expected.length;
 const height=1+seed%4000; expected[index]=height;api.heightChanged(index,height);
 const end=seed%(expected.length+1), prefix=expected.slice(0,end).reduce((a,b)=>a+b,0);
 check(api.sum(end)===prefix,'updated prefix '+n);
 const y=seed%expected.reduce((a,b)=>a+b,0);
 let at=0,start=0;while(at+1<expected.length&&start+expected[at]<=y)start+=expected[at++];
 const actual=api.indexAt(y);check(actual.index===at&&actual.start===start,'updated viewport lookup '+n);
}
check(document.querySelectorAll('iframe').length<=64,'bounded live chapter window');
"""

SHORT_CHAPTER_TEST = r"""
const frame = document.querySelector('#chapters iframe'), doc = frame.contentDocument;
check(doc.compatMode === 'BackCompat', 'chapter has no doctype');
for (const height of [64, 1200, 96]) {
  doc.querySelector('p').style.height = height + 'px';
  dispatchEvent(new Event('resize'));
  check(frame.offsetHeight === height, 'chapter follows content at ' + height + 'px',
        {actual: frame.offsetHeight});
}
"""

THEME_MOTION_TEST = r"""
await wait(80);
const flow=document.getElementById('reader-page-flow'), sample=flow.querySelector('p');
const color=getComputedStyle(sample).color;
const original=CSSStyleDeclaration.prototype.setProperty;
let assignments=0;
CSSStyleDeclaration.prototype.setProperty=function(){assignments++;return original.apply(this,arguments)};
try {
 for(let n=0;n<20;n++){flow.style.transform='translateX('+(-n-1)+'px)';await wait(20)}
 check(assignments===0,'moving the viewer does not restyle chapter',{assignments});
 flow.style.setProperty('color','magenta','important');await wait(60);
 check(getComputedStyle(sample).color===color,'authored container color changes still use the theme');
 const added=document.createElement('p');added.style.color='red';added.textContent='New paragraph';flow.appendChild(added);await wait(60);
 check(getComputedStyle(added).color===color,'new paragraphs receive the theme');
 const settled=assignments;await wait(100);check(assignments===settled,'theme observer becomes idle');
} finally {CSSStyleDeclaration.prototype.setProperty=original}
"""


def main():
    root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--browser', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--theme-script', type=Path, help='Production ReadingStyle.script() exported by ReadingThemeTest')
    parser.add_argument('--unit-results', type=Path, help='Run native navigation commands and compare indexed search counts from regression-test XML')
    args = parser.parse_args()
    assets = root / 'app/src/main/assets/reader'
    continuous = (assets / 'continuous-pages.js').read_text()
    energy = (assets / 'energy.js').read_text()
    finder = (assets / 'find.js').read_text()
    gif = (root / 'testdata/images/15.gif').as_uri()
    picture = '<img width="100" height="100" data-reader-motion="2" src="' + gif + '">'
    prose = ''.join('<p id="p' + str(i) + '">Paragraph ' + str(i) + ' ' +
                    'Readable words ' * 30 + '</p>' for i in range(100))
    content = '<div style="height:900px;background:#ccc">Fixed-height illustration</div>' + prose
    cases = [
        ('html-zoom-phone', 390, 844, content, continuous, ZOOM_TEST),
        ('html-zoom-wide', 800, 640, content, continuous, ZOOM_TEST),
        ('html-div-zoom', 390, 844, content.replace('<p ', '<div ').replace('</p>', '</div>'), continuous, ZOOM_TEST),
        ('anchored-text-zoom', 390, 844,
         re.sub(r'id="p(\d+)"', r'id="p\1" data-reader-anchor="\1"', content), continuous, ZOOM_TEST),
        ('hidden-gif-and-css', 390, 844,
         '<style>@keyframes pulse{from{transform:translateX(0)}to{transform:translateX(10px)}}'
         '.animated{width:40px;height:40px;background:red;animation:pulse 100s linear infinite}</style>'
         '<div id="holder" style="visibility:hidden">' + picture + '<div class="animated"></div>'
         '<svg width="40" height="40"><rect width="40" height="40"><animate attributeName="opacity" '
         'values="0;1;0" dur="2s" repeatCount="indefinite"/></rect></svg></div>',
         energy, ENERGY_TEST),
        ('display-none-gif', 390, 844, '<div id="holder" style="display:none">' + picture + '</div>',
         energy, ENERGY_TEST),
        ('hidden-iframe-gif', 390, 844,
         '<div id="holder" style="visibility:hidden"><iframe srcdoc="' + html.escape(picture, quote=True) +
         '"></iframe></div>', energy, FRAME_TEST),
    ]
    cases.append(('formatted-text-search', 390, 844, '<div id="find-fixture"></div>', finder, FIND_TEST))
    md=(root/'app/src/main/assets/md/reader.js').read_text()
    md_setup="""window.__powerRenders=0;const gate=new Promise(resolve=>window.__powerRelease=resolve);
window.IntersectionObserver=class{constructor(callback){window.__powerObserve=callback}observe(){}};
window.mermaid={initialize(){},async render(){window.__powerRenders++;if(window.__powerRenders===1)await gate;return{svg:'<svg/>'}}};"""
    blocks=''.join('<section class="md-block" data-md-kind="mermaid" data-md-display="true" style="height:100px">'
        '<textarea class="md-raw">#flowchart TD\nA'+str(n)+'--&gt;B'+str(n)+'</textarea><div class="md-view"></div></section>' for n in range(3))
    cases.append(('markdown-automatic-queue',390,844,blocks,md_setup+md,MD_QUEUE_TEST))
    flow=(assets/'scroll.js').read_text().replace('  windowAt(current);',
        '  window.__powerHeights={sum,heightChanged,indexAt};windowAt(current);')
    config="window.readerScrollConfig={index:5000,position:{path:'chapter5000'},chapters:Array.from({length:10000},(_,i)=>({path:'chapter'+i,url:'about:blank',label:'Chapter '+i,weight:6000}))};"
    cases.append(('continuous-height-index',390,844,'<div id="before"></div><main id="chapters"></main><div id="after"></div>',config+flow,HEIGHT_INDEX_TEST))
    short = "window.readerScrollConfig={index:0,position:{path:'short'},chapters:[{path:'short',url:'short.html',label:'Short',weight:100}]};"
    cases.append(('continuous-short-chapter',390,844,
                  '<style>iframe{border:0}</style><div id="before"></div><main id="chapters"></main><div id="after"></div>',
                  short + (assets / 'scroll.js').read_text(), SHORT_CHAPTER_TEST))
    if args.theme_script:
        themed='<div id="reader-page-viewport"><div id="reader-page-flow">'+''.join('<p>Paragraph '+str(n)+'</p>' for n in range(1000))+'</div></div>'
        cases.append(('theme-page-motion',390,844,themed,args.theme_script.read_text(),THEME_MOTION_TEST))

    if args.unit_results:
        native_cases = []
        for name in ('app.reader404.ui.WebBookmarkTest',):
            suite = ET.parse(args.unit_results / ('TEST-' + name + '.xml')).getroot()
            if int(suite.get('failures', '0')) or int(suite.get('errors', '0')):
                raise SystemExit('Native regression tests must pass before checking their DOM results')
            for line in (suite.findtext('system-out') or '').splitlines():
                if line.startswith('WEB_HOST_CASE='):
                    native_cases.append(json.loads(line.split('=', 1)[1]))
        if len(native_cases) != 3:
            raise SystemExit('Expected three native navigation commands')
        for case in native_cases:
            if case['type'] == 'navigation':
                test = '''
scrollTo(0,1800); ReaderPages.setMotion(0,1); ReaderPages.thumbnails(3,false); await wait(100);
check(ReaderPages.state().overview, 'fixture starts in thumbnails');
const notifications = [];
ReaderPages.onState = () => notifications.push({state:ReaderPages.state(), y:scrollY});
''' + case['command'] + ''';
await wait(60);
check(!ReaderPages.state().overview, 'native navigation leaves thumbnails');
check(Math.abs(scrollY - ''' + str(case['y']) + ''') <= 1, 'native navigation reaches requested position', {y:scrollY});
check(!document.getElementById('reader-page-flow'), 'original document flow restored');
check(notifications.length && !notifications.at(-1).state.overview && Math.abs(notifications.at(-1).y-scrollY)<=1,
      'native footer receives the new mode and position', notifications);
'''
                cases.append((case['name'], 390, 844, prose, continuous + ';' + (assets / 'page-overview.js').read_text(), test))
    results = []
    prelude = """
    window.prompt = () => '';
    // Deterministic JS frame clock for Canvas highlights; CSS/SMIL use the browser timeline.
    window.requestAnimationFrame = callback => setTimeout(() => callback(performance.now()), 16);
    window.cancelAnimationFrame = id => clearTimeout(id);
    const checks = [], errors = [], wait = ms => new Promise(resolve => setTimeout(resolve, ms));
    addEventListener('error', event => errors.push(String(event.error || event.message)));
    function check(ok, name, detail) { checks.push({name, ok:!!ok, detail}); if (!ok) throw Error(name); }
    """
    with tempfile.TemporaryDirectory(prefix='404-reader-web-') as directory:
        directory = Path(directory)
        (directory / 'short.html').write_text('<body style="margin:0"><p style="height:64px;margin:0">Short chapter</p></body>')
        for name, width, height, body, engine, test in cases:
            page = directory / (name + '.html')
            page.write_text('<!doctype html><meta charset="utf-8"><style>body{margin:12px;font:16px/1.4 sans-serif}</style>'
                            '<body>' + body + '<script>' + prelude + engine + ';'
                            'addEventListener("load",async()=>{try{' + test + '}'
                            'catch(e){errors.push(String(e))}finally{const out=document.createElement("pre");'
                            'out.id="qa-result";out.textContent=JSON.stringify({checks,errors});document.body.appendChild(out)}});</script>')
            command = [str(args.browser.resolve()), '--no-sandbox', '--disable-gpu',
                       '--allow-file-access-from-files', '--disable-background-networking', '--no-proxy-server',
                       '--host-resolver-rules=MAP * 0.0.0.0', f'--window-size={width},{height}',
                       '--force-device-scale-factor=1', '--virtual-time-budget=4000',
                       '--user-data-dir=' + str(directory / ('profile-' + name)), '--dump-dom', page.as_uri()]
            run = subprocess.run(command, capture_output=True, text=True, timeout=30)
            match = re.search(r'<pre id="qa-result">(.*?)</pre>', run.stdout, re.S)
            data = json.loads(html.unescape(match.group(1))) if match else {'checks': [], 'errors': [run.stderr[-1000:]]}
            ok = run.returncode == 0 and bool(data['checks']) and not data['errors'] and all(c['ok'] for c in data['checks'])
            results.append({'name': name, 'ok': ok, **data})
            print(json.dumps({'name': name, 'ok': ok, 'checks': len(data['checks']), 'errors': data['errors']}))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps({'environment': 'desktop Chromium DOM with a deterministic JS frame clock; not an Android power measurement',
                                     'cases': results}, indent=2) + '\n')
    if not all(case['ok'] for case in results):
        raise SystemExit(1)


if __name__ == '__main__':
    main()
