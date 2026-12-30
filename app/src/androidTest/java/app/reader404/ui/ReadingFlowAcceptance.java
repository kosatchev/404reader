package app.reader404.ui;

import app.reader404.AcceptanceRunner;
import app.reader404.formats.BookContent;
import app.reader404.library.ReadingBookmark;
import java.util.concurrent.atomic.AtomicReference;

/** Whole-book flow must be exercised in a real WebView, including iframe layout and eviction. */
public final class ReadingFlowAcceptance {
  public static void run(AcceptanceRunner runner) throws Exception {
    boolean scroll = runner.a.prefs.getBoolean("book_scroll", false);
    runner.ui(() -> runner.a.prefs.edit().putBoolean("book_scroll", true).apply());
    try {
      checkFlow(runner);
    } finally {
      runner.ui(() -> {
        runner.a.prefs.edit().putBoolean("book_scroll", scroll).apply();
        runner.a.bookmarks.mode(false);
      });
    }
  }

  private static void checkFlow(AcceptanceRunner runner) throws Exception {
    runner.bookOpen("reader.txt");
    BookReaderSession reader = (BookReaderSession) runner.a.readerSession;
    runner.jsTrue("!!(window.ReaderScroll && JSON.parse(ReaderScroll.capture()))");
    runner.ui(() -> {
      runner.a.bookmarks.mode(false);
      reader.open(new BookContent.Target(reader.book.chapters.get(0), ""), "");
    });
    runner.jsTrue("!!JSON.parse(ReaderScroll.capture()) && JSON.parse(ReaderScroll.capture()).path===" + org.json.JSONObject.quote(reader.book.chapters.get(0)));
    runner.step("Scroll crosses a chapter without replacing retained frames", () -> {
      runner.check(reader.book.chapters.size() >= 3, "multi-part text fixture");
      runner.js("window.flowFrame=document.querySelector('iframe');window.flowDocument=flowFrame.contentDocument;true");
      runner.jsTrue("document.querySelectorAll('section').length===2");
      runner.js("scrollTo(0,document.querySelectorAll('section')[1].offsetTop+120);true");
      runner.until(() -> runner.state(() -> reader.book.chapters.get(1).equals(runner.a.current.chmPath)));
      runner.jsTrue("document.querySelectorAll('iframe').length===3 && document.querySelector('iframe')===flowFrame && flowFrame.contentDocument===flowDocument");
      runner.ui(() -> {
        String path = runner.a.current.chmPath;
        reader.getTextPages().turn(1);
        runner.check(path.equals(runner.a.current.chmPath), "horizontal navigation keeps the chapter");
        runner.check(reader.getFooter().getNext() || reader.getFooter().getPrevious(), "chapter arrows available in flow");
      });
    });
    runner.step("Chapter targets scroll within the same whole-book document", () -> {
      runner.js("window.flowMarker='same-document';true");
      String last = reader.book.chapters.get(reader.book.chapters.size()-1);
      runner.ui(() -> reader.withPosition(() -> reader.open(new BookContent.Target(last, ""), "")));
      runner.until(() -> runner.state(() -> last.equals(runner.a.current.chmPath)));
      runner.jsTrue("window.flowMarker==='same-document' && JSON.parse(ReaderScroll.capture()).path===" + org.json.JSONObject.quote(last));
      runner.jsTrue("document.querySelectorAll('iframe').length<=3");
    });
    runner.step("Bookmarks capture the visible chapter and paragraph", () -> {
      runner.js("scrollBy(0,Math.min(300,innerHeight/2));true");
      runner.jsTrue("!!JSON.parse(ReaderScroll.capture())");
      AtomicReference<ReadingBookmark> captured = new AtomicReference<>();
      runner.ui(() -> runner.a.bookmarks.capture(captured::set));
      runner.until(() -> captured.get()!=null);
      runner.check(captured.get().ref().chmPath.equals(reader.book.chapters.get(reader.book.chapters.size()-1)), "bookmark chapter");
      runner.check(!captured.get().ref().bookAnchor.isEmpty(), "bookmark paragraph anchor");
      runner.check(!captured.get().title().isEmpty(), "bookmark text excerpt");
    });
    runner.step("Reload and animated text zoom preserve the paragraph and its offset", () -> {
      String before = runner.js("JSON.parse(ReaderScroll.capture()).anchor");
      double offset = Double.parseDouble(runner.js("JSON.parse(ReaderScroll.capture()).offset"));
      int token = reader.loadToken;
      runner.ui(() -> reader.withPosition(reader::reloadReading));
      runner.until(() -> runner.state(() -> reader.loadToken > token && runner.a.ready));
      runner.jsTrue("!!(window.ReaderScroll && JSON.parse(ReaderScroll.capture()))");
      runner.check(before.equals(runner.js("JSON.parse(ReaderScroll.capture()).anchor")), "paragraph restored");
      double restored = Double.parseDouble(runner.js("JSON.parse(ReaderScroll.capture()).offset"));
      runner.check(Math.abs(restored-offset)<.02, "paragraph offset restored without cumulative drift");
      int target = Integer.parseInt(runner.textState(() -> Integer.toString(reader.view.getSettings().getTextZoom())))==150 ? 125 : 150;
      runner.ui(() -> reader.textZoom.animateTo(target));
      runner.until(() -> runner.state(() -> !reader.textZoom.transition.running() && reader.view.getSettings().getTextZoom()==target));
      runner.check(before.equals(runner.js("JSON.parse(ReaderScroll.capture()).anchor")), "paragraph retained while zooming");
    });
    runner.step("Fullscreen exposes overall progress and Back returns to normal reading", () -> {
      runner.ui(() -> runner.a.display.set(true));
      // A user scroll starts with a touch, releasing the preceding typography-zoom anchor.
      runner.js("dispatchEvent(new Event('touchstart'));scrollTo(0,document.documentElement.scrollHeight);true");
      runner.until(() -> runner.state(() -> reader.documentProgress().getLabel().equals("100%")));
      runner.ui(() -> {
        runner.check(runner.a.display.overlayState().getProgress()!=null, "fullscreen progress visible");
        runner.a.getOnBackPressedDispatcher().onBackPressed();
        runner.check(!runner.a.display.active(), "Back exits fullscreen");
        runner.check(runner.a.display.overlayState().getProgress()==null, "progress hidden outside fullscreen");
      });
    });
    runner.step("The shared navigation sheet keeps its tabs and dismisses on Back", () -> {
      runner.ui(() -> runner.a.bookmarks.show(false));
      runner.until(() -> runner.clickAccessibleDescription(runner.a.s(app.reader404.R.string.bookmarks)));
      runner.dismissDialog();
      runner.until(() -> runner.state(() -> runner.a.bookmarks.dialog==null));
    });
    for (String[] sample : new String[][]{{"books", "reader3.epub"}, {"books", "reader.fb2"},
        {"books", "markdown-extended.md"}, {"word", "reader.docx"}, {"office", "reader.rtf"},
        {"office", "reader.odt"}, {"office", "reader.fodt"}, {"chm", "manual-utf8.chm"},
        {"kindle", "reader.mobi"}}) {
      runner.step("Whole-book flow renders " + sample[1], () -> {
        runner.bookOpen(sample[0], sample[1]);
        runner.jsTrue("!!(window.ReaderScroll && JSON.parse(ReaderScroll.capture()))");
        runner.jsTrue("Array.from(document.querySelectorAll('iframe')).some(f=>f.contentDocument && f.contentDocument.body.textContent.trim().length>10)");
      });
    }
  }
}
