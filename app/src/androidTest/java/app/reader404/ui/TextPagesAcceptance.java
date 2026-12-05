package app.reader404.ui;

import app.reader404.AcceptanceRunner;

/** Real WebView layout: page boundaries, paragraph reflow, search and all text engines. */
public final class TextPagesAcceptance {
  public static void run(AcceptanceRunner r) throws Exception {
    r.ui(() -> r.a.prefs.edit().putBoolean("book_scroll", false).putBoolean("book_paged", true).apply());
    r.bookOpen("reader.txt");
    r.jsTrue("!!window.ReaderPages && ReaderPages.state().count>2");
    BookReaderSession reader = (BookReaderSession) r.a.readerSession;
    r.step("Text pages have finite boundaries and share one live document", () -> {
      r.js("window.pageMarker='retained';ReaderPages.go(2);true");
      r.jsTrue("ReaderPages.state().page===2 && document.documentElement.scrollHeight<=innerHeight+2");
      r.ui(() -> reader.getTextPages().refresh());
      r.until(() -> r.state(() -> reader.getTextPages().getPage()==2));
      r.check(r.state(() -> reader.positionLabel().contains("3")), "actual screen number");
      r.js("ReaderPages.go(-100);true");
      r.jsTrue("ReaderPages.state().page===0 && window.pageMarker==='retained'");
      r.js("ReaderPages.go(1000000);true");
      r.jsTrue("ReaderPages.state().page===ReaderPages.state().count-1");
    });
    r.step("Text pages keep the saved text position visible through font changes", () -> {
      r.js("ReaderPages.go(2);window.pageAnchor=ReaderPages.capture();true");
      int target = r.state(() -> reader.view.getSettings().getTextZoom()==175) ? 125 : 175;
      r.ui(() -> reader.textZoom.animateTo(target));
      r.until(() -> r.state(() -> reader.view.getSettings().getTextZoom()==target));
      r.jsTrue("(function(){var e=document.querySelector('[data-reader-anchor=\"'+pageAnchor.anchor+'\"]');var t=document.createTreeWalker(e,NodeFilter.SHOW_TEXT).nextNode();var i=Math.min(t.length-1,Math.round(pageAnchor.offset*e.textContent.length));var range=document.createRange();range.setStart(t,i);range.setEnd(t,i+1);var b=range.getBoundingClientRect();return b.left>=-1&&b.right<=innerWidth+1&&b.top>=-1&&b.bottom<=innerHeight+1})()");
      r.jsTrue("document.documentElement.scrollHeight<=innerHeight+2");
    });
    r.step("Horizontal text pages follow the finger while vertical gestures keep the page", () -> {
      r.js("ReaderPages.go(0);true");
      r.ui(() -> { r.a.bookmarks.mode(false); reader.getTextPages().refresh(); });
      r.until(() -> r.state(() -> reader.getTextPages().getPage()==0));
      float[] size = new float[2];
      r.ui(() -> { size[0]=reader.view.getWidth(); size[1]=reader.view.getHeight(); });
      long down = android.os.SystemClock.uptimeMillis();
      touch(r, reader, down, down, 0, size[0]*.8f, size[1]*.5f);
      r.jsTrue("true");
      touch(r, reader, down, down+16, 2, size[0]*.65f, size[1]*.5f);
      r.jsTrue("ReaderPages.state().page===0 && document.getElementById('reader-page-flow').getBoundingClientRect().left<0");
      // Android drops stale velocity samples; model a real 60 Hz gesture.
      touch(r, reader, down, down+32, 2, size[0]*.6f, size[1]*.5f);
      touch(r, reader, down, down+48, 2, size[0]*.55f, size[1]*.5f);
      touch(r, reader, down, down+64, 2, size[0]*.48f, size[1]*.5f);
      touch(r, reader, down, down+80, 2, size[0]*.4f, size[1]*.5f);
      touch(r, reader, down, down+96, 1, size[0]*.4f, size[1]*.5f);
      r.until(() -> r.state(() -> !reader.getTextPages().getSettling()));
      r.check("1".equals(r.js("ReaderPages.state().page")), "swipe result: " + r.js("JSON.stringify({state:ReaderPages.state(),position:ReaderPages.capture()})"));
      long vertical = android.os.SystemClock.uptimeMillis();
      touch(r, reader, vertical, vertical, 0, size[0]*.5f, size[1]*.75f);
      r.jsTrue("true");
      touch(r, reader, vertical, vertical+200, 2, size[0]*.52f, size[1]*.25f);
      touch(r, reader, vertical, vertical+400, 1, size[0]*.52f, size[1]*.25f);
      r.until(() -> r.state(() -> !reader.getTextPages().getSettling()));
      r.jsTrue("ReaderPages.state().page===1");
    });
    r.step("Text thumbnails use shared columns and keep a bounded window", () -> {
      r.js("ReaderPages.go(10);true");
      r.ui(() -> reader.getTextPages().refresh());
      r.until(() -> r.state(() -> reader.getTextPages().getPage()==10));
      r.ui(() -> ReaderToolEntry.find(reader.tools(), app.reader404.R.string.zoom_thumbnails).activate());
      String label = r.a.getString(app.reader404.R.string.zoom_thumbnail_columns, 4);
      r.until(() -> r.accessibleBounds(label) != null);
      android.graphics.Rect row = r.accessibleBounds(label);
      // A selected radio row may omit ACTION_CLICK in the platform accessibility bridge.
      long time = android.os.SystemClock.uptimeMillis();
      android.view.MotionEvent press = android.view.MotionEvent.obtain(time,time,0,row.exactCenterX(),row.exactCenterY(),0);
      android.view.MotionEvent release = android.view.MotionEvent.obtain(time,time+50,1,row.exactCenterX(),row.exactCenterY(),0);
      try { r.sendPointerSync(press); r.sendPointerSync(release); } finally { press.recycle(); release.recycle(); }
      r.jsTrue("ReaderPages.state().overview && ReaderPages.state().columns===4");
      r.jsTrue("document.querySelectorAll('[data-reader-page]').length>0 && document.querySelectorAll('[data-reader-page]').length<=40");
      r.jsTrue("Array.from(document.querySelectorAll('[data-reader-page]')).some(e=>e.textContent.trim().length>20)");
      r.js("document.querySelector('[data-reader-page=\"11\"]').click();true");
      r.jsTrue("!ReaderPages.state().overview && ReaderPages.state().page===11");
      r.until(() -> r.state(() -> !reader.getTextPages().getOverview() && reader.getTextPages().getPage()==11));
      r.ui(() -> r.check(app.reader404.reader.PageLayouts.INSTANCE.initialColumns(r.a.prefs)==4, "shared thumbnail columns"));
    });
    r.step("Paged search highlights later screens and ignores thumbnail labels", () -> {
      r.search("Длинный", false);
      r.until(() -> r.state(() -> r.a.searchTotal > 100));
      r.ui(() -> r.a.dismissKeyboard());
      r.js("ReaderPages.go(4);true");
      r.jsTrue("(function(){var c=document.documentElement.querySelector(':scope>canvas[aria-hidden=\"true\"]');return c&&c.getContext('2d').getImageData(0,0,c.width,c.height).data.some((v,i)=>i%4===3&&v>0)})()");
      String chapterMatches = r.js("ReaderTextFind.query('Длинный','#8B5E3C').total");
      r.js("ReaderPages.thumbnails(4,false);true");
      r.js("ReaderTextFind.query('Длинный','#8B5E3C');true");
      r.jsTrue("!ReaderPages.state().overview");
      r.check(chapterMatches.equals(r.js("ReaderTextFind.query('Длинный','#8B5E3C').total")), "preview fragments do not duplicate chapter matches");
      r.ui(() -> r.a.closeSearch());
      r.until(() -> r.state(() -> {
        var insets = androidx.core.view.ViewCompat.getRootWindowInsets(r.a.root);
        return insets == null || !insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime());
      }));
    });
    r.step("Bookmarks do not change the adjacent text page command", () -> {
      r.js("ReaderPages.go(0);true");
      r.ui(() -> { r.a.bookmarks.mode(true); reader.getTextPages().refresh(); });
      r.until(() -> r.state(() -> reader.getTextPages().getPage()==0));
      r.ui(() -> reader.getTextPages().turn(1));
      r.jsTrue("ReaderPages.state().page===1");
      r.ui(() -> r.a.bookmarks.mode(false));
    });
    for (String[] sample : new String[][]{{"books", "reader3.epub"}, {"books", "reader.fb2"},
        {"books", "markdown-extended.md"}, {"word", "reader.docx"}, {"office", "reader.rtf"},
        {"office", "reader.odt"}, {"office", "reader.fodt"}, {"chm", "manual-utf8.chm"},
        {"kindle", "reader.mobi"}}) {
      r.step("Reflow pages render " + sample[1], () -> {
        r.bookOpen(sample[0], sample[1]);
        r.jsTrue("!!window.ReaderPages && ReaderPages.state().count>=1");
        r.jsTrue("document.getElementById('reader-page-flow').textContent.trim().length>10");
        r.jsTrue("document.documentElement.scrollHeight<=innerHeight+2");
      });
    }
    r.step("HTML pages restore logical bookmarks and the document start", () -> {
      r.open("index.html");
      r.jsTrue("!!window.ReaderPages");
      r.js("document.querySelector('#reader-page-flow p').textContent='HTML page text for a saved bookmark. '.repeat(1200);true");
      r.jsTrue("ReaderPages.state().count>3");
      r.js("ReaderPages.go(2);true");
      java.util.concurrent.atomic.AtomicReference<app.reader404.storage.DocRef> saved = new java.util.concurrent.atomic.AtomicReference<>();
      r.ui(() -> saved.set(r.a.current.copy()));
      r.check(app.reader404.reader.ReaderPosition.apply(r.js("JSON.stringify(ReaderPages.capture())"), saved.get()), "HTML position capture");
      app.reader404.library.ReadingBookmark mark = new app.reader404.library.ReadingBookmark("qa-html-page", saved.get(), "HTML", "", "text", false, 0, 0, 0);
      r.js("ReaderPages.go(0);true");
      r.ui(() -> r.check(r.a.readerSession.openBookmark(mark), "HTML bookmark accepted"));
      r.jsTrue("ReaderPages.state().page===2");
      r.ui(() -> r.a.readerSession.sections().get(0).open().run());
      r.jsTrue("ReaderPages.state().page===0");
    });
  }
  private static void touch(AcceptanceRunner r, BookReaderSession reader, long down, long time, int action, float x, float y) {
    r.ui(() -> {
      android.view.MotionEvent event = android.view.MotionEvent.obtain(down, time, action, x, y, 0);
      try { reader.view.dispatchTouchEvent(event); } finally { event.recycle(); }
    });
  }

}
