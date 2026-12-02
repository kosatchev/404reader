package app.reader404;

import app.reader404.formats.PdfMargins;
import app.reader404.formats.PdfReadMode;
import app.reader404.media.ImageCodec;
import app.reader404.media.ImageSettings;
import app.reader404.media.VideoKinds;
import app.reader404.reader.PageZoom;
import app.reader404.storage.DirectoryIndex;
import app.reader404.storage.DocRef;
import app.reader404.ui.ZoomTransition;

import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.view.*;
import android.widget.OverScroller;
import java.util.*;

/** A viewport anchored to a local row, never an array of all album page geometries. */
public final class GalleryCanvas extends View implements Drawable.Callback {
  public record Cell(int page, RectF rect, RectF content) {}

  public final ImageReaderSession host;
  public final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
  public final GestureDetector gestures;
  public final ScaleGestureDetector scale;
  public final OverScroller scroller;
  public final List<Cell> cells = new ArrayList<>();
  public int anchor, focused, count = 1, columns, lastScroll;
  public float top, panX, zoom = 1, startOffset;
  public String zoomMode;
  public final ZoomTransition zoomTransition = new ZoomTransition();
  public boolean crop, scaling, multi, touching, restoring = true;
  public PdfReadMode mode;

  public GalleryCanvas(ImageReaderSession session, DocRef initial) {
    super(session.a);
    host = session;
    zoom = PageZoom.clamp(initial.pdfZoom);
    zoomMode =
        initial.pageZoomMode.isEmpty()
            ? (VideoKinds.supported(initial.name, initial.mime) ? "fit" : "free")
            : initial.pageZoomMode;
    panX = initial.pdfX;
    startOffset = Float.isFinite(initial.pdfOffset) ? Math.max(0, initial.pdfOffset) : 0;
    columns = Math.max(2, Math.min(6, host.a.prefs.getInt("image_thumbnail_columns", 3)));
    crop = host.a.prefs.getBoolean("image_crop_margins", false);
    mode = PdfReadMode.from(host.a.prefs.getString("image_read_mode", "continuous"));
    setBackgroundColor(host.a.bg);
    setFocusable(true);
    setContentDescription(host.a.s(R.string.images_section));
    scroller = new OverScroller(getContext());
    scale =
        new ScaleGestureDetector(
            getContext(),
            new ScaleGestureDetector.SimpleOnScaleGestureListener() {
              public boolean onScaleBegin(ScaleGestureDetector d) {
                cancelZoom();
                scaling = true;
                host.video.motionStarted();
                scroller.forceFinished(true);
                return true;
              }

              public boolean onScale(ScaleGestureDetector d) {
                setZoom(zoom * d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                return true;
              }

              public void onScaleEnd(ScaleGestureDetector d) {
                scaling = false;
                if (grid()) zoom = 1f / columns;
                else if (zoom < metrics(focused).factor(PageZoom.Mode.FIT))
                  setZoom(metrics(focused).factor(PageZoom.Mode.FIT), d.getFocusX(), d.getFocusY());
                invalidate();
              }
            });
    scale.setQuickScaleEnabled(false);
    gestures =
        new GestureDetector(
            getContext(),
            new GestureDetector.SimpleOnGestureListener() {
              public boolean onDown(android.view.MotionEvent e) {
                scroller.forceFinished(true);
                return true;
              }

              public boolean onScroll(
                  android.view.MotionEvent first, android.view.MotionEvent e, float dx, float dy) {
                if (!scaling) {
                  panX =
                      Math.max(0, Math.min(Math.max(0, getWidth() * zoom - getWidth()), panX + dx));
                  move(dy);
                }
                return true;
              }

              public boolean onSingleTapConfirmed(android.view.MotionEvent e) {
                if (grid()) {
                  Cell c = at(e.getX(), e.getY());
                  if (c != null) {
                    zoomMode = "free";
                    go(c.page());
                    zoomTo(PageZoom.Mode.FIT);
                  }
                } else host.video.singleTap(e.getX(), e.getY());
                performClick();
                return true;
              }

              public boolean onDoubleTap(android.view.MotionEvent e) {
                Cell tapped = at(e.getX(), e.getY());
                if (grid() && tapped != null) {
                  zoomMode = "free";
                  go(tapped.page());
                  zoomTo(PageZoom.Mode.FIT);
                } else
                  zoomTo(
                      PageZoom.next(
                          zoom, host.a.prefs, metrics(tapped == null ? focused : tapped.page())),
                      e.getX(),
                      e.getY());
                return true;
              }

              public boolean onFling(
                  android.view.MotionEvent first,
                  android.view.MotionEvent end,
                  float vx,
                  float vy) {
                if (first == null || scaling) return false;
                if (!grid()
                    && Math.abs(vx) > Math.abs(vy) * 1.3f
                    && Math.abs(end.getX() - first.getX()) > getWidth() * .12f
                    && zoom <= 1.05f) {
                  host.turn(vx < 0 ? 1 : -1);
                  return true;
                }
                if (mode == PdfReadMode.PAGED
                    && !grid()
                    && zoom <= 1.05f
                    && Math.abs(vy) > Math.abs(vx) * 1.5f
                    && Math.abs(end.getY() - first.getY()) > host.a.dp(40)
                    && (vy < 0 && top <= Math.min(0, getHeight() - rowHeight(focused)) + 1
                        || vy > 0 && top >= -1)) {
                  host.turn(vy < 0 ? 1 : -1);
                  return true;
                }
                lastScroll = 0;
                scroller.fling(0, 0, 0, Math.round(-vy), 0, 0, -1000000, 1000000);
                postInvalidateOnAnimation();
                return true;
              }
            });
  }

  public boolean grid() {
    return "grid".equals(zoomMode);
  }

  public int step() {
    return grid() ? columns : 1;
  }

  public float gap() {
    return crop && !grid() ? 0 : host.a.dp(grid() ? 6 : 10);
  }

  public PdfMargins.Bounds bounds(int page) {
    ImageReaderSession.Photo p = host.photo(page);
    return crop && p != null && !host.isVideo(page) ? p.margins() : PdfMargins.Bounds.FULL;
  }

  public float ratio(int page) {
    ImageReaderSession.Photo p = host.photo(page);
    PdfMargins.Bounds b = bounds(page);
    return p == null ? 1.414f : p.metadata().ratio() * b.height() / b.width();
  }

  public float rowHeight(int page) {
    if (grid()) return getWidth() / (float) columns * 1.25f;
    float height = getWidth() * ratio(page);
    return Math.max(16, Math.min(2000000, height * zoom));
  }

  public int currentPage() {
    return focused;
  }

  public void reindex(int page, int n, boolean refresh) {
    count = n;
    anchor = focused = Math.max(0, Math.min(Math.max(0, n - 1), page));
    if (grid()) anchor = anchor / columns * columns;
    cells.clear();
    if (refresh) {
      top = 0;
      restoring = false;
    }
    invalidate();
  }

  public void restorePosition(float offset) {
    startOffset = offset;
    panX /= Math.max(1, getWidth());
    top = 0;
    restoring = true;
    invalidate();
  }

  public void preserveCentre(float oldHeight) {
    if (grid() || restoring || scaling) return;
    for (Cell cell : cells)
      if (cell.page() == focused) {
        float fraction = (oldHeight / 2 - cell.rect().top) / Math.max(1, cell.rect().height());
        anchor = focused;
        top = getHeight() / 2f - fraction * rowHeight(focused);
        break;
      }
  }

  public void dataChanged() {
    refreshPreset();
    preserveCentre(getHeight());
    normalize();
    invalidate();
  }

  @Override
  protected void onSizeChanged(int w, int h, int oldw, int oldh) {
    super.onSizeChanged(w, h, oldw, oldh);
    refreshPreset();
    if (oldw > 0 && !restoring) {
      panX = panX * w / oldw;
      preserveCentre(oldh);
      normalize();
    }
  }

  public void go(int page) {
    if (count == 0) return;
    cancelZoom();
    host.video.motionStarted();
    scroller.forceFinished(true);
    focused = Math.max(0, Math.min(count - 1, page));
    anchor = grid() ? focused / columns * columns : focused;
    top = 0;
    panX = 0;
    startOffset = 0;
    restoring = true;
    host.positionChanged();
    invalidate();
  }

  public void setMode(PdfReadMode value) {
    int page = focused;
    mode = value;
    go(page);
  }

  public Cell at(float x, float y) {
    for (Cell c : cells) if (c.rect().contains(x, y)) return c;
    return null;
  }

  public PageZoom.Metrics metrics(int page) {
    ImageReaderSession.Photo photo = host.photo(page);
    PdfMargins.Bounds b = bounds(page);
    var screen = getResources().getDisplayMetrics();
    float width = photo == null ? Math.max(1, getWidth()) : photo.metadata().width() * b.width();
    float height = photo == null ? width * 1.414f : photo.metadata().height() * b.height();
    DirectoryIndex.Row row = host.row(page);
    Float dpi = row == null ? null : host.resolutions.get(row.uri());
    return new PageZoom.Metrics(
        width,
        height,
        getWidth(),
        getHeight(),
        screen.density,
        screen.xdpi,
        dpi == null ? 160 : dpi,
        true);
  }

  public void refreshPreset() {
    PageZoom.Mode mode = PageZoom.Mode.from(zoomMode);
    if (mode != null && !zoomTransition.running() && getWidth() > 0 && getHeight() > 0)
      zoom = metrics(focused).factor(mode);
  }

  public void cancelZoom() {
    if (zoomTransition.running()) {
      zoomMode = "free";
      zoomTransition.cancel();
    }
    scaling = false;
  }

  public void setZoom(float value, float x, float y) {
    boolean before = grid();
    if (before && value > 1f / columns * 1.35f) {
      zoomMode = "free";
      value = metrics(focused).factor(PageZoom.Mode.FIT);
    } else if (!before && value < metrics(focused).factor(PageZoom.Mode.FIT) * .72f) {
      zoomMode = "grid";
      value = 1f / columns;
    } else if (!before) zoomMode = "free";
    applyZoom(value, x, y, before);
  }

  public void applyZoom(float value, float x, float y, boolean wasGrid) {
    host.video.motionStarted();
    Cell c = at(x, y);
    int page = c == null ? focused : c.page();
    float fraction = c == null ? 0 : (y - c.rect().top) / Math.max(1, c.rect().height());
    float old = zoom;
    zoom = PageZoom.clamp(value);
    anchor = grid() ? page / columns * columns : page;
    top = y - fraction * rowHeight(anchor);
    panX =
        grid() != wasGrid
            ? 0
            : Math.max(
                0,
                Math.min(
                    Math.max(0, getWidth() * zoom - getWidth()),
                    (panX + x) * zoom / Math.max(PageZoom.MIN, old) - x));
    restoring = false;
    normalize();
    host.positionChanged();
    invalidate();
  }

  public void zoomTo(PageZoom.Mode mode) {
    zoomTo(mode, getWidth() / 2f, getHeight() / 2f, focused);
  }

  public void zoomTo(PageZoom.Mode mode, float x, float y) {
    Cell tapped = at(x, y);
    zoomTo(mode, x, y, tapped == null ? focused : tapped.page());
  }

  public void zoomTo(PageZoom.Mode mode, float x, float y, int page) {
    cancelZoom();
    Cell c = null;
    for (Cell candidate : cells)
      if (candidate.page() == page) {
        c = candidate;
        break;
      }
    float fraction = c == null ? .5f : (y - c.rect().top) / Math.max(1, c.rect().height());
    float sourceX = c == null ? .5f : (x - c.content().left) / Math.max(1, c.content().width());
    if (mode == PageZoom.Mode.FIT) {
      fraction = .5f;
      sourceX = .5f;
      x = getWidth() / 2f;
      y = getHeight() / 2f;
    }
    final float focusX = x, focusY = y, vertical = fraction, horizontal = sourceX;
    focused = anchor = page;
    float from = zoom, to = metrics(page).factor(mode);
    zoomMode = mode.id;
    scaling = true;
    restoring = false;
    scroller.forceFinished(true);
    host.video.motionStarted();
    zoomTransition.start(
        getContext(),
        from,
        to,
        value -> {
          if (host.closed) return;
          zoom = value;
          anchor = page;
          top = focusY - vertical * rowHeight(page);
          float width = getWidth() * zoom;
          float centered = Math.max(0, (getWidth() - width) / 2);
          panX =
              Math.max(
                  0,
                  Math.min(
                      Math.max(0, width - getWidth()), centered + horizontal * width - focusX));
          normalize();
          invalidate();
        },
        () -> {
          scaling = false;
          if (!host.closed) {
            refreshPreset();
            host.positionChanged();
            invalidate();
          }
        });
  }

  public void thumbnails() {
    cancelZoom();
    int page = focused;
    zoomMode = "grid";
    zoom = 1f / columns;
    anchor = page / columns * columns;
    top = 0;
    panX = 0;
    restoring = false;
    normalize();
    host.video.motionStarted();
    host.positionChanged();
    invalidate();
  }

  public void move(float dy) {
    host.video.motionStarted();
    top -= dy;
    restoring = false;
    normalize();
    host.positionChanged();
    invalidate();
  }

  public void normalize() {
    if (getWidth() == 0 || count == 0) return;
    if (mode == PdfReadMode.PAGED && !grid()) {
      anchor = focused;
      float h = rowHeight(anchor);
      top = Math.max(Math.min(0, getHeight() - h), Math.min(0, top));
      return;
    }
    int step = step();
    anchor = Math.max(0, Math.min(count - 1, anchor));
    if (grid()) anchor = anchor / columns * columns;
    int walked = 0;
    while (top + rowHeight(anchor) + gap() < 0 && anchor + step < count && walked++ < 64) {
      top += rowHeight(anchor) + gap();
      anchor += step;
    }
    while (top > 0 && anchor >= step && walked++ < 128) {
      anchor -= step;
      top -= rowHeight(anchor) + gap();
    }
    if (walked >= 64 && top < -getHeight() * 4f) {
      int skip =
          Math.min(
              (count - 1 - anchor) / step, Math.max(0, (int) (-top / (rowHeight(anchor) + gap()))));
      anchor += skip * step;
      top += skip * (rowHeight(anchor) + gap());
    }
    if (anchor == 0)
      top = Math.min(grid() ? 0 : Math.max(0, (getHeight() - rowHeight(0)) / 2), top);
    if (anchor + step >= count) top = Math.max(Math.min(0, getHeight() - rowHeight(anchor)), top);
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    if (count == 0 || getWidth() == 0) return;
    if (restoring && host.photo(anchor) != null) {
      top = -startOffset * rowHeight(anchor);
      if (!grid() && mode == PdfReadMode.CONTINUOUS && startOffset == 0)
        top = Math.max(0, (getHeight() - rowHeight(anchor)) / 2);
      panX = Math.max(0, Math.min(getWidth() * zoom - getWidth(), panX * getWidth()));
      restoring = false;
    }
    normalize();
    cells.clear();
    boolean grid = grid();
    float h = getHeight();
    int step = step(), start = anchor;
    float y = top;
    int preload = ImageSettings.preload(host.a.prefs);
    float margin = preload * h;
    // Walk backwards by at most the configured viewport margin, independent of album size.
    int visited = 0;
    if (mode != PdfReadMode.PAGED || grid)
      while (y > -margin && start >= step && visited++ < 96) {
        start -= step;
        y -= rowHeight(start) + gap();
      }
    List<ImageReaderSession.Want> requests = new ArrayList<>();
    float closest = Float.MAX_VALUE;
    int center = focused;
    for (int row = start; row < count && y < h + margin && visited++ < 256; row += step) {
      float rh = rowHeight(row);
      for (int col = 0; col < step && row + col < count; col++) {
        int page = row + col;
        float cw = grid ? getWidth() / (float) columns : getWidth() * zoom;
        float left = grid ? col * cw : Math.max(0, (getWidth() - cw) / 2) - panX, cellTop = y;
        if (mode == PdfReadMode.PAGED && !grid && rh < h) cellTop += (h - rh) / 2;
        RectF rect =
            new RectF(
                left + (grid ? gap() / 2 : 0),
                cellTop,
                left + cw - (grid ? gap() / 2 : 0),
                cellTop + rh - (grid ? gap() : 0));
        RectF content = new RectF(rect);
        if (grid || host.isVideo(page)) {
          if (grid) content.bottom -= host.a.dp(22);
          float ratio = ratio(page), fit = Math.min(content.width(), content.height() / ratio);
          float ch = fit * ratio;
          float cx = content.centerX(), cy = content.centerY();
          content.set(cx - fit / 2, cy - ch / 2, cx + fit / 2, cy + ch / 2);
        }
        boolean visible = rect.bottom > 0 && rect.top < h;
        if (visible) {
          Cell cell = new Cell(page, rect, content);
          cells.add(cell);
          float distance =
              content.contains(getWidth() / 2f, h / 2)
                  ? -1
                  : (float)
                      Math.hypot(content.centerY() - h / 2, content.centerX() - getWidth() / 2f);
          if (distance < closest) {
            closest = distance;
            center = page;
          }
          paint.setColor(host.a.surface);
          canvas.drawRect(rect, paint);
          paint.setColor(host.a.muted);
          ImageReaderSession.Photo photo = host.photo(page);
          ImageCodec.Raster poster = host.poster(page), region = host.region(page);
          if (poster != null) draw(canvas, poster, content, bounds(page));
          if (region != null && !grid) draw(canvas, region, content, bounds(page));
          if (photo != null && !photo.error().isEmpty()) {
            paint.setTextSize(host.a.dp(14));
            canvas.drawText(
                host.a.s(R.string.image_invalid),
                rect.left + host.a.dp(8),
                Math.max(host.a.dp(24), rect.centerY()),
                paint);
          }
          if (host.isVideo(page) && grid) {
            paint.setColor(0xbb000000);
            canvas.drawRect(
                content.left, content.bottom - host.a.dp(24), content.right, content.bottom, paint);
            paint.setColor(Color.WHITE);
            paint.setTextSize(host.a.dp(12));
            String duration =
                photo == null || photo.duration() <= 0 ? "" : GalleryVideo.clock(photo.duration());
            canvas.drawText(
                "▶ " + duration, content.left + host.a.dp(4), content.bottom - host.a.dp(6), paint);
          }
          if (grid) {
            paint.setTextSize(host.a.dp(12));
            paint.setColor(host.a.muted);
            canvas.drawText(
                Integer.toString(page + 1),
                rect.left + host.a.dp(4),
                rect.bottom - host.a.dp(4),
                paint);
          }
        }
        RectF area = new RectF(0, 0, 1, 1);
        PdfMargins.Bounds cropBounds = bounds(page);
        if (visible && !grid) {
          RectF clip = new RectF(content);
          if (clip.intersect(0, 0, getWidth(), h)) {
            area.set(
                cropBounds.left()
                    + (clip.left - content.left) / content.width() * cropBounds.width(),
                cropBounds.top()
                    + (clip.top - content.top) / content.height() * cropBounds.height(),
                cropBounds.left()
                    + (clip.right - content.left) / content.width() * cropBounds.width(),
                cropBounds.top()
                    + (clip.bottom - content.top) / content.height() * cropBounds.height());
          }
        }
        float
            visibleW = Math.max(0, Math.min(content.right, getWidth()) - Math.max(content.left, 0)),
            visibleH = Math.max(0, Math.min(content.bottom, h) - Math.max(content.top, 0));
        int pixels =
            visible
                ? Math.max(
                    4096, (int) Math.min(ImageCodec.MAX_PIXELS, (double) visibleW * visibleH * 1.3))
                : 60000;
        requests.add(new ImageReaderSession.Want(page, area, pixels, visible));
      }
      if (mode == PdfReadMode.PAGED && !grid) break;
      y += rh + gap();
    }
    focused = center;
    ImageCodec.Animation animation = host.animation;
    if (animation != null
        && host.foreground
        && host.animationsEnabled
        && !grid
        && center == host.animationPage)
      for (Cell c : cells)
        if (c.page() == center) {
          canvas.save();
          canvas.clipRect(c.content());
          RectF destination = destination(new RectF(0, 0, 1, 1), c.content(), bounds(center));
          canvas.translate(destination.left, destination.top);
          Rect b = animation.drawable().getBounds();
          canvas.scale(
              destination.width() / Math.max(1, b.width()),
              destination.height() / Math.max(1, b.height()));
          animation.drawable().draw(canvas);
          canvas.restore();
          break;
        }
    if (mode == PdfReadMode.PAGED && !grid)
      for (int delta = 1; delta <= preload; delta++)
        for (int direction : new int[] {-1, 1}) {
          int nearby = center + delta * direction;
          if (nearby >= 0 && nearby < count)
            requests.add(new ImageReaderSession.Want(nearby, new RectF(0, 0, 1, 1), 60000, false));
        }
    long visiblePixels = 0;
    for (ImageReaderSession.Want w : requests) if (w.visible()) visiblePixels += w.pixels();
    if (visiblePixels > 3000000) {
      float factor = 3000000f / visiblePixels;
      for (int i = 0; i < requests.size(); i++) {
        ImageReaderSession.Want w = requests.get(i);
        if (w.visible())
          requests.set(
              i,
              new ImageReaderSession.Want(
                  w.page(), w.area(), Math.max(1024, (int) (w.pixels() * factor)), true));
      }
    }
    final int middle = center;
    requests.sort(
        Comparator.<ImageReaderSession.Want>comparingInt(w -> w.visible() ? 0 : 1)
            .thenComparingInt(w -> Math.abs(w.page() - middle)));
    List<ImageReaderSession.Want> bounded = new ArrayList<>();
    long budget = 0;
    for (ImageReaderSession.Want w : requests) {
      long cost = Math.min(120000, w.pixels());
      if (bounded.size() >= 128 || !w.visible() && budget + cost > 2700000) continue;
      bounded.add(w);
      budget += cost;
    }
    host.wanted(bounded, center);
  }

  public static RectF destination(RectF area, RectF content, PdfMargins.Bounds crop) {
    return new RectF(
        content.left + (area.left - crop.left()) / crop.width() * content.width(),
        content.top + (area.top - crop.top()) / crop.height() * content.height(),
        content.left + (area.right - crop.left()) / crop.width() * content.width(),
        content.top + (area.bottom - crop.top()) / crop.height() * content.height());
  }

  public void draw(Canvas canvas, ImageCodec.Raster raster, RectF content, PdfMargins.Bounds crop) {
    if (raster.bitmap().isRecycled()) return;
    canvas.save();
    canvas.clipRect(content);
    canvas.drawBitmap(raster.bitmap(), null, destination(raster.area(), content, crop), paint);
    canvas.restore();
  }

  public void save(DocRef ref) {
    save(ref, focused);
  }

  public void save(DocRef ref, int page) {
    ref.pdfZoom = zoom;
    ref.pageZoomMode = zoomMode;
    ref.pdfPage = host.comic == null ? 0 : page;
    ref.pdfX = panX / Math.max(1, getWidth());
    for (Cell c : cells)
      if (c.page() == page) {
        ref.pdfOffset = Math.max(0, -c.rect().top / Math.max(1, c.rect().height()));
        break;
      }
  }

  @Override
  public boolean onTouchEvent(MotionEvent event) {
    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
      cancelZoom();
      multi = false;
      touching = true;
    }
    if (event.getActionMasked() == MotionEvent.ACTION_UP
        || event.getActionMasked() == MotionEvent.ACTION_CANCEL) touching = false;
    if (event.getPointerCount() > 1) multi = true;
    scale.onTouchEvent(event);
    if (!scale.isInProgress() && !multi) gestures.onTouchEvent(event);
    if ((event.getActionMasked() == MotionEvent.ACTION_UP
            || event.getActionMasked() == MotionEvent.ACTION_CANCEL)
        && !scaling) {
      normalize();
      invalidate();
    }
    return true;
  }

  @Override
  public boolean performClick() {
    super.performClick();
    return true;
  }

  @Override
  public void computeScroll() {
    if (scroller.computeScrollOffset()) {
      int y = scroller.getCurrY();
      move(y - lastScroll);
      lastScroll = y;
      postInvalidateOnAnimation();
    }
  }

  @Override
  public void invalidateDrawable(Drawable d) {
    postInvalidateOnAnimation();
  }

  @Override
  public void scheduleDrawable(Drawable d, Runnable what, long when) {
    postDelayed(what, Math.max(0, when - android.os.SystemClock.uptimeMillis()));
  }

  @Override
  public void unscheduleDrawable(Drawable d, Runnable what) {
    removeCallbacks(what);
  }
}
