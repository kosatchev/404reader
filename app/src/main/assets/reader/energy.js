(function () {
  'use strict';
  if (window.ReaderEnergy) return;
  const token = '__READER_ENERGY_TOKEN__';
  const docs = new Map(), pictures = new Map(), pausedAnimations = new Set(), pausedSvg = new Set();
  const videos = new WeakSet(), motion = new Map(), knownMotion = new WeakMap();
  function images(values) {
    let changed = false;
    for (const url of Object.keys(values)) {
      const kind = values[url];
      if (kind !== 0 && kind !== 1 && kind !== 2 || url.length > 8192) continue;
      if (motion.get(url) !== kind) { motion.set(url, kind); changed = true; }
      while (motion.size > 256) motion.delete(motion.keys().next().value);
    }
    if (changed) schedule();
  }
  function motionKind(img, resource) {
    if (resource === img.src) {
      const inline = img.getAttribute('data-reader-motion');
      if (inline === '1' || inline === '2') return Number(inline);
    }
    const key = resource.startsWith('data:') ? resource : resource.split('#')[0];
    const kind = motion.get(key), previous = knownMotion.get(img);
    if (kind !== undefined) { knownMotion.set(img, { resource, kind }); return kind; }
    return previous && previous.resource === resource ? previous.kind : 0;
  }
  function restore(img, item) {
    item.hidden = false;
    if (item.original === null) img.removeAttribute('src'); else img.setAttribute('src', item.original);
    if (item.srcset !== null) img.setAttribute('srcset', item.srcset);
    for (const [source, value] of item.sources) source.setAttribute('srcset', value);
  }
  function forget(img, item) {
    pixels -= item.pixels; posterChars -= item.chars;
    if (item.pixels) posterCount--;
    pictures.delete(img);
  }
  const MAX_POSTERS = 8, MAX_PIXELS = 1500000, FRAME_PIXELS = 250000, MAX_POSTER_CHARS = 8000000;
  let timer = 0, sent = null, busy = false, pixels = 0, posterChars = 0, posterCount = 0, checks = 0, liveDocs = new Set();
  let port = null;
  function connect(event) {
    if (event.data !== token || event.ports.length !== 1) return;
    window.removeEventListener('message', connect);
    port = event.ports[0];
    if (sent !== null) port.postMessage(sent ? 'idle' : 'busy');
  }
  window.addEventListener('message', connect);
  function signal(idle) {
    if (sent === idle) return;
    sent = idle;
    if (port) port.postMessage(idle ? 'idle' : 'busy');
  }
  function schedule() {
    signal(false);
    clearTimeout(timer);
    timer = setTimeout(check, 200);
  }
  function visible(element, offset, allowed) {
    if (!allowed || element.ownerDocument.defaultView.getComputedStyle(element).visibility !== 'visible') return false;
    const r = element.getBoundingClientRect();
    return r.width > 0 && r.height > 0 && r.bottom + offset > 0 &&
      r.top + offset < innerHeight && r.right > 0 && r.left < innerWidth;
  }
  function placeholder(img) {
    const width = Math.max(1, img.naturalWidth), height = Math.max(1, img.naturalHeight);
    return 'data:image/svg+xml,' + encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" width="' +
      width + '" height="' + height + '"/>');
  }
  function trim() {
    for (const [img, item] of pictures) {
      if (!img.isConnected || !liveDocs.has(img.ownerDocument)) {
        forget(img, item);
      }
    }
    for (const [img, item] of pictures) {
      if (posterCount <= MAX_POSTERS && pixels <= MAX_PIXELS && posterChars <= MAX_POSTER_CHARS) break;
      if (item.pixels) {
        pixels -= item.pixels; posterChars -= item.chars; posterCount--; item.pixels = 0; item.chars = 0; item.poster = item.blank;
        if (item.hidden) img.src = item.blank;
      }
    }
  }
  function image(img, offset, allowed) {
    let item = pictures.get(img);
    const src = item && item.hidden ? item.resource : img.currentSrc || img.src;
    const kind = motionKind(img, src);
    if (kind === 1) {
      if (item) { if (item.hidden) restore(img, item); forget(img, item); }
      return;
    }
    if (!item && kind !== 2 && !/\.(gif|apng|png|webp|avif|svg)(?:[?#]|$)|^data:image\/(gif|apng|png|webp|avif|svg\+xml)/i.test(src)) return;
    const shown = visible(img, offset, allowed);
    if (!item) {
      // A pending resource keeps the page awake until its load/error event.
      if (!img.complete || !img.naturalWidth) { if (!img.complete) busy = true; return; }
      item = { resource: src, original: img.getAttribute('src'), srcset: img.getAttribute('srcset'), hidden: false,
        blank: placeholder(img), poster: '', pixels: 0, chars: 0, sources: [] };
      const picture = img.closest('picture');
      if (picture) for (const source of picture.querySelectorAll('source[srcset]'))
        item.sources.push([source, source.getAttribute('srcset')]);
      pictures.set(img, item);
    }
    if (!shown && !item.hidden) {
      if (!item.poster && posterCount < MAX_POSTERS && pixels < MAX_PIXELS && posterChars < MAX_POSTER_CHARS) {
        const budget = Math.min(FRAME_PIXELS, MAX_PIXELS - pixels);
        const ratio = Math.min(1, Math.sqrt(budget / (img.naturalWidth * img.naturalHeight)));
        const canvas = img.ownerDocument.createElement('canvas');
        canvas.width = Math.max(1, Math.floor(img.naturalWidth * ratio));
        canvas.height = Math.max(1, Math.floor(img.naturalHeight * ratio));
        if (canvas.width * canvas.height > budget) {
          if (canvas.width >= canvas.height) canvas.width = Math.max(1, Math.floor(budget / canvas.height));
          else canvas.height = Math.max(1, Math.floor(budget / canvas.width));
        }
        try {
          canvas.getContext('2d').drawImage(img, 0, 0, canvas.width, canvas.height);
          // Preserve intrinsic dimensions; a smaller preview must not reflow the book.
          const png = canvas.toDataURL('image/png');
          item.poster = 'data:image/svg+xml,' + encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" width="' +
            img.naturalWidth + '" height="' + img.naturalHeight + '" viewBox="0 0 ' + canvas.width + ' ' + canvas.height +
            '"><image width="' + canvas.width + '" height="' + canvas.height + '" href="' + png + '"/></svg>');
          item.pixels = canvas.width * canvas.height; pixels += item.pixels; posterCount++;
          item.chars = item.poster.length; posterChars += item.chars;
        } catch (_) { item.poster = item.blank; }
        canvas.width = canvas.height = 0;
      }
      if (!item.poster) item.poster = item.blank;
      item.hidden = true;
      img.removeAttribute('srcset');
      for (const [source] of item.sources) source.removeAttribute('srcset');
      img.src = item.poster || item.blank;
    } else if (shown && item.hidden) {
      restore(img, item);
    }
    if (shown) busy = true;
  }
  function watch(doc, win) {
    if (docs.has(doc)) return;
    const observer = new win.MutationObserver(schedule);
    observer.observe(doc.documentElement, { childList: true, subtree: true, attributes: true, characterData: true });
    const events = ['load', 'error', 'play', 'pause', 'ended', 'animationstart', 'animationend', 'transitionend', 'click', 'input', 'beginEvent', 'endEvent'];
    for (const event of events) doc.addEventListener(event, schedule, true);
    win.addEventListener('scroll', schedule, true); win.addEventListener('resize', schedule);
    if (doc.fonts) { doc.fonts.addEventListener('loading', schedule); doc.fonts.addEventListener('loadingdone', schedule); }
    docs.set(doc, () => {
      observer.disconnect();
      for (const event of events) doc.removeEventListener(event, schedule, true);
      win.removeEventListener('scroll', schedule, true); win.removeEventListener('resize', schedule);
      if (doc.fonts) { doc.fonts.removeEventListener('loading', schedule); doc.fonts.removeEventListener('loadingdone', schedule); }
    });
  }
  function inspect(doc, offset, allowed) {
    liveDocs.add(doc);
    const win = doc.defaultView;
    watch(doc, win);
    if (doc.readyState !== 'complete' || doc.fonts && doc.fonts.status === 'loading') busy = true;
    if (win.ReaderMd) {
      const state = win.ReaderMd.stats();
      if (state.working || state.queued) busy = true;
    }
    for (const img of doc.images) {
      if (!img.complete) busy = true;
      image(img, offset, allowed);
    }
    for (const video of doc.querySelectorAll('video')) {
      if (!visible(video, offset, allowed)) {
        if (!video.paused && !video.ended) { videos.add(video); video.pause(); }
      } else {
        if (videos.has(video)) { videos.delete(video); video.play().catch(() => {}); }
        if (!video.paused && !video.ended) busy = true;
      }
    }
    // Explicitly playing audio remains active while the reading document is visible.
    for (const audio of doc.querySelectorAll('audio')) if (!audio.paused && !audio.ended) busy = true;
    if (doc.getAnimations) for (const animation of doc.getAnimations()) {
      const target = animation.effect && animation.effect.target;
      if (!target) continue;
      if (!visible(target, offset, allowed)) {
        if (animation.playState === 'running') { animation.pause(); pausedAnimations.add(animation); }
      } else {
        if (pausedAnimations.delete(animation)) animation.play();
        if (animation.playState === 'running') busy = true;
      }
    }
    for (const svg of doc.querySelectorAll('svg')) if (svg.querySelector('animate,animateTransform,animateMotion,set')) {
      if (!visible(svg, offset, allowed)) {
        if (!svg.animationsPaused()) { svg.pauseAnimations(); pausedSvg.add(svg); }
      } else {
        if (pausedSvg.delete(svg)) svg.unpauseAnimations();
        if (!svg.animationsPaused()) for (const animation of svg.querySelectorAll('animate,animateTransform,animateMotion,set')) {
          try {
            const start = animation.getStartTime(), duration = animation.getSimpleDuration();
            const repeats = animation.getAttribute('repeatCount');
            if (repeats === 'indefinite' || svg.getCurrentTime() < start + duration * (Number(repeats) || 1)) busy = true;
          } catch (_) { /* No current SMIL interval. A beginEvent will wake the page. */ }
        }
      }
    }
    for (const frame of doc.querySelectorAll('iframe')) {
      try {
        const child = frame.contentDocument;
        if (!child || child.URL === 'about:blank' && frame.getAttribute('src') !== 'about:blank') { busy = true; continue; }
        inspect(child, offset + frame.getBoundingClientRect().top, visible(frame, offset, allowed));
      } catch (_) { busy = true; }
    }
  }
  function check() {
    clearTimeout(timer); timer = 0; checks++; busy = false; liveDocs = new Set();
    inspect(document, 0, true);
    for (const [doc, dispose] of docs) if (!liveDocs.has(doc)) { dispose(); docs.delete(doc); }
    for (const animation of pausedAnimations) if (!animation.effect || !animation.effect.target || !animation.effect.target.isConnected || !liveDocs.has(animation.effect.target.ownerDocument)) pausedAnimations.delete(animation);
    for (const svg of pausedSvg) if (!svg.isConnected || !liveDocs.has(svg.ownerDocument)) pausedSvg.delete(svg);
    trim();
    signal(!busy);
  }
  window.ReaderEnergy = { check, images, wake: () => { sent = null; schedule(); },
    stats: () => ({ idle: sent === true, documents: docs.size, posters: posterCount,
      posterPixels: pixels, posterChars, knownImages: motion.size, pausedAnimations: pausedAnimations.size, pausedSvg: pausedSvg.size, checks }) };
  schedule();
})();
