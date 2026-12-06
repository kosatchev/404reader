package app.reader404.ui;

import android.os.SystemClock;
import android.view.MotionEvent;
import app.reader404.AcceptanceRunner;
import app.reader404.reader.PageLayouts;
import app.reader404.reader.ZoomSettings;
import java.util.Map;

/** Real Android gesture detection and WebView layout; all files and preferences belong to QA. */
public final class TextPinchAcceptance {
  public static void run(AcceptanceRunner r) throws Exception {
    Map<String, ?> saved = r.a.prefs.getAll();
    String[] keys = {"book_paged", "book_scroll", PageLayouts.KEY, ZoomSettings.TEXT_VALUE, "page_thumbnail_columns"};
    try {
      for (int mode = 0; mode < 3; mode++) {
        final int selected = mode;
        r.ui(() -> r.a.prefs.edit().putBoolean("book_paged", selected == 0)
            .putBoolean("book_scroll", selected == 2)
            .putInt("page_thumbnail_columns", 2).putString(PageLayouts.KEY, "grid2,grid3,grid4,grid5").apply());
        r.bookOpen(mode == 2 ? "reader3.epub" : "reader.txt");
        BookReaderSession reader = (BookReaderSession) r.a.readerSession;
        r.jsTrue("!!window.ReaderPages && ReaderPages.capture()!==null");
        // Opening closes the previous reader, which persists its typography before this one starts.
        r.ui(() -> { reader.textZoom.apply(100); reader.textZoom.persist(); });
        r.jsTrue("!ReaderPages.state().overview");
        r.check(r.state(() -> reader.view.getSettings().getTextZoom() == 100), "initial typography");
        String label = mode == 0 ? "paged" : mode == 1 ? "chapter flow" : "whole-book flow";
        r.step(label + ": reaching minimum font needs another pinch for thumbnails", () -> {
          pinch(r, reader, "close");
          r.check(r.state(() -> reader.view.getSettings().getTextZoom() == 50), "minimum typography");
          r.jsTrue("!ReaderPages.state().overview");
        });
        r.step(label + ": held entry reverses and preserves reading position", () -> {
          r.js("window.qaBeforePinch=ReaderPages.capture();true");
          pinch(r, reader, "reverse");
          r.jsTrue("!ReaderPages.state().overview && ReaderPages.capture().anchor===qaBeforePinch.anchor");
        });
        r.step(label + ": minimum font enters a bounded grid", () -> {
          pinch(r, reader, "close");
          grid(r, reader, 2);
          r.jsTrue("document.querySelectorAll('[data-reader-page]').length<=40");
          r.jsTrue("Array.from(document.querySelectorAll('[data-reader-page]')).some(e=>e.getAttribute('data-preview-ready')==='true'&&e.textContent.length>30)");
        });
        r.step(label + ": one physical pinch visits one enabled grid step", () -> {
          pinch(r, reader, "close"); grid(r, reader, 3);
          pinch(r, reader, "close"); grid(r, reader, 4);
          pinch(r, reader, "open"); grid(r, reader, 3);
          pinch(r, reader, "open"); grid(r, reader, 2);
        });
        r.step(label + ": outward pinch restores the reading mode and selected position", () -> {
          pinch(r, reader, "exit");
          r.jsTrue("!ReaderPages.state().overview && ReaderPages.capture()!==null && ReaderPages.capture().anchor===qaExitPinch.anchor");
          r.check(r.state(() -> reader.view.getSettings().getTextZoom() == 50), "font stays at the minimum until a new gesture");
          r.check(r.state(() -> r.a.prefs.getBoolean("book_paged", false) == (selected == 0)
              && r.a.prefs.getBoolean("book_scroll", false) == (selected == 2)), "reading mode unchanged");
          if (selected == 2) {
            r.jsTrue("ReaderPages.capture().path===qaExitPinch.path");
            r.jsTrue("document.querySelectorAll('#chapters iframe').length<=64");
          }
          pinch(r, reader, "open");
          r.check(r.state(() -> reader.view.getSettings().getTextZoom() > 50), "the next pinch grows text");
        });
        if (selected == 2) r.step(label + ": chapter navigation keeps thumbnail gestures attached", () -> {
          String target = reader.book.chapters.get(1);
          r.ui(() -> reader.open(new app.reader404.formats.BookContent.Target(target, ""), ""));
          r.until(() -> r.state(() -> r.a.current.chmPath.equals(target) && reader.getTextPages().getAvailable()));
          r.jsTrue("!!window.ReaderPages && ReaderPages.vertical");
        });
      }
    } finally {
      r.ui(() -> {
        var editor = r.a.prefs.edit();
        for (String key : keys) {
          Object value = saved.get(key);
          if (value == null) editor.remove(key);
          else if (value instanceof Boolean flag) editor.putBoolean(key, flag);
          else if (value instanceof Integer number) editor.putInt(key, number);
          else if (value instanceof String text) editor.putString(key, text);
        }
        editor.apply();
      });
    }
  }

  private static void grid(AcceptanceRunner r, BookReaderSession reader, int count) throws Exception {
    r.until(() -> r.state(() -> reader.getTextPages().getOverview() && reader.getTextPages().getColumns() == count));
    r.jsTrue("ReaderPages.state().overview && ReaderPages.state().columns===" + count);
  }

  private static void pinch(AcceptanceRunner r, BookReaderSession reader, String kind) throws Exception {
    final float[] size = new float[3];
    r.ui(() -> { size[0] = reader.view.getWidth(); size[1] = reader.view.getHeight(); size[2] = reader.view.getResources().getDisplayMetrics().density; });
    float start = Math.min(280f * size[2], size[0] * .75f);
    long down = SystemClock.uptimeMillis();
    touch(r, reader, down, MotionEvent.ACTION_DOWN, start, 1, size);
    touch(r, reader, down, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), start, 2, size);
    touch(r, reader, down, MotionEvent.ACTION_MOVE, start - 40 * size[2], 2, size);
    r.check(r.state(() -> reader.textZoom.scaling), "Android recognizes the two-finger gesture");
    final float[] origin = new float[1];
    r.ui(() -> origin[0] = reader.textZoom.pinch.getCurrentSpan());
    boolean opening = kind.equals("open") || kind.equals("exit");
    float end = opening ? Math.min(size[0] * .97f, origin[0] + 110 * size[2]) : 8 * size[2];
    touch(r, reader, down, MotionEvent.ACTION_MOVE, (origin[0] + end) / 2, 2, size);
    touch(r, reader, down, MotionEvent.ACTION_MOVE, end, 2, size);
    if (kind.equals("reverse")) { end = origin[0]; touch(r, reader, down, MotionEvent.ACTION_MOVE, end, 2, size); }
    SystemClock.sleep(70);
    if (kind.equals("exit")) r.js("window.qaExitPinch=ReaderPages.capture();true");
    touch(r, reader, down, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), end, 2, size);
    touch(r, reader, down, MotionEvent.ACTION_UP, end, 1, size);
    r.until(() -> r.state(() -> !reader.textZoom.scaling));
  }

  private static void touch(AcceptanceRunner r, BookReaderSession reader, long down, int action, float span, int count, float[] size) {
    r.ui(() -> {
      MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
      MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
      for (int i = 0; i < count; i++) {
        properties[i] = new MotionEvent.PointerProperties(); properties[i].id = i; properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
        coords[i] = new MotionEvent.PointerCoords(); coords[i].x = size[0] / 2 + (i == 0 ? -span : span) / 2;
        coords[i].y = size[1] / 2; coords[i].pressure = 1; coords[i].size = 1;
      }
      MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, count, properties, coords, 0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
      try { reader.view.dispatchTouchEvent(event); } finally { event.recycle(); }
    });
    SystemClock.sleep(20);
  }
}
