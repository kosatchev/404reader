/* Reflowed chapter pages. One live DOM, event-driven layout and paragraph anchors. */
(function () {
  'use strict';
  if (window.ReaderPages) return ReaderPages.state();
  const root = document.documentElement, body = document.body;
  const css = document.createElement('style');
  css.textContent = 'html,body{overflow:hidden!important;height:100%!important;min-height:0!important;max-width:100%!important}' +
    'body{margin:0!important;padding:0!important;box-sizing:border-box!important}#reader-page-flow{position:absolute!important;box-sizing:content-box!important;column-fill:auto!important;column-rule:0!important}' +
    '#reader-page-flow img,#reader-page-flow svg{max-height:var(--reader-page-height)!important;object-fit:contain}' +
    '#reader-page-flow pre,.reader-page-table{max-height:var(--reader-page-height);overflow:auto;break-inside:avoid}' +
    '#reader-page-flow h1,#reader-page-flow h2,#reader-page-flow h3{break-after:avoid}' +
    '#reader-page-flow p{orphans:2;widows:2}';
  const bodyStyle = getComputedStyle(body);
  const baseMargin = Math.max(0, Math.min(48, (parseFloat(bodyStyle.marginLeft) || 0) + (parseFloat(bodyStyle.paddingLeft) || 0)));
  let margin = baseMargin;
  for (const element of [root, body]) {
    for (const [key, value] of [['height','100%'],['min-height','0'],['margin','0'],['padding','0'],['overflow','hidden'],['box-sizing','border-box']]) element.style.setProperty(key,value,'important');
  }
  const flow = document.createElement('div'); flow.id = 'reader-page-flow';
  while (body.firstChild) flow.appendChild(body.firstChild);
  const viewport = document.createElement('div'); viewport.id = 'reader-page-viewport';
  viewport.style.cssText = 'position:fixed;inset:0;overflow:hidden;transform-origin:0 0';
  viewport.appendChild(flow); body.appendChild(viewport); document.head.appendChild(css); window.scrollTo(0, 0);
  flow.querySelectorAll('table').forEach(table => {
    if (table.parentElement.closest('.reader-page-table')) return;
    const wrapper = document.createElement('div'); wrapper.className = 'reader-page-table';
    table.parentNode.insertBefore(wrapper, table); wrapper.appendChild(table);
  });
  let width = innerWidth, height = innerHeight, page = 0, count = 1, pending = false, zoomAnchor = null;
  let lastPosition = null, disposed = false, applyingLayout = false;
  if (!flow.querySelector('[data-reader-anchor]')) flow.querySelectorAll('p,li,h1,h2,h3,h4,h5,h6,pre,blockquote,img').forEach((e, i) => e.setAttribute('data-reader-anchor', i));
  const anchors = flow.querySelectorAll('[data-reader-anchor]');
  function state() { return { page, count, ratio: count > 1 ? page / (count - 1) : 1 }; }
  function paint(offset) { flow.style.transform = 'translateX(' + (-page * width + (offset || 0)) + 'px)'; dispatchEvent(new CustomEvent('reader-page',{detail:{layout:applyingLayout}})); }
  function notify() { if (window.ReaderPages && ReaderPages.onState) ReaderPages.onState(); }
  function go(value, restoring) { if (!restoring) zoomAnchor = null; page = Math.max(0, Math.min(count - 1, Math.round(value))); paint(0); lastPosition = capture(); notify(); return state(); }
  function nodePosition(element, fraction) {
    const walker = document.createTreeWalker(element, NodeFilter.SHOW_TEXT), nodes = [];
    let node, length = 0;
    while ((node = walker.nextNode())) { nodes.push(node); length += node.length; }
    let left = Math.min(Math.max(0, length - 1), Math.round(Math.max(0, Math.min(1, fraction || 0)) * length));
    for (const text of nodes) {
      if (left < text.length) { const range = document.createRange(); range.setStart(text, left); range.setEnd(text, Math.min(text.length, left + 1)); return range.getBoundingClientRect(); }
      left -= text.length;
    }
    return element.getBoundingClientRect();
  }
  function capture() {
    let element = null;
    for (const candidate of anchors) {
      if (Array.from(candidate.getClientRects()).some(r => r.height > 0 && r.right > margin && r.left < width - margin && r.bottom > margin)) { element = candidate; break; }
    }
    let offset = 0;
    if (element) {
      const walker = document.createTreeWalker(element, NodeFilter.SHOW_TEXT);
      let text, before = 0;
      while ((text = walker.nextNode())) {
        const whole = document.createRange(); whole.selectNodeContents(text);
        if (text.length && Array.from(whole.getClientRects()).some(r => r.width > 0 && r.right > margin && r.left < width - margin)) {
          let lo = 0, hi = text.length;
          while (lo < hi) {
            const mid = (lo + hi) >> 1, range = document.createRange();
            range.setStart(text, mid); range.setEnd(text, Math.min(text.length, mid + 1));
            const rect = range.getBoundingClientRect();
            if (rect.right <= margin) lo = mid + 1; else hi = mid;
          }
          offset = (before + lo) / Math.max(1, element.textContent.length); break;
        }
        before += text.length;
      }
    }
    return { anchor: element ? element.getAttribute('data-reader-anchor') : '', offset,
      text: element ? element.textContent.slice(Math.round(offset * element.textContent.length)).trim().slice(0, 120) : document.title,
      ratio: count > 1 ? page / (count - 1) : 1 };
  }
  function restore(position) {
    if (!position) return go(page);
    const element = position.fragment && (document.getElementById(position.fragment) || document.getElementsByName(position.fragment)[0]) ||
      (/^[0-9]{1,8}$/.test(position.anchor || '') && flow.querySelector('[data-reader-anchor="' + position.anchor + '"]'));
    if (element) { const rect = nodePosition(element, position.fragment ? 0 : position.offset); return go(Math.floor((rect.left + page * width - margin + 1) / width), true); }
    return go((position.ratio || 0) * (count - 1), true);
  }
  function layout(position) {
    if (disposed || innerWidth < 32 || innerHeight < 32) return state();
    const finish = window.ReaderPages && ReaderPages.beforeLayout ? ReaderPages.beforeLayout() : function () {};
    const previous = applyingLayout; applyingLayout = true;
    try {
      width = Math.max(1, innerWidth); height = Math.max(1, innerHeight);
      margin = Math.min(baseMargin, width / 8, height / 8);
      flow.style.left = margin + 'px'; flow.style.top = margin + 'px';
      flow.style.width = Math.max(1, width - 2 * margin) + 'px';
      flow.style.height = Math.max(1, height - 2 * margin) + 'px';
      flow.style.columnWidth = Math.max(1, width - 2 * margin) + 'px';
      flow.style.columnGap = (2 * margin) + 'px';
      flow.style.setProperty('--reader-page-height', Math.max(1, height - 2 * margin) + 'px');
      count = Math.max(1, Math.ceil((flow.scrollWidth + 2 * margin - 1) / width));
      const result = restore(position || lastPosition);
      dispatchEvent(new Event('reader-reflow'));
      return result;
    } finally { applyingLayout = previous; finish(); }
  }
  function schedule() {
    if (pending || disposed) return;
    pending = true; requestAnimationFrame(function () { pending = false; layout(zoomAnchor || lastPosition); });
  }
  const observer = new ResizeObserver(schedule); observer.observe(root);
  const mutations = new MutationObserver(schedule); mutations.observe(flow, {childList:true,subtree:true,characterData:true});
  if (document.fonts) document.fonts.ready.then(schedule);
  flow.addEventListener('load', schedule, true);
  window.addEventListener('resize', schedule);
  flow.addEventListener('click', function (event) {
    if (event.defaultPrevented) return;
    const link = event.target.closest && event.target.closest('a[href^="#"]');
    if (!link || link.matches('a[role="doc-noteref"],a[rel="footnote"],a.note,a.noteref,a[data-reader-note]') || /noteref/.test(link.getAttribute("epub:type") || "")) return;
    let id; try { id = decodeURIComponent(link.hash.slice(1)); } catch (_) { return; }
    const target = document.getElementById(id) || document.getElementsByName(id)[0];
    if (target) { event.preventDefault(); reveal(target); }
  });
  function reveal(target, prepared) {
    let element = target.nodeType ? target : target.startContainer;
    if (element && element.nodeType !== Node.ELEMENT_NODE) element = element.parentElement;
    // Search prepares nested scrollports itself. The pager owns the outer viewport.
    for (let parent = prepared ? null : element; parent && parent !== flow; parent = parent.parentElement) {
      const style = getComputedStyle(parent), bounds = parent.getBoundingClientRect(), rect = target.getBoundingClientRect();
      if (/auto|scroll/.test(style.overflowY) && parent.scrollHeight > parent.clientHeight + 2)
        parent.scrollTop += rect.top - bounds.top - parent.clientHeight / 3;
      if (/auto|scroll/.test(style.overflowX) && parent.scrollWidth > parent.clientWidth + 2)
        parent.scrollLeft += rect.left - bounds.left - parent.clientWidth / 3;
    }
    const rect = target.getClientRects()[0] || target.getBoundingClientRect();
    return go(Math.floor((rect.left + page * width - margin + 1) / width));
  }
  window.ReaderPages = { state, go, capture, restore, reveal,
    drag: paint, reflow: function () { return layout(zoomAnchor || lastPosition); },
    captureZoom: function () { zoomAnchor = window.ReaderPages.capture(); },
    restoreZoom: function () { layout(zoomAnchor || lastPosition); },
    finishZoom: function () { zoomAnchor = null; },
    dispose: function () { disposed = true; observer.disconnect(); mutations.disconnect(); window.removeEventListener('resize', schedule); }
  };
  layout(null); return state();
})()
