/* A bounded window of live reflow-page previews; no duplicate chapter documents. */
(function () {
  'use strict';
  const api = window.ReaderPages;
  if (!api || api.thumbnails) return;
  const flow = document.getElementById('reader-page-flow');
  const originalState = api.state, originalCapture = api.capture, originalReveal = api.reveal;
  let grid = null, sheet = null, tiles = null, before = null, after = null;
  let columns = api.initialColumns || 3, cellHeight = 1, current = 0, position = null, frame = 0, filling = 0;
  let duration = 0, closing = false, holder = null, progress = 0, timer = 0, animation = 0;
  const cards = new Map(), LIMIT = 40, GAP = 8;
  api.state = function () { return Object.assign(originalState(), { overview: !!grid, columns }); };
  api.capture = function () { return grid && position ? position : originalCapture(); };
  const notify = function () { if (api.onState) api.onState(); };
  api.setMotion = function (milliseconds, zoom) { duration = Math.max(0, Math.min(10000, milliseconds)); document.documentElement.style.setProperty('--reader-ui-zoom', Math.max(.5, zoom || 1)); };
  function paper() {
    const body = getComputedStyle(document.body).backgroundColor;
    return body !== 'rgba(0, 0, 0, 0)' && body !== 'transparent' ? body : getComputedStyle(document.documentElement).backgroundColor;
  }
  function ensureHolder() {
    if (holder) return;
    holder = document.getElementById('reader-page-viewport');
    holder.style.zIndex = '3'; holder.style.transformOrigin = '0 0';
    holder.style.setProperty('background-color', paper(), 'important');
  }
  function caret(x, y) {
    const range = document.caretRangeFromPoint(x, y);
    if (!range || range.startContainer.nodeType !== Node.TEXT_NODE || !flow.contains(range.startContainer)) return null;
    const bounds = range.getBoundingClientRect();
    return bounds.right >= 0 && bounds.left <= innerWidth && bounds.bottom >= 0 && bounds.top <= innerHeight ? range : null;
  }
  function edge(fromTop, margin) {
    const step = Math.max(8, innerHeight / 24);
    for (let n = 0; n < 24; n++) {
      const y = fromTop ? margin + 3 + n * step : innerHeight - margin - 3 - n * step;
      if (y < margin || y > innerHeight - margin) break;
      const xs = fromTop ? [margin + 2, innerWidth / 2, innerWidth - margin - 2] : [innerWidth - margin - 2, innerWidth / 2, margin + 2];
      for (const x of xs) { const range = caret(x, y); if (range) return range; }
    }
    return null;
  }
  function fragment(index) {
    const transform = flow.style.transform, visible = grid.style.visibility;
    const display = holder.style.display, opacity = holder.style.opacity, holderTransform = holder.style.transform;
    const margin = parseFloat(flow.style.left) || 0;
    try {
      grid.style.visibility = 'hidden'; holder.style.display = 'block'; holder.style.opacity = '0'; holder.style.transform = 'none';
      flow.style.transform = 'translateX(' + (-index * innerWidth) + 'px)';
      const first = edge(true, margin), last = edge(false, margin);
      let result = document.createDocumentFragment();
      if (first && last && first.compareBoundaryPoints(Range.START_TO_START, last) <= 0) {
        const range = document.createRange(); range.setStart(first.startContainer, first.startOffset); range.setEnd(last.startContainer, last.startOffset);
        if (range.toString().length <= 24000) {
          result = range.cloneContents();
          let ancestor = range.commonAncestorContainer;
          if (ancestor.nodeType !== Node.ELEMENT_NODE) ancestor = ancestor.parentElement;
          while (ancestor && ancestor !== flow) {
            const wrapper = ancestor.cloneNode(false); wrapper.appendChild(result); result = wrapper; ancestor = ancestor.parentElement;
          }
        }
      }
      if (!result.textContent.trim()) {
        const copied = []; let size = 0;
        for (let row = 0; row < 12 && copied.length < 8; row++) for (const x of [margin + 4, innerWidth / 2, innerWidth - margin - 4]) {
          let element = document.elementFromPoint(x, margin + (innerHeight - 2 * margin) * (row + .5) / 12);
          element = element && element.closest('img,svg,[data-reader-anchor]');
          if (!element || !flow.contains(element) || copied.some(parent => parent.contains(element))) continue;
          const length = element.textContent.length;
          if (length + size > 24000) continue;
          result.appendChild(element.cloneNode(true)); size += length; copied.push(element);
        }
      }
      const wrapper = document.createElement('div'); wrapper.appendChild(result);
      wrapper.querySelectorAll('script,iframe,frame,object,embed,form,video,audio,canvas').forEach(e => e.remove());
      wrapper.querySelectorAll('*').forEach(e => {
        for (const attribute of Array.from(e.attributes)) if (/^on/i.test(attribute.name) || attribute.name === 'autofocus') e.removeAttribute(attribute.name);
        if (e.matches('a,button,input,select,textarea,[tabindex]')) e.setAttribute('tabindex', '-1');
      });
      wrapper.querySelectorAll('img,svg').forEach(e => e.style.setProperty('max-height', (innerHeight - 2 * margin) + 'px', 'important'));
      return wrapper;
    } finally {
      flow.style.transform = transform; grid.style.visibility = visible;
      holder.style.display = display; holder.style.opacity = opacity; holder.style.transform = holderTransform;
    }
  }
  function fill() {
    filling = 0;
    if (!grid) return;
    let prepared = 0;
    for (const [index, card] of Array.from(cards).sort((a, b) => Math.abs(a[0] - current) - Math.abs(b[0] - current))) {
      if (card.ready) continue;
      card.paper.appendChild(fragment(index)); card.ready = true; card.node.setAttribute('data-preview-ready', 'true');
      if (++prepared >= 3) break;
    }
    if (Array.from(cards.values()).some(card => !card.ready)) filling = requestAnimationFrame(fill);
  }
  function render() {
    frame = 0;
    if (!grid) return;
    const rows = Math.ceil(originalState().count / columns);
    const row = Math.max(0, Math.floor(grid.scrollTop / cellHeight) - 1);
    const first = row * columns;
    const end = Math.min(originalState().count, first + Math.min(LIMIT, (Math.ceil(innerHeight / cellHeight) + 2) * columns));
    for (const [index, card] of cards) if (index < first || index >= end) { card.node.remove(); cards.delete(index); }
    const width = Math.max(1, (innerWidth - GAP * (columns + 1)) / columns), scale = width / innerWidth;
    for (let index = first; index < end; index++) {
      let card = cards.get(index);
      if (!card) {
        const node = document.createElement('div'); node.setAttribute('role', 'button'); node.tabIndex = 0;
        node.style.cssText = 'min-width:0;overflow:hidden;cursor:pointer';
        node.setAttribute('aria-label', (index + 1) + ' / ' + originalState().count);
        node.setAttribute('data-reader-page', String(index));
        const pane = document.createElement('div'); pane.setAttribute('aria-hidden', 'true');
        pane.style.cssText = 'position:relative;overflow:hidden;width:' + width + 'px;height:' + (innerHeight * scale) + 'px;border:1px solid currentColor;box-sizing:border-box';
        const content = document.createElement('div'); content.style.cssText = 'width:' + innerWidth + 'px;height:' + innerHeight + 'px;overflow:hidden;box-sizing:border-box;padding:' + (parseFloat(flow.style.left) || 0) + 'px;transform:scale(' + scale + ');transform-origin:0 0;pointer-events:none';
        pane.appendChild(content); node.appendChild(pane);
        const label = document.createElement('div'); label.textContent = String(index + 1);
        label.style.cssText = 'height:24px;text-align:center;font:calc(12px / var(--reader-ui-zoom,1)) sans-serif;line-height:24px'; node.appendChild(label);
        node.addEventListener('click', () => choose(index));
        node.addEventListener('keydown', e => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); choose(index); } });
        card = { node, pane, paper: content, ready: false }; cards.set(index, card);
      }
      const next = tiles.children[index - first];
      if (next !== card.node) tiles.insertBefore(card.node, next || null);
    }
    before.style.height = (row * cellHeight) + 'px';
    after.style.height = Math.max(0, (rows - Math.ceil(end / columns)) * cellHeight) + 'px';
    if (!filling) filling = requestAnimationFrame(fill);
    updateProgress(progress);
  }
  function schedule() { if (!frame && grid) frame = requestAnimationFrame(render); }
  function updateProgress(value) {
    progress = Math.max(0, Math.min(1, value));
    if (!grid) return;
    const card = cards.get(current), bounds = card && card.pane.getBoundingClientRect();
    if (!bounds) return;
    const scale = bounds.width / innerWidth;
    holder.style.display = progress >= 1 ? 'none' : 'block'; holder.style.opacity = '1';
    holder.style.transform = 'translate(' + (bounds.left * progress) + 'px,' + (bounds.top * progress) + 'px) scale(' + (1 + (scale - 1) * progress) + ')';
    for (const [index, entry] of cards) {
      const visible = index === current && progress < 1 ? 'hidden' : 'visible';
      if (entry.pane.style.visibility !== visible) entry.pane.style.visibility = visible;
    }
    if (sheet) sheet.style.opacity = String(1 - progress);
  }
  function cleanup(silent) {
    animation++; if (timer) clearTimeout(timer); timer = 0;
    if (frame) cancelAnimationFrame(frame); if (filling) cancelAnimationFrame(filling);
    frame = filling = 0;
    if (grid) grid.remove(); if (sheet) sheet.remove();
    grid = sheet = tiles = before = after = null; cards.clear(); closing = false;
    holder.style.display = 'block'; holder.style.transform = 'none'; holder.style.transition = 'none'; holder.style.opacity = '1';
    if (!silent) notify();
  }
  function open(count, manual) {
    if (innerWidth < 32 || innerHeight < 32) return api.state();
    if (grid) cleanup(true);
    ensureHolder(); position = originalCapture(); current = originalState().page;
    columns = Math.max(2, Math.min(5, count));
    cellHeight = innerHeight * ((innerWidth - GAP * (columns + 1)) / columns) / innerWidth + 24 + GAP;
    grid = document.createElement('div'); grid.setAttribute('data-reader-ui', 'true');
    grid.style.cssText = 'position:fixed;inset:0;z-index:1;overflow-y:auto;overflow-x:hidden;padding:' + GAP + 'px;box-sizing:border-box';
    before = document.createElement('div'); after = document.createElement('div'); tiles = document.createElement('div');
    tiles.style.cssText = 'display:grid;grid-template-columns:repeat(' + columns + ',minmax(0,1fr));gap:' + GAP + 'px';
    grid.appendChild(before); grid.appendChild(tiles); grid.appendChild(after); document.body.appendChild(grid);
    const row = Math.max(0, Math.floor(current / columns) - (columns === 3 ? 1 : 0));
    before.style.height = (row * cellHeight) + 'px'; after.style.height = (Math.ceil(originalState().count / columns) * cellHeight) + 'px';
    grid.scrollTop = Math.min(row * cellHeight, Math.max(0, Math.ceil(originalState().count / columns) * cellHeight - innerHeight));
    sheet = document.createElement('div'); sheet.style.cssText = 'position:fixed;inset:0;z-index:2;pointer-events:none'; sheet.style.setProperty('background-color', paper(), 'important'); document.body.appendChild(sheet);
    grid.addEventListener('scroll', schedule, {passive:true});
    render(); progress = manual ? 1 : 0; updateProgress(progress); notify();
    return api.state();
  }
  function choose(index) {
    if (!grid || closing) return;
    closing = true; current = index; position = null;
    holder.style.display = 'block'; holder.style.opacity = '0'; holder.style.transform = 'none';
    api.go(index); position = originalCapture(); holder.style.opacity = '1';
    holder.style.display = 'block'; updateProgress(1);
    const card = cards.get(current), rect = card && card.pane.getBoundingClientRect();
    if (!rect || duration === 0) { cleanup(); return; }
    holder.style.display = 'block'; updateProgress(.9999);
    holder.getBoundingClientRect();
    holder.style.transition = 'transform ' + duration + 'ms cubic-bezier(0,0,.2,1)';
    const token = ++animation;
    requestAnimationFrame(() => { if (closing && token === animation) { holder.style.transform = 'none'; timer = setTimeout(() => { if (token === animation) cleanup(); }, duration); } });
  }
  api.thumbnails = function (count, animate) {
    open(count, duration === 0 || animate === false);
    if (!grid || duration === 0 || animate === false) return api.state();
    holder.getBoundingClientRect();
    holder.style.transition = 'transform ' + duration + 'ms cubic-bezier(0,0,.2,1)';
    sheet.style.transition = 'opacity ' + duration + 'ms linear';
    const token = ++animation;
    requestAnimationFrame(() => {
      if (!grid || token !== animation) return;
      updateProgress(.9999);
      timer = setTimeout(() => { if (grid && token === animation) { holder.style.transition = 'none'; updateProgress(1); notify(); } }, duration);
    });
    return api.state();
  };
  api.prepareThumbnails = function (count) { return open(count, false); };
  api.overviewProgress = updateProgress;
  api.cancelThumbnails = function () { if (grid) cleanup(); };
  api.leaveThumbnails = function () { if (grid) choose(current); return api.state(); };
  api.reveal = function (target) { if (grid) cleanup(); return originalReveal(target); };
  api.beforeLayout = function () {
    if (!grid) return function () {};
    const display = holder.style.display, opacity = holder.style.opacity, transform = holder.style.transform;
    holder.style.display = 'block'; holder.style.opacity = '0'; holder.style.transform = 'none';
    return function () { holder.style.display = display; holder.style.opacity = opacity; holder.style.transform = transform; };
  };
  addEventListener('reader-reflow', () => { if (grid) requestAnimationFrame(() => { if (grid && !closing) open(columns, true); }); });
})()
