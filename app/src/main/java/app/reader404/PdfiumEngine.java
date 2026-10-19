package app.reader404;

import android.graphics.*;
import android.os.ParcelFileDescriptor;
import io.legere.pdfiumandroid.*;
import io.legere.pdfiumandroid.api.PdfPasswordException;
import java.io.*;
import java.util.*;
import java.util.function.BooleanSupplier;

final class PdfiumEngine implements PdfEngine {
  static final int MAX_PAGES = 10000, MAX_PAGE_TEXT = 500000;
  private final PdfDocument document;
  private final List<PageSize> sizes = new ArrayList<>();
  private final List<Outline> outline = new ArrayList<>();
  private final String title;
  private boolean closed;

  PdfiumEngine(File file, String password) throws IOException {
    ParcelFileDescriptor fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    PdfDocument opened = null;
    try {
      opened = openCore().newDocument(fd, password);
      int count = opened.getPageCount();
      if (count < 1 || count > MAX_PAGES) throw new IOException("pdf_pages_limit");
      for (var size : opened.getPageSizes(72)) {
        if (size.getWidth() <= 0 || size.getHeight() <= 0) throw new IOException("pdf_invalid");
        sizes.add(new PageSize(size.getWidth(), size.getHeight()));
      }
      String value = opened.getDocumentMeta().getTitle();
      title = value == null ? "" : value.trim();
      flatten(opened.getTableOfContents(), 0);
      document = opened;
    } catch (Throwable e) {
      if (opened != null) opened.close();
      fd.close();
      if (e instanceof PdfPasswordException) throw new IOException("pdf_password");
      if (e instanceof IOException) throw (IOException) e;
      if (e instanceof Error) throw (Error) e;
      throw new IOException("pdf_invalid", e);
    }
  }

  private static PdfiumCore openCore() throws IOException {
    try {
      return new PdfiumCore();
    } catch (RuntimeException | LinkageError e) {
      throw new IOException("pdf_engine", e);
    }
  }

  private void flatten(List<io.legere.pdfiumandroid.api.Bookmark> bookmarks, int depth) {
    if (depth > 32 || outline.size() >= 10000) return;
    for (var b : bookmarks) {
      if (outline.size() >= 10000) return;
      long page = b.getPageIdx();
      if (page >= 0 && page < sizes.size())
        outline.add(new Outline(b.getTitle() == null ? "" : b.getTitle(), (int) page, depth));
      flatten(b.getChildren(), depth + 1);
    }
  }

  private PdfPage page(int index) {
    if (closed) throw new IllegalStateException("closed");
    PdfPage p = document.openPage(index);
    if (p == null) throw new IllegalStateException("page");
    return p;
  }

  @Override
  public List<PageSize> sizes() {
    return Collections.unmodifiableList(sizes);
  }

  @Override
  public String title() {
    return title;
  }

  @Override
  public List<Outline> outline() {
    return Collections.unmodifiableList(outline);
  }

  @Override
  public synchronized Bitmap render(
      int index, int width, int height, int left, int top, int tileWidth, int tileHeight) {
    Bitmap bitmap = Bitmap.createBitmap(tileWidth, tileHeight, Bitmap.Config.ARGB_8888);
    try (PdfPage p = page(index)) {
      p.renderPageBitmap(bitmap, -left, -top, width, height, true, false, Color.WHITE, Color.WHITE);
      return bitmap;
    } catch (Throwable t) {
      bitmap.recycle();
      throw t;
    }
  }

  private RectF normalized(PdfPage page, RectF rect) {
    Rect r = page.mapRectToDevice(0, 0, 100000, 100000, 0, rect);
    return new RectF(
        Math.min(r.left, r.right) / 100000f,
        Math.min(r.top, r.bottom) / 100000f,
        Math.max(r.left, r.right) / 100000f,
        Math.max(r.top, r.bottom) / 100000f);
  }

  @Override
  public synchronized List<Link> links(int index) {
    List<Link> result = new ArrayList<>();
    try (PdfPage p = page(index)) {
      for (var link : p.getPageLinks())
        result.add(new Link(normalized(p, link.getBounds()), link.getDestPageIdx(), link.getUri()));
    }
    return result;
  }

  @Override
  public synchronized List<Match> search(int index, String query, BooleanSupplier cancelled) {
    List<Match> result = new ArrayList<>();
    try (PdfPage p = page(index);
        PdfTextPage text = p.openTextPage();
        FindResult find = text.findStart(query, Collections.emptySet(), 0)) {
      if (find != null)
        while (!cancelled.getAsBoolean() && find.findNext()) {
          result.add(new Match(index, find.getSchResultIndex(), find.getSchCount()));
          if (result.size() >= 100000) break;
        }
    }
    return result;
  }

  private List<RectF> boxes(PdfPage p, PdfTextPage t, int start, int count) {
    List<RectF> result = new ArrayList<>();
    int n = t.textPageCountRects(start, count);
    for (int i = 0; i < n && i < 10000; i++) {
      RectF r = t.textPageGetRect(i);
      if (r != null) result.add(normalized(p, r));
    }
    return result;
  }

  @Override
  public synchronized List<RectF> bounds(Match m) {
    try (PdfPage p = page(m.page());
        PdfTextPage t = p.openTextPage()) {
      return boxes(p, t, m.start(), m.count());
    }
  }

  private String text(PdfTextPage t) {
    int count = t.textPageCountChars();
    if (count > MAX_PAGE_TEXT) throw new IllegalStateException("pdf_text_limit");
    String value = t.textPageGetText(0, count);
    return value == null ? "" : value;
  }

  @Override
  public synchronized String text(int index) {
    try (PdfPage p = page(index);
        PdfTextPage t = p.openTextPage()) {
      return text(t);
    }
  }

  @Override
  public synchronized Selection select(int index, float x, float y, Integer anchor) {
    try (PdfPage p = page(index);
        PdfTextPage t = p.openTextPage()) {
      PointF point =
          p.mapDeviceCoordsToPage(
              0, 0, 100000, 100000, 0, Math.round(x * 100000), Math.round(y * 100000));
      int at = t.textPageGetCharIndexAtPos(point.x, point.y, 10, 10);
      int count = t.textPageCountChars();
      if (at < 0 || at >= count) return null;
      int start = at, end = at + 1;
      if (anchor != null) {
        start = Math.min(Math.max(0, anchor), at);
        end = Math.min(count, Math.max(anchor, at) + 1);
      } else {
        while (start > 0
            && at - start < 1000
            && Character.isLetterOrDigit(t.textPageGetUnicode(start - 1))) start--;
        while (end < count
            && end - at < 1000
            && Character.isLetterOrDigit(t.textPageGetUnicode(end))) end++;
      }
      if (end - start > MAX_PAGE_TEXT) throw new IllegalStateException("pdf_text_limit");
      String value = t.textPageGetText(start, end - start);
      return new Selection(
          index, start, end, value == null ? "" : value, boxes(p, t, start, end - start));
    }
  }

  @Override
  public synchronized void close() {
    if (!closed) {
      closed = true;
      document.close();
    }
  }
}
