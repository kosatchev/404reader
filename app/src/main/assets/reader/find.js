/* Bounded text index and viewport-only accent overlays; authored DOM is never rewritten. */
(function () {
  if (window.ReaderTextFind) return;
  let state = null, canvas = null, raf = 0, observed = null;
  function clear() {
    if (raf) cancelAnimationFrame(raf);
    raf = 0;
    if (observed) observed.disconnect();
    observed = null;
    if (state) { state.win.removeEventListener('scroll', schedule, true); state.win.removeEventListener('resize', schedule); }
    removeEventListener('scroll', schedule, true); removeEventListener('resize', schedule); removeEventListener('reader-page', schedule);
    if (canvas) canvas.remove();
    canvas = state = null;
  }
  function index(doc, query, limit) {
    const win = doc.defaultView, walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT);
    const pieces = [], parts = [];
    let length = 0, lastSpace = true, previousBlock = null, node;
    const block = element => {
      while (element && !element.matches('.line') &&
          !/^(BODY|DIV|P|H[1-6]|LI|TD|TH|TR|PRE|BLOCKQUOTE|SECTION|ARTICLE|DT|DD)$/.test(element.tagName))
        element = element.parentElement;
      return element;
    };
    while ((node = walker.nextNode()) && length < limit) {
      const parent = node.parentElement;
      if (!parent || parent.closest('script,style,noscript,object,[hidden],[aria-hidden="true"],[data-reader-ui]') ||
          !parent.getClientRects().length || win.getComputedStyle(parent).visibility === 'hidden') continue;
      const nextBlock = block(parent);
      if (length && !lastSpace && (previousBlock !== nextBlock ||
          node.previousSibling && node.previousSibling.nodeName === 'BR')) {
        parts.push(' '); length++; lastSpace = true;
      }
      previousBlock = nextBlock;
      const start = length, offsets = [], chars = [];
      for (let i = 0; i < node.data.length && length < limit; i++) {
        const c = /\s/.test(node.data[i]) ? ' ' : node.data[i];
        if (c === ' ' && lastSpace) continue;
        chars.push(c); offsets.push(i); length++; lastSpace = c === ' ';
      }
      if (length > start) {
        parts.push(chars.join('')); pieces.push({ node, start, end: length, offsets });
      }
    }
    const text = parts.join('').toLowerCase(), needle = query.toLowerCase(), matches = [];
    let at = 0;
    while (matches.length < 100000 && (at = text.indexOf(needle, at)) >= 0) {
      matches.push(at); at += needle.length;
    }
    return { doc, win, pieces, matches, size: needle.length, selected: matches.length ? 0 : -1 };
  }
  function pieceAt(at) {
    const items = state.pieces;
    let a = 0, b = items.length;
    while (a < b) { const m = (a + b) >> 1; if (items[m].end <= at) a = m + 1; else b = m; }
    return items[a];
  }
  function rangeAt(i) {
    const at = state.matches[i], end = at + state.size - 1;
    const first = pieceAt(at), last = pieceAt(end);
    if (!first || !last || at < first.start || end < last.start) return null;
    const range = state.doc.createRange();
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
    if (!state || !canvas || !state.matches.length) return;
    const width = innerWidth, height = innerHeight;
    const scale = Math.min(devicePixelRatio || 1, 4096 / width, 4096 / height,
      Math.sqrt(4 * 1024 * 1024 / (width * height)));
    canvas.width = Math.max(1, Math.floor(width * scale));
    canvas.height = Math.max(1, Math.floor(height * scale));
    canvas.style.width = width + 'px'; canvas.style.height = height + 'px';
    const ctx = canvas.getContext('2d'), offset = frameOffset();
    ctx.scale(scale, scale); ctx.fillStyle = state.color; ctx.strokeStyle = state.color;
    const paged = !!window.ReaderPages && !ReaderPages.vertical && state.win === window;
    let a = 0, b = state.matches.length;
    while (a < b) {
      const m = (a + b) >> 1, range = rangeAt(m);
      const rect = range && range.getBoundingClientRect();
      if (!rect || (paged ? rect.right + offset.left < 0 : rect.bottom + offset.top < 0)) a = m + 1; else b = m;
    }
    for (let i = a, drawn = 0; i < state.matches.length && drawn < 2048; i++) {
      const range = rangeAt(i); if (!range) continue;
      const bounds = range.getBoundingClientRect();
      if (paged ? bounds.left + offset.left > width : bounds.top + offset.top > height) break;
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
    state.win.addEventListener('scroll', schedule, true); state.win.addEventListener('resize', schedule);
    addEventListener('scroll', schedule, true); addEventListener('resize', schedule); addEventListener('reader-page', schedule);
    observed = new ResizeObserver(schedule); observed.observe(state.doc.body);
  }
  function reveal() {
    const range = state && state.selected >= 0 && rangeAt(state.selected);
    if (range) {
      const r = range.getBoundingClientRect();
      if (window.ReaderScroll && state.win !== window) ReaderScroll.revealFind(state.path, r.top);
      else if (window.ReaderPages) ReaderPages.reveal(range);
      else state.win.scrollBy(0, r.top - state.win.innerHeight / 3);
    }
    schedule();
    return { current: state ? state.selected + 1 : 0, total: state ? state.matches.length : 0 };
  }
  function query(text, color) {
    clear(); text = text.trim().replace(/\s+/g, ' ');
    if (!text || !document.body) return { current: 0, total: 0 };
    if (window.ReaderPages && ReaderPages.state().overview) ReaderPages.cancelThumbnails();
    install(index(document, text, 2 * 1024 * 1024), color);
    return reveal();
  }
  function show(path, query, ordinal, color) {
    if (!query) { clear(); return true; }
    if (window.ReaderPages && ReaderPages.state().overview) ReaderPages.cancelThumbnails();
    const doc = window.ReaderScroll ? ReaderScroll.findDocument(path) : document;
    if (!doc || !doc.body) return false;
    install(index(doc, query, 300000), color);
    state.path = path;
    if (ordinal >= state.matches.length) return false;
    state.selected = ordinal; reveal(); return true;
  }
  function next(forward) {
    if (state && state.matches.length)
      state.selected = (state.selected + (forward ? 1 : state.matches.length - 1)) % state.matches.length;
    return reveal();
  }
  window.ReaderTextFind = { clear, show, query, next };
})();
