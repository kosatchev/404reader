#!/usr/bin/env python3
"""Exercise actual presentation copies and the production DOM override in desktop Chromium."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from release_config import CHECKS
from pathlib import Path
import argparse,html,json,re,subprocess,tempfile
ROOT=Path(__file__).resolve().parents[2]
WORK=ROOT/'.cache/theme-research'
def main():
 parser=argparse.ArgumentParser();parser.add_argument('--browser',type=Path,required=True);args=parser.parse_args()
 palettes=json.loads((WORK/'palettes.json').read_text());checks=[]
 with tempfile.TemporaryDirectory(prefix='reader404-themes-')as directory:
  directory=Path(directory)
  def run(name,source,code):
   path=directory/(name+'.html');path.write_text(source.replace('</body>',"<pre id='acceptance'></pre><script>"+code+'</script></body>'))
   result=subprocess.run([str(args.browser.resolve()),'--no-sandbox','--disable-gpu','--disable-background-networking','--no-proxy-server','--host-resolver-rules=MAP * 0.0.0.0','--window-size=390,844','--virtual-time-budget=5000','--run-all-compositor-stages-before-draw','--user-data-dir='+str(directory/'profile'),'--dump-dom',path.as_uri()],capture_output=True,text=True,timeout=30,check=True)
   match=re.search(r'<pre\b(?=[^>]*\bid="acceptance")[^>]*>(.*?)</pre>',result.stdout,re.S);assert match and match.group(1),(name,result.stdout[-1000:],result.stderr[-300:])
   values=json.loads(html.unescape(match.group(1)));checks.extend(dict(c,page=name)for c in values)
  common=r'''
var results=[];function check(name,ok,detail){results.push({name:name,status:ok?'passed':'failed',detail:detail||''})}
function rgb(hex){var e=document.createElement('span');e.style.color=hex;document.body.appendChild(e);var value=getComputedStyle(e).color;e.remove();return value}
function inspect(p){var paragraph=document.getElementById('paragraph'),root=document.documentElement;
check('page-background',getComputedStyle(document.body).backgroundColor===rgb(p.background));
check('paragraph-overrides-inline-important',getComputedStyle(paragraph).color===rgb(p.foreground),getComputedStyle(paragraph).color);
check('link-uses-theme-accent',getComputedStyle(paragraph.querySelector('a')).color===rgb(p.accent));
check('font-overrides-authored-important',getComputedStyle(paragraph).fontFamily==='sans-serif',getComputedStyle(paragraph).fontFamily);
check('authored-font-size-stays-zoomable',getComputedStyle(paragraph).fontSize==='22px');
check('code-stays-monospace',getComputedStyle(document.querySelector('code')).fontFamily==='monospace');
check('svg-is-not-recolored',document.querySelector('svg text').getAttribute('fill')==='#ffa500'&&getComputedStyle(document.querySelector('svg')).backgroundColor==='rgb(128, 0, 128)');
check('image-source-is-retained',document.querySelector('img').src.indexOf('data:image/gif;base64,')===0);
check('table-cells-stay-readable',getComputedStyle(document.querySelector('td')).color===rgb(p.foreground)&&document.querySelectorAll('td').length===2);
check('content-and-code-remain-literal',document.querySelector('code').textContent==='    return <literal>;'&&paragraph.textContent.indexOf('Тёплая бумага')>=0);
check('theme-matches-color-scheme',getComputedStyle(document.body).colorScheme===(p.dark?'dark':'light'));
check('text-fits-phone-width',root.scrollWidth<=root.clientWidth+1,{scroll:root.scrollWidth,viewport:root.clientWidth});
}
'''
  for name,palette in palettes.items():
   after=common+'inspect('+json.dumps(palette)+');document.getElementById("acceptance").textContent=JSON.stringify(results);'
   run(name+'-static',(WORK/(name+'.html')).read_text(),after)
   dynamic=common+(WORK/(name+'-dynamic.js')).read_text()+r''';
setTimeout(function(){var e=document.createElement('p');e.id='late';e.textContent='Поздний абзац';e.style.cssText='color:lime!important;background:magenta!important;font-family:cursive!important';document.body.appendChild(e);document.getElementById('paragraph').style.cssText='color:lime!important;background:red!important;font-family:fantasy!important;font-size:22px';},30);
setTimeout(function(){var p=PALETTE;inspect(p);var late=document.getElementById('late');check('late-dom-uses-theme',getComputedStyle(late).color===rgb(p.foreground));check('no-observer-style-growth',late.getAttribute('style').length<1500);document.getElementById('acceptance').textContent=JSON.stringify(results)},400);
'''.replace('PALETTE',json.dumps(palette))
   run(name+'-dynamic',(WORK/'author.html').read_text(),dynamic)
  original=common+"check('unchecked-keeps-author-background',getComputedStyle(document.body).backgroundColor==='rgb(0, 0, 255)');check('unchecked-keeps-author-font-and-color',getComputedStyle(document.getElementById('paragraph')).color==='rgb(255, 255, 0)'&&getComputedStyle(document.getElementById('paragraph')).fontFamily==='fantasy');document.getElementById('acceptance').textContent=JSON.stringify(results);"
  run('author-unchecked',(WORK/'author.html').read_text(),original)
 result={'environment':'Desktop Chromium, production Kotlin-generated HTML and DOM script; not Android WebView acceptance','browser':subprocess.check_output([str(args.browser.resolve()),'--version'],text=True).strip(),'checks':checks}
 (ROOT/CHECKS/'reading-themes-host.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n');bad=[c for c in checks if c['status']!='passed'];print(json.dumps({'checks':len(checks),'failed':bad},ensure_ascii=False));assert not bad
if __name__=='__main__':main()
