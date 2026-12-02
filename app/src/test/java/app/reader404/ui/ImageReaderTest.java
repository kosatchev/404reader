package app.reader404.ui;

import app.reader404.GalleryCanvas;
import app.reader404.ImageReaderSession;
import app.reader404.MainActivity;
import app.reader404.R;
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
import android.view.View;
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
    session.canvas.reindex(0, count, false);
    session.canvas.measure(
        View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
    session.canvas.layout(0, 0, 1080, 1920);
    return session;
  }

  public void paint() {
    Bitmap bitmap = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888);
    session.canvas.draw(new Canvas(bitmap));
    bitmap.recycle();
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
    session.canvas.measure(
        View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY));
    session.canvas.layout(0, 0, 1920, 1080);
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
  public void settingsContainPersistentPreloadChoice() {
    a.showScreen("settings");
    assertTrue(contains(a.body, a.s(R.string.image_preload)));
    a.prefs.edit().putInt(ImageSettings.PRELOAD, 2).commit();
    assertTrue(a.imagePreloadLabel().contains("2"));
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
    float offset = a.store.get(previous).pdfOffset;
    assertTrue(offset > 0);
    session.go(1);
    paint();
    assertEquals("file:///synthetic/11.jpg", a.current.uri);
    assertEquals(offset, a.store.get(previous).pdfOffset, .0001f);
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
    a.navigation.accept(a.current, true);
    session.canvas.go(99999);
    paint();
    assertFalse(session.canNavigate(-1));
    a.onBackPressed();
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
    assertNull(a.store.get(old));
  }

  @Test
  public void deviceFolderRequiresPermissionAndRevocationKeepsAddedFolders() {
    a.store.folder("content://example/tree/added", "Added folder");
    Shadows.shadowOf(a.getApplication())
        .denyPermissions(
            android.Manifest.permission.READ_EXTERNAL_STORAGE,
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE);
    a.showScreen("folders");
    assertTrue(contains(a.body, "Added folder"));
    assertFalse(contains(a.body, a.s(R.string.device_storage)));
    Shadows.shadowOf(a.getApplication())
        .grantPermissions(
            android.Manifest.permission.READ_EXTERNAL_STORAGE,
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE);
    controller.pause().resume();
    assertTrue(contains(a.body, a.s(R.string.device_storage)));
    Shadows.shadowOf(a.getApplication())
        .denyPermissions(
            android.Manifest.permission.READ_EXTERNAL_STORAGE,
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE);
    controller.pause().resume();
    assertFalse(contains(a.body, a.s(R.string.device_storage)));
    assertTrue(contains(a.body, "Added folder"));
  }

  public boolean contains(View v, String text) {
    if (v instanceof TextView t && t.getText().toString().contains(text)) return true;
    if (v instanceof android.view.ViewGroup g)
      for (int i = 0; i < g.getChildCount(); i++) if (contains(g.getChildAt(i), text)) return true;
    return false;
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
}
