/* A bounded window of live reflow-page previews; no duplicate chapter documents. */
(function () {
  'use strict';
  const api = window.ReaderPages;
  if (!api || api.thumbnails) return;
  let flow = document.getElementById('reader-page-flow');
  const originalState = api.state, originalCapture = api.capture, originalReveal = api.reveal;
  let grid = null, sheet = null, tiles = null, before = null, after = null;
  let columns = api.initialColumns || 3, cellHeight = 1, current = 0, position = null, frame = 0, filling = 0;
  let duration = 0, closing = false, holder = null, progress = 0, timer = 0, animation = 0;
  const cards = new Map(), LIMIT = 40, GAP = 8;
  let pinch = null, settling = 0, completeMotion = null;
  const originalRestore = api.restore;

  api.state = function () { return Object.assign(originalState(), grid ? {page:current,overview:true,columns} : {overview:false,columns}); };
  api.capture = function () { return grid && position ? position : originalCapture(); };
  const notify = function () { if (api.onState) api.onState(); };
  api.setMotion = function (milliseconds, zoom) { duration = Math.max(0, Math.min(10000, milliseconds)); document.documentElement.style.setProperty('--reader-ui-zoom', Math.max(.5, zoom || 1)); };
  function paper() {
    const body = getComputedStyle(document.body).backgroundColor;
    return body !== 'rgba(0, 0, 0, 0)' && body !== 'transparent' ? body : getComputedStyle(document.documentElement).backgroundColor;
  }
  function ensureHolder() {
    if (api.beginOverview) holder = api.beginOverview();
    else holder = document.getElementById('reader-page-viewport');
    if (!holder) return false;
    flow = document.getElementById('reader-page-flow');
    holder.style.zIndex = '3'; holder.style.transformOrigin = '0 0';
    holder.style.setProperty('background-color', paper(), 'important');
    return true;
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
    if (api.fragment) {
      const display = holder.style.display, opacity = holder.style.opacity, transform = holder.style.transform, visibility = grid.style.visibility;
      holder.style.display = 'block'; holder.style.opacity = '0'; holder.style.transform = 'none'; grid.style.visibility = 'hidden';
      try { return api.fragment(index); }
      finally { holder.style.display = display; holder.style.opacity = opacity; holder.style.transform = transform; grid.style.visibility = visibility; }
    }
    const transform = flow.style.transform, visible = grid.style.visibility;
    const display = holder.style.display, opacity = holder.style.opacity, holderTransform = holder.style.transform, pointer = holder.style.pointerEvents;
    const margin = parseFloat(flow.style.left) || 0;
    try {
      grid.style.visibility = 'hidden'; holder.style.display = 'block'; holder.style.opacity = '0'; holder.style.transform = 'none';
      holder.style.pointerEvents = 'auto';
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
      holder.style.pointerEvents = pointer;
    }
  }
  function fill() {
    filling = 0;
    if (!grid) return;
    let prepared = 0;
    for (const [index, card] of Array.from(cards).sort((a, b) => Math.abs(a[0] - current) - Math.abs(b[0] - current))) {
      if (card.ready) continue;
      const content = fragment(index);
      if (content == null) continue;
      card.paper.textContent = ''; card.paper.appendChild(content); card.ready = true; card.node.setAttribute('data-preview-ready', 'true');
      if (++prepared >= 3) break;
    }
    if (prepared && Array.from(cards.values()).some(card => !card.ready)) filling = requestAnimationFrame(fill);
  }
  function createCard(index, width, scale) {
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
        const card = { node, pane, paper: content, ready: false }; cards.set(index, card);
        return card;
  }
  function sizeCard(card, width) {
    const scale = width / innerWidth;
    card.node.style.width = width + 'px';
    card.pane.style.width = width + 'px'; card.pane.style.height = (innerHeight * scale) + 'px';
    card.paper.style.width = innerWidth + 'px'; card.paper.style.height = innerHeight + 'px';
    card.paper.style.transform = 'scale(' + scale + ')';
  }
  function render() {
    frame = 0;
    if (!grid || pinch && pinch.fromGrid) return;
    const rows = Math.ceil(originalState().count / columns);
    const row = Math.max(0, Math.floor(grid.scrollTop / cellHeight) - 1);
    const first = row * columns;
    const end = Math.min(originalState().count, first + Math.min(LIMIT, (Math.ceil(innerHeight / cellHeight) + 2) * columns));
    if (api.previewWindow) api.previewWindow(first, end);
    for (const [index, card] of cards) if (index < first || index >= end) { card.node.remove(); cards.delete(index); }
    const width = Math.max(1, (innerWidth - GAP * (columns + 1)) / columns), scale = width / innerWidth;
    for (let index = first; index < end; index++) {
      let card = cards.get(index);
      if (!card) card = createCard(index, width, scale);
      sizeCard(card, width);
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
    // Flow chapters still need layout for their bounded preview window and ResizeObservers.
    holder.style.display = progress >= 1 && !api.vertical ? 'none' : 'block'; holder.style.opacity = '1';
    holder.style.visibility = progress >= 1 && api.vertical ? 'hidden' : 'visible';
    holder.style.pointerEvents = 'none';
    holder.style.transform = 'translate(' + (bounds.left * progress) + 'px,' + (bounds.top * progress) + 'px) scale(' + (1 + (scale - 1) * progress) + ')';
    for (const [index, entry] of cards) {
      const visible = index === current && progress < 1 ? 'hidden' : 'visible';
      if (entry.pane.style.visibility !== visible) entry.pane.style.visibility = visible;
    }
    if (sheet) sheet.style.opacity = String(1 - progress);
  }
  function cleanup(silent) {
    animation++; if (timer) clearTimeout(timer); timer = 0;
    if (settling) cancelAnimationFrame(settling); settling = 0; completeMotion = null; pinch = null;
    if (frame) cancelAnimationFrame(frame); if (filling) cancelAnimationFrame(filling);
    frame = filling = 0;
    if (grid) grid.remove(); if (sheet) sheet.remove();
    grid = sheet = tiles = before = after = null; cards.clear(); closing = false;
    holder.style.display = 'block'; holder.style.visibility = 'visible'; holder.style.pointerEvents = '';
    holder.style.transform = 'none'; holder.style.transition = 'none'; holder.style.opacity = '1';
    if (api.endOverview) { api.endOverview(position); holder = null; flow = null; }
    if (!silent) notify();
  }
  function open(count, manual) {
    if (innerWidth < 32 || innerHeight < 32) return api.state();
    if (grid) cleanup(true);
    position = originalCapture(); current = originalState().page;
    if (!position || !ensureHolder()) return api.state();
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
  function choose(index, leaving) {
    if (!grid || closing || pinch || !leaving && (!cards.get(index) || !cards.get(index).ready)) return;
    closing = true; current = index; position = null;
    holder.style.display = 'block'; holder.style.opacity = '0'; holder.style.transform = 'none';
    const target = api.positionFor ? api.positionFor(index) : null;
    api.go(index); position = target || (api.vertical ? position : originalCapture()); holder.style.opacity = '1';
    holder.style.display = 'block'; updateProgress(1);
    const card = cards.get(current), rect = card && card.pane.getBoundingClientRect();
    if (!rect || duration === 0) { cleanup(); return; }
    holder.style.display = 'block'; updateProgress(.9999);
    holder.getBoundingClientRect();
    holder.style.transition = 'transform ' + duration + 'ms cubic-bezier(0,0,.2,1)';
    const token = ++animation;
    requestAnimationFrame(() => { if (closing && token === animation) { holder.style.transform = 'none'; timer = setTimeout(() => { if (token === animation) cleanup(); }, duration); } });
  }
  function prepareReading(index) {
    holder.style.display = 'block'; holder.style.opacity = '0'; holder.style.transform = 'none';
    const next = api.positionFor ? api.positionFor(index) : null;
    api.go(index); position = next || (api.vertical ? position : originalCapture());
    holder.style.opacity = '1';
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
  api.leaveThumbnails = function () { if (grid) { finishOverviewMotion(); if (grid) choose(current, true); } return api.state(); };
  api.reveal = function (target) { if (grid) cleanup(); return originalReveal(target); };
  api.beforeLayout = function () {
    if (!grid) return function () {};
    const display = holder.style.display, opacity = holder.style.opacity, transform = holder.style.transform;
    holder.style.display = 'block'; holder.style.opacity = '0'; holder.style.transform = 'none';
    return function () { holder.style.display = display; holder.style.opacity = opacity; holder.style.transform = transform; };
  };
  function finishOverviewMotion() {
    if (completeMotion) { const done = completeMotion; completeMotion = null; if (settling) cancelAnimationFrame(settling); settling = 0; done(); }
    else if (grid && !pinch && timer) {
      animation++; clearTimeout(timer); timer = 0;
      if (closing) cleanup(); else { holder.style.transition = 'none'; sheet.style.transition = 'none'; updateProgress(1); }
    }
  }
  function animate(from, to, draw, done) {
    if (settling) cancelAnimationFrame(settling);
    const milliseconds = duration * Math.min(1, Math.abs(to - from));
    const finish = () => { settling = 0; completeMotion = null; draw(to); done(); };
    if (!milliseconds || from === to) { finish(); return; }
    completeMotion = finish;
    let start = null;
    const frame = time => {
      if (!completeMotion || !grid) return;
      if (start == null) start = time;
      const t = Math.min(1, (time - start) / milliseconds), ease = 1 - Math.pow(1 - t, 3);
      draw(from + (to - from) * ease);
      if (t < 1) settling = requestAnimationFrame(frame); else finish();
    };
    settling = requestAnimationFrame(frame);
  }
  function scene(count, center) {
    const width = Math.max(1, (innerWidth - GAP * (count + 1)) / count);
    const paneHeight = innerHeight * width / innerWidth, pitch = paneHeight + 24 + GAP;
    const rows = Math.ceil(originalState().count / count);
    const top = center == null ? GAP - grid.scrollTop : Math.min(GAP, Math.max(innerHeight - GAP - rows * pitch + GAP,
      center - paneHeight / 2 - Math.floor(current / count) * pitch));
    return {count, width, paneHeight, pitch, top,
      cell:index => ({left:GAP + index % count * (width + GAP),top:top + Math.floor(index / count) * pitch,width,height:paneHeight})};
  }
  function drawReflow(value, target) {
    if (!pinch || !grid) return;
    const from = pinch.scene, to = scene(target, pinch.center), t = Math.abs(value);
    const first = Math.max(0, Math.min(Math.floor(-from.top / from.pitch) * from.count, Math.floor(-to.top / to.pitch) * to.count));
    const end = Math.min(originalState().count, first + LIMIT);
    if (api.previewWindow) api.previewWindow(first, end);
    for (const [index, card] of cards) if (index < first || index >= end) { card.node.remove(); cards.delete(index); }
    tiles.style.display = 'block'; grid.style.overflowY = 'hidden';
    for (let index = first; index < end; index++) {
      const a = from.cell(index), b = to.cell(index), width = a.width + (b.width - a.width) * t;
      let card = cards.get(index);
      if (!card) { card = createCard(index, width, width / innerWidth); tiles.appendChild(card.node); }
      sizeCard(card, width);
      card.node.style.position = 'absolute'; card.node.style.left = (a.left + (b.left - a.left) * t) + 'px';
      card.node.style.top = (grid.scrollTop + a.top + (b.top - a.top) * t) + 'px';
    }
    if (!filling) filling = requestAnimationFrame(fill);
  }
  function adopt(count) {
    const destination = scene(count, pinch.center);
    pinch = null; columns = count; cellHeight = destination.pitch;
    grid.style.overflowY = 'auto'; tiles.style.display = 'grid'; tiles.style.gridTemplateColumns = 'repeat(' + columns + ',minmax(0,1fr))';
    for (const card of cards.values()) { card.node.style.position = ''; card.node.style.left = ''; card.node.style.top = ''; }
    before.style.height = '0'; after.style.height = (Math.ceil(originalState().count / columns) * cellHeight) + 'px';
    grid.scrollTop = Math.max(0, GAP - destination.top);
    render(); updateProgress(1); notify();
  }
  api.beginOverviewPinch = function (count, fromGrid, x, y) {
    finishOverviewMotion();
    if (!fromGrid) { open(count, false); if (grid) pinch = {fromGrid:false,value:0,target:count}; return api.state(); }
    if (!grid) return api.state();
    let nearest = null, distance = Infinity;
    for (const [index, card] of cards) {
      const r = card.pane.getBoundingClientRect(), d = Math.hypot(x - (r.left + r.right)/2, y - (r.top+r.bottom)/2);
      if (card.ready && d < distance) { nearest = index; distance = d; }
    }
    if (nearest != null) current = nearest;
    const source = scene(columns), cell = source.cell(current);
    pinch = {fromGrid:true,columns,scene:source,center:cell.top+cell.height/2,value:0,target:columns,reading:false};
    return api.state();
  };
  api.overviewPinch = function (value, target) {
    if (!pinch || !grid) return;
    pinch.value = Math.max(-1,Math.min(1,value)); pinch.target = target;
    if (!pinch.fromGrid) { updateProgress(.5 * Math.max(0,pinch.value)); return; }
    if (target === 0) {
      if (!pinch.reading) {
        prepareReading(current); pinch.reading = true;
      }
      updateProgress(1 - .5 * Math.abs(pinch.value));
    } else {
      if (pinch.reading) { updateProgress(1); pinch.reading = false; }
      drawReflow(pinch.value, target);
    }
  };
  api.finishOverviewPinch = function (count) {
    if (!pinch || !grid) return api.state();
    const fromGrid = pinch.fromGrid, value = Math.abs(pinch.value), target = pinch.target, initial = pinch.columns;
    if (!fromGrid) {
      pinch = null;
      animate(progress, count > 0 ? 1 : 0, updateProgress, () => { if (count > 0) notify(); else cleanup(); });
    } else if (target === 0) {
      pinch = null;
      animate(progress, count === 0 ? 0 : 1, updateProgress, () => { if (count === 0) cleanup(); else notify(); });
    } else animate(value, count === target ? 1 : 0, next => drawReflow(next,target), () => adopt(count || initial));
    return api.state();
  };
  api.finishOverviewMotion = finishOverviewMotion;
  addEventListener('reader-preview-ready', () => {
    if (!grid) return;
    const update = api.refreshOverview && api.refreshOverview();
    if (update) {
      current = update.page;
      after.style.height = (Math.ceil(originalState().count / columns) * cellHeight) + 'px';
      grid.scrollTop += update.shift * cellHeight / columns;
      if (pinch && pinch.fromGrid) {
        pinch.scene = scene(pinch.columns,pinch.center);
        if (pinch.target > 0) drawReflow(pinch.value,pinch.target);
      } else render();
    }
    for (const card of cards.values()) { card.ready = false; card.node.removeAttribute('data-preview-ready'); }
    if (!filling) filling = requestAnimationFrame(fill);
  });
  addEventListener('reader-reflow', () => { if (grid && !pinch) requestAnimationFrame(() => { if (grid && !closing && !pinch) open(columns, true); }); });
})()
