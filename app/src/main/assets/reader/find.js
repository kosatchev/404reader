/* Bounded text index and viewport-only accent overlays; authored text nodes stay intact. */
(function () {
  if (window.ReaderTextFind) return;
  let state = null, canvas = null, raf = 0, observed = null, mutations = null, revealEpoch = 0, pendingReveal = null, positioning = false;
  function cancelReveal() {
    revealEpoch++;
    if (pendingReveal) pendingReveal.finish();
  }
  function layoutChanged() {
    if (!state) return;
    if (pendingReveal && pendingReveal.active) pendingReveal.move();
    schedule();
  }
  function projectionChanged() { Promise.resolve().then(layoutChanged); }
  function viewportChanged() { if (state) state.dirty = true; layoutChanged(); }
  function pageChanged(event) {
    if (!positioning && !(event.detail && event.detail.layout)) cancelReveal();
    schedule();
  }
  function clear() {
    if (raf) cancelAnimationFrame(raf);
    raf = 0;
    if (observed) observed.disconnect();
    observed = null;
    if (mutations) mutations.disconnect();
    mutations = null;
    if (state) {
      state.win.removeEventListener('scroll', schedule, true); state.win.removeEventListener('resize', viewportChanged);
      for (const type of ['pointerdown','touchstart','wheel','keydown']) state.win.removeEventListener(type,cancelReveal,true);
    }
    for (const type of ['pointerdown','touchstart','wheel','keydown']) removeEventListener(type,cancelReveal,true);
    removeEventListener('scroll', schedule, true); removeEventListener('resize', schedule); removeEventListener('reader-page', pageChanged);
    removeEventListener('reader-reflow',projectionChanged); removeEventListener('reader-layout',projectionChanged);
    removeEventListener('reader-navigation',cancelReveal);
    if (canvas) canvas.remove();
    canvas = state = null;
    cancelReveal();
  }
  // One normalized stream for the disk index and live highlights. CSS is resolved
  // by this document's browser, not by a second CSS parser in native code.
  function* scan(doc, limit) {
    const win = doc.defaultView, walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_ELEMENT);
    const pieces = [], parts = [], excluded = new WeakMap(), styles = new WeakMap(), blocks = new WeakMap();
    let length = 0, lastSpace = true, previousBlock = null, node, semantic = null;
    function style(element) {
      if (!styles.has(element)) {
        const value = win.getComputedStyle(element);
        styles.set(element, {display:value.display, visibility:value.visibility});
      }
      return styles.get(element);
    }
    function omitted(element) {
      if (!element) return false;
      if (excluded.has(element)) return excluded.get(element);
      const hidden = element.matches('script,style,noscript,object,[aria-hidden="true"],[data-reader-ui],.md-toolbar,svg title,svg desc,defs') ||
        style(element).display === 'none' || omitted(element.parentElement);
      excluded.set(element, hidden); return hidden;
    }
    function block(element) {
      if (!element) return null;
      if (!blocks.has(element)) {
        const display = style(element).display;
        const boundary = element.matches('.line,.md-block,.md-line') ||
          display !== 'contents' && display !== 'none' && !/^(inline|ruby)/.test(display);
        blocks.set(element, boundary ? element : block(element.parentElement));
      }
      return blocks.get(element);
    }
    while ((node = walker.nextNode()) && length < limit) {
      yield;
      if (semantic && semantic.contains(node)) continue;
      semantic = null;
      const element = node.nodeType === Node.ELEMENT_NODE ? node : node.parentElement;
      if (!element || omitted(element) || /^(hidden|collapse)$/.test(style(element).visibility)) continue;
      const raw = doc.body.classList.contains('reader-md') && node.nodeType === Node.ELEMENT_NODE && node.matches('.md-block') && node.querySelector('.md-raw');
      // Markdown lazily replaces block previews. Its persistent source is the
      // logical text for code/formulas/diagrams, with the whole block as a target.
      if (raw && node.getAttribute('data-md-kind') !== 'table') semantic = node;
      const lineBreak = node.nodeType === Node.ELEMENT_NODE && node.tagName === 'BR';
      if (!semantic && node.nodeType !== Node.TEXT_NODE && !lineBreak) continue;
      if (lineBreak) {
        if (length && !lastSpace) { parts.push(' '); length++; lastSpace = true; }
        continue;
      }
      const nextBlock = block(element);
      if (length && !lastSpace && previousBlock !== nextBlock) { parts.push(' '); length++; lastSpace = true; }
      previousBlock = nextBlock;
      const data = semantic ? raw.value.substring(1) : node.data;
      const start = length, offsets = [], chars = [];
      for (let i = 0; i < data.length && length < limit; i++) {
        if (i && i % 4096 === 0) yield;
        const c = /\s/.test(data[i]) ? ' ' : data[i];
        if (c === ' ' && lastSpace) continue;
        chars.push(c); offsets.push(i); length++; lastSpace = c === ' ';
      }
      if (length > start) {
        parts.push(chars.join('')); pieces.push({ node, block:semantic, start, end:length, offsets });
      }
    }
    return { doc, win, pieces, text:parts.join('').trimEnd() };
  }
  function complete(iterator) { let step; do { step = iterator.next(); } while (!step.done); return step.value; }
  function index(doc, query, limit) {
    const data = complete(scan(doc, limit)), text = data.text.toLowerCase(), needle = query.toLowerCase(), matches = [];
    let at = 0;
    if (needle) while (matches.length < 100000 && (at = text.indexOf(needle, at)) >= 0) {
      matches.push(at); at += needle.length;
    }
    let foldOffsets = null;
    if (text.length !== data.text.length) {
      foldOffsets = []; let source = 0;
      for (const character of data.text) {
        for (let j=0;j<character.toLowerCase().length;j++) foldOffsets.push(source + Math.min(j,character.length-1));
        source += character.length;
      }
    }
    return Object.assign(data, {query,limit,matches,foldOffsets,size:needle.length,selected:matches.length ? 0 : -1,dirty:false});
  }
  function pieceAt(at, data = state) {
    const items = data.pieces;
    let a = 0, b = items.length;
    while (a < b) { const m = (a + b) >> 1; if (items[m].end <= at) a = m + 1; else b = m; }
    return items[a];
  }
  function invalidate(records) {
    if (!state || state.dirty) return;
    state.dirty = records.some(record => {
      const target = record.target;
      if (target === canvas) return false;
      // Page translation changes geometry, not the indexed text or its CSS flow.
      if (record.type === 'attributes' && record.attributeName === 'style' &&
          target.matches('#reader-page-flow,#reader-page-viewport')) return false;
      return true;
    });
  }
  function refreshIndex() {
    if (!state) return;
    if (mutations) invalidate(mutations.takeRecords());
    if (!state.dirty) return;
    const selected = state.selected, folded = state.matches[selected];
    const at = state.foldOffsets ? state.foldOffsets[folded] : folded;
    const anchor = selected >= 0 ? pieceAt(at) : null;
    const offset = anchor && anchor.offsets[at - anchor.start];
    const next = index(state.doc, state.query, state.limit);
    next.selected = Math.min(selected, next.matches.length - 1);
    const piece = anchor && next.pieces.find(item => item.node === anchor.node);
    const local = piece ? piece.offsets.indexOf(offset) : -1;
    if (local >= 0) {
      const target = piece.start + local;
      const kept = next.matches.findIndex(value => (next.foldOffsets ? next.foldOffsets[value] : value) === target);
      if (kept >= 0) next.selected = kept;
    }
    // A pending reveal owns this state object and any Markdown block lease.
    Object.assign(state, next);
  }
  function closedDetails(node) {
    let hidden = null;
    for (let element = node.nodeType === Node.ELEMENT_NODE ? node : node.parentElement; element; element = element.parentElement) {
      if (element.tagName !== 'DETAILS' || element.open) continue;
      const summary = Array.from(element.children).find(child => child.tagName === 'SUMMARY');
      if (!summary || !summary.contains(node)) hidden = element;
    }
    return hidden;
  }
  function collapsedRange(range) { return closedDetails(range.startContainer) || closedDetails(range.endContainer); }
  function expandDetails(range) {
    const opened = new Set(); let hidden;
    while ((hidden = collapsedRange(range)) && !opened.has(hidden)) { opened.add(hidden); hidden.open = true; }
  }
  function rangeAt(i) {
    const folded = state.matches[i], foldedEnd = folded + state.size - 1;
    const at = state.foldOffsets ? state.foldOffsets[folded] : folded, end = state.foldOffsets ? state.foldOffsets[foldedEnd] : foldedEnd;
    const first = pieceAt(at), last = pieceAt(end);
    if (!first || !last || at < first.start || end < last.start) return null;
    const range = state.doc.createRange();
    if (first.block || last.block) {
      const target = first.block || last.block, view = target.querySelector('.md-view') || target;
      if (first === last && target.getAttribute('data-md-kind') === 'code') {
        let map = first.domMap;
        if (!map || !map.length || !map[0].node.isConnected) {
          const raw = target.querySelector('.md-raw');
          if (raw && view.textContent === raw.value.substring(1)) {
            map = []; let offset = 0, node;
            const walker = state.doc.createTreeWalker(view, NodeFilter.SHOW_TEXT);
            while ((node=walker.nextNode())) { map.push({node,start:offset,end:offset+node.length}); offset+=node.length; }
            first.domMap = map;
          }
        }
        if (map && map.length && map[0].node.isConnected) {
          const a=first.offsets[at-first.start],b=first.offsets[end-first.start];
          const start=map.find(p=>a<p.end),finish=map.find(p=>b<p.end);
          if (start && finish) { range.setStart(start.node,a-start.start);range.setEnd(finish.node,b-finish.start+1);return range; }
        }
      }
      range.selectNodeContents(view); return range;
    }
    range.setStart(first.node, first.offsets[at - first.start]);
    range.setEnd(last.node, last.offsets[end - last.start] + 1);
    return range;
  }
  function frameOffset() {
    const frame = state.win.frameElement;
    return frame ? frame.getBoundingClientRect() : { left: 0, top: 0 };
  }
  function draw() {
    raf = 0;
    if (!state || !canvas) return;
    refreshIndex();
    const width = innerWidth, height = innerHeight;
    const scale = Math.min(devicePixelRatio || 1, 4096 / width, 4096 / height,
      Math.sqrt(4 * 1024 * 1024 / (width * height)));
    canvas.width = Math.max(1, Math.floor(width * scale));
    canvas.height = Math.max(1, Math.floor(height * scale));
    canvas.style.width = width + 'px'; canvas.style.height = height + 'px';
    if (!state.matches.length) return;
    const ctx = canvas.getContext('2d'), offset = frameOffset();
    ctx.scale(scale, scale); ctx.fillStyle = state.color; ctx.strokeStyle = state.color;
    const paged = !!window.ReaderPages && !ReaderPages.vertical && state.win === window;
    let a = 0, b = state.matches.length;
    while (a < b) {
      const m = (a + b) >> 1, range = rangeAt(m);
      const rect = range && (collapsedRange(range) || range).getBoundingClientRect();
      if (!rect || (paged ? rect.right + offset.left < 0 : rect.bottom + offset.top < 0)) a = m + 1; else b = m;
    }
    for (let i = a, drawn = 0; i < state.matches.length && drawn < 2048; i++) {
      const range = rangeAt(i); if (!range) continue;
      const hidden = collapsedRange(range), bounds = (hidden || range).getBoundingClientRect();
      if (paged ? bounds.left + offset.left > width : bounds.top + offset.top > height) break;
      if (hidden) continue;
      for (const r of range.getClientRects()) {
        const left = Math.max(0, r.left + offset.left), top = Math.max(0, r.top + offset.top);
        const right = Math.min(width, r.right + offset.left), bottom = Math.min(height, r.bottom + offset.top);
        if (right <= left || bottom <= top) continue;
        ctx.globalAlpha = i === state.selected ? .48 : .24;
        ctx.fillRect(left, top, right - left, bottom - top);
        if (i === state.selected) { ctx.globalAlpha = 1; ctx.strokeRect(left, top, right - left, bottom - top); }
        if (++drawn >= 2048) break;
      }
    }
  }
  function schedule() { if (!raf) raf = requestAnimationFrame(draw); }
  function install(next, color) {
    clear(); state = next; state.color = color;
    canvas = document.createElement('canvas');
    canvas.setAttribute('aria-hidden', 'true');
    canvas.style.cssText = 'position:fixed;left:0;top:0;pointer-events:none;z-index:2147483647';
    document.documentElement.appendChild(canvas);
    state.win.addEventListener('scroll', schedule, true); state.win.addEventListener('resize', viewportChanged);
    for (const win of new Set([window,state.win])) for (const type of ['pointerdown','touchstart','wheel','keydown'])
      win.addEventListener(type,cancelReveal,{capture:true,passive:true});
    addEventListener('scroll', schedule, true); addEventListener('resize', schedule); addEventListener('reader-page', pageChanged);
    addEventListener('reader-reflow',projectionChanged); addEventListener('reader-layout',projectionChanged);
    addEventListener('reader-navigation',cancelReveal);
    observed = new ResizeObserver(layoutChanged); observed.observe(state.doc.body);
    // Invalidation is passive. Reindex only for a requested reveal/paint/Next,
    // never poll or start a render loop when an authored script changes the DOM.
    mutations = new MutationObserver(invalidate);
    mutations.observe(state.doc.documentElement, {childList:true,subtree:true,characterData:true,attributes:true});
  }
  function revealContainers(range) {
    let node = range.commonAncestorContainer;
    if (node.nodeType !== Node.ELEMENT_NODE) node = node.parentElement;
    const flow = state.win === window && window.ReaderPages && !ReaderPages.vertical ? document.getElementById('reader-page-flow') : null;
    for (; node && node !== flow && node !== state.doc.body && node !== state.doc.documentElement; node = node.parentElement) {
      const style = state.win.getComputedStyle(node), bounds = node.getBoundingClientRect();
      // Rectangles include transforms; scrollLeft/Top use the element's own CSS pixels.
      const scaleX = bounds.width / (node.offsetWidth || bounds.width || 1);
      const scaleY = bounds.height / (node.offsetHeight || bounds.height || 1);
      const left = bounds.left + node.clientLeft * scaleX, top = bounds.top + node.clientTop * scaleY;
      const width = node.clientWidth * scaleX, height = node.clientHeight * scaleY;
      let rect = range.getBoundingClientRect();
      if (/auto|scroll|hidden/.test(style.overflowX) && node.scrollWidth > node.clientWidth + 1) {
        const delta = rect.left < left || rect.width > width ? rect.left - left : Math.max(0, rect.right - left - width);
        node.scrollLeft += delta / (scaleX || 1);
      }
      rect = range.getBoundingClientRect();
      if (/auto|scroll|hidden/.test(style.overflowY) && node.scrollHeight > node.clientHeight + 1) {
        const delta = rect.top < top || rect.height > height ? rect.top - top : Math.max(0, rect.bottom - top - height);
        node.scrollTop += delta / (scaleY || 1);
      }
    }
  }
  function positionMatch() {
    refreshIndex();
    const range = state && state.selected >= 0 && rangeAt(state.selected);
    if (!range) return;
    expandDetails(range);
    positioning = true;
    try {
      revealContainers(range);
      if (window.ReaderScroll && state.win !== window) ReaderScroll.revealFind(state.path, range.getBoundingClientRect().top);
      else if (window.ReaderPages) ReaderPages.reveal(range,true);
      else state.win.scrollBy(0, range.getBoundingClientRect().top - state.win.innerHeight / 3);
    } finally { positioning = false; }
    schedule();
  }
  function reveal() {
    cancelReveal();
    const owner = state, token = revealEpoch;
    if (owner && owner.selected >= 0) {
      const at = owner.matches[owner.selected], piece = pieceAt(owner.foldOffsets ? owner.foldOffsets[at] : at);
      const md = piece && piece.block && owner.win.ReaderMd;
      const release = md ? md.retain(piece.block) : () => {};
      let quiet = 0, deadline = 0;
      const job = {
        active:false,
        current:() => state === owner && revealEpoch === token && pendingReveal === job,
        finish:() => {
          clearTimeout(quiet); clearTimeout(deadline);
          if (pendingReveal === job) pendingReveal = null;
          release();
        },
        move:() => {
          if (!job.current()) return;
          if (md && !piece.block.isConnected) { job.finish(); return; }
          positionMatch();
          // The block lease ends once local rendering is quiet; projection changes
          // may still arrive later, so keep the lightweight anchor until deadline/input.
          clearTimeout(quiet); quiet = setTimeout(release,100);
        },
        start:() => {
          if (!job.current()) return;
          job.active = true; deadline = setTimeout(job.finish,1500); job.move();
        }
      };
      pendingReveal = job;
      if (md) {
        const frame = () => new Promise(resolve => requestAnimationFrame(resolve));
        // Rendering replaces the old text nodes. Acquire a fresh Range afterwards,
        // and follow resize events briefly while neighbouring blocks settle.
        (async () => {
          try {
            await Promise.resolve();
            if (!job.current()) return;
            await md.render(piece.block);
            if (!job.current()) return;
            if (!piece.block.isConnected) { job.finish(); return; }
            await frame();
            job.start();
            await frame();
            if (job.current()) job.move();
          } catch (_) { job.finish(); }
        })();
      } else job.start();
    }
    schedule();
    return { current: owner ? owner.selected + 1 : 0, total: owner ? owner.matches.length : 0 };
  }
  function normalizedQuery(value) { return value.trim().replace(/\s+/g, ' '); }
  function query(text, color) {
    clear(); text = normalizedQuery(text);
    if (!text || !document.body) return { current: 0, total: 0 };
    if (window.ReaderPages && ReaderPages.state().overview) ReaderPages.cancelThumbnails();
    install(index(document, text, 2 * 1024 * 1024), color);
    return reveal();
  }
  function count(path, query) {
    if (window.ReaderPages && ReaderPages.state().overview) ReaderPages.cancelThumbnails();
    const doc = window.ReaderScroll ? ReaderScroll.findDocument(path) : document;
    if (!doc || !doc.body) return {ready:false,total:0};
    return {ready:true,total:index(doc,normalizedQuery(query),300000).matches.length};
  }
  function show(path, query, ordinal, color) {
    query = normalizedQuery(query);
    if (!query) { clear(); return {ready:true,shown:false,total:0}; }
    if (window.ReaderPages && ReaderPages.state().overview) ReaderPages.cancelThumbnails();
    const doc = window.ReaderScroll ? ReaderScroll.findDocument(path) : document;
    if (!doc || !doc.body) return {ready:false,shown:false,total:0};
    install(index(doc, query, 300000), color);
    state.path = path;
    if (ordinal >= state.matches.length) return {ready:true,shown:false,total:state.matches.length};
    state.selected = ordinal; reveal(); return {ready:true,shown:true,total:state.matches.length};
  }
  function next(forward) {
    refreshIndex();
    if (state && state.matches.length)
      state.selected = state.selected < 0 ? (forward ? 0 : state.matches.length - 1) :
        (state.selected + (forward ? 1 : state.matches.length - 1)) % state.matches.length;
    return reveal();
  }
  function exportText(token, path) {
    function connect(event) {
      if (event.data !== token || event.ports.length !== 1) return;
      window.removeEventListener('message', connect);
      streamText(event.ports[0], path);
    }
    window.addEventListener('message', connect);
  }
  async function streamText(port, path) {
    const send = data => port.postMessage(JSON.stringify(data));
    try {
      const doc = window.ReaderScroll ? ReaderScroll.findDocument(path) : document;
      if (!doc || !doc.body) throw Error('search_frame_not_ready');
      if (doc.fonts) await doc.fonts.ready;
      // Observe settling once, without a permanent polling/animation loop.
      await new Promise((resolve,reject) => {
        let quiet, deadline;
        const finish = error => { clearTimeout(quiet); clearTimeout(deadline); observer.disconnect(); error ? reject(error) : resolve(); };
        const reset = () => { clearTimeout(quiet); quiet=setTimeout(()=>finish(),80); };
        const observer = new MutationObserver(reset); observer.observe(doc.body,{childList:true,subtree:true,characterData:true,attributes:true});
        deadline=setTimeout(()=>finish(Error('document_did_not_settle')),3000); reset();
      });
      const iterator=scan(doc,300001); let step;
      do {
        const end=performance.now()+4;
        do { step=iterator.next(); } while (!step.done && performance.now()<end);
        if (!step.done) await new Promise(resolve=>setTimeout(resolve,0));
      } while (!step.done);
      const text=step.value.text;
      if (text.length>300000) throw Error('chm_index_page_limit');
      for(let start=0; start<text.length; start+=32768) send({chunk:text.slice(start,start+32768)});
      send({done:true});
    } catch(error) { send({error:String(error.message||error)}); }
  }
  window.ReaderTextFind = { clear, show, count, query, next, text:limit=>index(document,'',limit||300001).text, exportText };
})();
