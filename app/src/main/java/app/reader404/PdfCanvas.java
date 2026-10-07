package app.reader404;

import android.content.Context;
import android.graphics.*;
import android.os.Bundle;
import android.util.LruCache;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.OverScroller;
import java.util.*;

/** Virtual continuous PDF surface. Only visible 512px tiles are requested. */
// This view requires document metadata and is constructed in code, never inflated from XML.
@android.annotation.SuppressLint("ViewConstructor")
final class PdfCanvas extends View {
  static final ColorMatrixColorFilter NIGHT_FILTER =
      new ColorMatrixColorFilter(
          new float[] {
            -.7882353f,
            0,
            0,
            0,
            222,
            0,
            -.7921569f,
            0,
            0,
            229,
            0,
            0,
            -.7960784f,
            0,
            242,
            0,
            0,
            0,
            1,
            0
          });
  final android.util.LongSparseArray<Tile> tileKeys = new android.util.LongSparseArray<>();

  static final int TILE = 512;

  record Tile(int page, int width, int height, int x, int y, int w, int h) {}

  interface Host {
    void tile(Tile tile);

    void pageChanged(int page);

    void tap(int page, float x, float y);

    void select(int page, float x, float y, Integer anchor);
  }

  final List<PdfEngine.PageSize> pages;
  final Host host;
  final AppPalette palette;
  final Paint paint = new Paint(3);
  final Set<Tile> pending = new HashSet<>();
  final LruCache<Tile, Bitmap> tiles;
  final OverScroller fling;
  final ScaleGestureDetector scale;
  final GestureDetector gestures;
  PdfPageLayout layout;
  float zoom = 1, sx, sy;
  int visiblePage = -1, highlightPage = -1;
  boolean night, closed, draggingSelection;
  Integer anchor;
  PdfEngine.Selection selection;
  List<RectF> highlights = Collections.emptyList();
  DocRef initial;
  long lastSelection;

  PdfCanvas(
      Context context,
      List<PdfEngine.PageSize> pages,
      DocRef initial,
      AppPalette palette,
      Host host) {
    super(context);
    this.pages = pages;
    this.initial = initial.copy();
    this.palette = palette;
    this.host = host;
    zoom = PdfPageLayout.clamp(initial.pdfZoom, 1, 5);
    tiles =
        new LruCache<>(
            (int)
                Math.max(
                    8 * 1024 * 1024,
                    Math.min(32 * 1024 * 1024, Runtime.getRuntime().maxMemory() / 6))) {
          @Override
          protected int sizeOf(Tile key, Bitmap bitmap) {
            return bitmap.getAllocationByteCount();
          }
        };
    fling = new OverScroller(context);
    setFocusable(true);
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    scale =
        new ScaleGestureDetector(
            context,
            new ScaleGestureDetector.SimpleOnScaleGestureListener() {
              @Override
              public boolean onScale(ScaleGestureDetector detector) {
                setZoom(
                    zoom * detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                return true;
              }
            });
    gestures =
        new GestureDetector(
            context,
            new GestureDetector.SimpleOnGestureListener() {
              @Override
              public boolean onDown(android.view.MotionEvent e) {
                fling.forceFinished(true);
                return true;
              }

              @Override
              public boolean onScroll(
                  android.view.MotionEvent first, android.view.MotionEvent e, float dx, float dy) {
                if (!scale.isInProgress()) scroll(dx, dy);
                return true;
              }

              @Override
              public boolean onFling(
                  android.view.MotionEvent first, android.view.MotionEvent e, float vx, float vy) {
                if (layout != null) {
                  fling.fling(
                      (int) sx,
                      (int) sy,
                      (int) -vx,
                      (int) -vy,
                      0,
                      (int) Math.max(0, layout.width - getWidth() + gap() * 2),
                      0,
                      (int) maxScroll());
                  postInvalidateOnAnimation();
                }
                return true;
              }

              @Override
              public boolean onDoubleTap(android.view.MotionEvent e) {
                setZoom(zoom > 1.5f ? 1 : 2.5f, e.getX(), e.getY());
                return true;
              }

              @Override
              public boolean onSingleTapConfirmed(android.view.MotionEvent e) {
                performClick();
                if (selection != null) {
                  clearSelection();
                  return true;
                }
                hit(e.getX(), e.getY(), false, null);
                return true;
              }

              @Override
              public void onLongPress(android.view.MotionEvent e) {
                if (!scale.isInProgress()) hit(e.getX(), e.getY(), true, null);
              }
            });
  }

  int gap() {
    return Math.round(12 * getResources().getDisplayMetrics().density);
  }

  float left() {
    return Math.max(gap(), (getWidth() - layout.width) / 2f);
  }

  @Override
  protected void onSizeChanged(int w, int h, int oldW, int oldH) {
    DocRef position = initial;
    if (position == null && layout != null) {
      position = new DocRef("");
      save(position);
    }
    layout = new PdfPageLayout(pages, Math.max(1, w - gap() * 2) * zoom, gap());
    if (position != null) restore(position);
    initial = null;
    constrain();
    invalidate();
  }

  void restore(DocRef ref) {
    int page = Math.max(0, Math.min(pages.size() - 1, ref.pdfPage));
    sy = layout.top[page] + PdfPageLayout.clamp(ref.pdfOffset, 0, 1) * layout.height[page];
    sx = PdfPageLayout.clamp(ref.pdfX, 0, 1) * layout.width;
    constrain();
  }

  void position(DocRef ref) {
    if (layout == null) {
      initial = ref.copy();
      zoom = PdfPageLayout.clamp(ref.pdfZoom, 1, 5);
      return;
    }
    setZoom(ref.pdfZoom, getWidth() / 2f, getHeight() / 2f);
    restore(ref);
    notifyPage();
    invalidate();
  }

  void save(DocRef ref) {
    ref.pdfZoom = zoom;
    if (layout != null) {
      int p = layout.pageAt(sy + gap());
      ref.pdfPage = p;
      ref.pdfOffset = PdfPageLayout.clamp((sy - layout.top[p]) / layout.height[p], 0, 1);
      ref.pdfX = PdfPageLayout.clamp(sx / layout.width, 0, 1);
    }
  }

  void setZoom(float value, float focusX, float focusY) {
    if (layout == null) return;
    float next = PdfPageLayout.clamp(value, 1, 5);
    if (Math.abs(next - zoom) < .005f) return;
    fling.forceFinished(true);
    int p = layout.pageAt(sy + focusY);
    float relative = (sy + focusY - layout.top[p]) / layout.height[p];
    float oldWidth = layout.width;
    float localX = (sx + focusX - left()) / oldWidth;
    zoom = next;
    layout = new PdfPageLayout(pages, Math.max(1, getWidth() - gap() * 2) * zoom, gap());
    sx = localX * layout.width - focusX + left();
    sy = layout.top[p] + relative * layout.height[p] - focusY;
    constrain();
    invalidate();
  }

  void fit() {
    setZoom(1, getWidth() / 2f, getHeight() / 2f);
  }

  void go(int page, float fraction) {
    if (layout == null) {
      initial.pdfPage = Math.max(0, Math.min(pages.size() - 1, page));
      initial.pdfOffset = fraction;
      return;
    }
    fling.forceFinished(true);
    page = Math.max(0, Math.min(pages.size() - 1, page));
    sy = layout.top[page] + PdfPageLayout.clamp(fraction, 0, 1) * layout.height[page];
    constrain();
    notifyPage();
    invalidate();
  }

  void scroll(float dx, float dy) {
    if (layout == null) return;
    sx += dx;
    sy += dy;
    constrain();
    notifyPage();
    invalidate();
  }

  float maxScroll() {
    return Math.max(layout.total - getHeight(), layout.top[pages.size() - 1]);
  }

  void constrain() {
    if (layout != null) {
      sx = PdfPageLayout.clamp(sx, 0, layout.width + gap() * 2 - getWidth());
      sy = PdfPageLayout.clamp(sy, 0, maxScroll());
    }
  }

  int currentPage() {
    return layout == null ? initial == null ? 0 : initial.pdfPage : layout.pageAt(sy + gap());
  }

  void notifyPage() {
    int p = currentPage();
    if (p != visiblePage) {
      visiblePage = p;
      setContentDescription(getResources().getString(R.string.pdf_page_of, p + 1, pages.size()));
      host.pageChanged(p);
    }
  }

  @Override
  public void computeScroll() {
    if (fling.computeScrollOffset()) {
      sx = fling.getCurrX();
      sy = fling.getCurrY();
      notifyPage();
      postInvalidateOnAnimation();
    }
  }

  @Override
  protected void onDraw(Canvas canvas) {
    canvas.drawColor(palette.background());
    if (layout == null || closed) return;
    notifyPage();
    int first = layout.pageAt(sy), last = layout.pageAt(sy + getHeight());
    float left = left() - sx;
    paint.setColorFilter(night ? NIGHT_FILTER : null);
    for (int p = first; p <= last; p++) {
      float top = layout.top[p] - sy;
      int width = Math.max(1, Math.round(layout.width)),
          height = Math.max(1, Math.round(layout.height[p]));
      paint.setColor(night ? palette.codeBackground() : Color.WHITE);
      ColorFilter filter = paint.getColorFilter();
      paint.setColorFilter(null);
      canvas.drawRect(left, top, left + width, top + height, paint);
      paint.setColorFilter(filter);
      int x0 = Math.max(0, (int) (-left) / TILE),
          x1 = Math.min((width - 1) / TILE, (int) (getWidth() - left) / TILE);
      int y0 = Math.max(0, (int) (-top) / TILE),
          y1 = Math.min((height - 1) / TILE, (int) (getHeight() - top) / TILE);
      for (int y = y0; y <= y1; y++)
        for (int x = x0; x <= x1; x++) {
          Tile tile =
              tile(
                  p,
                  width,
                  height,
                  x * TILE,
                  y * TILE,
                  Math.min(TILE, width - x * TILE),
                  Math.min(TILE, height - y * TILE));
          Bitmap b = tiles.get(tile);
          if (b != null && !b.isRecycled())
            canvas.drawBitmap(b, left + tile.x(), top + tile.y(), paint);
          else if (pending.size() < 48 && pending.add(tile)) host.tile(tile);
        }
    }
    paint.setColorFilter(null);
    drawBounds(canvas, highlightPage, highlights, 0x77EBAE35);
    if (selection != null) {
      drawBounds(canvas, selection.page(), selection.bounds(), 0x776E98FF);
      paint.setColor(palette.accent());
      if (!selection.bounds().isEmpty()) {
        RectF a = selection.bounds().get(0),
            b = selection.bounds().get(selection.bounds().size() - 1);
        float y = layout.top[selection.page()] - sy;
        canvas.drawCircle(
            left + a.left * layout.width,
            y + a.bottom * layout.height[selection.page()],
            gap() * .65f,
            paint);
        canvas.drawCircle(
            left + b.right * layout.width,
            y + b.bottom * layout.height[selection.page()],
            gap() * .65f,
            paint);
      }
    }
  }

  Tile tile(int page, int width, int height, int x, int y, int w, int h) {
    long key = ((long) page << 50) | ((long) width << 32) | ((long) (x / TILE) << 23) | (y / TILE);
    Tile result = tileKeys.get(key);
    if (result == null || result.height() != height || result.w() != w || result.h() != h) {
      if (tileKeys.size() >= 512) tileKeys.clear();
      result = new Tile(page, width, height, x, y, w, h);
      tileKeys.put(key, result);
    }
    return result;
  }

  void drawBounds(Canvas canvas, int page, List<RectF> bounds, int color) {
    if (page < 0 || page >= pages.size()) return;
    paint.setColor(color);
    float top = layout.top[page] - sy, left = left() - sx;
    for (RectF r : bounds)
      canvas.drawRect(
          left + r.left * layout.width,
          top + r.top * layout.height[page],
          left + r.right * layout.width,
          top + r.bottom * layout.height[page],
          paint);
  }

  void tileReady(Tile tile, Bitmap bitmap) {
    pending.remove(tile);
    if (closed) {
      if (bitmap != null) bitmap.recycle();
      return;
    }
    if (bitmap != null) tiles.put(tile, bitmap);
    invalidate();
  }

  boolean wanted(Tile tile) {
    return !closed
        && layout != null
        && Math.round(layout.width) == tile.width()
        && tile.page() >= layout.pageAt(sy) - 1
        && tile.page() <= layout.pageAt(sy + getHeight()) + 1;
  }

  void highlight(int page, List<RectF> bounds) {
    highlightPage = page;
    highlights = bounds;
    if (!bounds.isEmpty() && layout != null) {
      go(page, bounds.get(0).top);
      sy = Math.max(0, sy - getHeight() * .25f);
      constrain();
    }
    invalidate();
  }

  void clearSelection() {
    selection = null;
    anchor = null;
    invalidate();
  }

  void hit(float x, float y, boolean select, Integer anchor) {
    if (layout == null) return;
    int p = layout.pageAt(y + sy);
    float nx = (x + sx - left()) / layout.width, ny = (y + sy - layout.top[p]) / layout.height[p];
    if (nx < 0 || nx > 1 || ny < 0 || ny > 1) return;
    if (select) host.select(p, nx, ny, anchor);
    else host.tap(p, nx, ny);
  }

  @Override
  @android.annotation.SuppressLint(
      "ClickableViewAccessibility") // GestureDetector calls performClick in onSingleTapConfirmed.
  public boolean onTouchEvent(android.view.MotionEvent event) {
    if (closed) return false;
    if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN
        && selection != null
        && layout != null
        && !selection.bounds().isEmpty()) {
      RectF a = selection.bounds().get(0),
          b = selection.bounds().get(selection.bounds().size() - 1);
      float x = event.getX() + sx - left(), y = event.getY() + sy - layout.top[selection.page()];
      float threshold = gap() * 2.5f;
      if (Math.hypot(x - a.left * layout.width, y - a.bottom * layout.height[selection.page()])
          < threshold) {
        draggingSelection = true;
        anchor = selection.end() - 1;
      } else if (Math.hypot(
              x - b.right * layout.width, y - b.bottom * layout.height[selection.page()])
          < threshold) {
        draggingSelection = true;
        anchor = selection.start();
      }
    }
    if (draggingSelection) {
      if (event.getActionMasked() == android.view.MotionEvent.ACTION_MOVE) {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastSelection > 70) {
          lastSelection = now;
          hit(event.getX(), event.getY(), true, anchor);
        }
        if (event.getY() < gap() * 3) scroll(0, -gap());
        if (event.getY() > getHeight() - gap() * 3) scroll(0, gap());
      }
      if (event.getActionMasked() == android.view.MotionEvent.ACTION_UP
          || event.getActionMasked() == android.view.MotionEvent.ACTION_CANCEL)
        draggingSelection = false;
      return true;
    }
    scale.onTouchEvent(event);
    if (!scale.isInProgress()) gestures.onTouchEvent(event);
    return true;
  }

  @Override
  public boolean performClick() {
    super.performClick();
    return true;
  }

  @Override
  public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
    super.onInitializeAccessibilityNodeInfo(info);
    info.setScrollable(true);
    info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
    info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
  }

  @Override
  public boolean performAccessibilityAction(int action, Bundle args) {
    if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
      scroll(0, getHeight() * .8f);
      return true;
    }
    if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
      scroll(0, -getHeight() * .8f);
      return true;
    }
    return super.performAccessibilityAction(action, args);
  }

  void close() {
    closed = true;
    fling.forceFinished(true);
    tiles.evictAll();
    tileKeys.clear();
    pending.clear();
    clearSelection();
  }
}
