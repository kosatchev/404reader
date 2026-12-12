(function(){'use strict';
  var ru=document.documentElement.lang.indexOf('ru')===0;
  var labels=ru?{open:'Крупно',copy:'Копировать',wrap:'Перенос строк',note:'Примечание',tip:'Совет',important:'Важно',warning:'Предупреждение',caution:'Осторожно',error:'Не удалось отобразить блок. Исходник сохранён.',limit:'Блок превышает предел отображения. Доступен исходник.'}:{open:'Expand',copy:'Copy',wrap:'Wrap lines',note:'Note',tip:'Tip',important:'Important',warning:'Warning',caution:'Caution',error:'Unable to render this block. Source is available.',limit:'Rendering limit exceeded. Source is available.'};
  document.querySelectorAll('[data-md-label]').forEach(function(e){e.textContent=labels[e.getAttribute('data-md-label')]||e.textContent;});
  document.querySelectorAll('[data-md-callout]').forEach(function(e){e.textContent=labels[e.getAttribute('data-md-callout')]||e.textContent;});
  var dark=getComputedStyle(document.body).getPropertyValue('--md-dark').trim()==='1';
  if(window.mermaid)mermaid.initialize({startOnLoad:false,securityLevel:'strict',theme:dark?'dark':'default',maxTextSize:65536,maxEdges:256,suppressErrorRendering:true,flowchart:{htmlLabels:false},sequence:{useMaxWidth:false},secure:['securityLevel','startOnLoad','maxTextSize','maxEdges','theme','flowchart','sequence']});
  var cache=new Map(),bytes=0,live=new Map(),retained=new Map(),queue=[],working=false,serial=0;
  function remember(key,html){if(html.length>262144)throw Error(labels.limit);if(cache.has(key)){bytes-=cache.get(key).length*2;cache.delete(key);}cache.set(key,html);bytes+=html.length*2;while(cache.size>32||bytes>4*1024*1024){var first=cache.keys().next().value;bytes-=cache.get(first).length*2;cache.delete(first);}}
  function fail(block,message){block.setAttribute('data-md-status','error');var e=block.querySelector('.md-error');if(!e){e=document.createElement('span');e.className='md-error';block.appendChild(e);}e.textContent=message||labels.error;}
  function trim(){live.forEach(function(value,block){if(retained.has(block)||pending.has(block))return;var r=block.getBoundingClientRect();if((live.size>48||r.bottom<-2*innerHeight||r.top>3*innerHeight)&&(r.bottom<0||r.top>innerHeight)){var v=block.querySelector('.md-view');v.style.minHeight=Math.min(20000,v.getBoundingClientRect().height)+'px';v.textContent='…';block.removeAttribute('data-md-done');live.delete(block);}});}
  // A navigation operation owns its target until rendering and positioning finish.
  function retain(block){
    retained.set(block,(retained.get(block)||0)+1);var released=false;
    return function(){if(released)return;released=true;var count=retained.get(block)-1;if(count)retained.set(block,count);else retained.delete(block);trim();};
  }
  var pending=new Map();
  function render(block){if(pending.has(block))return pending.get(block);var promise=build(block).then(function(){pending.delete(block);trim();},function(){pending.delete(block);trim();});pending.set(block,promise);return promise;}
  async function build(block){
    if(block.hasAttribute('data-md-done')||block.getAttribute('data-md-status')==='error')return;
    var raw=block.querySelector('.md-raw'),view=block.querySelector('.md-view');if(!raw||!view)return;
    var text=raw.value.substring(1),kind=block.getAttribute('data-md-kind'),key=kind+'\n'+block.getAttribute('data-md-display')+'\n'+(block.getAttribute('data-md-language')||'')+'\n'+text;
    if(kind==='table'){block.setAttribute('data-md-done','true');block.setAttribute('data-md-status','ready');return;}
    try{
      if(text.length>(kind==='math'?32768:65536))throw Error(labels.limit);
      var result=cache.get(key);
      if(result===undefined){
        if(kind==='math'){
          if(!window.katex)throw Error(labels.error);
          result=katex.renderToString(text,{displayMode:block.getAttribute('data-md-display')==='true',throwOnError:true,trust:false,strict:'warn',maxExpand:1000,maxSize:20,output:'htmlAndMathml'});
        }else if(kind==='mermaid'){
          if(!window.mermaid)throw Error(labels.error);
          if(!/^\s*(?:(?:%%[^\n]*\n)\s*)*(?:flowchart\s|graph\s|sequenceDiagram\s*(?:\n|$))/.test(text))throw Error(ru?'Поддерживаются блок-схемы и последовательности. Исходник сохранён.':'Flowcharts and sequence diagrams are supported. Source is available.');
          if(/%%\s*\{|^\s*---\s*$/m.test(text)||text.split('\n').length>512)throw Error(labels.limit);
          var parts=text.match(/(?:-->|-.->|==>|->>|-->>|;|\n)/g)||[];if(parts.length>384)throw Error(labels.limit);
          var value=await mermaid.render('readerDiagram'+(++serial),text);result=value.svg;
        }else if(kind==='code'){
          var language=block.getAttribute('data-md-language')||'plaintext';
          if(!window.hljs||!hljs.getLanguage(language))language='plaintext';
          if(!window.hljs)throw Error(labels.error);
          result='<pre><code class="hljs">'+hljs.highlight(text,{language:language,ignoreIllegals:true}).value+'</code></pre>';
        }else return;
        remember(key,result);
      }else{cache.delete(key);cache.set(key,result);}
      view.innerHTML=result;if(kind==='code')numberCode(view.querySelector('code'));view.style.minHeight='';block.setAttribute('data-md-done','true');block.setAttribute('data-md-status','ready');live.delete(block);live.set(block,true);trim();
    }catch(error){fail(block,error.message&&error.message.length<180?error.message:labels.error);}
  }
  var automatic=new Set();
  function nearby(block){var r=block.getBoundingClientRect();return r.bottom>-innerHeight&&r.top<innerHeight*2;}
  async function drain(){if(working)return;working=true;try{while(queue.length){var b=queue.shift();if(b.isConnected&&automatic.has(b)&&nearby(b))await render(b);await new Promise(function(resolve){setTimeout(resolve,0);});}}finally{working=false;}}
  function schedule(block){if(!block.hasAttribute('data-md-done')&&queue.indexOf(block)<0){queue.push(block);drain();}}
  var blocks=document.querySelectorAll('.md-block');
  if(window.IntersectionObserver){var observer=new IntersectionObserver(function(entries){entries.forEach(function(e){if(e.isIntersecting){automatic.add(e.target);schedule(e.target);}else automatic.delete(e.target);});queue=queue.filter(function(b){return b.isConnected&&automatic.has(b);});trim();},{rootMargin:'100% 0px'});blocks.forEach(function(b){observer.observe(b);});}else{var fallback=function(){blocks.forEach(function(b){if(nearby(b)){automatic.add(b);schedule(b);}else automatic.delete(b);});queue=queue.filter(function(b){return b.isConnected&&automatic.has(b);});trim();};addEventListener('scroll',fallback,{passive:true});fallback();}
  document.addEventListener('click',function(event){
    var wrap=event.target.closest('[data-md-wrap]');if(wrap){event.preventDefault();toggleWrap(wrap.closest('.md-block')); return;}
    var command=event.target.closest('[data-md-action]');
    if(command){event.preventDefault();request(command.getAttribute('data-md-action'),command.closest('.md-block'));return;}
    var inline=event.target.closest('.md-inline');if(inline&&!event.target.closest('a'))request('open',inline);
  });

  function request(action,block){
    function send(){var raw=block.querySelector('.md-raw'),view=block.querySelector('.md-view');
      window.prompt('reader404-md-v1',JSON.stringify({action:action,id:block.getAttribute('data-md-id'),kind:block.getAttribute('data-md-kind'),source:raw?raw.value.substring(1):'',html:view?view.innerHTML:''}));}
    if(action==='open'){
      var release=retain(block);
      render(block).then(function(){try{send();}finally{release();}},release);
    }else send();
  }
  // Preserve highlighting across newlines, including multiline tokens, in one linear DOM walk.
  function numberCode(code){
    if(!code||code.classList.contains('md-lines'))return;
    var original=Array.from(code.childNodes),output=document.createDocumentFragment(),parents=[],copies=[],line,number=0;
    function next(){if(number)output.appendChild(document.createTextNode('\n'));line=document.createElement('span');line.className='md-line';line.setAttribute('data-line',String(++number));output.appendChild(line);copies=[];}
    function emit(text){var target=line;for(var i=0;i<parents.length;i++){if(!copies[i]){copies[i]=parents[i].cloneNode(false);target.appendChild(copies[i]);}target=copies[i];}target.appendChild(document.createTextNode(text));}
    function visit(node){if(node.nodeType===3){var parts=node.nodeValue.split('\n');parts.forEach(function(part,i){if(i)next();emit(part);});}else if(node.nodeType===1){parents.push(node);copies.push(null);Array.from(node.childNodes).forEach(visit);parents.pop();copies.pop();}}
    next();original.forEach(visit);code.textContent='';code.appendChild(output);code.classList.add('md-lines');code.style.setProperty('--md-digits',String(number).length+'ch');
  }
  function toggleWrap(block){
    var view=block.querySelector('.md-view'),lines=Array.from(block.querySelectorAll('.md-line')),anchor=lines.find(function(e){return e.getBoundingClientRect().bottom>0;})||block;
    var before=anchor.getBoundingClientRect().top;block.classList.toggle('md-wrap');if(view)view.scrollLeft=0;
    var button=block.querySelector('[data-md-wrap]');if(button)button.setAttribute('aria-pressed',String(block.classList.contains('md-wrap')));
    scrollBy(0,anchor.getBoundingClientRect().top-before);return true;
  }
  function codeAt(x,y){var node=document.elementFromPoint(x,y);return !!(node&&node.closest('.md-code'));}
  window.ReaderMd={codeAt:codeAt,render:render,retain:retain,renderAll:async function(){for(var b of blocks)await render(b);},stats:function(){return{cacheBytes:bytes,cacheEntries:cache.size,live:live.size,retained:retained.size,queued:queue.length,working:working};}};
})();
