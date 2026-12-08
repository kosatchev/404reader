package app.reader404.ui;

import app.reader404.AcceptanceRunner;
import app.reader404.formats.BookContent;
import android.net.Uri;

/** Navigation boundaries in the isolated app, with real WebView and PDF sessions. */
public final class NavigationAcceptance {
  public static void run(AcceptanceRunner r) throws Exception {
    r.ui(() -> r.a.prefs.edit().putBoolean("book_scroll", false).putBoolean("book_paged", false).apply());
    r.bookOpen("reader3.epub");
    BookReaderSession book = (BookReaderSession) r.a.readerSession;
    r.check(book.book.chapters.size() >= 2, "two chapter fixture");
    String first = book.book.chapters.get(0), second = book.book.chapters.get(1);
    r.ui(() -> {
      r.a.bookmarks.mode(false);
      var start = r.a.current.copy(); start.clearProgress(); start.chmPath=first;
      book.load(start, false, false, "");
    });
    ready(r, first);
    r.step("Ordinary chapter turns leave the header jump history empty", () -> {
      r.ui(() -> book.step(1)); ready(r, second);
      r.check(r.state(() -> !r.a.canMoveInDocument(-1) && !r.a.canMoveInDocument(1)), "no history for a chapter turn");
    });
    r.step("Header arrows return between deliberate jumps and stop at both boundaries", () -> {
      r.ui(() -> book.open(new BookContent.Target(first, ""), "")); ready(r, first);
      r.ui(() -> book.step(1)); ready(r, second);
      r.ui(() -> book.step(-1)); ready(r, first);
      r.check(r.state(() -> book.getNavIndex()==1), "ordinary turns did not append history");
      r.ui(() -> r.a.moveInDocument(-1)); ready(r, second);
      r.check(r.state(() -> !r.a.canMoveInDocument(-1) && r.a.canMoveInDocument(1)), "left boundary");
      r.ui(() -> r.a.moveInDocument(1)); ready(r, first);
      r.check(r.state(() -> r.a.canMoveInDocument(-1) && !r.a.canMoveInDocument(1)), "right boundary");
    });
    r.step("Back closes search and source separately; fullscreen closes source and exits to the origin list", () -> {
      r.source();
      r.ui(() -> { r.a.startSearch(true); r.a.returnScreen="folders"; });
      back(r);
      r.check(r.state(() -> !r.a.finding && r.a.sourceOpen && !r.a.display.active()), "only search closed");
      back(r);
      r.check(r.state(() -> !r.a.sourceOpen && !r.a.display.active()), "only source closed");
      r.source();
      r.ui(() -> { r.a.startSearch(true); r.a.display.set(true); });
      r.check(r.state(() -> !r.a.finding && !r.a.sourceOpen && r.a.display.active()), "fullscreen closes code and its search");
      back(r);
      r.check(r.state(() -> !r.a.display.active() && r.a.screen.equals("home")), "only fullscreen closed");
      back(r);
      r.check(r.state(() -> r.a.screen.equals("folders") && r.a.current.chmPath.equals(first)), "origin list without rewinding chapters");
      r.ui(() -> r.a.showScreen("home"));
    });
    r.step("Back returns to the selected origin list without changing the document", () -> {
      String id = r.textState(() -> r.a.current.id());
      for (String screen : new String[]{"history", "bookmarks"}) {
        r.ui(() -> r.a.returnScreen=screen);
        back(r);
        r.check(r.state(() -> r.a.screen.equals(screen) && r.a.current.id().equals(id)), "origin: " + screen);
        r.ui(() -> r.a.showScreen("home"));
      }
    });
    var file = r.pdfFixture("reader.pdf");
    r.ui(() -> r.a.openUri(Uri.fromFile(file), "application/pdf"));
    r.until(() -> r.state(() -> r.a.ready && r.a.readerSession instanceof PdfReaderSession pdf
        && pdf.canvas.getWidth()>0 && pdf.canvas.getHeight()>0));
    PdfReaderSession pdf = (PdfReaderSession) r.a.readerSession;
    r.step("PDF page turns and swipes do not become header history", () -> {
      r.ui(() -> {
        r.a.bookmarks.mode(false); pdf.canvas.go(0,0f);
        pdf.turn(1); pdf.swipeCommand(2).run();
        r.check(!r.a.canMoveInDocument(-1), "no history for page turns");
        pdf.go(0);
        r.check(r.a.canMoveInDocument(-1), "explicit jump recorded");
        r.a.moveInDocument(-1);
        r.check(pdf.canvas.currentPage()==2 && !r.a.canMoveInDocument(-1), "PDF source and left boundary");
        r.a.moveInDocument(1);
        r.check(pdf.canvas.currentPage()==0 && !r.a.canMoveInDocument(1), "PDF destination and right boundary");
      });
    });
    r.step("Back leaves a root library instead of reopening the document", () -> {
      r.ui(() -> { r.a.returnScreen="history"; r.a.getOnBackPressedDispatcher().onBackPressed(); });
      r.check(r.state(() -> r.a.screen.equals("history") && !r.a.isFinishing()), "returned to history");
      back(r);
      r.until(() -> r.state(() -> r.a.isFinishing()
          || !r.a.getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)));
      r.check(r.state(() -> r.a.screen.equals("history")), "root Back does not reopen the document");
    });
  }
  private static void back(AcceptanceRunner r) { r.ui(() -> r.a.getOnBackPressedDispatcher().onBackPressed()); }
  private static void ready(AcceptanceRunner r, String path) throws Exception {
    r.until(() -> r.state(() -> r.a.ready && !((BookReaderSession)r.a.readerSession).chapterPending && r.a.current.chmPath.equals(path)));
  }
}
