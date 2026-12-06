package app.reader404.ui;

import app.reader404.formats.PdfEngine;
import app.reader404.formats.PdfMargins;
import app.reader404.formats.PdfPageLayout;
import app.reader404.formats.PdfReadMode;
import app.reader404.reader.AppPalette;
import app.reader404.reader.PageZoom;
import app.reader404.storage.DocRef;

import static org.junit.Assert.*;

import android.graphics.*;
import android.view.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class PdfViewportTest {
  public PdfCanvas view;
  public final List<PdfEngine.PageSize> pages = new ArrayList<>();
  public Host host;

  public class Host implements PdfCanvas.Host {
    public final List<PdfCanvas.Tile> requested = new ArrayList<>();
    public final Set<Integer> previews = new HashSet<>();
    public int opened = -1, hit = -1;
    public float x, y;

    public void tile(PdfCanvas.Tile tile) {
      requested.add(tile);
    }

    public void preview(int page) {
      previews.add(page);
    }

    public void crop(int page) {}

    public void openPage(int page) {
      opened = page;
      view.go(page, 0);
    }

    public void pageChanged(int page) {}

    public void tap(int page, float x, float y) {
      hit = page;
      this.x = x;
      this.y = y;
    }

    public void select(int page, float x, float y, Integer anchor) {
      tap(page, x, y);
    }
  }

  @Before
  public void start() {
    for (int p = 0; p < 30; p++) pages.add(new PdfEngine.PageSize(300, 600));
    host = new Host();
    view =
        new PdfCanvas(
            RuntimeEnvironment.getApplication(),
            pages,
            new DocRef("file:///test.pdf"),
            AppPalette.forMode(false),
            host,
            3,
            false,
            PdfReadMode.CONTINUOUS);
    view.resize(360, 640);
  }

  @After
  public void stop() {
    view.close();
  }

  @Test
  public void pageThemeRecolorsCachedTilesAndPreviewsWithoutChangingGeometryOrPixels() {
    Bitmap preview = image(60, 120, Color.WHITE);
    int w = view.rasterWidth(0), h = view.rasterHeight(0, w);
    PdfCanvas.Tile tile = view.tile(0, w, h, 0, 0, Math.min(512, w), 512);
    Bitmap pixels = image(tile.w(), tile.h(), Color.BLACK);
    view.previews.put(0, preview);
    view.tiles.put(tile, pixels);
    float x = view.sx, y = view.sy, zoom = view.zoom;
    for (var theme : app.reader404.reader.ReadingTheme.values()) {
      var palette = theme.palette(view.palette);
      view.colors(new app.reader404.reader.PageColors(palette));
      Bitmap output = frame();
      assertEquals(palette.foreground(), output.getPixel(180, 180));
      assertEquals(palette.background(), output.getPixel(180, 600));
      output.recycle();
      assertSame(pixels, view.tiles.get(tile));
      assertSame(preview, view.previews.get(0));
      assertEquals(Color.BLACK, pixels.getPixel(0, 0));
      assertEquals(Color.WHITE, preview.getPixel(0, 0));
      assertEquals(x, view.sx, 0);
      assertEquals(y, view.sy, 0);
      assertEquals(zoom, view.zoom, 0);
      assertNull(view.paint.getColorFilter());
    }
    view.colors(null);
    Bitmap original = frame();
    assertEquals(Color.BLACK, original.getPixel(180, 180));
    assertEquals(Color.WHITE, original.getPixel(180, 600));
    original.recycle();
  }

  @Test
  public void findingNearThePageHeadKeepsTheFoundPageActiveAtEachViewportHeight() {
    for (int height : new int[] {240, 480, 640, 900}) {
      view.resize(360, height);
      view.highlight(2, List.of(new RectF(.1f, .01f, .4f, .04f)));
      assertEquals("height=" + height, 2, view.currentPage());
      assertEquals(2, view.highlightPage);
    }
  }

  public Bitmap image(int w, int h, int color) {
    Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
    b.eraseColor(color);
    return b;
  }

  public Bitmap frame() {
    Bitmap b = image(360, 640, Color.TRANSPARENT);
    view.draw(new Canvas(b));
    return b;
  }

  @Test
  public void oldRenderedPixelsRemainVisibleWhileReplacementTilesArePending() {
    int w = view.rasterWidth(0), h = view.rasterHeight(0, w);
    PdfCanvas.Tile tile = view.tile(0, w, h, 0, 0, Math.min(512, w), 512);
    // Seed an already cached raster, independently of the next viewport's demand.
    view.tiles.put(tile, image(tile.w(), tile.h(), Color.BLUE));
    assertEquals(Color.BLUE, frame().getPixel(180, 180));
    for (float zoom : new float[] {1.1f, 1.7f, 2.4f, 3.1f, 1.25f}) {
      view.setZoom(zoom, 180, 180);
      assertEquals("old image at zoom " + zoom, Color.BLUE, frame().getPixel(180, 180));
      assertTrue(view.pending.size() <= 48);
    }
  }

  @Test
  public void completeGridTilesDoNotTriggerEndlessPreviewRegeneration() {
    view.setZoom(view.minZoom(), 180, 240);
    view.go(0, 0);
    int w = view.rasterWidth(0), h = view.rasterHeight(0, w);
    PdfCanvas.Tile full = view.tile(0, w, h, 0, 0, w, h);
    view.tiles.put(full, image(w, h, Color.BLUE));
    frame();
    assertFalse(host.previews.contains(0));
    assertEquals(
        Color.BLUE,
        frame()
            .getPixel(
                Math.round(view.pageLeft(0) + 10), Math.round(view.getLayout().top[0] - view.sy + 10)));
  }

  @Test
  public void verticalAndPausedShortSwipesDoNotTurnPagedDocuments() {
    view.mode(PdfReadMode.PAGED);
    motion(100, MotionEvent.ACTION_DOWN, 200, 50, 1);
    motion(120, MotionEvent.ACTION_MOVE, 202, 350, 1);
    motion(140, MotionEvent.ACTION_UP, 204, 600, 1);
    assertEquals(-1, host.opened);
    assertEquals(0, view.currentPage());
    motion(1000, MotionEvent.ACTION_DOWN, 300, 200, 1);
    motion(1010, MotionEvent.ACTION_MOVE, 236, 202, 1);
    motion(1220, MotionEvent.ACTION_UP, 236, 202, 1);
    assertEquals(-1, host.opened);
    assertEquals(0, view.currentPage());
    view.preparePageDrag(1);
    assertEquals(0, view.currentPage());
    assertTrue(view.pageWanted(1));
    assertTrue(view.previewPending.size() <= 64);
  }

  @Test
  public void horizontalSwipeTurnsOnePageAndZoomedSwipeOnlyPans() {
    view.mode(PdfReadMode.PAGED);
    motion(100, MotionEvent.ACTION_DOWN, 300, 0, 1);
    motion(130, MotionEvent.ACTION_MOVE, 200, 0, 1);
    motion(170, MotionEvent.ACTION_UP, 50, 0, 1);
    assertEquals(1, host.opened);
    assertEquals(1, view.currentPage());
    host.opened = -1;
    view.setZoom(2, 180, 240);
    motion(1000, MotionEvent.ACTION_DOWN, 300, 0, 1);
    motion(1030, MotionEvent.ACTION_MOVE, 200, 0, 1);
    motion(1070, MotionEvent.ACTION_UP, 50, 0, 1);
    assertEquals(-1, host.opened);
  }

  @Test
  public void pagePreviewKeepsImageVisibleDuringPinchWithoutQueuingFineTiles() {
    view.previews.put(0, image(60, 120, Color.BLUE));
    view.scaling = true;
    for (float zoom : new float[] {1.4f, 2.2f, 3.5f, 1.2f}) {
      view.setZoom(zoom, 180, 240);
      assertEquals(Color.BLUE, frame().getPixel(180, 240));
    }
    assertTrue(host.requested.isEmpty());
    assertTrue(view.wantedTiles.isEmpty());
    view.scaling = false;
    frame();
    assertFalse(host.requested.isEmpty());
  }

  @Test
  public void actualTwoFingerGestureKeepsImageAndResumesFineRendering() {
    view.previews.put(0, image(60, 120, Color.BLUE));
    motion(100, MotionEvent.ACTION_DOWN, 150, 210, 1);
    motion(
        120,
        MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
        150,
        210,
        2);
    motion(180, MotionEvent.ACTION_MOVE, 120, 240, 2);
    motion(240, MotionEvent.ACTION_MOVE, 90, 270, 2);
    motion(250, MotionEvent.ACTION_MOVE, 60, 300, 2);
    assertTrue(view.scaling);
    assertTrue(view.zoom > 1);
    assertEquals(Color.BLUE, frame().getPixel(180, 240));
    assertTrue(host.requested.isEmpty());
    motion(
        260,
        MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
        90,
        270,
        2);
    motion(280, MotionEvent.ACTION_UP, 90, 270, 1);
    assertFalse(view.scaling);
    frame();
    assertFalse(host.requested.isEmpty());
  }

  public void motion(long time, int action, float firstX, float secondX, int count) {
    MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
    MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
    for (int p = 0; p < count; p++) {
      properties[p] = new MotionEvent.PointerProperties();
      properties[p].id = p;
      properties[p].toolType = MotionEvent.TOOL_TYPE_FINGER;
      coords[p] = new MotionEvent.PointerCoords();
      coords[p].x = p == 0 ? firstX : secondX;
      coords[p].y = 240;
      coords[p].pressure = 1;
      coords[p].size = 1;
    }
    MotionEvent event =
        MotionEvent.obtain(
            100,
            time,
            action,
            count,
            properties,
            coords,
            0,
            0,
            1,
            1,
            0,
            0,
            android.view.InputDevice.SOURCE_TOUCHSCREEN,
            0);
    view.touch(event);
    event.recycle();
  }

  public void finishZoom() {
    org.robolectric.shadows.ShadowLooper.idleMainLooper(
        500, java.util.concurrent.TimeUnit.MILLISECONDS);
  }

  @Test
  public void pinchCanCrossThumbnailThresholdAndReverseBeforeRelease() {
    view.mode(PdfReadMode.PAGED);
    view.go(14, 0);
    view.fit();
    finishZoom();
    float fit = view.metrics(14).factor(PageZoom.Mode.FIT);
    view.beginPinch(180, 320, 200f * RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().density);
    view.setZoom(fit * .6f, 180, 320);
    assertFalse(view.overview());
    assertEquals(14, view.currentPage());
    view.setZoom(fit * .95f, 180, 320);
    RectF held = view.thumbnailTransition.rect();
    int opacity = view.thumbnailTransition.getBackgroundAlpha();
    view.endPinch(180, 320);
    assertTrue(view.thumbnailTransition.getReturning());
    assertEquals(held, view.thumbnailTransition.rect());
    assertEquals(opacity, view.thumbnailTransition.getBackgroundAlpha());
    finishZoom();
    assertFalse(view.overview());
    assertEquals(14, view.currentPage());
    assertEquals(fit, view.zoom, .0001f);
  }

  @Test
  public void movingThePinchCentreDoesNotChangeTheFixedThumbnailPath() {
    view.mode(PdfReadMode.PAGED);
    view.go(14, 0); view.fit(); finishZoom();
    RectF original = view.pageRect(14);
    float fit = view.zoom;
    view.beginPinch(100, 300, 200f * RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().density);
    view.setZoom(fit * .8f, 100, 300);
    ThumbnailTransition path = view.thumbnailTransition;
    RectF held = path.rect();
    RectF target = new RectF(path.getTo());
    int alpha = path.getBackgroundAlpha();
    assertEquals(original, path.getFrom());
    view.setZoom(fit * .8f, 260, 450);
    assertSame(path, view.thumbnailTransition);
    assertEquals(held, path.rect());
    assertEquals(original, path.getFrom());
    assertEquals(target, path.getTo());
    assertEquals(alpha, path.getBackgroundAlpha());
    view.setZoom(fit * .9f, 40, 180);
    assertEquals(original, path.getFrom());
    assertTrue(path.getProgress() < .2f);
    view.endPinch(40, 180); finishZoom();
    assertEquals(original, view.pageRect(14));
  }

  @Test
  public void aClosingPinchCanUseMomentumBeforeThePositionalThreshold() {
    view.mode(PdfReadMode.PAGED);
    view.go(14, 0); view.fit(); finishZoom();
    float fit = view.zoom;
    motion(100, MotionEvent.ACTION_DOWN, 30, 330, 1);
    motion(120, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 30, 330, 2);
    motion(140, MotionEvent.ACTION_MOVE, 60, 300, 2);
    motion(160, MotionEvent.ACTION_MOVE, 77, 283, 2);
    motion(180, MotionEvent.ACTION_MOVE, 84, 276, 2);
    assertTrue(view.thumbnailTransition.getProgress() < .5f);
    assertFalse(view.overview());
    motion(190, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 84, 276, 2);
    motion(200, MotionEvent.ACTION_UP, 84, 276, 1);
    assertTrue(view.overview());
    finishZoom();
    assertEquals(14, view.currentPage());
  }

  @Test
  public void closeFingersCanReverseBeforeReleaseEvenWithSystemAnimationsDisabled() throws Exception {
    var durationScale = android.animation.ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
    durationScale.invoke(null, 0f);
    try {
      view.mode(PdfReadMode.PAGED);
      view.go(14, 0);
      view.fit();
      float fit = view.zoom;
      motion(100, MotionEvent.ACTION_DOWN, 30, 330, 1);
      motion(120, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 30, 330, 2);
      motion(140, MotionEvent.ACTION_MOVE, 60, 300, 2);
      motion(160, MotionEvent.ACTION_MOVE, 175, 185, 2);
      assertTrue(view.scaling);
      assertFalse(view.overview());
      assertNotNull(view.thumbnailTransition);
      assertEquals(.5f, view.thumbnailTransition.getProgress(), .0001f);
      assertEquals(127, view.thumbnailTransition.getBackgroundAlpha());
      assertEquals(14, view.currentPage());
      motion(180, MotionEvent.ACTION_MOVE, 60, 300, 2);
      assertEquals(fit, view.zoom, .0001f);
      motion(200, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 60, 300, 2);
      motion(220, MotionEvent.ACTION_UP, 60, 300, 1);
      assertFalse(view.overview());
      assertFalse(view.scaling);
      view.beginPinch(180, 320, 200f * RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().density);
      view.setZoom(fit * .6f, 180, 320);
      assertFalse(view.overview());
      view.endPinch(180, 320);
      assertTrue(view.overview());
      assertNull(view.thumbnailTransition);
      assertFalse(view.getPageMotionActive());
      assertEquals(14, view.currentPage());
    } finally { durationScale.invoke(null, 1f); }
  }

  @Test
  public void releasedPinchMovesTheSameCachedPageIntoItsVisibleGridCell() {
    view.mode(PdfReadMode.PAGED);
    view.go(14, 0);
    view.fit();
    finishZoom();
    Bitmap pixels = image(60, 120, Color.BLUE);
    view.previews.put(14, pixels);
    float fit = view.metrics(14).factor(PageZoom.Mode.FIT);
    view.beginPinch(180, 320, 200f * RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().density);
    view.setZoom(fit * .6f, 180, 320);
    ThumbnailTransition held = view.thumbnailTransition;
    RectF from = held.rect();
    int alpha = held.getBackgroundAlpha();
    float progress = held.getProgress();
    ThumbnailTransition.Cell exposed = held.getGrid().stream()
        .filter(cell -> cell.getPage() != 14 && !from.contains(cell.getContent().centerX(), cell.getContent().centerY()))
        .findFirst().orElseThrow();
    view.previews.put(exposed.getPage(), image(60, 120, Color.RED));
    Bitmap heldFrame = frame();
    assertEquals(Color.BLUE, heldFrame.getPixel(Math.round(from.centerX()), Math.round(from.centerY())));
    int revealed = heldFrame.getPixel(Math.round(exposed.getContent().centerX()), Math.round(exposed.getContent().centerY()));
    int background = AppPalette.forMode(false).background();
    assertEquals((255 * (255 - alpha) + Color.red(background) * alpha) / 255, Color.red(revealed), 2);
    assertEquals(Color.green(background) * alpha / 255, Color.green(revealed), 2);
    assertEquals(Color.blue(background) * alpha / 255, Color.blue(revealed), 2);
    heldFrame.recycle();
    view.endPinch(180, 320);
    assertTrue(view.overview());
    assertSame(held, view.thumbnailTransition);
    RectF continued = view.thumbnailTransition.rect();
    assertEquals(from.left, continued.left, .001f);
    assertEquals(from.top, continued.top, .001f);
    assertEquals(from.right, continued.right, .001f);
    assertEquals(from.bottom, continued.bottom, .001f);
    assertEquals(alpha, view.thumbnailTransition.getBackgroundAlpha());
    assertEquals(progress, view.thumbnailTransition.getProgress(), 0);
    int duration = RuntimeEnvironment.getApplication().getResources().getInteger(android.R.integer.config_shortAnimTime);
    assertTrue(view.zoomTransition.animator.getDuration() <= duration * (1 - progress) + 1);
    RectF target = view.thumbnailTransition.getTo();
    assertTrue(target.left >= 0 && target.top >= 0);
    assertTrue(target.right <= 360 && target.bottom <= 640);
    assertTrue(target.width() < from.width());
    Bitmap start = frame();
    assertEquals(Color.BLUE, start.getPixel(Math.round(from.centerX()), Math.round(from.centerY())));
    start.recycle();
    assertTrue(view.wantedTiles.isEmpty());
    finishZoom();
    assertNull(view.thumbnailTransition);
    assertEquals(14, view.currentPage());
    Bitmap end = frame();
    assertEquals(Color.BLUE, end.getPixel(Math.round(target.centerX()), Math.round(target.centerY())));
    assertSame(pixels, view.previews.get(14));
    end.recycle();
  }

  @Test
  public void thumbnailScrollCannotLeaveWholeEmptyRowsAtEitherEnd() {
    view.thumbnails();
    finishZoom();
    view.scroll(0, 10000000);
    assertEquals(Math.max(0, view.getLayout().total - 640), view.sy, .001f);
    assertTrue(view.pageRect(29).bottom <= 640);
    view.scroll(0, -10000000);
    assertEquals(0, view.sy, 0);
  }

  @Test
  public void thumbnailTargetsStayVisibleForEveryColumnAndVeryTallPages() {
    view.mode(PdfReadMode.PAGED);
    for (int columns = 2; columns <= 6; columns++) {
      view.fit();
      finishZoom();
      view.columns(columns);
      view.go(29, 0);
      view.thumbnails();
      RectF target = view.thumbnailTransition.getTo();
      assertTrue(target.left >= 0 && target.right <= 360);
      assertTrue(target.top >= 0 && target.bottom <= 640);
      finishZoom();
      assertEquals(29, view.currentPage());
    }
    PdfCanvas tall = new PdfCanvas(RuntimeEnvironment.getApplication(),
        List.of(new PdfEngine.PageSize(320, 9000)), new DocRef("file:///tall.pdf"),
        AppPalette.forMode(false), host, 3, false, PdfReadMode.PAGED);
    try {
      tall.resize(360, 640);
      tall.fit(); finishZoom();
      tall.thumbnails();
      RectF target = tall.thumbnailTransition.getTo();
      assertTrue(target.width() > 0 && target.height() <= 640);
      assertTrue(target.left >= 0 && target.top >= 0 && target.right <= 360 && target.bottom <= 640);
    } finally { tall.close(); }
  }

  @Test
  public void selectedThumbnailUsesTheRequestedSlotAndNeighborsFillEveryOtherCell() {
    view.mode(PdfReadMode.PAGED);
    for (int columns : new int[] {2, 3}) {
      for (int page : new int[] {10, 11, 12}) {
        view.fit(); finishZoom();
        view.columns(columns);
        view.go(page, 0);
        view.thumbnails();
        RectF target = view.thumbnailTransition.getTo();
        int first = Math.max(0, page / columns - (columns == 3 ? 1 : 0)) * columns;
        float expectedX = view.left() + (page % columns) * (view.getLayout().width + view.gap()) + view.getLayout().width / 2f;
        assertEquals(expectedX, target.centerX(), .01f);
        assertEquals(columns == 3 ? 1 : 0,
            view.getLayout().rowAt(view.getLayout().top[page]) - view.getLayout().rowAt(view.sy + view.gap()));
        assertEquals(first, view.getLayout().pageAt(view.sy + view.gap()));
        // Every other slot belongs to the adjacent page, including while this one is flying.
        int last = view.getLayout().lastAt(view.sy + 640);
        for (int p = first; p <= last; p++) {
          RectF cell = view.pageRect(p);
          assertEquals(p, view.getLayout().hit(cell.centerX() - view.left() + view.sx, view.getLayout().top[p] + cell.height() / 2));
        }
        assertEquals(page, view.currentPage());
        finishZoom();
      }
    }
  }

  @Test
  public void firstAndLastThumbnailWindowsUseAvailablePagesWithoutEmptyRows() {
    view.mode(PdfReadMode.PAGED);
    for (int columns : new int[] {2, 3}) {
      for (int page : new int[] {0, 1, 28, 29}) {
        view.fit(); finishZoom();
        view.columns(columns);
        view.go(page, 0);
        view.thumbnails();
        RectF target = view.thumbnailTransition.getTo();
        assertTrue(target.left >= 0 && target.top >= 0 && target.right <= 360 && target.bottom <= 640);
        if (page == 0) {
          assertEquals(0, view.getLayout().pageAt(view.sy));
          assertEquals(0f, view.sy, .001f);
        } else if (page >= 28) {
          assertEquals(view.getLayout().total - 640, view.sy, .001f);
          RectF last = view.pageRect(29);
          assertTrue(last.centerX() > 180);
          assertEquals(29, view.getLayout().lastAt(view.sy + 640));
        }
        finishZoom();
        assertEquals(page, view.currentPage());
      }
    }
  }

  @Test
  public void backgroundMarginDetectionKeepsTheSelectedThumbnailInItsRequestedSlot() {
    for (int columns : new int[] {2, 3}) {
      PdfCanvas subject = new PdfCanvas(RuntimeEnvironment.getApplication(),
          Collections.nCopies(300, new PdfEngine.PageSize(420, 600)), new DocRef("file:///cropped-grid.pdf"),
          AppPalette.forMode(false), host, columns, true, PdfReadMode.PAGED);
      try {
        subject.resize(1080, 2340);
        subject.go(17, 0);
        subject.fit(); finishZoom();
        subject.thumbnails();
        int first = Math.max(0, 17 / columns - (columns == 3 ? 1 : 0)) * columns;
        for (int p = first; p < first + columns * 4; p++) {
          subject.cropReady(p, new PdfMargins.Bounds(.3f, 0f, .7f, 1f));
          RectF selected = subject.pageRect(17);
          assertTrue(selected.top >= 0 && selected.bottom <= 2340);
          assertEquals(selected, subject.thumbnailTransition.getTo());
          assertEquals(subject.left() + (17 % columns) * (subject.getLayout().width + subject.gap()) + subject.getLayout().width / 2f,
              selected.centerX(), .01f);
          assertEquals(first, subject.getLayout().pageAt(subject.sy + subject.gap()));
        }
        finishZoom();
        assertEquals(17, subject.currentPage());
      } finally { subject.close(); }
    }
  }

  @Test
  public void settledReadingPreparesTheNextGridBeforeZoomingAndStopsWhenDetached() {
    view.mode(PdfReadMode.PAGED);
    view.go(14, 0);
    view.attach();
    frame();
    finishZoom();
    frame();
    assertFalse(view.overview());
    assertEquals(14, view.currentPage());
    assertFalse(view.thumbnailPages.isEmpty());
    assertTrue(view.thumbnailPages.contains(10));
    assertTrue(view.thumbnailPages.contains(18));
    assertTrue(view.thumbnailPages.size() <= 64);
    assertTrue(host.previews.containsAll(view.thumbnailPages));
    assertTrue(host.requested.stream().allMatch(tile -> tile.page() == 14));
    Set<Integer> prepared = new HashSet<>(view.thumbnailPages);
    for (int page : prepared) view.previewReady(page, image(60, 120, Color.BLUE), false);
    view.thumbnails();
    frame();
    for (int page : view.wantedPages) {
      RectF rect = view.pageRect(page);
      if (rect.bottom > 0 && rect.top < 640) assertTrue(prepared.contains(page));
    }
    view.detach();
    assertTrue(view.thumbnailPages.isEmpty());
    Bitmap stale = image(60, 120, Color.BLUE);
    view.previewReady(10, stale, false);
    assertTrue(stale.isRecycled());
  }

  @Test
  public void continuousPinchStopsAtHalfWidthStripBeforeEnteringThumbnails() {
    view.mode(PdfReadMode.CONTINUOUS);
    view.zoomTo(PageZoom.Mode.WIDTH); finishZoom();
    view.beginPinch(180, 320, 200f * RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().density);
    view.setZoom(.2f, 180, 320);
    view.endPinch(180, 320); finishZoom();
    assertEquals("strip50", view.zoomMode);
    assertEquals(.5f, view.zoom, .0001f);
    assertFalse(view.overview());
    assertEquals(1, view.getLayout().columns);
    view.beginPinch(180, 320, 200f * RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().density);
    view.setZoom(.2f, 180, 320);
    view.endPinch(180, 320); finishZoom();
    assertTrue(view.overview());
  }

  @Test
  public void minimumZoomUsesConfiguredColumnsAndThumbnailTapReturnsToReading() {
    view.columns(4);
    view.setZoom(.01f, 180, 240);
    assertTrue(view.overview());
    assertEquals(4, view.getLayout().columns);
    int first = view.getLayout().pageAt(view.sy), page = first + 2;
    float x = view.pageLeft(page) + view.getLayout().width / 2;
    float y = view.getLayout().top[page] - view.sy + view.getLayout().height[page] / 3;
    view.openThumbnail(x, y);
    assertEquals(page, host.opened);
    finishZoom();
    assertEquals(page, view.currentPage());
    assertEquals(view.metrics(page).factor(PageZoom.Mode.FIT), view.zoom, .0001);
    assertEquals(1, view.getLayout().columns);
  }

  @Test
  public void fitFromGridKeepsSelectedPageInsteadOfJumpingToViewportCenter() {
    view.setZoom(view.minZoom(), 180, 240);
    view.go(14, 0);
    assertEquals(14, view.currentPage());
    view.fit();
    finishZoom();
    assertEquals(view.metrics(14).factor(PageZoom.Mode.FIT), view.zoom, .0001);
    assertEquals(14, view.currentPage());
  }

  @Test
  public void changingColumnsAtMinimumRefillsTheRowAndPersistsPosition() {
    view.setZoom(view.minZoom(), 180, 240);
    view.columns(6);
    assertEquals(6, view.getLayout().columns);
    assertEquals(1f / 6, view.zoom, .00001f);
    view.go(14, 0);
    DocRef saved = new DocRef("file:///test.pdf");
    view.save(saved);
    assertEquals(14, saved.pdfPage);
    view.position(saved);
    assertEquals(14, view.currentPage());
    assertEquals(6, view.getLayout().columns);
  }

  @Test
  public void pagedModeShowsOnlyCurrentPageAndOverviewStillShowsWholeDocument() {
    view.mode(PdfReadMode.PAGED);
    view.go(8, 0);
    frame();
    assertEquals(Collections.singleton(8), view.wantedPages);
    assertTrue(view.getLayout().paged);
    view.turn(1);
    assertEquals(9, host.opened);
    assertEquals(9, view.currentPage());
    view.setZoom(view.minZoom(), 180, 240);
    frame();
    assertFalse(view.getLayout().paged);
    assertTrue(view.wantedPages.size() > 1);
    int page = view.getLayout().pageAt(view.sy) + 1;
    view.openThumbnail(
        view.pageLeft(page) + view.getLayout().width / 2,
        view.getLayout().top[page] - view.sy + view.getLayout().height[page] / 2);
    assertTrue(view.getLayout().paged);
    assertEquals(page, view.currentPage());
  }

  @Test
  public void croppedContinuousModeJoinsPagesAndPagedModeRemainsSinglePage() {
    view.crop(true);
    view.cropReady(0, new PdfMargins.Bounds(.1f, .15f, .9f, .85f));
    view.cropReady(1, new PdfMargins.Bounds(.2f, .1f, .8f, .9f));
    assertEquals(view.getLayout().height[0], view.getLayout().top[1], .001f);
    assertNotEquals(view.getLayout().crops[0], view.getLayout().crops[1]);
    view.mode(PdfReadMode.PAGED);
    assertTrue(view.getLayout().paged);
    assertTrue(view.cropEnabled);
    view.crop(false);
    assertEquals(PdfMargins.Bounds.FULL, view.getLayout().crops[0]);
  }

  @Test
  public void croppedHitTestingAndHighlightsUseOriginalPdfCoordinates() {
    view.crop(true);
    view.cropReady(0, new PdfMargins.Bounds(.2f, .1f, .8f, .9f));
    view.go(0, 0);
    float x = view.pointX(0, .4f), y = view.pointY(0, .35f);
    view.hit(x, y, false, null);
    assertEquals(0, host.hit);
    assertEquals(.4f, host.x, .0001f);
    assertEquals(.35f, host.y, .0001f);
    Bitmap b = frame();
    Canvas canvas = new Canvas(b);
    view.drawBounds(
        canvas, 0, Collections.singletonList(new RectF(.38f, .33f, .42f, .37f)), Color.RED);
    assertEquals(Color.RED, b.getPixel(Math.round(x), Math.round(y)));
  }

  @Test
  public void cropAndZoomPreserveOriginalCoordinatesInSavedPosition() {
    view.crop(true);
    view.cropReady(0, new PdfMargins.Bounds(.2f, .1f, .8f, .9f));
    DocRef ref = new DocRef("file:///test.pdf");
    ref.pdfZoom = 2;
    ref.pdfOffset = .35f;
    ref.pdfX = .3f;
    view.position(ref);
    DocRef saved = ref.copy();
    view.save(saved);
    assertEquals(.35f, saved.pdfOffset, .001f);
    assertEquals(.3f, saved.pdfX, .001f);
    view.position(saved);
    assertEquals(0, view.currentPage());
  }

  @Test
  public void detectorFindsIndependentMarginsOnAllFourSides() {
    Bitmap a = image(400, 600, Color.WHITE);
    Paint ink = new Paint();
    ink.setColor(Color.BLACK);
    new Canvas(a).drawRect(50, 80, 350, 500, ink);
    PdfMargins.Bounds first = PdfMargins.detect(a);
    assertEquals(.125f, first.left(), .02f);
    assertEquals(.875f, first.right(), .02f);
    assertEquals(80f / 600, first.top(), .02f);
    assertEquals(500f / 600, first.bottom(), .02f);
    Bitmap b = image(400, 600, Color.rgb(246, 244, 238));
    new Canvas(b).drawRect(100, 150, 300, 450, ink);
    PdfMargins.Bounds second = PdfMargins.detect(b);
    assertTrue(second.left() > first.left());
    assertTrue(second.top() > first.top());
    assertTrue(second.right() < first.right());
    assertTrue(second.bottom() < first.bottom());
  }

  @Test
  public void blankDarkAndFullBleedPagesAreKeptWhole() {
    assertEquals(PdfMargins.Bounds.FULL, PdfMargins.detect(image(400, 600, Color.WHITE)));
    assertEquals(PdfMargins.Bounds.FULL, PdfMargins.detect(image(400, 600, Color.BLACK)));
    Bitmap page = image(400, 600, Color.WHITE);
    Paint ink = new Paint();
    ink.setColor(Color.BLACK);
    new Canvas(page).drawRect(0, 0, 400, 400, ink);
    assertEquals(PdfMargins.Bounds.FULL, PdfMargins.detect(page));
  }

  @Test
  public void faintEdgeNotesAreKeptAndIsolatedPageNumbersDoNotOvermagnify() {
    Bitmap page = image(400, 600, Color.WHITE);
    Paint ink = new Paint();
    ink.setColor(Color.rgb(239, 239, 239));
    new Canvas(page).drawRect(12, 25, 388, 580, ink);
    PdfMargins.Bounds bounds = PdfMargins.detect(page);
    assertTrue(bounds.left() < .04f);
    assertTrue(bounds.top() < .05f);
    assertTrue(bounds.right() > .96f);
    page.eraseColor(Color.WHITE);
    ink.setColor(Color.BLACK);
    new Canvas(page).drawRect(198, 550, 204, 562, ink);
    bounds = PdfMargins.detect(page);
    assertTrue(bounds.width() >= .199f);
    assertTrue(bounds.height() >= .099f);
    assertTrue(bounds.top() < 550f / 600 && bounds.bottom() > 562f / 600);
  }

  @Test
  public void mixedAspectGridUsesRowMaximumAndRejectsGaps() {
    List<PdfEngine.PageSize> sizes =
        Arrays.asList(
            new PdfEngine.PageSize(400, 600),
            new PdfEngine.PageSize(600, 400),
            new PdfEngine.PageSize(400, 600));
    PdfPageLayout grid =
        new PdfPageLayout(
            sizes,
            200,
            12,
            2,
            new PdfMargins.Bounds[] {
              new PdfMargins.Bounds(.1f, .2f, .9f, .8f),
              new PdfMargins.Bounds(.25f, .1f, .75f, .9f),
              null
            },
            false,
            0,
            20);
    assertEquals(225, grid.height[0], .001f);
    assertEquals(grid.top[0], grid.top[1], 0);
    assertEquals(269, grid.top[2], .001f);
    assertEquals(1, grid.hit(250, 40));
    assertEquals(-1, grid.hit(205, 40));
    assertEquals(2, grid.pageAt(275));
  }

  @Test
  public void fitTallPageRemainsOnePageAcrossSaveRestoreAndRotation() {
    pages.set(0, new PdfEngine.PageSize(300, 6000));
    view.mode(PdfReadMode.PAGED);
    view.go(0, 0);
    view.fit();
    finishZoom();
    assertFalse(view.overview());
    assertEquals(1, view.getLayout().columns);
    assertTrue(view.getLayout().height[0] <= view.getHeight());
    DocRef saved = new DocRef("file:///test.pdf");
    view.save(saved);
    assertEquals("fit", saved.pageZoomMode);
    assertTrue(saved.pdfZoom < view.minZoom());
    view.thumbnails();
    assertTrue(view.overview());
    view.position(saved);
    assertFalse(view.overview());
    view.resize(640, 360);
    view.position(saved);
    assertEquals(view.metrics(0).factor(PageZoom.Mode.FIT), view.zoom, .0001);
    assertEquals(1, view.getLayout().columns);
    assertTrue(view.getLayout().height[0] <= 360);
  }

  @Test
  public void doubleTapAdvancesAnimatedCycleAndNewTouchCancelsAtCurrentScale() {
    view.mode(PdfReadMode.PAGED);
    view.zoomTo(PageZoom.Mode.FIT);
    finishZoom();
    doubleTap();
    assertTrue(view.zoomTransition.running());
    finishZoom();
    assertEquals(1, view.zoom, .0001);
    doubleTap();
    finishZoom();
    assertEquals(2, view.zoom, .0001);
    doubleTap();
    finishZoom();
    assertEquals(view.metrics(0).factor(PageZoom.Mode.FIT), view.zoom, .0001);
    view.zoomTo(PageZoom.Mode.WIDTH_4);
    org.robolectric.shadows.ShadowLooper.idleMainLooper(
        50, java.util.concurrent.TimeUnit.MILLISECONDS);
    MotionEvent e = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 180, 320, 0);
    view.touch(e);
    e.recycle();
    float stopped = view.zoom;
    finishZoom();
    assertEquals(stopped, view.zoom, 0);
    assertFalse(view.scaling);
    view.zoomTo(PageZoom.Mode.WIDTH_4);
    view.go(4, 0);
    finishZoom();
    assertEquals(4, view.currentPage());
    assertFalse(view.zoomTransition.running());
  }

  public void doubleTap() {
    long now = android.os.SystemClock.uptimeMillis() + 1000;
    int[] actions = {0, 1, 0, 1};
    for (int i = 0; i < 4; i++) {
      MotionEvent e = MotionEvent.obtain(now, now + i * 40, actions[i], 180, 320, 0);
      view.touch(e);
      e.recycle();
    }
  }
}
