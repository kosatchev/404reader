package app.reader404;

import android.content.Context;
import android.graphics.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.json.*;

/** Uses the same page UI, normalized rectangles and UTF-16 text offsets as PDF. */
final class DjvuEngine implements PdfEngine {
  interface Transport extends AutoCloseable {
    byte[] request(int operation, File input, int... args) throws IOException;

    void close();
  }

  final Transport connection;
  final List<PageSize> sizes = new ArrayList<>();
  final List<Integer> resolutions = new ArrayList<>();
  final List<Outline> outline = new ArrayList<>();
  final LinkedHashMap<Integer, DjvuText.Page> pages = new LinkedHashMap<>(8, .75f, true);
  volatile boolean closed;

  DjvuEngine(Context context, File file) throws IOException {
    this(adapt(new DjvuConnection(context)), file);
  }

  static Transport adapt(DjvuConnection connection) {
    return new Transport() {
      public byte[] request(int op, File file, int... args) throws IOException {
        return connection.request(op, file, args);
      }

      public void close() {
        connection.close();
      }
    };
  }

  DjvuEngine(Transport transport, File file) throws IOException {
    connection = transport;
    try {
      JSONObject info =
          new JSONObject(
              new String(connection.request(1, file, new int[7]), StandardCharsets.UTF_8));
      JSONArray array = info.getJSONArray("sizes");
      if (array.length() < 1 || array.length() > 10000) throw new IOException("djvu_limit");
      for (int i = 0; i < array.length(); i++) {
        JSONArray a = array.getJSONArray(i);
        int w = a.getInt(0), h = a.getInt(1);
        if (w < 1 || h < 1) throw new IOException("djvu_invalid");
        sizes.add(new PageSize(w, h));
        resolutions.add(a.optInt(2, 160));
      }
      JSONArray toc = info.getJSONArray("outline");
      if (toc.length() > 10000) throw new IOException("djvu_limit");
      for (int i = 0; i < toc.length(); i++) {
        JSONArray item = toc.getJSONArray(i);
        int page = item.getInt(1), depth = item.getInt(2);
        if (page >= 0 && page < sizes.size())
          outline.add(new Outline(item.getString(0), page, Math.max(0, Math.min(32, depth))));
      }
    } catch (JSONException | IllegalArgumentException failure) {
      connection.close();
      throw new IOException("djvu_invalid", failure);
    } catch (IOException | RuntimeException failure) {
      connection.close();
      throw failure;
    } catch (Error failure) {
      connection.close();
      throw failure;
    }
  }

  void check(int page) {
    if (closed) throw new IllegalStateException("closed");
    if (page < 0 || page >= sizes.size()) throw new IllegalArgumentException("page");
  }

  synchronized DjvuText.Page data(int page) {
    check(page);
    DjvuText.Page cached = pages.get(page);
    if (cached != null) return cached;
    try {
      var result =
          DjvuText.parse(
              new String(
                  connection.request(3, null, page, 0, 0, 0, 0, 0, 0), StandardCharsets.UTF_8));
      int bytes = cost(result);
      // Keep text metadata below 8 MiB in total, including books with unusually large layers.
      if (bytes < 8 * 1024 * 1024) {
        int used = bytes;
        for (var p : pages.values()) used += cost(p);
        while (!pages.isEmpty() && (pages.size() >= 8 || used > 8 * 1024 * 1024)) {
          var key = pages.keySet().iterator().next();
          var old = pages.remove(key);
          used -= cost(old);
        }
        pages.put(page, result);
      }
      return result;
    } catch (IOException | JSONException failure) {
      throw new IllegalStateException(failure.getMessage(), failure);
    }
  }

  static int cost(DjvuText.Page page) {
    int bytes = page.text().text.length() * 2 + page.text().words.size() * 96;
    for (Link link : page.links()) bytes += 96 + (link.uri() == null ? 0 : link.uri().length() * 2);
    return bytes;
  }

  @Override
  public List<PageSize> sizes() {
    return Collections.unmodifiableList(sizes);
  }

  int dpi(int page) {
    check(page);
    return resolutions.get(page);
  }

  @Override
  public String title() {
    return "";
  }

  @Override
  public List<Outline> outline() {
    return Collections.unmodifiableList(outline);
  }

  @Override
  public synchronized Bitmap render(
      int page, int width, int height, int left, int top, int tileWidth, int tileHeight) {
    check(page);
    Bitmap bitmap = null;
    try {
      byte[] pixels =
          connection.request(2, null, page, width, height, left, top, tileWidth, tileHeight);
      if ((long) tileWidth * tileHeight * 4 != pixels.length) throw new IOException("djvu_invalid");
      int[] colors = new int[pixels.length / 4];
      for (int i = 0; i < colors.length; i++) {
        int at = i * 4;
        colors[i] =
            0xff000000
                | (pixels[at] & 255) << 16
                | (pixels[at + 1] & 255) << 8
                | (pixels[at + 2] & 255);
      }
      bitmap = Bitmap.createBitmap(colors, tileWidth, tileHeight, Bitmap.Config.ARGB_8888);
      return bitmap;
    } catch (IOException | RuntimeException failure) {
      if (bitmap != null) bitmap.recycle();
      throw new IllegalStateException(failure.getMessage(), failure);
    }
  }

  @Override
  public synchronized List<Link> links(int page) {
    return data(page).links();
  }

  @Override
  public synchronized List<Match> search(int page, String query, BooleanSupplier cancelled) {
    if (cancelled.getAsBoolean()) return Collections.emptyList();
    List<Match> results = new ArrayList<>();
    for (Match m : data(page).text().search(page, query, cancelled))
      results.add(new Match(m.page(), m.start(), m.count()));
    return results;
  }

  @Override
  public synchronized List<RectF> bounds(Match match) {
    return data(match.page()).text().bounds(match.start(), match.count());
  }

  @Override
  public synchronized Selection select(int page, float x, float y, Integer anchor) {
    return data(page).text().select(page, x, y, anchor);
  }

  @Override
  public synchronized String text(int page) {
    return data(page).text().text;
  }

  @Override
  public void close() {
    if (!closed) {
      closed = true;
      connection.close();
    }
  }
}
