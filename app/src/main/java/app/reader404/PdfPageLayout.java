package app.reader404;

import java.util.List;

/** Geometry independent of Android views; page positions stay stable across zoom and rotation. */
final class PdfPageLayout {
  final float[] top, height;
  final float width, total;

  PdfPageLayout(List<PdfEngine.PageSize> pages, float width, float gap) {
    this.width = Math.max(1, width);
    top = new float[pages.size()];
    height = new float[pages.size()];
    float y = gap;
    for (int i = 0; i < pages.size(); i++) {
      var s = pages.get(i);
      top[i] = y;
      height[i] = this.width * s.height() / s.width();
      y += height[i] + gap;
    }
    total = y;
  }

  int pageAt(float y) {
    int lo = 0, hi = top.length - 1;
    while (lo < hi) {
      int mid = (lo + hi + 1) / 2;
      if (top[mid] <= y) lo = mid;
      else hi = mid - 1;
    }
    return lo;
  }

  static float clamp(float value, float min, float max) {
    return Float.isFinite(value) ? Math.max(min, Math.min(Math.max(min, max), value)) : min;
  }
}
