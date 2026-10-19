package app.reader404;

import android.graphics.Bitmap;
import android.graphics.Color;
import java.util.Arrays;

/** Conservative paper/ink detection on an unfiltered page; coordinates always refer to the PDF. */
final class PdfMargins {
  record Bounds(float left, float top, float right, float bottom) {
    static final Bounds FULL = new Bounds(0, 0, 1, 1);

    Bounds {
      if (!Float.isFinite(left)
          || !Float.isFinite(top)
          || !Float.isFinite(right)
          || !Float.isFinite(bottom)
          || left < 0
          || top < 0
          || right > 1
          || bottom > 1
          || right <= left
          || bottom <= top) throw new IllegalArgumentException("pdf_crop");
    }

    float width() {
      return right - left;
    }

    float height() {
      return bottom - top;
    }
  }

  static Bounds detect(Bitmap image) {
    int w = image.getWidth(), h = image.getHeight();
    if (w < 16 || h < 16) return Bounds.FULL;
    int[] pixels = new int[w * h];
    image.getPixels(pixels, 0, w, 0, 0, w, h);
    int[] red = new int[36], green = new int[36], blue = new int[36];
    int n = 0;
    for (int cy : new int[] {0, h - 3})
      for (int cx : new int[] {0, w - 3})
        for (int y = cy; y < cy + 3; y++)
          for (int x = cx; x < cx + 3; x++) {
            int color = pixels[y * w + x];
            red[n] = Color.red(color);
            green[n] = Color.green(color);
            blue[n] = Color.blue(color);
            n++;
          }
    Arrays.sort(red);
    Arrays.sort(green);
    Arrays.sort(blue);
    int r = red[n / 2], g = green[n / 2], b = blue[n / 2];
    // Dark, colored or full-bleed corners are not confidently empty paper.
    if (Math.min(r, Math.min(g, b)) < 190
        || red[n - 1] - red[0] > 32
        || green[n - 1] - green[0] > 32
        || blue[n - 1] - blue[0] > 32) return Bounds.FULL;
    int left = w, right = -1, top = h, bottom = -1;
    int ink = 0;
    for (int y = 0; y < h; y++)
      for (int x = 0; x < w; x++) {
        int color = pixels[y * w + x];
        if (Color.alpha(color) < 128) continue;
        if (Math.max(
                Math.abs(Color.red(color) - r),
                Math.max(Math.abs(Color.green(color) - g), Math.abs(Color.blue(color) - b)))
            <= 12) continue;
        left = Math.min(left, x);
        right = Math.max(right, x);
        top = Math.min(top, y);
        bottom = Math.max(bottom, y);
        ink++;
      }
    if (ink < 4 || right < left || bottom < top) return Bounds.FULL;
    int padX = Math.max(2, Math.round(w * .012f)), padY = Math.max(2, Math.round(h * .008f));
    left = Math.max(0, left - padX);
    right = Math.min(w, right + 1 + padX);
    top = Math.max(0, top - padY);
    bottom = Math.min(h, bottom + 1 + padY);
    // An isolated page number must not magnify into a huge, nearly empty page.
    if (right - left < w * .2f) {
      float center = (left + right) / 2f;
      left = Math.max(0, Math.min(w - Math.round(w * .2f), Math.round(center - w * .1f)));
      right = Math.min(w, left + Math.round(w * .2f));
    }
    if (bottom - top < h * .1f) {
      float center = (top + bottom) / 2f;
      top = Math.max(0, Math.min(h - Math.round(h * .1f), Math.round(center - h * .05f)));
      bottom = Math.min(h, top + Math.round(h * .1f));
    }
    return new Bounds(left / (float) w, top / (float) h, right / (float) w, bottom / (float) h);
  }
}
