#!/usr/bin/env python3
"""Exercise production-generated MD HTML, bundled JS/fonts, CSP and responsive CSS in Chromium."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from release_config import CHECKS
from pathlib import Path
import http.server,threading,subprocess,argparse,json,re,html,tempfile
ROOT=Path(__file__).resolve().parents[2]
def main():
 p=argparse.ArgumentParser();p.add_argument('--browser',type=Path,required=True);a=p.parse_args();checks=[];requests=[]
 class Handler(http.server.BaseHTTPRequestHandler):
  def log_message(self,*args):pass
  def do_GET(self):
   requests.append(self.path)
   if self.path.startswith('/assets/'):
    f=ROOT/'app/src/main/assets/md'/self.path.removeprefix('/assets/');mime='application/javascript'if f.suffix=='.js'else 'text/css'if f.suffix=='.css'else 'font/woff2'if f.suffix=='.woff2'else 'application/octet-stream'
    if not f.is_file():self.send_error(404);return
    data=f.read_bytes();self.send_response(200);self.send_header('Content-Type',mime);self.send_header('Access-Control-Allow-Origin','*');self.end_headers();self.wfile.write(data);return
   name=self.path.lstrip('/').split('?')[0]
   if name not in ['chapter0.html','chapter1.html','night.html','large.html','expanded-table.html','source.html','expanded-code.html','long-json.html','long-json-md.html']:self.send_error(404);return
   source=(ROOT/'.cache/md-research'/name).read_text();match=re.search(r'nonce="([^"]+)"',source);nonce=match.group(1) if match else 'host-check';source=source.replace('https://markdown.reader404.invalid/',base+'/assets/')
   source=source.replace('</body>',"<pre id='acceptance'></pre><script nonce='"+nonce+"'>"+('window.__toggleCode=function(){'+(ROOT/'.cache/md-research/code-toggle.js').read_text()+'};'+script)+'</script></body>')
   self.send_response(200);self.send_header('Content-Type','text/html; charset=utf-8');self.send_header('Content-Security-Policy',"default-src 'self' data: blob: 'unsafe-inline'; script-src 'nonce-"+nonce+"'; connect-src 'none'; object-src 'none'");self.end_headers();self.wfile.write(source.encode())
 script=r'''
 addEventListener('load',function(){setTimeout(async function(){var results=[];
 function check(name,ok,extra){results.push({name:name,status:ok?'passed':'failed',detail:extra||''});}
 try{

 if(location.pathname.indexOf('expanded-table')>=0){var table=document.querySelector('table');check('expanded-table-has-readable-size',getComputedStyle(table).fontSize==='18px');check('expanded-table-keeps-all-columns',table.getBoundingClientRect().width>innerWidth&&table.querySelectorAll('th').length>=3);document.getElementById('acceptance').textContent=JSON.stringify(results);return;}
 if(location.pathname.indexOf('source.html')>=0||location.pathname.indexOf('expanded-code')>=0||location.pathname.endsWith('/long-json.html')){var source=document.querySelector('pre'),line=source.querySelectorAll('.line,.md-line'),before=source.textContent;check('source-scrolls-before-wrap',document.documentElement.scrollWidth>innerWidth);window.__toggleCode();check('source-wrap-fits-screen',document.documentElement.scrollWidth<=innerWidth+1,{width:document.documentElement.scrollWidth});check('source-continuation-keeps-number',line[1].getBoundingClientRect().height>50&&(line.length===4||line.length>1000));check('source-wrap-keeps-literal-text',source.textContent===before);var container=source.querySelector('.md-lines')||source,number=getComputedStyle(line[Math.min(999,line.length-1)],'::before');check('source-gutter-does-not-overlap-code',parseFloat(getComputedStyle(container).paddingLeft)>parseFloat(number.width)+8);check('source-line-numbers-never-wrap',number.whiteSpace==='nowrap'&&number.overflowWrap==='normal'&&parseFloat(number.width)>0,number.whiteSpace);window.__toggleCode();check('source-wrap-is-reversible',document.documentElement.scrollWidth>innerWidth&&!document.body.classList.contains('code-wrap'));document.getElementById('acceptance').textContent=JSON.stringify(results);return;}
 check('trusted-runtime-loaded',!!window.ReaderMd);check('authored-script-not-run',window.authored===undefined);
 var blocks=Array.from(document.querySelectorAll('.md-block'));
 for(var i=0;i<blocks.length;i++){
  var b=blocks[i],kind=b.getAttribute('data-md-kind'),raw=b.querySelector('.md-raw').value.substring(1);b.scrollIntoView();await ReaderMd.render(b);
  var status=b.getAttribute('data-md-status'),v=b.querySelector('.md-view');
  if(kind==='math'){var invalid=raw.indexOf('notARealCommand')>=0;check(invalid?'invalid-math-retains-source':'typeset-math-'+i,invalid?status==='error'&&v.textContent.indexOf(raw.trim())>=0:status==='ready'&&!!v.querySelector('.katex-html'),status);}
  if(kind==='mermaid'){var invalid=raw.indexOf('classDiagram')>=0;check(invalid?'unsupported-diagram-retains-source':'svg-diagram-'+i,invalid?status==='error'&&v.textContent.indexOf('classDiagram')>=0:status==='ready'&&!!v.querySelector('svg'),v.textContent.slice(0,150));}
  if(kind==='code'){
   check('numbered-code-preserves-all-literal-lines-'+i,v.querySelector('code').textContent===raw&&v.querySelectorAll('.md-line').length===raw.split('\n').length);
   var before=raw,oldZoom=getComputedStyle(document.body).fontSize;
   v.dispatchEvent(new MouseEvent('dblclick',{bubbles:true,cancelable:true}));
   check('code-double-click-wraps-'+i,b.classList.contains('md-wrap')&&v.scrollWidth<=v.clientWidth+1,{width:v.scrollWidth,viewport:v.clientWidth});
   check('code-wrap-keeps-text-and-font-'+i,v.querySelector('code').textContent===before&&getComputedStyle(document.body).fontSize===oldZoom);
   v.dispatchEvent(new MouseEvent('dblclick',{bubbles:true,cancelable:true}));
   check('code-double-click-restores-'+i,!b.classList.contains('md-wrap'));
   if(location.pathname.indexOf('long-json-md')>=0){var numbered=b.querySelectorAll('.md-line');b.querySelector('[data-md-wrap]').click();var digits=getComputedStyle(numbered[999],'::before');check('four-digit-md-numbers-never-wrap',numbered.length>1000&&digits.whiteSpace==='nowrap'&&digits.overflowWrap==='normal'&&parseFloat(digits.width)>20,{rows:numbered.length,width:digits.width});b.querySelector('[data-md-wrap]').click();}


   if(raw.indexOf('def kinetic_energy')>=0){check('python-highlighting',!!v.querySelector('.hljs-keyword'));check('leading-blank-and-code-whitespace',raw.indexOf('\ndef kinetic_energy')===0&&v.querySelector('code').textContent===raw);var button=b.querySelector('[data-md-wrap]');button.click();check('code-wrap-toggle',getComputedStyle(v.querySelector('pre')).whiteSpace==='pre-wrap');button.click();}
   if(raw.indexOf('$$ Это обычный код')>=0)check('code-fence-stays-literal',v.textContent.indexOf('$$')>=0&&!v.querySelector('.katex'));
  }
  if(kind==='table'){check('wide-table-scrolls-within-block',v.scrollWidth>v.clientWidth,{scroll:v.scrollWidth,viewport:v.clientWidth});check('table-expand-is-local-button',b.querySelector('[data-md-action=open]').tagName==='BUTTON'&&b.getAttribute('data-md-status')==='ready');}
  if(kind==='math'&&location.pathname.indexOf('large')>=0)check('large-formula-scrolls-inside-block',v.scrollWidth>v.clientWidth&&getComputedStyle(v).overflowX==='auto',{width:v.scrollWidth,viewport:v.clientWidth});

  var oldPrompt=window.prompt,requests=[],address=location.href;
  window.prompt=function(message,payload){requests.push({message:message,data:JSON.parse(payload)});return ''};
  b.querySelector('[data-md-action=open]').click();await new Promise(function(resolve){setTimeout(resolve,0)});
  var opened=requests[0];check('expand-passes-block-to-native-'+i,!!opened&&opened.message==='reader404-md-v1'&&opened.data.kind===kind&&opened.data.source===raw&&location.href===address);
  b.querySelector('[data-md-action=copy]').click();check('copy-passes-original-source-'+i,requests.length===2&&requests[1].data.action==='copy'&&requests[1].data.source===raw);
  window.prompt=oldPrompt;
  var stats=ReaderMd.stats();check('bounded-cache-'+i,stats.cacheBytes<=4*1024*1024&&stats.cacheEntries<=32,stats);
 }
 check('page-does-not-scroll-horizontally',document.documentElement.scrollWidth<=document.documentElement.clientWidth+1,{width:document.documentElement.scrollWidth,viewport:document.documentElement.clientWidth});
 var callouts=document.querySelectorAll('.md-callout');if(callouts.length)check('five-localized-callouts',callouts.length===5&&callouts[0].querySelector('strong').textContent==='Примечание');
 if(location.pathname.indexOf('night')>=0)check('night-theme',getComputedStyle(document.body).getPropertyValue('--md-dark').trim()==='1');
 var template=document.querySelector('.md-math');if(template){for(var n=0;n<80;n++){var extra=template.cloneNode(true);extra.removeAttribute('data-md-done');extra.removeAttribute('data-md-status');extra.setAttribute('data-md-id','stress'+n);extra.querySelector('.md-raw').value=String.fromCharCode(8288)+'x_{'+n+'}=\\frac{1}{'+(n+1)+'}';document.body.appendChild(extra);await ReaderMd.render(extra);}var bounded=ReaderMd.stats();check('eighty-formula-cache-eviction',bounded.cacheEntries===32&&bounded.cacheBytes<=4*1024*1024&&bounded.live<=48,bounded);}

 }catch(error){check('runtime-exception',false,error.stack||String(error));}
 document.getElementById('acceptance').textContent=JSON.stringify(results);
 },150);});
 '''
 server=http.server.ThreadingHTTPServer(('127.0.0.1',0),Handler);base='http://127.0.0.1:'+str(server.server_port);thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
 try:
  with tempfile.TemporaryDirectory(prefix='md-browser-')as tmp:
   for name in ['chapter0.html','chapter1.html','night.html','large.html','expanded-table.html','source.html','expanded-code.html','long-json.html','long-json-md.html']:
    r=subprocess.run([str(a.browser.resolve()),'--no-sandbox','--disable-gpu','--disable-background-networking','--no-proxy-server','--host-resolver-rules=MAP * 0.0.0.0','--window-size=390,844','--force-device-scale-factor=1','--virtual-time-budget=20000','--run-all-compositor-stages-before-draw','--user-data-dir='+tmp,'--dump-dom',base+'/'+name],capture_output=True,text=True,timeout=45,check=True)
    (ROOT/'.cache/md-research'/('dom-'+name)).write_text(r.stdout)
    m=re.search(r'<pre id="acceptance">(.*?)</pre>',r.stdout,re.S);assert m and m.group(1),(name,r.stderr[-600:],r.stdout[-1000:]);data=json.loads(html.unescape(m.group(1)))
    for c in data:c['page']=name
    checks+=data
 finally:server.shutdown();server.server_close()
 result={'environment':'Desktop Chromium; not Android WebView or hardware acceptance','browser':subprocess.check_output([str(a.browser.resolve()),'--version'],text=True).strip(),'checks':checks,'localRequests':len(requests)}
 (ROOT/CHECKS/'markdown-host.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n');bad=[c for c in checks if c['status']!='passed'];print(json.dumps({'checks':len(checks),'failed':bad},ensure_ascii=False));assert not bad
if __name__=='__main__':main()
