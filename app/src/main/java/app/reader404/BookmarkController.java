package app.reader404;

import app.reader404.formats.SiteServer;
import app.reader404.library.BookmarkStore;
import app.reader404.library.ReadingBookmark;
import app.reader404.reader.ReaderPosition;
import app.reader404.storage.DocRef;

import android.app.*;
import android.view.*;
import android.webkit.WebView;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;
import org.json.*;

/** One document-local navigation mode and one command for adding the current reading place. */
public final class BookmarkController {
  public record Section(String title, String detail, int depth, Runnable open) {}

  public final MainActivity app;
  public int captureEpoch;
  public ReadingBookmark pendingSource;
  public Dialog dialog;
  public String cachedDocument = "";
  public long cachedRevision = -1;
  public ReaderSession cachedSession;
  public List<ReadingBookmark> cachedMarks = List.of();

  public BookmarkController(MainActivity app) {
    this.app = app;
  }

  public String modeKey(DocRef ref) {
    return "bookmark_navigation_" + SiteServer.treeHost(ref.id());
  }

  public boolean mode() {
    return app.current != null && app.prefs.getBoolean(modeKey(app.current), false);
  }

  public void mode(boolean enabled) {
    if (app.current == null) return;
    app.prefs.edit().putBoolean(modeKey(app.current), enabled).apply();
    changed();
  }

  public List<ReadingBookmark> list() {
    return app.current == null ? List.of() : list(app.current);
  }

  public List<ReadingBookmark> list(DocRef ref) {
    if (ref.id().equals(cachedDocument)
        && cachedRevision == app.store.places.revision
        && cachedSession == app.readerSession) return cachedMarks;
    List<ReadingBookmark> marks = app.store.places.list(ref);
    if (app.readerSession instanceof BookReaderSession reader && app.current.id().equals(ref.id()))
      marks.sort(
          (a, b) -> {
            int x = reader.book.chapters.indexOf(a.ref().chmPath);
            int y = reader.book.chapters.indexOf(b.ref().chmPath);
            return x >= 0 && y >= 0 && x != y ? Integer.compare(x, y) : BookmarkStore.compare(a, b);
          });
    cachedDocument = ref.id();
    cachedRevision = app.store.places.revision;
    cachedSession = app.readerSession;
    cachedMarks = List.copyOf(marks);
    return cachedMarks;
  }

  public int sequence(DocRef ref) {
    if (app.readerSession instanceof BookReaderSession reader)
      return reader.book.chapters.indexOf(ref.chmPath);
    return ref.pdfPage;
  }

  public String type() {
    return app.standalone || app.sourceOpen ? "code" : BookmarkStore.kind(app.current);
  }

  // Capture the first visible source line or paragraph, not the chapter's last saved position.
  public static final String CAPTURE =
      "(function(){var p=JSON.parse("
          + ReaderPosition.CAPTURE
          + ");var "
          + "lines=READER_SOURCE?document.querySelectorAll('.line,.md-line'):[],n=0,e=null;for(var"
          + " i=0;i<lines.length;i++)if(lines[i].getBoundingClientRect().bottom>1){n=i+1;e=lines[i];break}if(!e){var"
          + " a=document.querySelectorAll('[data-reader-anchor]');for(var j=0;j<a.length;j++)"
          + "if(a[j].getBoundingClientRect().bottom>12){e=a[j];break}}p.line=n;p.text=e?e.textContent.trim().slice(0,120):document.title;return"
          + " JSON.stringify(p)})()";

  public void capture(Consumer<ReadingBookmark> completed) {
    if (app.current == null || !app.ready) return;
    app.savePosition();
    DocRef ref = app.current.copy();
    ref.fragment = "";
    boolean source = app.standalone || app.sourceOpen;
    String kind = type();
    if (source && (app.code == null || !app.sourceReady)) {
      app.toast(R.string.bookmark_capture_error);
      return;
    }
    String identity = ref.id(), chapter = ref.chmPath;
    int token = ++captureEpoch, documentEpoch = app.loadEpoch;
    WebView web =
        source
            ? app.code
            : app.readerSession instanceof BookReaderSession
                    || app.readerSession instanceof WebReaderSession
                ? app.page
                : null;
    if (web == null) {
      completed.accept(
          new ReadingBookmark(
              "", ref, "", detail(ref, kind, 0), kind, source, 0, sequence(ref), 0));
      return;
    }
    if (!web.getSettings().getJavaScriptEnabled()) {
      completed.accept(
          new ReadingBookmark(
              "", ref, "", detail(ref, kind, 0), kind, source, 0, sequence(ref), 0));
      return;
    }
    web.evaluateJavascript(
        CAPTURE.replace("READER_SOURCE", Boolean.toString(source)),
        raw -> {
          if (token != captureEpoch
              || documentEpoch != app.loadEpoch
              || app.current == null
              || !identity.equals(app.current.id())
              || !chapter.equals(app.current.chmPath)
              || !app.ready) return;
          try {
            Object decoded = new JSONTokener(raw).nextValue();
            JSONObject data =
                decoded instanceof JSONObject
                    ? (JSONObject) decoded
                    : new JSONObject(String.valueOf(decoded));
            if (!source) {
              if (!ReaderPosition.apply(raw, ref)) throw new JSONException("position");
              ReaderPosition.apply(raw, app.current);
              app.store.save(app.current);
            }
            int line = data.optInt("line", 0);
            if (source && line < 1) throw new JSONException("line");
            completed.accept(
                new ReadingBookmark(
                    "",
                    ref,
                    data.optString("text"),
                    detail(ref, kind, line),
                    kind,
                    source,
                    line,
                    sequence(ref),
                    0));
          } catch (Exception failure) {
            app.toast(R.string.bookmark_capture_error);
          }
        });
  }

  public String detail(DocRef ref, String kind, int line) {
    if (kind.equals("page")) return app.getString(R.string.reading_screen, ref.pdfPage + 1);
    if (line > 0) return app.getString(R.string.bookmark_line, line);
    if (kind.equals("media")) return ref.name;
    String chapter =
        app.readerSession instanceof BookReaderSession reader
            ? reader.book.label(ref.chmPath)
            : ref.name;
    return chapter + " · " + Math.round(ref.bookProgress * 100) + "%";
  }

  public void add(Runnable finished) {
    capture(
        position -> {
          String title = position.title().isBlank() ? position.detail() : position.title();
          app.store.places.add(
              position.ref(),
              title,
              position.detail(),
              position.kind(),
              position.source(),
              position.line(),
              position.sequence());
          app.toast(R.string.bookmark_saved);
          changed();
          if (finished != null) finished.run();
        });
  }

  public void remove(ReadingBookmark mark, Runnable finished) {
    app.confirm(
        app.s(R.string.remove_bookmark),
        mark.title(),
        R.string.delete,
        () -> {
          app.store.places.remove(mark.id());
          changed();
          if (finished != null) finished.run();
        });
  }

  public void changed() {
    if (app.readerSession != null) app.readerSession.bookmarksChanged();
    app.updateHeader();
    if (app.sourceOpen || app.standalone) app.sourceLayout();
  }

  public ReadingBookmark current(
      List<ReadingBookmark> marks, DocRef ref, String type, boolean source, int line) {
    for (var mark : marks) if (mark.matches(ref, type, source, line)) return mark;
    return null;
  }

  public ReadingBookmark next(List<ReadingBookmark> marks, ReadingBookmark position, int direction) {
    ReadingBookmark exact =
        current(marks, position.ref(), position.kind(), position.source(), position.line());
    if (exact != null) {
      int index = marks.indexOf(exact) + direction;
      return index >= 0 && index < marks.size() ? marks.get(index) : null;
    }
    if (direction > 0) {
      for (var mark : marks) if (comparePosition(mark, position) > 0) return mark;
    } else {
      for (int i = marks.size() - 1; i >= 0; i--)
        if (comparePosition(marks.get(i), position) < 0) return marks.get(i);
    }
    return null;
  }

  public int comparePosition(ReadingBookmark a, ReadingBookmark b) {
    if (app.readerSession instanceof BookReaderSession reader) {
      int x = reader.book.chapters.indexOf(a.ref().chmPath);
      int y = reader.book.chapters.indexOf(b.ref().chmPath);
      if (x >= 0 && y >= 0 && x != y) return Integer.compare(x, y);
    }
    // IDs only break ties in storage, never decide which side of a reading position a mark is on.
    var sameId =
        new ReadingBookmark(
            a.id(),
            b.ref(),
            b.title(),
            b.detail(),
            b.kind(),
            b.source(),
            b.line(),
            b.sequence(),
            b.created());
    return BookmarkStore.compare(a, sameId);
  }

  public boolean canStep(int direction) {
    if (!mode() || app.current == null) return false;
    DocRef ref = app.current.copy();
    if (app.ready && app.readerSession != null && !app.standalone)
      app.readerSession.savePosition(ref);
    return next(
            list(),
            new ReadingBookmark(
                "", ref, "", "", type(), app.sourceOpen || app.standalone, 0, sequence(ref), 0),
            direction)
        != null;
  }

  public boolean step(int direction) {
    if (!mode()) return false;
    capture(
        position -> {
          ReadingBookmark next = next(list(), position, direction);
          if (next != null) restore(next);
        });
    return true;
  }

  public void open(ReadingBookmark mark) {
    if (app.current != null && app.ready && app.screen.equals("home"))
      capture(position -> restore(mark));
    else restore(mark);
  }

  public void restore(ReadingBookmark mark) {
    app.savePosition();
    DocRef ref = mark.ref().copy();
    app.prefs.edit().putBoolean(modeKey(ref), true).apply();
    pendingSource = mark.source() ? mark : null;
    boolean sameDocument = app.current != null && app.current.id().equals(ref.id());
    if (sameDocument) {
      app.showScreen("home");
      if (!mark.source() && !app.standalone && app.sourceOpen) app.closeSource();
      if (mark.source()) {
        app.sourceOpen = true;
        app.expanded = !app.standalone;
      }
    }
    if (sameDocument && app.standalone && app.sourceReady && app.code != null && mark.source()) {
      app.current.codeY = ref.codeY;
      sourceReady(app.code);
      changed();
      return;
    }
    if (sameDocument && app.readerSession != null && app.readerSession.openBookmark(mark)) {
      if (mark.source() && app.readerSession instanceof WebReaderSession) {
        if (app.sourceReady && app.code != null) sourceReady(app.code);
        else app.loadSource(app.standalone, false, true);
      }
      app.sourceLayout();
      changed();
      return;
    }
    app.sourceOpen = mark.source();
    app.expanded = mark.source() && !app.standalone;
    app.open(ref, true, false, true);
  }

  public void sourceReady(WebView view) {
    ReadingBookmark mark = pendingSource;
    if (mark == null || app.current == null || !mark.ref().id().equals(app.current.id())) return;
    if (!mark.ref().chmPath.equals(app.current.chmPath)) {
      pendingSource = null;
      return;
    }
    if (mark.line() < 1) {
      pendingSource = null;
      return;
    }
    view.evaluateJavascript(
        lineScript(mark.line()),
        result -> {
          if (view == app.code && "false".equals(result)) app.toast(R.string.bookmark_missing);
        });
    pendingSource = null;
  }

  public static String lineScript(int line) {
    if (line < 1) throw new IllegalArgumentException("line");
    return "(function(){var e=document.querySelectorAll('.line,.md-line')["
        + (line - 1)
        + "];if(!e)return"
        + " false;window.scrollTo(0,Math.ceil(window.scrollY+e.getBoundingClientRect().top));return"
        + " true})()";
  }

  public void decorate(TextView button) {
    boolean bookmarks = mode();
    String tag = bookmarks ? "navigation-bookmarks" : "navigation-chapters";
    if (!tag.equals(button.getTag())) {
      button.setTag(tag);
      button.setCompoundDrawablePadding(app.dp(4));
      button.setCompoundDrawablesRelativeWithIntrinsicBounds(
          Glyph.drawable(app, bookmarks ? "bookmark" : "chapters", app.accent), null, null, null);
    }
    button.setContentDescription(
        app.s(bookmarks ? R.string.bookmarks : R.string.chm_chapters) + " · " + button.getText());
  }

  public String label(String normal) {
    if (!mode()) return normal;
    List<ReadingBookmark> marks = list();
    ReadingBookmark mark = current(marks, app.current, type(), app.sourceOpen || app.standalone, 0);
    return app.s(R.string.bookmarks)
        + (mark == null
            ? " · " + normal
            : " " + (marks.indexOf(mark) + 1) + " / " + marks.size() + " · " + mark.title());
  }

  public void dismissDialog() {
    if (dialog != null) {
      dialog.dismiss();
      dialog = null;
    }
  }

  public void show(boolean selected) {
    if (app.current == null || !app.ready) return;
    if (app.readerSession != null) {
      new BookmarkNavigationDialog(
              this, app.readerSession.sections(), app.readerSession.sectionTitle(), selected)
          .show();
    } else if (app.standalone && app.code != null) {
      String[] lines = app.sourceText.split("\\r\\n|\\r|\\n", -1);
      List<Section> sections =
          new AbstractList<>() {
            public int size() {
              return Math.min(20000, lines.length);
            }

            public Section get(int position) {
              return new Section(
                  app.getString(R.string.bookmark_line, position + 1),
                  lines[position]
                      .strip()
                      .substring(0, Math.min(100, lines[position].strip().length())),
                  0,
                  () -> app.code.evaluateJavascript(lineScript(position + 1), null));
            }
          };
      new BookmarkNavigationDialog(this, sections, R.string.bookmark_lines, selected).show();
    }
  }
}
