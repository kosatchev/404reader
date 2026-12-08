/* Screen-sized slices of the existing vertical flow; normal reading keeps its original DOM. */
(function () {
  'use strict';
  if (window.ReaderPages) return;
  const root = document.documentElement, body = document.body;
  let surface = null, flow = null, saved = null, origin = null, y = 0, originY = 0, originPage = 0, total = 1, height = innerHeight;
  let zoomAnchor = null, pendingPosition = null;
  let flowTop = 0;
  const indexes = new WeakMap();
  function nodes(doc, container) {
    let list = indexes.get(container);
    if (!list) {
      list = container.querySelectorAll('[data-reader-anchor]');
      if (!list.length) list = container.querySelectorAll('p,li,h1,h2,h3,h4,h5,h6,pre,blockquote,img,table');
      indexes.set(container, list);
    }
    return list;
  }
  function firstAt(list, top, base) {
    let lo = 0, hi = list.length;
    while (lo < hi) { const mid = (lo + hi) >>> 1; if (list[mid].getBoundingClientRect().bottom - base <= top) lo = mid + 1; else hi = mid; }
    return Math.min(lo, Math.max(0, list.length - 1));
  }
  function elementAt(top) {
    const container = flow || body, base = container.getBoundingClientRect().top;
    const local = top + 12 - (flow ? flowTop : base + scrollY);
    const list = nodes(document, container), node = list[firstAt(list, local, base)];
    const rect = node && node.getBoundingClientRect();
    return {node, offset:rect ? (local - (rect.top - base)) / Math.max(1, rect.height) : 0};
  }
  function positionAt(top) {
    if (window.ReaderScroll) return ReaderScroll.captureAt(top);
    const {node, offset} = elementAt(top);
    return { anchor: node && node.getAttribute('data-reader-anchor') || '',
      offset,
      text: node ? node.textContent.trim().slice(0, 120) : document.title,
      ratio: Math.max(0, Math.min(1, top / Math.max(1, extent() - innerHeight))) };
  }
  function extent() { return surface ? total : window.ReaderScroll ? ReaderScroll.extent() : Math.max(body.scrollHeight, root.scrollHeight); }
  function capture() { return window.ReaderScroll ? JSON.parse(ReaderScroll.capture()) : positionAt(scrollY); }
  function state() {
    const count = Math.max(1, Math.min(1000000, Math.ceil(extent() / Math.max(1, innerHeight))));
    return { page: Math.min(count - 1, Math.floor((surface ? y : scrollY) / Math.max(1, innerHeight))), count };
  }
  function restore(position) {
    if (!position) return;
    if (window.ReaderScroll) { ReaderScroll.go(position); return; }
    const node = /^[0-9]{1,8}$/.test(position.anchor || '') && body.querySelector('[data-reader-anchor="' + position.anchor + '"]');
    scrollTo(0, node ? node.getBoundingClientRect().top + scrollY + (position.offset || 0) * node.getBoundingClientRect().height - 12 :
      (position.ratio || 0) * Math.max(0, extent() - innerHeight));
  }
  function begin() {
    if (surface) return surface;
    origin = capture(); if (!origin) return null;
    y = originY = scrollY; total = extent(); height = innerHeight; originPage = Math.floor(y / height); pendingPosition = null;
    const computed = getComputedStyle(body), bounds = body.getBoundingClientRect();
    flowTop = bounds.top + y;
    saved = [root.getAttribute('style'), body.getAttribute('style')];
    if (window.ReaderScroll) ReaderScroll.beginPreview();
    surface = document.createElement('div'); surface.id = 'reader-page-viewport';
    surface.style.cssText = 'position:fixed;inset:0;overflow:hidden;transform-origin:0 0';
    flow = document.createElement('div'); flow.id = 'reader-page-flow';
    flow.style.cssText = 'position:absolute;box-sizing:border-box;left:' + bounds.left + 'px;top:' + (bounds.top + y) + 'px;width:' + bounds.width + 'px';
    for (const key of ['font','font-size','line-height','color','text-align','direction','padding']) flow.style.setProperty(key, computed.getPropertyValue(key));
    while (body.firstChild) flow.appendChild(body.firstChild);
    surface.appendChild(flow); body.appendChild(surface);
    for (const element of [root, body]) for (const [key,value] of [['overflow','hidden'],['height','100%'],['margin','0'],['padding','0']]) element.style.setProperty(key,value,'important');
    scrollTo(0, 0); flow.style.transform = 'translateY(' + (-y) + 'px)';
    return surface;
  }
  function end(position) {
    if (!surface) return;
    const target = position || pendingPosition || origin;
    while (flow.firstChild) body.insertBefore(flow.firstChild, surface);
    surface.remove(); surface = flow = null;
    [root, body].forEach((element, i) => { if (saved[i] == null) element.removeAttribute('style'); else element.setAttribute('style', saved[i]); });
    if (window.ReaderScroll) ReaderScroll.endPreview(target); else restore(target);
    pendingPosition = origin = saved = null;
  }
  function cloneSlice(doc, container, top, size) {
    const list = nodes(doc, container), base = container.getBoundingClientRect().top;
    if (!list.length) return doc.createElement('div');
    const first = firstAt(list, top, base);
    let last = first;
    while (last + 1 < list.length && last - first < 128 && list[last + 1].getBoundingClientRect().top - base < top + size) last++;
    function boundary(element, edge, end) {
      if (element.matches('img,svg') && element.parentNode) {
        const index = Array.prototype.indexOf.call(element.parentNode.childNodes,element);
        return [element.parentNode,index + (end ? 1 : 0)];
      }
      const walk = doc.createTreeWalker(element, NodeFilter.SHOW_TEXT);
      let node, limit = 0;
      while ((node = walk.nextNode()) && limit++ < 512) {
        if (!node.length) continue;
        const range = doc.createRange(); range.selectNodeContents(node);
        const bounds = range.getBoundingClientRect();
        if (!bounds.height || bounds.bottom - base < edge) continue;
        let lo = 0, hi = node.length;
        while (lo < hi) {
          const mid = (lo + hi) >>> 1; range.setStart(node, mid); range.setEnd(node, mid + 1);
          const r = range.getBoundingClientRect();
          if ((end ? r.top : r.bottom) - base < edge) lo = mid + 1; else hi = mid;
        }
        return [node, lo];
      }
      return [element, end ? element.childNodes.length : 0];
    }
    const a = boundary(list[first], top, false), b = boundary(list[last], top + size, true);
    const range = doc.createRange(); range.setStart(a[0], a[1]); range.setEnd(b[0], b[1]);
    const wrapper = doc.createElement('div');
    if (range.toString().length > 24000) return wrapper;
    let fragment = range.cloneContents(), ancestor = range.commonAncestorContainer;
    if (ancestor.nodeType !== Node.ELEMENT_NODE) ancestor = ancestor.parentElement;
    while (ancestor && ancestor !== container) { const copy = ancestor.cloneNode(false); copy.appendChild(fragment); fragment = copy; ancestor = ancestor.parentElement; }
    wrapper.appendChild(fragment);
    if (wrapper.querySelectorAll('*').length > 512) { wrapper.textContent = range.toString().slice(0, 24000); return wrapper; }
    const style = doc.defaultView.getComputedStyle(container);
    for (const key of ['font','font-size','line-height','color','text-align','direction']) wrapper.style.setProperty(key, style.getPropertyValue(key));
    wrapper.querySelectorAll('script,iframe,frame,object,embed,form,video,audio,canvas').forEach(e => e.remove());
    for (const node of wrapper.querySelectorAll('*')) {
      for (const attr of Array.from(node.attributes)) if (/^on/i.test(attr.name) || attr.name === 'autofocus') node.removeAttribute(attr.name);
      const original = node.id && doc.getElementById(node.id) || node.hasAttribute('data-reader-anchor') && container.querySelector('[data-reader-anchor="' + node.getAttribute('data-reader-anchor') + '"]');
      if (original) {
        const css = doc.defaultView.getComputedStyle(original);
        for (const key of ['font','font-size','line-height','color','text-align','direction','white-space']) node.style.setProperty(key, css.getPropertyValue(key));
      }
      if (node.matches('img')) {
        const source = node.getAttribute('src');
        if (source) node.setAttribute('src', new URL(source, doc.baseURI).href);
      }
      if (node.matches('a,button,input,select,textarea,[tabindex]')) node.setAttribute('tabindex','-1');
    }
    return wrapper;
  }
  window.ReaderPages = {
    vertical: true, state, capture, restore,
    beginOverview: begin, endOverview: end,
    positionFor: index => index === originPage ? origin : positionAt(index * height),
    go: index => { y = Math.max(0, Math.min(state().count - 1, Math.round(index))) * height; pendingPosition = positionAt(y); if (flow) flow.style.transform = 'translateY(' + (-y) + 'px)'; return state(); },
    previewWindow: (first, end) => { if (window.ReaderScroll) ReaderScroll.previewWindow(first * height, end * height); },
    refreshOverview: () => {
      if (!surface || !window.ReaderScroll) return null;
      const update = ReaderScroll.previewRebase();
      originY = update.origin; originPage = Math.floor(originY / height); total = ReaderScroll.extent();
      if (!pendingPosition) { y = originY; flow.style.transform = 'translateY(' + (-y) + 'px)'; }
      return {page:originPage,shift:update.shift / height};
    },
    fragment: index => {
      const top = index === originPage ? originY : index * height;
      const parts = window.ReaderScroll ? ReaderScroll.previewParts(top, height) : [{doc:document, root:flow, top:top-flowTop, height}];
      if (parts == null) return null;
      const result = document.createElement('div');
      for (const part of parts) result.appendChild(document.importNode(cloneSlice(part.doc, part.root, part.top, part.height), true));
      return result;
    },
    // Keep an actual DOM element during reflow: authored HTML need not have reader anchors.
    // This transient page-local reference never enters a saved position.
    captureZoom: () => {
      if (window.ReaderScroll) { ReaderScroll.captureZoom(); return; }
      zoomAnchor = elementAt(scrollY);
      if (!zoomAnchor.node) {
        const node = document.elementFromPoint(innerWidth / 2, 12);
        if (node && body.contains(node)) {
          const rect = node.getBoundingClientRect();
          zoomAnchor = {node, offset:(12 - rect.top) / Math.max(1, rect.height)};
        }
      }
    },
    restoreZoom: () => {
      if (window.ReaderScroll) ReaderScroll.restoreZoom();
      else if (zoomAnchor && zoomAnchor.node && zoomAnchor.node.isConnected) {
        const rect = zoomAnchor.node.getBoundingClientRect();
        scrollBy(0, rect.top + zoomAnchor.offset * rect.height - 12);
      }
    },
    finishZoom: () => { zoomAnchor = null; if (window.ReaderScroll) ReaderScroll.endZoom(); },
    reveal: target => { end(); scrollBy(0,target.getBoundingClientRect().top-innerHeight/3); },
    reflow: () => state(), drag: () => {}
  };
})()
