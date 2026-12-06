package app.reader404.ui;

import app.reader404.reader.PageThemeScope;

import app.reader404.MainActivity;
import app.reader404.formats.PdfMargins;
import app.reader404.formats.PdfReadMode;
import app.reader404.library.BookmarkStore;
import app.reader404.media.ImageCodec;
import app.reader404.media.ImageSettings;
import app.reader404.reader.PageZoom;
import app.reader404.storage.DirectoryIndex;
import app.reader404.storage.DocRef;

import static org.junit.Assert.*;

import android.graphics.*;
import android.net.Uri;
import android.os.Looper;
import android.view.MotionEvent;
import android.widget.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, shadows = ActivityTest.Workers.class)
public class ImageReaderTest {
  @org.junit.Rule public final ReaderUiRule readerUi = new ReaderUiRule();

  public org.robolectric.android.controller.ActivityController<MainActivity> controller;
  public MainActivity a;
  public ImageReaderSession session;

  @Before
  public void setup() {
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    a = controller.get();
  }

  @After
  public void stop() {
    controller.pause().stop().destroy();
  }

  public ImageReaderSession album(int count) {
    DocRef ref = new DocRef("file:///synthetic/2.jpg");
    ref.name = "2.jpg";
    ref.mime = "image/jpeg";
    a.current = ref;
    session = new ImageReaderSession(a, ref);
    a.readerSession = session;
    a.ready = true;
    session.active(false);
    session.count = count;
    session.sequence = app.reader404.reader.PageSequence.Companion.create(count, app.reader404.reader.PageSequence.Mode.OFF, null);
    session.canvas.reindex(0, count, false);
    session.canvas.resize(1080, 1920);
    return session;
  }

  public void paint() {
    Bitmap bitmap = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888);
    session.canvas.draw(new Canvas(bitmap));
    bitmap.recycle();
  }

  public DocRef committed(String id) {
    readerUi.libraryBarrier(a);
    return a.store.get(id);
  }

  @Test
  @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
  public void pageColorsReuseStaticPostersAndLeaveAnimationAndVideoPostersOriginal() {
    album(1);
    var ref = a.current;
    session.photos.put(ref.uri, new ImageReaderSession.Photo(
        new ImageCodec.Metadata(360, 540, 1, false, "png"), PdfMargins.Bounds.FULL, ""));
    Bitmap pixels = Bitmap.createBitmap(64, 96, Bitmap.Config.ARGB_8888);
    pixels.eraseColor(Color.WHITE);
    var raster = new ImageCodec.Raster(pixels, new RectF(0, 0, 1, 1));
    session.posters.put(ref.uri, raster);
    paint();
    float top = session.canvas.top, zoom = session.canvas.zoom;
    int chrome = a.bg;
    session.themePages(PageThemeScope.ALL);
    for (var theme : app.reader404.reader.ReadingTheme.values()) {
      a.prefs.edit().putString(app.reader404.reader.ReadingTheme.KEY, theme.id).apply();
      ReadingThemeUi.refresh(a);
      Bitmap output = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888);
      session.canvas.draw(new Canvas(output));
      assertEquals(ReadingThemeUi.palette(a).background(), output.getPixel(540, 960));
      assertEquals(chrome, a.bg);
      assertEquals(top, session.canvas.top, 0);
      assertEquals(zoom, session.canvas.zoom, 0);
      assertSame(raster, session.poster(0));
      assertEquals(Color.WHITE, pixels.getPixel(0, 0));
      assertNull(session.canvas.paint.getColorFilter());
      output.recycle();
    }
    session.photos.put(ref.uri, new ImageReaderSession.Photo(
        new ImageCodec.Metadata(360, 540, 1, true, "gif"), PdfMargins.Bounds.FULL, ""));
    Bitmap original = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888);
    session.canvas.draw(new Canvas(original));
    assertEquals(Color.WHITE, original.getPixel(540, 960));
    session.rows.put(0, new DirectoryIndex.Row(0, 0, "clip.mp4", "video/mp4", ref.uri, false, -1));
    session.photos.put(ref.uri, new ImageReaderSession.Photo(
        new ImageCodec.Metadata(360, 540, 1, false, "mp4"), PdfMargins.Bounds.FULL, ""));
    session.canvas.draw(new Canvas(original));
    assertEquals(Color.WHITE, original.getPixel(540, 960));
    original.recycle();
    session.themePages(PageThemeScope.OFF);
    assertNull(session.canvas.pageColors);
  }

  @Test
  public void pagedAlbumKeepsPositionWhilePeekingAndIgnoresVerticalFlings() {
    album(100000);
    a.prefs.edit().putInt(ImageSettings.PRELOAD, 0).apply();
    session.canvas.setMode(PdfReadMode.PAGED);
    long time = 100;
    int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP};
    float distance = 64f * a.getResources().getDisplayMetrics().density;
    float[] x = {900, 900 - distance, 900 - distance};
    for (int i = 0; i < actions.length; i++) {
      MotionEvent event = MotionEvent.obtain(time, time + (i == 2 ? 220 : i * 10), actions[i], x[i], 500, 0);
      try {
        session.canvas.touch(event);
        if (i == 1) {
          paint();
          assertEquals(0, session.canvas.currentPage());
          assertTrue(session.wants.stream().anyMatch(w -> w.page() == 1 && !w.visible()));
          assertTrue(session.wants.size() <= 8);
        }
      } finally { event.recycle(); }
    }
    assertEquals(0, session.canvas.currentPage());
    for (int i = 0; i < actions.length; i++) {
      MotionEvent event = MotionEvent.obtain(1000, 1000 + i * 10, actions[i], 500, 200 + i * 700, 0);
      try { session.canvas.touch(event); } finally { event.recycle(); }
    }
    assertEquals(0, session.canvas.currentPage());
  }

  @Test
  public void hundredThousandPageAlbumLaysOutOnlyNearbyRows() {
    album(100000);
    session.canvas.reindex(90000, 100000, false);
    paint();
    assertTrue(session.wants.size() <= 128);
    assertTrue(session.canvas.cells.size() < 32);
    assertTrue(session.canvas.currentPage() >= 90000);
    assertTrue(session.rows.size() <= 512);
    session.canvas.go(99999);
    paint();
    assertEquals(99999, session.canvas.currentPage());
  }

  @Test
  public void pinchThumbnailEntryCanBeReversedAndRetainsTheSelectedFrameInHugeAlbum() {
    album(100000);
    session.canvas.setMode(PdfReadMode.PAGED);
    session.canvas.go(89999);
    paint();
    float fit = session.canvas.metrics(89999).factor(PageZoom.Mode.FIT);
    session.canvas.beginPinch(540, 960, 200f * RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().density);
    session.canvas.setZoom(fit * .6f, 540, 960);
    assertFalse(session.canvas.grid());
    session.canvas.setZoom(fit * .95f, 540, 960);
    RectF returningFrom = session.canvas.thumbnailTransition.rect();
    int returningAlpha = session.canvas.thumbnailTransition.getBackgroundAlpha();
    session.canvas.endPinch(540, 960);
    assertTrue(session.canvas.thumbnailTransition.getReturning());
    assertEquals(returningFrom, session.canvas.thumbnailTransition.rect());
    assertEquals(returningAlpha, session.canvas.thumbnailTransition.getBackgroundAlpha());
    session.canvas.zoomTransition.animator.setCurrentFraction(.25f);
    paint();
    ThumbnailTransition returning = session.canvas.thumbnailTransition;
    RectF visible = returning.rect();
    RectF targetBeforeMetadata = new RectF(returning.getTo());
    session.canvas.dataChanged();
    assertEquals(targetBeforeMetadata, returning.getTo());
    assertEquals(visible.left, returning.rect().left, .001f);
    assertEquals(visible.top, returning.rect().top, .001f);
    assertEquals(visible.right, returning.rect().right, .001f);
    assertEquals(visible.bottom, returning.rect().bottom, .001f);
    org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS);
    paint();
    assertFalse(session.canvas.grid());
    assertEquals(89999, session.canvas.currentPage());
    session.canvas.beginPinch(540, 960, 200f * RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().density);
    session.canvas.setZoom(fit * .6f, 540, 960);
    ThumbnailTransition held = session.canvas.thumbnailTransition;
    RectF heldRect = held.rect();
    int alpha = held.getBackgroundAlpha();
    float progress = held.getProgress();
    session.canvas.endPinch(540, 960);
    assertTrue(session.canvas.grid());
    assertSame(held, session.canvas.thumbnailTransition);
    assertEquals(heldRect, held.rect());
    assertEquals(alpha, held.getBackgroundAlpha());
    assertEquals(progress, held.getProgress(), 0);
    RectF target = session.canvas.thumbnailTransition.getTo();
    assertTrue(target.left >= 0 && target.top >= 0 && target.right <= 1080 && target.bottom <= 1920);
    paint();
    assertEquals(89999, session.canvas.currentPage());
    assertTrue(session.wants.size() <= 128);
    assertTrue(session.rows.size() <= 512);
    org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS);
    paint();
    assertEquals(89999, session.canvas.currentPage());
    assertNull(session.canvas.thumbnailTransition);
  }

  @Test
  public void translatingThePinchDoesNotMoveTheFrameAndAClosingFlickCanFinishEarly() {
    album(100000);
    session.canvas.setMode(PdfReadMode.PAGED);
    session.canvas.go(89999); paint();
    float fit = session.canvas.metrics(89999).factor(PageZoom.Mode.FIT);
    RectF original = new RectF(session.canvas.cells.get(0).content());
    session.canvas.beginPinch(400, 800, 200f * RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().density);
    session.canvas.setZoom(fit * .8f, 400, 800);
    ThumbnailTransition path = session.canvas.thumbnailTransition;
    RectF held = path.rect();
    assertEquals(original, path.getFrom());
    session.canvas.setZoom(fit * .8f, 700, 1100);
    assertEquals(held, path.rect());
    assertEquals(original, path.getFrom());
    session.canvas.setZoom(fit * .95f, 700, 1100);
    session.canvas.endPinch(700, 1100);
    org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS);
    pinchTouch(100, MotionEvent.ACTION_DOWN, 900, 1);
    pinchTouch(120, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 900, 2);
    pinchTouch(140, MotionEvent.ACTION_MOVE, 700, 2);
    pinchTouch(160, MotionEvent.ACTION_MOVE, 676, 2);
    pinchTouch(180, MotionEvent.ACTION_MOVE, 652, 2);
    assertTrue(session.canvas.thumbnailTransition.getProgress() < .5f);
    assertFalse(session.canvas.grid());
    pinchTouch(190, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 652, 2);
    pinchTouch(200, MotionEvent.ACTION_UP, 652, 1);
    assertTrue(session.canvas.grid());
  }

  @Test
  public void heldPinchCanReverseAtMinimumSpanAndDisabledAnimationsCommitImmediately() throws Exception {
    var durationScale = android.animation.ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
    durationScale.invoke(null, 0f);
    try {
      album(100000);
      session.canvas.setMode(PdfReadMode.PAGED);
      session.canvas.go(89999);
      session.canvas.zoomTo(PageZoom.Mode.FIT);
      paint();
      float fit = session.canvas.zoom;
      pinchTouch(100, MotionEvent.ACTION_DOWN, 900, 1);
      pinchTouch(120, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 900, 2);
      pinchTouch(140, MotionEvent.ACTION_MOVE, 700, 2);
      pinchTouch(160, MotionEvent.ACTION_MOVE, 10, 2);
      assertTrue(session.canvas.scaling);
      assertFalse(session.canvas.grid());
      assertNotNull(session.canvas.thumbnailTransition);
      assertEquals(.5f, session.canvas.thumbnailTransition.getProgress(), .0001f);
      assertEquals(127, session.canvas.thumbnailTransition.getBackgroundAlpha());
      paint();
      assertEquals(89999, session.canvas.currentPage());
      pinchTouch(180, MotionEvent.ACTION_MOVE, 700, 2);
      assertEquals(fit, session.canvas.zoom, .0001f);
      pinchTouch(200, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 700, 2);
      pinchTouch(220, MotionEvent.ACTION_UP, 700, 1);
      assertFalse(session.canvas.grid());
      assertFalse(session.canvas.scaling);
      session.canvas.beginPinch(540, 960, 200f * RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().density);
      session.canvas.setZoom(fit * .6f, 540, 960);
      assertFalse(session.canvas.grid());
      session.canvas.endPinch(540, 960);
      assertTrue(session.canvas.grid());
      assertNull(session.canvas.thumbnailTransition);
      assertFalse(session.canvas.getPageMotionActive());
      paint();
      assertEquals(89999, session.canvas.currentPage());
    } finally { durationScale.invoke(null, 1f); }
  }

  @Test
  public void hugeAlbumGridScrollClampsBothEndsWithoutWalkingEveryRow() {
    album(100000);
    session.canvas.thumbnails();
    org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS);
    session.canvas.move(100000000);
    paint();
    RectF last = session.canvas.gridContentRect(99999);
    assertTrue(last.top >= 0 && last.bottom <= 1920);
    assertTrue(session.canvas.top <= 0);
    assertTrue(session.canvas.anchor > 99900);
    assertTrue(session.canvas.cells.size() <= 64);
    session.canvas.move(-100000000);
    paint();
    assertEquals(0, session.canvas.anchor);
    assertEquals(0, session.canvas.top, 0);
  }

  private void pinchTouch(long time, int action, float span, int count) {
    MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
    MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
    for (int p = 0; p < count; p++) {
      properties[p] = new MotionEvent.PointerProperties();
      properties[p].id = p;
      properties[p].toolType = MotionEvent.TOOL_TYPE_FINGER;
      coords[p] = new MotionEvent.PointerCoords();
      coords[p].x = 540 + (p == 0 ? -span / 2 : span / 2);
      coords[p].y = 960;
      coords[p].pressure = 1;
      coords[p].size = 1;
    }
    MotionEvent event = MotionEvent.obtain(100, time, action, count, properties, coords,
        0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
    try { session.canvas.touch(event); } finally { event.recycle(); }
  }

  @Test
  public void landscapeThumbnailCellsFitOnScreenAndKeepColumnCount() {
    album(100);
    session.canvas.resize(1920, 1080);
    session.canvas.setMode(PdfReadMode.PAGED);
    paint();
    for (int columns = 2; columns <= 6; columns++) {
      session.canvas.columns = columns;
      session.canvas.zoomTo(PageZoom.Mode.FIT);
      org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS);
      paint();
      session.canvas.thumbnails();
      RectF target = session.canvas.thumbnailTransition.getTo();
      assertTrue(target.left >= 0 && target.top >= 0 && target.right <= 1920 && target.bottom <= 1080);
      paint();
      assertEquals(columns, session.canvas.step());
    }
  }

  @Test
  public void gridEntryFillsNeighborsAroundTheRequestedSlotAndKeepsScrollingInOrder() {
    album(100000);
    session.canvas.setMode(PdfReadMode.PAGED);
    for (int columns : new int[] {2, 3}) {
      for (int page : new int[] {89998, 89999, 90000}) {
        session.canvas.zoomTo(PageZoom.Mode.FIT);
        org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS);
        session.canvas.columns = columns;
        session.canvas.go(page);
        paint();
        session.canvas.thumbnails();
        paint();
        var cells = session.canvas.cells;
        int first = Math.max(0, page / columns - (columns == 3 ? 1 : 0)) * columns;
        assertEquals(first, cells.get(0).page());
        for (int i = 0; i < cells.size(); i++) assertEquals(first + i, cells.get(i).page());
        var selected = cells.stream().filter(c -> c.page() == page).findFirst().orElseThrow();
        assertEquals((page % columns + .5f) * 1080 / columns, selected.rect().centerX(), .01f);
        assertEquals(columns == 3 ? session.canvas.rowHeight(page) + session.canvas.gap() : 0,
            selected.rect().top, .01f);
        assertEquals(page, session.canvas.currentPage());
        assertTrue(session.wants.size() <= 128);
        assertTrue(session.rows.size() <= 512);
        org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS);
        // Returning to the start keeps the same numbered grid.
        session.canvas.go(0);
        paint();
        assertEquals(0, cells.get(0).page());
        for (int i = 0; i < cells.size(); i++) assertEquals(i, cells.get(i).page());
      }
    }
  }

  @Test
  public void gridEntryAtAlbumEndsFillsTheViewportAndKeepsLastFrameVisible() {
    album(100000);
    session.canvas.setMode(PdfReadMode.PAGED);
    for (int columns : new int[] {2, 3}) {
      for (int page : new int[] {0, 1, 99998, 99999}) {
        session.canvas.zoomTo(PageZoom.Mode.FIT);
        org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS);
        session.canvas.columns = columns;
        session.canvas.go(page);
        paint();
        session.canvas.thumbnails();
        paint();
        var cells = session.canvas.cells;
        var selected = cells.stream().filter(c -> c.page() == page).findFirst().orElseThrow();
        assertTrue(selected.content().left >= 0 && selected.content().top >= 0
            && selected.content().right <= 1080 && selected.content().bottom <= 1920);
        int first = cells.get(0).page();
        for (int i = 0; i < cells.size(); i++) assertEquals(first + i, cells.get(i).page());
        if (page == 0) assertEquals(0, first);
        if (page >= 99998) {
          var last = cells.get(cells.size() - 1);
          assertEquals(99999, last.page());
          assertEquals(1920 - session.canvas.gap(), last.rect().bottom, .01f);
          assertEquals((99999 % columns + .5f) * 1080 / columns, last.rect().centerX(), .01f);
        }
        assertEquals(page, session.canvas.currentPage());
        org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS);
      }
    }
  }

  @Test
  public void pinchPreparesNeighborPostersBeforeTheGridWithoutChangingPlaybackOrReadingPage() {
    album(100000);
    session.canvas.setMode(PdfReadMode.PAGED);
    session.canvas.go(89999);
    paint();
    String identity = a.current.id();
    session.canvas.beginPinch(540, 960, 200f * RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().density);
    paint();
    assertFalse(session.canvas.grid());
    assertEquals(89999, session.canvas.currentPage());
    assertEquals(89999, session.animationPage);
    assertEquals(identity, a.current.id());
    assertFalse(session.canvas.thumbnailPages.isEmpty());
    assertTrue(session.canvas.thumbnailPages.getFirst() <= 89995);
    assertTrue(session.canvas.thumbnailPages.getLast() > 90000);
    assertTrue(session.canvas.thumbnailPages.getLast() - session.canvas.thumbnailPages.getFirst() < 64);
    for (int p = session.canvas.thumbnailPages.getFirst(); p <= session.canvas.thumbnailPages.getLast(); p++) {
      final int page = p;
      var want = session.wants.stream().filter(w -> w.page() == page).findFirst().orElseThrow();
      if (page != 89999) {
        assertFalse(want.visible());
        assertTrue(want.pixels() <= 60000);
      }
    }
    session.canvas.detach();
    assertTrue(session.canvas.thumbnailPages.isEmpty());
    assertTrue(session.wants.stream().allMatch(w -> w.visible()));
    session.canvas.setMode(PdfReadMode.CONTINUOUS);
    session.canvas.go(42);
    paint();
    assertEquals(43, session.canvas.at(540, 1800).page());
    session.canvas.beginPinch(540, 1800, 200f * RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().density);
    assertEquals(39, session.canvas.thumbnailPages.getFirst());
    paint();
    assertFalse(session.canvas.thumbnailPages.isEmpty());
    assertEquals(43, session.canvas.currentPage());
  }

  @Test
  public void pinchOverviewHasTwoToSixColumnsAndPagedReadingReturnsToOnePage() {
    album(100);
    session.canvas.columns = 6;
    session.canvas.setMode(PdfReadMode.PAGED);
    session.canvas.setZoom(.1f, 0, 0);
    paint();
    assertTrue(session.canvas.grid());
    assertEquals(6, session.canvas.step());
    assertTrue(session.canvas.cells.size() > 1);
    session.canvas.setZoom(1, 0, 0);
    paint();
    assertFalse(session.canvas.grid());
    assertEquals(1, session.canvas.cells.size());
  }

  @Test
  public void halfWidthStripKeepsOneContinuousColumnAndCanScrollBeforeTheNextPinch() {
    album(100000);
    session.canvas.setMode(PdfReadMode.CONTINUOUS);
    session.canvas.go(50);
    paint();
    session.canvas.zoomTo(PageZoom.Mode.STRIP_50);
    org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS);
    paint();
    assertEquals(.5f, session.canvas.zoom, .0001f);
    assertFalse(session.canvas.grid());
    assertEquals(1, session.canvas.step());
    assertTrue(session.canvas.cells.size() > 1);
    session.canvas.move(2000); paint();
    assertTrue(session.canvas.currentPage() > 50);
    session.canvas.beginPinch(540, 960, 200f * RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().density);
    session.canvas.setZoom(.2f, 540, 960);
    session.canvas.endPinch(540, 960);
    assertTrue(session.canvas.grid());
  }

  @Test
  public void preloadSettingChangesRequestedAreaWithinTheSameSession() {
    album(100);
    session.canvas.go(50);
    a.prefs.edit().putInt(ImageSettings.PRELOAD, 0).commit();
    paint();
    int visible = session.wants.size();
    a.prefs.edit().putInt(ImageSettings.PRELOAD, 3).commit();
    paint();
    assertTrue(session.wants.size() > visible);
    assertTrue(session.wants.size() <= 128);
    session.canvas.setMode(PdfReadMode.PAGED);
    session.canvas.go(50);
    paint();
    assertEquals(7, session.wants.size());
    a.prefs.edit().putInt(ImageSettings.PRELOAD, 0).commit();
    paint();
    assertEquals(1, session.wants.size());
  }

  @Test
  public void previewSurvivesZoomAndPhotoColoursHaveNoNightFilter() {
    album(1);
    ImageCodec.Metadata metadata = new ImageCodec.Metadata(360, 540, 1, false, "jpg");
    session.photos.put(
        a.current.uri, new ImageReaderSession.Photo(metadata, PdfMargins.Bounds.FULL, ""));
    Bitmap preview = Bitmap.createBitmap(64, 96, Bitmap.Config.ARGB_8888);
    preview.eraseColor(Color.RED);
    session.posters.put(a.current.uri, new ImageCodec.Raster(preview, new RectF(0, 0, 1, 1)));
    paint();
    session.canvas.setZoom(4, 540, 960);
    paint();
    assertSame(preview, session.poster(0).bitmap());
    assertFalse(preview.isRecycled());
    assertNull(session.canvas.paint.getColorFilter());
    GalleryCanvas.Cell old = session.canvas.cells.get(0);
    float point = (960 - old.rect().top) / old.rect().height();
    session.canvas.resize(1920, 1080);
    paint();
    GalleryCanvas.Cell resized = session.canvas.cells.get(0);
    assertEquals(point, (540 - resized.rect().top) / resized.rect().height(), .0001f);
  }

  @Test
  public void croppingChangesAllFourSidesAndRemovesContinuousGaps() {
    album(1);
    session.photos.put(
        a.current.uri,
        new ImageReaderSession.Photo(
            new ImageCodec.Metadata(1000, 2000, 1, false, "jpg"),
            new PdfMargins.Bounds(.1f, .2f, .8f, .9f),
            ""));
    session.canvas.crop = true;
    session.canvas.mode = PdfReadMode.CONTINUOUS;
    assertEquals(.1f, session.canvas.bounds(0).left(), 0);
    assertEquals(.2f, session.canvas.bounds(0).top(), 0);
    assertEquals(.8f, session.canvas.bounds(0).right(), 0);
    assertEquals(.9f, session.canvas.bounds(0).bottom(), 0);
    assertEquals(0, session.canvas.gap(), 0);
  }

  @Test
  public void imageBookmarkUsesUriRatherThanMutableAlbumNumber() {
    album(100);
    DocRef second = new DocRef("file:///synthetic/11.jpg");
    second.name = "11.jpg";
    a.store.places.add(second, "Place", "", BookmarkStore.kind(second), false, 0, -1);
    session.rows.put(
        50, new DirectoryIndex.Row(50, 50, "11.jpg", "image/jpeg", second.uri, false, -1));
    session.canvas.go(50);
    paint();
    assertEquals(second.id(), a.current.id());
    assertTrue(a.store.places.contains(a.current));
    session.rows.put(
        51, new DirectoryIndex.Row(51, 51, "11.jpg", "image/jpeg", second.uri, false, -1));
    session.canvas.go(51);
    paint();
    assertTrue(a.store.places.contains(a.current));
  }

  @Test
  public void firstLandscapeGifCanOwnTheCentreAtFitWidth() {
    album(2);
    session.photos.put(
        a.current.uri,
        new ImageReaderSession.Photo(
            new ImageCodec.Metadata(1080, 300, 1, true, "gif"), PdfMargins.Bounds.FULL, ""));
    String next = "file:///synthetic/next.jpg";
    session.rows.put(1, new DirectoryIndex.Row(1, 1, "next.jpg", "image/jpeg", next, false, -1));
    session.photos.put(
        next,
        new ImageReaderSession.Photo(
            new ImageCodec.Metadata(1080, 1800, 1, false, "jpg"), PdfMargins.Bounds.FULL, ""));
    paint();
    assertEquals(0, session.canvas.currentPage());
    assertEquals(0, session.animationPage);
    assertTrue(session.canvas.cells.get(0).content().contains(540, 960));
  }

  @Test
  public void loadingEarlierPageDimensionsKeepsTheSameVisibleContentPoint() {
    album(3);
    for (int i = 0; i < 3; i++) {
      String uri = i == 0 ? a.current.uri : "file:///synthetic/" + i + ".jpg";
      session.rows.put(i, new DirectoryIndex.Row(i, i, i + ".jpg", "image/jpeg", uri, false, -1));
      session.photos.put(
          uri,
          new ImageReaderSession.Photo(
              new ImageCodec.Metadata(1080, i == 1 ? 300 : 1600, 1, false, "jpg"),
              PdfMargins.Bounds.FULL,
              ""));
    }
    session.canvas.go(1);
    paint();
    GalleryCanvas.Cell before = null;
    for (GalleryCanvas.Cell cell : session.canvas.cells) if (cell.page() == 1) before = cell;
    assertNotNull(before);
    session.photos.put(
        session.row(0).uri(),
        new ImageReaderSession.Photo(
            new ImageCodec.Metadata(1080, 400, 1, false, "jpg"), PdfMargins.Bounds.FULL, ""));
    session.canvas.dataChanged();
    paint();
    GalleryCanvas.Cell after = null;
    for (GalleryCanvas.Cell cell : session.canvas.cells) if (cell.page() == 1) after = cell;
    assertNotNull(after);
    assertEquals(1, session.canvas.currentPage());
    assertEquals(before.content().centerY(), after.content().centerY(), .1f);
  }

  @Test
  public void aLongStaticImageAtScreenCentreKeepsEdgeGifInactive() {
    album(2);
    session.photos.put(
        a.current.uri,
        new ImageReaderSession.Photo(
            new ImageCodec.Metadata(1080, 5000, 1, false, "jpg"), PdfMargins.Bounds.FULL, ""));
    String gif = "file:///synthetic/edge.gif";
    session.rows.put(1, new DirectoryIndex.Row(1, 1, "edge.gif", "image/gif", gif, false, -1));
    session.photos.put(
        gif,
        new ImageReaderSession.Photo(
            new ImageCodec.Metadata(1080, 500, 1, true, "gif"), PdfMargins.Bounds.FULL, ""));
    session.canvas.restoring = false;
    session.canvas.top = -4000;
    paint();
    assertEquals(0, session.canvas.currentPage());
    assertEquals(0, session.animationPage);
  }

  @Test
  public void turningThePagePreservesThePreviousImagesSavedOffset() {
    album(2);
    String previous = a.current.uri;
    session.photos.put(
        previous,
        new ImageReaderSession.Photo(
            new ImageCodec.Metadata(1080, 5400, 1, false, "jpg"), PdfMargins.Bounds.FULL, ""));
    session.rows.put(
        1,
        new DirectoryIndex.Row(
            1, 1, "11.jpg", "image/jpeg", "file:///synthetic/11.jpg", false, -1));
    session.canvas.restoring = false;
    session.canvas.top = -1000;
    paint();
    a.savePosition();
    float offset = committed(previous).pdfOffset;
    assertTrue(offset > 0);
    session.go(1);
    paint();
    assertEquals("file:///synthetic/11.jpg", a.current.uri);
    assertEquals(offset, committed(previous).pdfOffset, .0001f);
    session.active(false);
    a.savePosition();
    assertEquals(a.current.id(), a.prefs.getString("last", ""));
  }

  @Test
  public void renamingASingleFileReopensItsNewIdentityAndKeepsPosition() throws Exception {
    album(1);
    java.io.File before = new java.io.File(a.getFilesDir(), "before.png"),
        after = new java.io.File(a.getFilesDir(), "renamed.png");
    Bitmap image = Bitmap.createBitmap(20, 40, Bitmap.Config.ARGB_8888);
    try (java.io.OutputStream out = new java.io.FileOutputStream(before)) {
      image.compress(Bitmap.CompressFormat.PNG, 100, out);
    }
    image.recycle();
    a.current.uri = Uri.fromFile(before).toString();
    a.current.name = before.getName();
    a.current.mime = "image/png";
    session.rows.put(
        0, new DirectoryIndex.Row(0, 0, before.getName(), "image/png", a.current.uri, false, -1));
    session.canvas.zoom = 2;
    a.savePosition();
    String original = a.current.uri;
    assertTrue(before.renameTo(after));
    DocRef next = a.current.copy();
    next.uri = Uri.fromFile(after).toString();
    next.name = after.getName();
    a.store.relocate(original, next);
    ImageReaderSession previous = session;
    session.fileRelocated(original, next);
    session.refresh();
    long until = System.currentTimeMillis() + 7000;
    while (System.currentTimeMillis() < until && (a.readerSession == previous || !a.ready)) {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      Thread.sleep(10);
    }
    assertTrue(a.ready);
    assertNotSame(previous, a.readerSession);
    assertEquals(next.uri, a.current.uri);
    assertEquals("renamed.png", a.current.name);
    assertEquals(2, a.current.pdfZoom, .0001f);
  }

  @Test
  public void aNewlySelectedImageIsFoundAfterTheCachedFolderBecomesStale() throws Exception {
    File directory = Files.createTempDirectory(a.getFilesDir().toPath(), "new-photo-").toFile();
    File first = new File(directory, "1.png"), second = new File(directory, "2.png");
    Bitmap pixel = Bitmap.createBitmap(20, 30, Bitmap.Config.ARGB_8888);
    try (OutputStream out = new FileOutputStream(first)) {
      pixel.compress(Bitmap.CompressFormat.PNG, 100, out);
    }
    String tree = Uri.fromFile(directory).toString();
    try (DirectoryIndex cached =
        DirectoryIndex.build(
            a, a.storage, tree, "", new android.os.CancellationSignal(), n -> {})) {
      assertEquals(1, cached.images);
      try (OutputStream out = new FileOutputStream(second)) {
        pixel.compress(Bitmap.CompressFormat.PNG, 100, out);
      }
      pixel.recycle();
      DocRef ref = new DocRef(Uri.fromFile(second).toString());
      ref.name = second.getName();
      ref.mime = "image/png";
      ref.tree = tree;
      ref.path = second.getName();
      a.current = ref;
      session = new ImageReaderSession(a, ref);
      a.readerSession = session;
      a.ready = true;
      session.active(false);
      long until = System.currentTimeMillis() + 7000;
      while (System.currentTimeMillis() < until && session.index == null) {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Thread.sleep(10);
      }
      assertNotNull(session.index);
      assertEquals(2, session.count);
      assertEquals(1, session.canvas.currentPage());
      assertEquals(ref.uri, session.row(1).uri());
    }
  }

  @Test
  public void scrollingDoesNotMakeBackWalkThroughThousandsOfPictures() {
    album(100000);
    a.returnScreen = "folders";
    a.getNavigation().accept(a.current, true);
    session.canvas.go(99999);
    paint();
    assertFalse(session.canNavigate(-1));
    a.getOnBackPressedDispatcher().onBackPressed();
    assertEquals("folders", a.screen);
  }

  @Test
  public void movingTheCurrentImageDoesNotRestoreItsDeletedIdentityWhileRefreshing() {
    album(2);
    String old = a.current.uri;
    DocRef next = a.current.copy();
    next.uri = "file:///other/2.jpg";
    next.tree = "file:///other";
    next.path = "2.jpg";
    session.fileRelocated(old, next);
    paint();
    assertEquals(next.uri, a.current.uri);
    assertNull(committed(old));
  }

  @Test
  public void fitVeryTallImageIsOnePageAndExplicitThumbnailsRemainSeparate() {
    album(100);
    session.photos.put(
        a.current.uri,
        new ImageReaderSession.Photo(
            new ImageCodec.Metadata(320, 9000, 1, false, "png"), PdfMargins.Bounds.FULL, ""));
    session.canvas.setMode(PdfReadMode.PAGED);
    paint();
    session.canvas.zoomTo(PageZoom.Mode.FIT);
    org.robolectric.shadows.ShadowLooper.idleMainLooper(
        500, java.util.concurrent.TimeUnit.MILLISECONDS);
    paint();
    assertFalse(session.canvas.grid());
    assertEquals(1, session.canvas.cells.size());
    assertTrue(session.canvas.zoom < .1f);
    GalleryCanvas.Cell c = session.canvas.cells.get(0);
    assertTrue(c.rect().top >= -1);
    assertTrue(c.rect().bottom <= 1921);
    DocRef saved = a.current.copy();
    session.canvas.save(saved);
    assertEquals("fit", saved.pageZoomMode);
    session.canvas.thumbnails();
    paint();
    assertTrue(session.canvas.grid());
    assertEquals(3, session.canvas.step());
    session.canvas.zoomTo(PageZoom.Mode.FIT);
    org.robolectric.shadows.ShadowLooper.idleMainLooper(
        500, java.util.concurrent.TimeUnit.MILLISECONDS);
    paint();
    assertFalse(session.canvas.grid());
    assertEquals(1, session.canvas.cells.size());
  }
  @Test
  public void changedZoomAndViewportRejectObsoleteRegionsOnTheSamePage() {
    album(1);
    session.foreground = true;
    String uri = a.current.uri;
    RectF initial = new RectF(0, 0, 1, 1);
    session.wants = List.of(new ImageReaderSession.Want(0, initial, 640000, true));
    var old = session.key(uri, initial, 640000);
    assertTrue(session.regionWanted(0, old));
    RectF zoomed = new RectF(.25f, .25f, .75f, .75f);
    session.wants = List.of(new ImageReaderSession.Want(0, zoomed, 2000000, true));
    assertFalse(session.regionWanted(0, old));
    var current = session.key(uri, zoomed, 2000000);
    assertTrue(session.regionWanted(0, current));
    session.wants = List.of(new ImageReaderSession.Want(0, zoomed, 2000000, false));
    assertFalse(session.regionWanted(0, current));
    session.wants = List.of(new ImageReaderSession.Want(0, zoomed, 2000000, true));
    session.imageRevision++;
    assertFalse(session.regionWanted(0, current));
    session.foreground = false;
  }

}
