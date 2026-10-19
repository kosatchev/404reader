package app.reader404;

import android.graphics.*;
import java.util.*;

/** All coordinates exposed to the reader use the rendered page, normalized to 0..1. */
interface PdfEngine extends AutoCloseable {
  record PageSize(int width, int height) {}

  record Outline(String title, int page, int depth) {}

  record Link(RectF bounds, Integer page, String uri) {}

  record Match(int page, int start, int count, boolean ocr) {
    Match(int page, int start, int count) {
      this(page, start, count, false);
    }
  }

  record Selection(int page, int start, int end, String text, List<RectF> bounds) {}

  List<PageSize> sizes();

  String title();

  List<Outline> outline();

  Bitmap render(int page, int width, int height, int left, int top, int tileWidth, int tileHeight);

  List<Link> links(int page);

  List<Match> search(int page, String query, java.util.function.BooleanSupplier cancelled);

  List<RectF> bounds(Match match);

  Selection select(int page, float x, float y, Integer anchor);

  String text(int page);

  @Override
  void close();
}
