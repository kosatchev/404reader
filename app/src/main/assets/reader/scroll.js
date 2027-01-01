/* Whole-book flow: a viewport-sized chapter window, capped at 64 live frames. */
(function () {
  'use strict';
  const cfg = window.readerScrollConfig, chapters = cfg.chapters;
  const top = document.getElementById('before'), body = document.getElementById('chapters');
  const bottom = document.getElementById('after');
  const heights = chapters.map(c => Math.max(innerHeight, Math.min(100000, c.weight * .18)));
  // Mutable prefix sums: measuring one chapter and locating a viewport are logarithmic.
  const heightSums = new Float64Array(heights.length + 1);
  for (let i = 1; i < heightSums.length; i++) {
    heightSums[i] += heights[i - 1];
    const parent = i + (i & -i);
    if (parent < heightSums.length) heightSums[parent] += heightSums[i];
  }
  const frames = new Map();
  let current = cfg.index, scheduled = false, restoring = true, zoomAnchor = null, fitChapter = null, navigationEpoch = 0;
  let previewing = false, previewPosition = null;
  let previewSource = null, previewAnchor = null, previewFirst = 0;
  const prefix = [0];
  chapters.forEach(c => prefix.push(prefix[prefix.length - 1] + c.weight));
  function sum(end) { let n = 0; for (let i = end; i > 0; i -= i & -i) n += heightSums[i]; return n; }
  function heightChanged(index, height) {
    const delta = height - heights[index]; heights[index] = height;
    for (let i = index + 1; i < heightSums.length; i += i & -i) heightSums[i] += delta;
  }
  function spacer(element, height) {
    const value = height + 'px';
    if (element.style.height !== value) element.style.height = value;
  }
  function spacers() {
    const keys = Array.from(frames.keys());
    spacer(top, sum(Math.min.apply(null, keys)));
    spacer(bottom, sum(chapters.length) - sum(Math.max.apply(null, keys) + 1));
  }
  function active() {
    for (const [i, item] of Array.from(frames).sort((a, b) => a[0] - b[0])) {
      const r = item.box.getBoundingClientRect();
      if (r.bottom > 12 && r.top < innerHeight) return { i, item, local: Math.max(0, 12 - r.top) };
    }
    return null;
  }
  function capture() {
    const a = active();
    if (!a || !a.item.ready || restoring) return null;
    const doc = a.item.frame.contentDocument;
    let node = null;
    for (const e of doc.querySelectorAll('[data-reader-anchor]')) {
      const r = e.getBoundingClientRect();
      if (r.height > 0 && r.bottom > a.local) { node = e; break; }
    }
    const ratio = Math.max(0, Math.min(1, (a.local - 12) / Math.max(1, heights[a.i] - innerHeight)));
    const end = scrollY + innerHeight >= document.documentElement.scrollHeight - 2;
    return { path: chapters[a.i].path, anchor: node ? node.getAttribute('data-reader-anchor') : '',
      text: node ? node.textContent.trim().slice(0, 120) : chapters[a.i].label, line: 0,
      offset: node ? (a.local - node.getBoundingClientRect().top) / Math.max(1, node.getBoundingClientRect().height) : 0,
      ratio, overall: end ? 1 : (prefix[a.i] + ratio * chapters[a.i].weight) / prefix[chapters.length] };
  }
  function restore(position) {
    const i = chapters.findIndex(c => c.path === position.path), item = frames.get(i);
    if (!item || !item.ready) return;
    const doc = item.frame.contentDocument;
    const fragment = position.fragment && (doc.getElementById(position.fragment) || doc.getElementsByName(position.fragment)[0]);
    const anchor = /^[0-9]{1,8}$/.test(position.anchor || '') &&
      doc.querySelector('[data-reader-anchor="' + position.anchor + '"]');
    const node = fragment || anchor;
    const y = node ? node.getBoundingClientRect().top + (fragment ? 0 : (position.offset || 0) * node.getBoundingClientRect().height - 12) :
      (position.ratio || 0) * Math.max(0, heights[i] - innerHeight);
    scrollTo(0, sum(i) + y);
  }
  function measure(i, item) {
    if (!item.ready || !item.frame.contentDocument) return;
    const doc = item.frame.contentDocument;
    const style = item.frame.contentWindow.getComputedStyle(doc.body);
    const bounds = doc.body.getBoundingClientRect();
    let extent = bounds.height;
    for (const element of doc.body.children) extent = Math.max(extent, element.getBoundingClientRect().bottom - bounds.top);
    for (const element of doc.querySelectorAll('img,svg,video,table'))
      extent = Math.max(extent, element.getBoundingClientRect().bottom - bounds.top);
    const height = Math.max(1, Math.ceil(extent +
      (parseFloat(style.marginTop) || 0) + (parseFloat(style.marginBottom) || 0)));
    const delta = height - heights[i];
    if (Math.abs(delta) < 2) return;
    const above = item.box.getBoundingClientRect().bottom <= 12;
    heightChanged(i, height);
    item.box.style.height = height + 'px';
    item.frame.style.height = height + 'px';
    spacers();
    if (above && !restoring && !previewing) scrollBy(0, delta);
    dispatchEvent(new Event('reader-layout'));
    if (previewing) dispatchEvent(new Event('reader-preview-ready'));
    else if (!scheduled) { scheduled = true; requestAnimationFrame(update); }
  }
  function windowAt(index, end = scrollY + innerHeight * 2) {
    const oldY = scrollY;
    const lo = Math.max(0, index - 1);
    let hi = Math.min(chapters.length - 1, index + 1);
    while (hi + 1 < chapters.length && hi - lo + 1 < 64 && sum(hi + 1) < end) hi++;
    for (const [i, item] of frames) if (i < lo || i > hi) {
      if (item.observer) item.observer.disconnect();
      item.frame.src = 'about:blank'; item.box.remove(); frames.delete(i);
    }
    for (let i = lo; i <= hi; i++) if (!frames.has(i)) {
      const box = document.createElement('section'), frame = document.createElement('iframe');
      box.style.height = heights[i] + 'px';
      frame.style.height = heights[i] + 'px';
      frame.title = chapters[i].label;
      // Keep chapter links in the outer reader, with independent chapter styles.
      frame.setAttribute('sandbox', 'allow-same-origin allow-scripts');
      frame.setAttribute('scrolling', 'auto');
      box.appendChild(frame);
      const item = { box, frame, ready: false, observer: null };
      const next = Array.from(frames).filter(pair => pair[0] > i).sort((a, b) => a[0] - b[0])[0];
      body.insertBefore(box, next ? next[1].box : null);
      frames.set(i, item);
      frame.onload = function () {
        if (frames.get(i) !== item || frame.getAttribute('src') === 'about:blank') return;
        const doc = frame.contentDocument;
        if (!doc || !doc.body || doc.URL === 'about:blank') return;
        item.ready = true;
        const style = doc.createElement('style');
        style.textContent = (cfg.frameCss || '') + 'html{overflow-y:hidden!important;min-height:0!important;height:auto!important}body{display:flow-root!important;min-height:0!important;height:auto!important}body *{min-height:0!important}section,article{height:auto!important;break-before:auto!important;break-after:auto!important}';
        // In quirks mode an auto-height body can fill the iframe even after its content shrinks.
        if (doc.compatMode === 'BackCompat') style.textContent += 'body{height:max-content!important}';
        // Viewport-relative chapter styles must use the reader viewport, not the growing iframe.
        const viewportRules = [];
        function rules(list) {
          for (const rule of list) {
            if (rule.style) for (const name of Array.from(rule.style)) {
              const value = rule.style.getPropertyValue(name);
              if (/[-.\d]+(?:[dsl])?vh\b/.test(value)) viewportRules.push({ style: rule.style, name, value,
                priority: rule.style.getPropertyPriority(name) });
            }
            try { if (rule.cssRules) rules(rule.cssRules); if (rule.styleSheet) rules(rule.styleSheet.cssRules); } catch (_) {}
          }
        }
        for (const sheet of doc.styleSheets) { try { rules(sheet.cssRules); } catch (_) {} }
        for (const element of doc.querySelectorAll('[style]')) {
          rules([{ style: element.style }]);
        }
        item.viewport = () => {
          for (const rule of viewportRules) rule.style.setProperty(rule.name,
            rule.value.replace(/([-\d.]+)(?:[dsl])?vh\b/g, (_, n) => (Number(n) * innerHeight / 100) + 'px'), rule.priority);
        };
        item.viewport();
        doc.head.appendChild(style);
        if (fitChapter) fitChapter(doc, frame.contentWindow);
        measure(i, item);
        item.observer = new ResizeObserver(() => {
          measure(i, item);
          if (zoomAnchor) restore(zoomAnchor);
        });
        item.observer.observe(doc.body);
        doc.addEventListener('click', function (event) {
          const a = event.target.closest('a[href]');
          if (a) { event.preventDefault(); window.location.href = a.href; }
        });
        if (i === cfg.index && restoring) {
          restoring = false;
          restore(cfg.position);
          const epoch = navigationEpoch;
          requestAnimationFrame(() => {
            if (epoch === navigationEpoch && frames.get(i) === item && !previewing) restore(cfg.position);
          });
        }
        if (previewing) dispatchEvent(new Event('reader-preview-ready'));
      };
      frame.src = chapters[i].url;
    }
    spacers();
    if (!restoring && !previewing) scrollTo(0, oldY);
  }
  function update() {
    scheduled = false;
    if (restoring || previewing) return;
    const a = active();
    let index = a ? a.i : 0;
    if (!a) index = indexAt(scrollY + 12).index;
    current = index; windowAt(index);
  }
  function indexAt(y) {
    let index = 0, start = 0, bit = 1;
    while (bit * 2 < heightSums.length) bit *= 2;
    for (; bit; bit >>>= 1) {
      const next = index + bit;
      if (next < heights.length && start + heightSums[next] <= y) {
        start += heightSums[next]; index = next;
      }
    }
    return {index, start};
  }
  function captureAt(y) {
    const {index, start} = indexAt(y), item = frames.get(index);
    if (!item || !item.ready) return null;
    const doc = item.frame.contentDocument, local = y - start + 12;
    let node = null;
    for (const e of doc.querySelectorAll('[data-reader-anchor]')) if (e.getBoundingClientRect().bottom > local) { node = e; break; }
    const ratio = Math.max(0, Math.min(1, (y - start) / Math.max(1, heights[index] - innerHeight)));
    return {path:chapters[index].path, anchor:node ? node.getAttribute('data-reader-anchor') : '',
      offset:node ? (local - node.getBoundingClientRect().top) / Math.max(1,node.getBoundingClientRect().height) : 0,
      text:node ? node.textContent.trim().slice(0,120) : chapters[index].label, ratio,
      overall:(prefix[index] + ratio * chapters[index].weight) / prefix[chapters.length]};
  }
  window.ReaderScroll = {
    extent: () => sum(chapters.length),
    captureAt,
    beginPreview: () => {
      previewPosition = capture();
      const at = indexAt(scrollY); previewSource = {index:at.index,local:scrollY-at.start};
      previewAnchor = null; previewing = true;
    },
    endPreview: position => { previewing = false; previewPosition = null; previewSource = previewAnchor = null; if (position) ReaderScroll.go(position); },
    previewWindow: (first, end) => {
      if (!previewing) return;
      const at = indexAt(first); previewAnchor = {index:at.index,local:first-at.start}; previewFirst = first;
      windowAt(at.index, end);
    },
    previewRebase: () => {
      const first = previewAnchor ? sum(previewAnchor.index) + previewAnchor.local : previewFirst;
      const shift = first - previewFirst; previewFirst = first;
      return {origin:previewSource ? sum(previewSource.index) + previewSource.local : scrollY,shift};
    },
    previewParts: (first, size) => {
      const parts = [], end = first + size;
      let {index, start} = indexAt(first);
      while (index < chapters.length && start < end && parts.length < 64) {
        const item = frames.get(index);
        if (!item || !item.ready) return null;
        const top = Math.max(0, first - start), height = Math.min(heights[index] - top, end - start - top);
        parts.push({doc:item.frame.contentDocument,root:item.frame.contentDocument.body,top,height});
        start += heights[index++];
      }
      return parts;
    },
    configureFit: fit => {
      fitChapter = fit;
      for (const item of frames.values()) if (item.ready) fit(item.frame.contentDocument, item.frame.contentWindow);
    },
    go: position => {
      const index = chapters.findIndex(c => c.path === position.path);
      if (index < 0) return;
      navigationEpoch++;
      dispatchEvent(new Event('reader-navigation'));
      zoomAnchor = null;
      cfg.index = current = index; cfg.position = position; restoring = true;
      windowAt(index);
      scrollTo(0, sum(index));
      if (frames.get(index).ready) { restoring = false; restore(position); }
    },
    findDocument: path => {
      const index = chapters.findIndex(c => c.path === path), item = frames.get(index);
      return !restoring && item && item.ready ? item.frame.contentDocument : null;
    },
    revealFind: (path, y) => {
      const index = chapters.findIndex(c => c.path === path);
      if (index >= 0) { navigationEpoch++; scrollTo(0, sum(index) + y - innerHeight / 3); }
    },
    capture: () => JSON.stringify(previewing ? previewPosition : capture()),
    captureZoom: () => { zoomAnchor = capture(); },
    restoreZoom: () => { if (zoomAnchor) restore(zoomAnchor); },
    endZoom: () => { zoomAnchor = null; },
    protectAt: (x, y) => {
      for (const item of frames.values()) {
        const r = item.box.getBoundingClientRect();
        if (!item.ready || y < r.top || y >= r.bottom) continue;
        if (item.frame.contentDocument.documentElement.scrollWidth > item.frame.clientWidth + 2) return true;
        let e = item.frame.contentDocument.elementFromPoint(x, y - r.top);
        while (e && e !== item.frame.contentDocument.body) {
          const style = item.frame.contentWindow.getComputedStyle(e);
          if (e.matches('pre,.md-code,.md-table,video,audio,input,textarea') ||
              e.scrollWidth > e.clientWidth + 2 && /auto|scroll/.test(style.overflowX)) return true;
          e = e.parentElement;
        }
      }
      return false;
    },
    codeAt: (x, y) => {
      for (const item of frames.values()) {
        const r = item.box.getBoundingClientRect();
        if (!item.ready || y < r.top || y >= r.bottom) continue;
        const win = item.frame.contentWindow;
        return !!(win.ReaderMd && win.ReaderMd.codeAt(x, y - r.top));
      }
      return false;
    }
  };
  addEventListener('resize', () => { for (const [i,item] of frames) if (item.ready) { item.viewport(); measure(i,item); } });
  addEventListener('touchstart', () => { zoomAnchor = null; }, { passive: true });
  addEventListener('scroll', () => { if (!scheduled) { scheduled = true; requestAnimationFrame(update); } }, { passive: true });
  windowAt(current);
  scrollTo(0, sum(current));
})();
