package app.reader404;

import java.util.List;

/** Immutable geometry shared by painting, hit testing, zoom anchors and saved positions. */
final class PdfPageLayout {
  final float[] top, left, height, fullWidth, fullHeight, rowTop;
  final PdfMargins.Bounds[] crops;
  final float width, span, total, gap, labelHeight;
  final int columns, activePage;
  final boolean paged;

  PdfPageLayout(List<PdfEngine.PageSize> pages, float width, float gap) {
    this(pages, width, gap, 1, null, false, 0, 0);
  }

  PdfPageLayout(
      List<PdfEngine.PageSize> pages,
      float width,
      float gap,
      int columns,
      PdfMargins.Bounds[] crops,
      boolean paged,
      int activePage,
      float labelHeight) {
    this.width = Math.max(1, width);
    this.gap = gap;
    this.columns = Math.max(1, columns);
    this.paged = paged;
    this.activePage = Math.max(0, Math.min(pages.size() - 1, activePage));
    this.labelHeight = labelHeight;
    span = this.width * this.columns + gap * (this.columns - 1);
    int count = pages.size();
    top = new float[count];
    left = new float[count];
    height = new float[count];
    fullWidth = new float[count];
    fullHeight = new float[count];
    this.crops = new PdfMargins.Bounds[count];
    for (int p = 0; p < count; p++) {
      this.crops[p] = crops == null || crops[p] == null ? PdfMargins.Bounds.FULL : crops[p];
      fullWidth[p] = this.width / this.crops[p].width();
      fullHeight[p] = fullWidth[p] * pages.get(p).height() / pages.get(p).width();
      height[p] = fullHeight[p] * this.crops[p].height();
      left[p] = (p % this.columns) * (this.width + gap);
    }
    if (paged) {
      rowTop = new float[] {gap};
      top[this.activePage] = gap;
      total = height[this.activePage] + gap * 2;
    } else {
      rowTop = new float[(count + this.columns - 1) / this.columns];
      float y = gap;
      for (int row = 0; row < rowTop.length; row++) {
        rowTop[row] = y;
        float tallest = 0;
        for (int p = row * this.columns; p < Math.min(count, (row + 1) * this.columns); p++) {
          top[p] = y;
          tallest = Math.max(tallest, height[p]);
        }
        y += tallest + labelHeight + gap;
      }
      total = y;
    }
  }

  int rowAt(float y) {
    int lo = 0, hi = rowTop.length - 1;
    while (lo < hi) {
      int mid = (lo + hi + 1) / 2;
      if (rowTop[mid] <= y) lo = mid;
      else hi = mid - 1;
    }
    return lo;
  }

  int pageAt(float y) {
    return paged ? activePage : rowAt(y) * columns;
  }

  int lastAt(float y) {
    return paged ? activePage : Math.min(top.length - 1, (rowAt(y) + 1) * columns - 1);
  }

  int closest(float x, float y) {
    if (paged) return activePage;
    int column = (int) clamp((float) Math.floor(x / (width + gap)), 0, columns - 1);
    return Math.min(top.length - 1, pageAt(y) + column);
  }

  int hit(float x, float y) {
    int p = closest(x, y);
    return x >= left[p] && x <= left[p] + width && y >= top[p] && y <= top[p] + height[p] ? p : -1;
  }

  static float clamp(float value, float min, float max) {
    return Float.isFinite(value) ? Math.max(min, Math.min(Math.max(min, max), value)) : min;
  }
}
