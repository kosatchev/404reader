package app.reader404;

import app.reader404.formats.PdfEngine;
import app.reader404.formats.PdfMargins;
import app.reader404.formats.PdfPageLayout;
import app.reader404.formats.PdfReadMode;
import app.reader404.reader.AppPalette;
import app.reader404.reader.PageZoom;
import app.reader404.storage.DocRef;
import app.reader404.ui.ZoomTransition;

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
public @android.annotation.SuppressLint("ViewConstructor")
final class PdfCanvas extends View {
  public static final ColorMatrixColorFilter NIGHT_FILTER =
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
  public static final int TILE = 512;

  public record Tile(int page, int width, int height, int x, int y, int w, int h) {}

  public record Anchor(int page, float x, float y, float screenX, float screenY) {}

  public interface Host {
    public void tile(Tile tile);

    public void preview(int page);

    public void crop(int page);

    public void openPage(int page);

    public void pageChanged(int page);

    public void tap(int page, float x, float y);

    public void select(int page, float x, float y, Integer anchor);

    public default void selectionCleared() {}

    public default void scaleChanged() {}

    public default boolean bookmarkTurn(int direction) {
      return false;
    }
  }

  public final List<PdfEngine.PageSize> pages;
  public final Host host;
  public final AppPalette palette;
  public final Paint paint = new Paint(3), labelPaint = new Paint(3);
  public final android.util.LongSparseArray<Tile> tileKeys = new android.util.LongSparseArray<>();
  public final Set<Tile> pending = new HashSet<>();
  public final Set<Integer> previewPending = new HashSet<>(),
      previewFailed = new HashSet<>(),
      cropPending = new HashSet<>();
  public final LruCache<Tile, Bitmap> tiles;
  public final LruCache<Integer, Bitmap> previews;
  public final PdfMargins.Bounds[] margins;
  public final OverScroller fling;
  public final ScaleGestureDetector scale;
  public final GestureDetector gestures;
  public volatile Set<Tile> wantedTiles = Collections.emptySet();
  public volatile Set<Integer> wantedPages = Collections.emptySet();
  public volatile boolean closed;
  public PdfPageLayout layout;
  public PdfReadMode readMode;
  public int thumbnailColumns, focusedPage, visiblePage = -1, highlightPage = -1;
  public float zoom = 1, sx, sy;
  public String zoomMode;
  public boolean rasterUnits;
  public java.util.function.IntToDoubleFunction sourceDpi = page -> 160;
  public final ZoomTransition zoomTransition = new ZoomTransition();
  public boolean cropEnabled, night, scaling, draggingSelection;
  public Integer anchor;
  public PdfEngine.Selection selection;
  public List<RectF> highlights = Collections.emptyList();
  public DocRef initial;
  public long lastSelection;

  public PdfCanvas(
      Context context,
      List<PdfEngine.PageSize> pages,
      DocRef initial,
      AppPalette palette,
      Host host,
      int columns,
      boolean crop,
      PdfReadMode mode) {
    super(context);
    this.pages = pages;
    this.initial = initial.copy();
    this.palette = palette;
    this.host = host;
    thumbnailColumns = Math.max(2, Math.min(6, columns));
    cropEnabled = crop;
    readMode = mode;
    focusedPage = Math.max(0, Math.min(pages.size() - 1, initial.pdfPage));
    margins = new PdfMargins.Bounds[pages.size()];
    zoom = PageZoom.clamp(initial.pdfZoom);
    zoomMode = initial.pageZoomMode.isEmpty() ? "free" : initial.pageZoomMode;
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
    previews =
        new LruCache<>(
            (int)
                Math.max(
                    4 * 1024 * 1024,
                    Math.min(8 * 1024 * 1024, Runtime.getRuntime().maxMemory() / 16))) {
          @Override
          protected int sizeOf(Integer page, Bitmap bitmap) {
            return bitmap.getAllocationByteCount();
          }
        };
    labelPaint.setTextSize(12 * getResources().getDisplayMetrics().scaledDensity);
    labelPaint.setTextAlign(Paint.Align.CENTER);
    fling = new OverScroller(context);
    setFocusable(true);
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    scale =
        new ScaleGestureDetector(
            context,
            new ScaleGestureDetector.SimpleOnScaleGestureListener() {
              @Override
              public boolean onScaleBegin(ScaleGestureDetector d) {
                cancelZoom();
                scaling = true;
                draggingSelection = false;
                clearSelection();
                fling.forceFinished(true);
                wantedTiles = Collections.emptySet();
                return true;
              }

              @Override
              public boolean onScale(ScaleGestureDetector d) {
                setZoom(zoom * d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                return true;
              }

              @Override
              public void onScaleEnd(ScaleGestureDetector d) {
                scaling = false;
                if (overview()) zoom = minZoom();
                else if (zoom < metrics(focusedPage).factor(PageZoom.Mode.FIT))
                  setZoom(
                      metrics(focusedPage).factor(PageZoom.Mode.FIT), d.getFocusX(), d.getFocusY());
                host.scaleChanged();
                invalidate();
              }
            });
    scale.setQuickScaleEnabled(false);
    gestures =
        new GestureDetector(
            context,
            new GestureDetector.SimpleOnGestureListener() {
              @Override
              public boolean onDown(MotionEvent e) {
                fling.forceFinished(true);
                return true;
              }

              @Override
              public boolean onScroll(MotionEvent first, MotionEvent e, float dx, float dy) {
                if (!scaling) scroll(dx, dy);
                return true;
              }

              @Override
              public boolean onFling(MotionEvent first, MotionEvent e, float vx, float vy) {
                if (layout == null || scaling) return true;
                if (!overview()
                    && zoom <= 1.02f
                    && first != null
                    && Math.abs(vx) > Math.abs(vy) * 1.3f
                    && Math.abs(e.getX() - first.getX()) > Math.max(gap() * 3, getWidth() * .12f)) {
                  turn(vx < 0 ? 1 : -1);
                  return true;
                }
                if (layout.paged && zoom <= 1.02f && first != null) {
                  if (Math.abs(vx) > Math.abs(vy) * 1.25f
                      && Math.abs(e.getX() - first.getX()) > gap() * 3) {
                    turn(vx < 0 ? 1 : -1);
                    return true;
                  }
                  if (Math.abs(vy) > Math.abs(vx) * 1.5f
                      && Math.abs(e.getY() - first.getY()) > gap() * 4
                      && ((vy < 0 && sy >= maxScroll() - 1) || (vy > 0 && sy <= 1))) {
                    turn(vy < 0 ? 1 : -1);
                    return true;
                  }
                }
                fling.fling(
                    (int) sx,
                    (int) sy,
                    (int) -vx,
                    (int) -vy,
                    0,
                    (int) maxX(),
                    0,
                    (int) maxScroll());
                postInvalidateOnAnimation();
                return true;
              }

              @Override
              public boolean onDoubleTap(MotionEvent e) {
                if (overview()) openThumbnail(e.getX(), e.getY());
                else
                  zoomTo(
                      PageZoom.next(
                          zoom,
                          PageZoom.preferences(getContext()),
                          metrics(anchorAt(e.getX(), e.getY()).page())),
                      e.getX(),
                      e.getY());
                return true;
              }

              @Override
              public boolean onSingleTapConfirmed(MotionEvent e) {
                performClick();
                if (selection != null) {
                  clearSelection();
                  return true;
                }
                if (overview()) openThumbnail(e.getX(), e.getY());
                else hit(e.getX(), e.getY(), false, null);
                return true;
              }

              @Override
              public void onLongPress(MotionEvent e) {
                if (!scaling && !overview()) hit(e.getX(), e.getY(), true, null);
              }
            });
  }

  public int gap() {
    return Math.round(12 * getResources().getDisplayMetrics().density);
  }

  public float minZoom() {
    return 1f / thumbnailColumns;
  }

  public boolean overview() {
    return "grid".equals(zoomMode);
  }

  public float left() {
    return Math.max(gap(), (getWidth() - layout.span) / 2f);
  }

  public float pageLeft(int p) {
    return left() + layout.left[p] - sx;
  }

  public float fullLeft(int p) {
    return pageLeft(p) - layout.crops[p].left() * layout.fullWidth[p];
  }

  public float fullTop(int p) {
    return layout.top[p] - sy - layout.crops[p].top() * layout.fullHeight[p];
  }

  public float pointX(int p, float x) {
    return fullLeft(p) + x * layout.fullWidth[p];
  }

  public float pointY(int p, float y) {
    return fullTop(p) + y * layout.fullHeight[p];
  }

  public void rebuild() {
    int columns = overview() ? thumbnailColumns : 1;
    float factor = overview() ? 1f / columns : zoom;
    float width = Math.max(1, getWidth() - gap() * 2 - gap() * (columns - 1)) * factor;
    boolean paged = readMode == PdfReadMode.PAGED && !overview();
    float spacing = overview() || !cropEnabled ? gap() : 0;
    layout =
        new PdfPageLayout(
            pages,
            width,
            spacing,
            columns,
            cropEnabled ? margins : null,
            paged,
            focusedPage,
            overview() ? Math.max(gap() * 1.8f, labelPaint.getFontSpacing() + gap() * .5f) : 0);
    if (paged && layout.total < getHeight()) {
      layout.top[focusedPage] = Math.max(gap(), (getHeight() - layout.height[focusedPage]) / 2f);
      layout.rowTop[0] = layout.top[focusedPage];
    }
    // Grid columns use the same horizontal spacing even when a cropped reading strip has no gap.
    wantedTiles = Collections.emptySet();
    wantedPages = Collections.emptySet();
  }

  @Override
  protected void onSizeChanged(int w, int h, int oldW, int oldH) {
    DocRef position = initial;
    if (position == null && layout != null) {
      position = new DocRef("");
      save(position);
    }
    refreshPreset();
    rebuild();
    if (position != null) restore(position);
    initial = null;
    constrain();
    invalidate();
  }

  public void restore(DocRef ref) {
    focusedPage = Math.max(0, Math.min(pages.size() - 1, ref.pdfPage));
    if (layout.paged && layout.activePage != focusedPage) rebuild();
    var crop = layout.crops[focusedPage];
    sy =
        layout.top[focusedPage]
            + (PdfPageLayout.clamp(ref.pdfOffset, crop.top(), crop.bottom()) - crop.top())
                * layout.fullHeight[focusedPage];
    sx =
        (PdfPageLayout.clamp(ref.pdfX, crop.left(), crop.right()) - crop.left())
            * layout.fullWidth[focusedPage];
    constrain();
  }

  public void position(DocRef ref) {
    cancelZoom();
    zoom = PageZoom.clamp(ref.pdfZoom);
    zoomMode = ref.pageZoomMode.isEmpty() ? "free" : ref.pageZoomMode;
    focusedPage = Math.max(0, Math.min(pages.size() - 1, ref.pdfPage));
    if (layout == null) {
      initial = ref.copy();
      return;
    }
    refreshPreset();
    rebuild();
    restore(ref);
    notifyPage();
    invalidate();
  }

  public void save(DocRef ref) {
    ref.pdfZoom = zoom;
    ref.pageZoomMode = zoomMode;
    if (layout != null) {
      int p = currentPage();
      ref.pdfPage = p;
      ref.pdfOffset =
          PdfPageLayout.clamp(
              layout.crops[p].top() + (sy - layout.top[p]) / layout.fullHeight[p], 0, 1);
      ref.pdfX = PdfPageLayout.clamp(layout.crops[p].left() + sx / layout.fullWidth[p], 0, 1);
    }
  }

  public Anchor anchorAt(float x, float y) {
    int p = layout.closest(sx + x - left(), sy + y);
    return new Anchor(
        p,
        PdfPageLayout.clamp((x - fullLeft(p)) / layout.fullWidth[p], 0, 1),
        PdfPageLayout.clamp((y - fullTop(p)) / layout.fullHeight[p], 0, 1),
        x,
        y);
  }

  public void restoreAnchor(Anchor a) {
    focusedPage = a.page();
    sx =
        left()
            + layout.left[a.page()]
            + (a.x() - layout.crops[a.page()].left()) * layout.fullWidth[a.page()]
            - a.screenX();
    sy =
        layout.top[a.page()]
            + (a.y() - layout.crops[a.page()].top()) * layout.fullHeight[a.page()]
            - a.screenY();
    constrain();
  }

  public PageZoom.Metrics metrics(int page) {
    int p = Math.max(0, Math.min(pages.size() - 1, page));
    PdfMargins.Bounds b = cropEnabled && margins[p] != null ? margins[p] : PdfMargins.Bounds.FULL;
    var size = pages.get(p);
    var screen = getResources().getDisplayMetrics();
    return new PageZoom.Metrics(
        size.width() * b.width(),
        size.height() * b.height(),
        Math.max(1, getWidth() - 2 * gap()),
        Math.max(1, getHeight() - 2 * gap()),
        screen.density,
        screen.xdpi,
        (float) sourceDpi.applyAsDouble(p),
        rasterUnits);
  }

  public void refreshPreset() {
    PageZoom.Mode mode = PageZoom.Mode.from(zoomMode);
    if (mode != null && !zoomTransition.running() && getWidth() > 0 && getHeight() > 0)
      zoom = metrics(focusedPage).factor(mode);
  }

  public void cancelZoom() {
    if (zoomTransition.running()) {
      zoomMode = "free";
      zoomTransition.cancel();
    }
    scaling = false;
  }

  public void setZoom(float value, float focusX, float focusY) {
    if (layout == null) return;
    boolean grid = overview();
    if (grid && value > minZoom() * 1.35f) {
      zoomMode = "free";
      value = metrics(currentPage()).factor(PageZoom.Mode.FIT);
    } else if (!grid && value < metrics(currentPage()).factor(PageZoom.Mode.FIT) * .72f) {
      zoomMode = "grid";
      value = minZoom();
    } else if (!grid) zoomMode = "free";
    applyZoom(value, focusX, focusY);
  }

  public void applyZoom(float value, float focusX, float focusY) {
    if (layout == null) return;
    Anchor a = anchorAt(focusX, focusY);
    focusedPage = a.page();
    zoom = PageZoom.clamp(value);
    fling.forceFinished(true);
    if (overview()) clearSelection();
    rebuild();
    restoreAnchor(a);
    notifyPage();
    invalidate();
  }

  public void zoomTo(PageZoom.Mode mode) {
    zoomTo(mode, getWidth() / 2f, getHeight() / 2f, currentPage());
  }

  public void zoomTo(PageZoom.Mode mode, float x, float y) {
    if (layout != null) zoomTo(mode, x, y, anchorAt(x, y).page());
  }

  public void zoomTo(PageZoom.Mode mode, float x, float y, int page) {
    cancelZoom();
    if (layout == null) {
      zoomMode = mode.id;
      return;
    }
    Anchor tapped = anchorAt(x, y);
    final Anchor anchor =
        mode == PageZoom.Mode.FIT
            ? new Anchor(page, .5f, .5f, getWidth() / 2f, getHeight() / 2f)
            : tapped.page() == page ? tapped : new Anchor(page, .5f, .5f, x, y);
    focusedPage = anchor.page();
    float from = zoom, to = metrics(focusedPage).factor(mode);
    zoomMode = mode.id;
    clearSelection();
    scaling = true;
    zoomTransition.start(
        getContext(),
        from,
        to,
        value -> {
          if (closed) return;
          zoom = value;
          rebuild();
          restoreAnchor(anchor);
          invalidate();
        },
        () -> {
          scaling = false;
          if (!closed) {
            refreshPreset();
            rebuild();
            restoreAnchor(anchor);
            notifyPage();
            host.scaleChanged();
            invalidate();
          }
        });
  }

  public void thumbnails() {
    cancelZoom();
    if (layout == null) return;
    Anchor a = anchorAt(getWidth() / 2f, getHeight() / 2f);
    zoomMode = "grid";
    zoom = minZoom();
    clearSelection();
    rebuild();
    restoreAnchor(a);
    notifyPage();
    invalidate();
  }

  public void fit() {
    zoomTo(PageZoom.Mode.FIT);
  }

  public void columns(int count) {
    DocRef position = new DocRef("");
    save(position);
    thumbnailColumns = Math.max(2, Math.min(6, count));
    zoom = overview() ? minZoom() : zoom;
    if (layout != null) {
      rebuild();
      restore(position);
      notifyPage();
      invalidate();
    }
  }

  public void crop(boolean enabled) {
    if (cropEnabled == enabled) return;
    Anchor a = layout == null ? null : anchorAt(getWidth() / 2f, getHeight() / 2f);
    cropEnabled = enabled;
    refreshPreset();
    if (layout != null) {
      rebuild();
      restoreAnchor(a);
      notifyPage();
      invalidate();
    }
  }

  public void mode(PdfReadMode mode) {
    if (readMode == mode) return;
    DocRef position = new DocRef("");
    save(position);
    readMode = mode;
    clearSelection();
    if (layout != null) {
      rebuild();
      restore(position);
      notifyPage();
      invalidate();
    }
  }

  public void go(int page, float fraction) {
    cancelZoom();
    page = Math.max(0, Math.min(pages.size() - 1, page));
    focusedPage = page;
    if (layout == null) {
      initial.pdfPage = page;
      initial.pdfOffset = fraction;
      return;
    }
    fling.forceFinished(true);
    if (layout.paged && layout.activePage != page) rebuild();
    var crop = layout.crops[page];
    sy =
        layout.top[page]
            + (PdfPageLayout.clamp(fraction, crop.top(), crop.bottom()) - crop.top())
                * layout.fullHeight[page];
    constrain();
    notifyPage();
    invalidate();
  }

  public void turn(int delta) {
    if (host.bookmarkTurn(delta)) return;
    int p = currentPage() + delta;
    if (p >= 0 && p < pages.size()) host.openPage(p);
  }

  public void openThumbnail(float x, float y) {
    int page = layout.hit(x + sx - left(), y + sy);
    if (page < 0) return;
    focusedPage = page;
    zoomMode = "free";
    rebuild();
    host.openPage(page);
    zoomTo(PageZoom.Mode.FIT, getWidth() / 2f, getHeight() / 2f, page);
  }

  public void scroll(float dx, float dy) {
    if (layout == null) return;
    sx += dx;
    sy += dy;
    constrain();
    notifyPage();
    invalidate();
  }

  public float maxX() {
    return Math.max(0, layout.span + gap() * 2 - getWidth());
  }

  public float maxScroll() {
    return Math.max(layout.total - getHeight(), layout.rowTop[layout.rowTop.length - 1]);
  }

  public void constrain() {
    if (layout != null) {
      sx = PdfPageLayout.clamp(sx, 0, maxX());
      sy = PdfPageLayout.clamp(sy, 0, maxScroll());
    }
  }

  public int currentPage() {
    if (layout == null) return focusedPage;
    if (layout.paged) return layout.activePage;
    int first = layout.pageAt(sy + (overview() || !cropEnabled ? gap() : 0));
    return focusedPage >= first
            && focusedPage <= layout.lastAt(sy + (overview() || !cropEnabled ? gap() : 0))
        ? focusedPage
        : first;
  }

  public void notifyPage() {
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

  public int rasterWidth(int p) {
    return Math.max(1, Math.min(65536, (int) Math.ceil(layout.fullWidth[p] / 64) * 64));
  }

  public int rasterHeight(int p, int width) {
    return Math.max(
        1,
        Math.round(
            Math.min(16000000f, (float) width * pages.get(p).height() / pages.get(p).width())));
  }

  @Override
  protected void onDraw(Canvas canvas) {
    canvas.drawColor(palette.background());
    if (layout == null || closed) return;
    notifyPage();
    List<Integer> previewRequests = new ArrayList<>(), cropRequests = new ArrayList<>();
    List<Tile> tileRequests = new ArrayList<>();
    Set<Tile> demand = new HashSet<>();
    Set<Integer> pageDemand = new HashSet<>();
    int firstPage = layout.pageAt(sy), lastPage = layout.lastAt(sy + getHeight());
    Map<Integer, List<Map.Entry<Tile, Bitmap>>> cachedPages = new HashMap<>();
    for (var entry : tiles.snapshot().entrySet()) {
      int page = entry.getKey().page();
      if (page >= firstPage && page <= lastPage)
        cachedPages.computeIfAbsent(page, ignored -> new ArrayList<>()).add(entry);
    }
    for (int p = firstPage; p <= lastPage; p++) {
      List<Map.Entry<Tile, Bitmap>> oldTiles = cachedPages.getOrDefault(p, Collections.emptyList());
      if (!oldTiles.isEmpty()) oldTiles.sort(Comparator.comparingInt(e -> e.getKey().width()));
      boolean fullPageCached = false;
      for (var entry : oldTiles) {
        Tile tile = entry.getKey();
        if (tile.x() == 0
            && tile.y() == 0
            && tile.w() == tile.width()
            && tile.h() == tile.height()
            && !entry.getValue().isRecycled()) fullPageCached = true;
      }
      float x = pageLeft(p), y = layout.top[p] - sy;
      RectF visible = new RectF(x, y, x + layout.width, y + layout.height[p]);
      if (y > getHeight() || visible.bottom + layout.labelHeight < 0) continue;
      pageDemand.add(p);
      Bitmap preview = previews.get(p);
      if (preview == null
          && !fullPageCached
          && !previewFailed.contains(p)
          && previewPending.size() < 64
          && previewPending.add(p)) previewRequests.add(p);
      if (cropEnabled && margins[p] == null && cropPending.size() < 32 && cropPending.add(p))
        cropRequests.add(p);
      paint.setColorFilter(null);
      paint.setColor(night ? palette.codeBackground() : Color.WHITE);
      canvas.drawRect(visible, paint);
      int saved = canvas.save();
      canvas.clipRect(visible);
      paint.setColorFilter(night ? NIGHT_FILTER : null);
      if (preview != null && !preview.isRecycled())
        canvas.drawBitmap(
            preview,
            null,
            new RectF(
                fullLeft(p),
                fullTop(p),
                fullLeft(p) + layout.fullWidth[p],
                fullTop(p) + layout.fullHeight[p]),
            paint);
      int width = rasterWidth(p), height = rasterHeight(p, width);
      // Keep the last rendered image visible across zoom levels until replacement tiles arrive.
      for (var entry : oldTiles)
        if (entry.getKey().page() == p
            && entry.getKey().width() != width
            && !entry.getValue().isRecycled()) drawTile(canvas, entry.getKey(), entry.getValue());
      RectF viewport = new RectF(visible);
      if (viewport.intersect(0, 0, getWidth(), getHeight())) {
        int x0 =
            Math.max(0, (int) ((viewport.left - fullLeft(p)) / layout.fullWidth[p] * width) / TILE);
        int x1 =
            Math.min(
                (width - 1) / TILE,
                Math.max(
                        x0,
                        (int)
                                Math.ceil(
                                    (viewport.right - fullLeft(p)) / layout.fullWidth[p] * width)
                            - 1)
                    / TILE);
        int y0 =
            Math.max(0, (int) ((viewport.top - fullTop(p)) / layout.fullHeight[p] * height) / TILE);
        int y1 =
            Math.min(
                (height - 1) / TILE,
                Math.max(
                        y0,
                        (int)
                                Math.ceil(
                                    (viewport.bottom - fullTop(p)) / layout.fullHeight[p] * height)
                            - 1)
                    / TILE);
        for (int ty = y0; ty <= y1; ty++)
          for (int tx = x0; tx <= x1; tx++) {
            Tile tile =
                tile(
                    p,
                    width,
                    height,
                    tx * TILE,
                    ty * TILE,
                    Math.min(TILE, width - tx * TILE),
                    Math.min(TILE, height - ty * TILE));
            Bitmap image = tiles.get(tile);
            if (image != null && !image.isRecycled()) drawTile(canvas, tile, image);
            if (!scaling) {
              demand.add(tile);
              if (image == null && pending.size() < 48 && pending.add(tile)) tileRequests.add(tile);
            }
          }
      }
      canvas.restoreToCount(saved);
      if (overview()) {
        labelPaint.setColor(palette.foreground());
        canvas.drawText(
            Integer.toString(p + 1),
            x + layout.width / 2,
            visible.bottom + gap() * .25f - labelPaint.getFontMetrics().ascent,
            labelPaint);
      }
    }
    // Publish immutable demand before any worker can start a newly enqueued render.
    wantedTiles = Collections.unmodifiableSet(demand);
    wantedPages = Collections.unmodifiableSet(pageDemand);
    for (int page : previewRequests) host.preview(page);
    for (int page : cropRequests) host.crop(page);
    for (Tile tile : tileRequests) host.tile(tile);
    paint.setColorFilter(null);
    if (!overview()) {
      drawBounds(canvas, highlightPage, highlights, 0x77EBAE35);
      if (selection != null && (!layout.paged || layout.activePage == selection.page())) {
        drawBounds(canvas, selection.page(), selection.bounds(), 0x776E98FF);
        paint.setColor(palette.accent());
        if (!selection.bounds().isEmpty()) {
          RectF a = selection.bounds().get(0),
              b = selection.bounds().get(selection.bounds().size() - 1);
          canvas.drawCircle(
              pointX(selection.page(), a.left),
              pointY(selection.page(), a.bottom),
              gap() * .65f,
              paint);
          canvas.drawCircle(
              pointX(selection.page(), b.right),
              pointY(selection.page(), b.bottom),
              gap() * .65f,
              paint);
        }
      }
    }
  }

  public void drawTile(Canvas canvas, Tile tile, Bitmap bitmap) {
    int p = tile.page();
    canvas.drawBitmap(
        bitmap,
        null,
        new RectF(
            fullLeft(p) + tile.x() / (float) tile.width() * layout.fullWidth[p],
            fullTop(p) + tile.y() / (float) tile.height() * layout.fullHeight[p],
            fullLeft(p) + (tile.x() + tile.w()) / (float) tile.width() * layout.fullWidth[p],
            fullTop(p) + (tile.y() + tile.h()) / (float) tile.height() * layout.fullHeight[p]),
        paint);
  }

  public Tile tile(int page, int width, int height, int x, int y, int w, int h) {
    long key = ((long) page << 50) | ((long) width << 32) | ((long) (x / TILE) << 23) | (y / TILE);
    Tile result = tileKeys.get(key);
    if (result == null || result.height() != height || result.w() != w || result.h() != h) {
      if (tileKeys.size() >= 512) tileKeys.clear();
      result = new Tile(page, width, height, x, y, w, h);
      tileKeys.put(key, result);
    }
    return result;
  }

  public void drawBounds(Canvas canvas, int page, List<RectF> bounds, int color) {
    if (page < 0 || page >= pages.size() || (layout.paged && layout.activePage != page)) return;
    paint.setColor(color);
    int save = canvas.save();
    canvas.clipRect(
        pageLeft(page),
        layout.top[page] - sy,
        pageLeft(page) + layout.width,
        layout.top[page] - sy + layout.height[page]);
    for (RectF r : bounds)
      canvas.drawRect(
          pointX(page, r.left),
          pointY(page, r.top),
          pointX(page, r.right),
          pointY(page, r.bottom),
          paint);
    canvas.restoreToCount(save);
  }

  public void tileReady(Tile tile, Bitmap bitmap) {
    pending.remove(tile);
    if (closed) {
      if (bitmap != null) bitmap.recycle();
      return;
    }
    if (bitmap != null) tiles.put(tile, bitmap);
    invalidate();
  }

  public void previewReady(int page, Bitmap bitmap, boolean failed) {
    previewPending.remove(page);
    if (closed) {
      if (bitmap != null) bitmap.recycle();
      return;
    }
    if (bitmap != null) previews.put(page, bitmap);
    if (failed) previewFailed.add(page);
    invalidate();
  }

  public void cropReady(int page, PdfMargins.Bounds bounds) {
    cropPending.remove(page);
    if (closed) return;
    if (bounds != null) {
      Anchor position = layout == null ? null : anchorAt(getWidth() / 2f, getHeight() / 2f);
      margins[page] = bounds;
      if (cropEnabled && position != null) {
        rebuild();
        restoreAnchor(position);
        notifyPage();
      }
    }
    invalidate();
  }

  public boolean wanted(Tile tile) {
    return !closed && wantedTiles.contains(tile);
  }

  public boolean pageWanted(int page) {
    return !closed && wantedPages.contains(page);
  }

  public void highlight(int page, List<RectF> bounds) {
    highlightPage = page;
    highlights = bounds;
    if (!bounds.isEmpty() && layout != null) {
      if (overview()) {
        focusedPage = page;
        setZoom(1, getWidth() / 2f, getHeight() / 2f);
      }
      go(page, bounds.get(0).top);
      sy = Math.max(0, sy - getHeight() * .25f);
      constrain();
    }
    invalidate();
  }

  public void clearSelection() {
    selection = null;
    anchor = null;
    host.selectionCleared();
    invalidate();
  }

  public void hit(float x, float y, boolean select, Integer anchor) {
    if (layout == null) return;
    int p = layout.hit(x + sx - left(), y + sy);
    if (p < 0) return;
    float nx = (x - fullLeft(p)) / layout.fullWidth[p],
        ny = (y - fullTop(p)) / layout.fullHeight[p];
    if (select) host.select(p, nx, ny, anchor);
    else host.tap(p, nx, ny);
  }

  @Override
  @android.annotation.SuppressLint("ClickableViewAccessibility")
  public boolean onTouchEvent(MotionEvent event) {
    if (event.getActionMasked() == MotionEvent.ACTION_DOWN && zoomTransition.running())
      cancelZoom();
    if (closed) return false;
    if (event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) {
      draggingSelection = false;
      MotionEvent cancel = MotionEvent.obtain(event);
      cancel.setAction(MotionEvent.ACTION_CANCEL);
      gestures.onTouchEvent(cancel);
      cancel.recycle();
    }
    if (event.getActionMasked() == MotionEvent.ACTION_DOWN
        && selection != null
        && layout != null
        && !selection.bounds().isEmpty()
        && !overview()) {
      RectF a = selection.bounds().get(0),
          b = selection.bounds().get(selection.bounds().size() - 1);
      float threshold = gap() * 2.5f;
      if (Math.hypot(
              event.getX() - pointX(selection.page(), a.left),
              event.getY() - pointY(selection.page(), a.bottom))
          < threshold) {
        draggingSelection = true;
        anchor = selection.end() - 1;
      } else if (Math.hypot(
              event.getX() - pointX(selection.page(), b.right),
              event.getY() - pointY(selection.page(), b.bottom))
          < threshold) {
        draggingSelection = true;
        anchor = selection.start();
      }
    }
    if (draggingSelection && event.getPointerCount() == 1) {
      if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastSelection > 70) {
          lastSelection = now;
          hit(event.getX(), event.getY(), true, anchor);
        }
        if (event.getY() < gap() * 3) scroll(0, -gap());
        if (event.getY() > getHeight() - gap() * 3) scroll(0, gap());
      }
      if (event.getActionMasked() == MotionEvent.ACTION_UP
          || event.getActionMasked() == MotionEvent.ACTION_CANCEL) draggingSelection = false;
      return true;
    }
    scale.onTouchEvent(event);
    if (!scaling
        && event.getPointerCount() == 1
        && event.getActionMasked() != MotionEvent.ACTION_POINTER_UP) gestures.onTouchEvent(event);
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
    if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
      int direction = action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 1 : -1;
      if (layout != null && layout.paged) turn(direction);
      else scroll(0, direction * getHeight() * .8f);
      return true;
    }
    return super.performAccessibilityAction(action, args);
  }

  public void close() {
    closed = true;
    zoomTransition.close();
    fling.forceFinished(true);
    wantedTiles = Collections.emptySet();
    wantedPages = Collections.emptySet();
    tiles.evictAll();
    previews.evictAll();
    tileKeys.clear();
    pending.clear();
    previewPending.clear();
    cropPending.clear();
    clearSelection();
  }
}
