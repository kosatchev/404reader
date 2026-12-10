package app.reader404.ui;

import app.reader404.MainActivity;
import app.reader404.formats.PdfMargins;
import app.reader404.formats.PdfReadMode;
import app.reader404.media.ImageCodec;
import app.reader404.media.ImageSettings;
import app.reader404.media.VideoBackend;
import app.reader404.media.VideoEvents;
import app.reader404.media.VideoFactory;
import app.reader404.reader.PageZoom;
import app.reader404.storage.DirectoryIndex;
import app.reader404.storage.DocRef;
import app.reader404.storage.StorageAccess;

import static org.junit.Assert.*;

import android.graphics.*;
import android.view.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, shadows = ActivityTest.Workers.class)
public class GalleryVideoTest {
  @org.junit.Rule public final ReaderUiRule readerUi = new ReaderUiRule();

  public org.robolectric.android.controller.ActivityController<MainActivity> controller;
  public MainActivity a;
  public ImageReaderSession session;
  public VideoFactory original;
  public final List<Fake> players = new ArrayList<>();

  public static final class Fake implements VideoBackend {
    public VideoEvents events;
    public long position, duration = 20000;
    public int loads, stops, closes;
    public boolean playing, ended, muted, seekable = true;
    public String uri;

    public Fake(VideoEvents events) {
      this.events = events;
    }

    public void load(String uri, long position) {
      this.uri = uri;
      this.position = position;
      loads++;
      ended = false;
    }

    public void play(boolean value) {
      playing = value;
      events.changed();
    }

    public void seek(long value) {
      position = value;
      ended = false;
    }

    public long position() {
      return position;
    }

    public long duration() {
      return duration;
    }

    public boolean playing() {
      return playing;
    }

    public boolean ended() {
      return ended;
    }

    public boolean seekable() {
      return seekable;
    }

    public void mute(boolean value) {
      muted = value;
    }

    public void stop() {
      playing = false;
      stops++;
      position = 0;
    }

    public void close() {
      closes++;
      playing = false;
    }
  }

  @Before
  public void setup() {
    original = GalleryVideo.factory;
    GalleryVideo.factory =
        (texture, events) -> {
          Fake f = new Fake(events);
          players.add(f);
          return f;
        };
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    a = controller.get();
    a.prefs.edit().putBoolean(ImageSettings.AUTO_VIDEO, false).commit();
  }

  @After
  public void close() {
    controller.pause().stop().destroy();
    GalleryVideo.factory = original;
  }

  public void album(int count) {
    DocRef ref = new DocRef("file:///synthetic/0.mp4");
    ref.name = "0.mp4";
    ref.mime = "video/mp4";
    a.current = ref;
    session = new ImageReaderSession(a, ref);
    a.readerSession = session;
    a.ready = true;
    session.active(false); // The fake player is tested without opening synthetic media files.
    session.count = count;
    session.sequence = app.reader404.reader.PageSequence.Companion.create(count, app.reader404.reader.PageSequence.Mode.OFF, null);
    session.canvas.reindex(0, count, false);
    for (int i = 0; i < Math.min(count, 128); i++) row(i, true, 900, 2000);
    sizeViewport();
    session.video.active(true);
  }

  public void sizeViewport() {
    // Exercise viewport geometry independently from the Compose window lifecycle.
    session.canvas.resize(1080, 1920);
  }

  public void row(int page, boolean video, int w, int h) {
    String uri = "file:///synthetic/" + page + (video ? ".mp4" : ".jpg");
    session.rows.put(
        page,
        new DirectoryIndex.Row(
            page,
            page,
            page + (video ? ".mp4" : ".jpg"),
            video ? "video/mp4" : "image/jpeg",
            uri,
            false,
            -1));
    session.photos.put(
        uri,
        new ImageReaderSession.Photo(
            new ImageCodec.Metadata(w, h, 1, false, video ? "video" : "jpg"),
            PdfMargins.Bounds.FULL,
            "",
            video ? 20000 : 0));
    session.revisions.put(uri, 0);
    if (video) session.unavailableVideoPosters.put(uri, 0);
  }

  public void paint() {
    Bitmap bitmap = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888);
    session.canvas.draw(new Canvas(bitmap));
    bitmap.recycle();
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
  }

  @Test
  public void openingVideoShowsControlsWithoutAllocatingAPlayerUntilPlay() {
    album(3);
    paint();
    assertTrue(players.isEmpty());
    assertTrue(session.video.getViewState().getVisible());
    session.video.togglePlay();
    assertEquals(1, players.size());
    assertTrue(players.get(0).playing);
    assertEquals("file:///synthetic/0.mp4", players.get(0).uri);
    session.video.togglePlay();
    assertFalse(players.get(0).playing);
  }

  @Test
  public void scrollingPausesImmediatelyAndOffscreenClipsNeverPlay() {
    a.prefs.edit().putBoolean(ImageSettings.AUTO_VIDEO, true).commit();
    album(4);
    paint();
    Fake f = players.get(0);
    assertTrue(f.playing);
    session.canvas.touching = true;
    session.canvas.move(20);
    assertFalse(f.playing);
    paint();
    assertFalse(f.playing);
    session.canvas.touching = false;
    session.canvas.go(1);
    paint();
    assertTrue(f.playing);
    assertEquals("file:///synthetic/1.mp4", f.uri);
    assertEquals(1, players.size());
    assertEquals(2, f.loads);
    row(2, false, 1080, 1920);
    session.canvas.go(2);
    paint();
    assertFalse(f.playing);
    assertFalse(session.video.getViewState().getVisible());
  }

  @Test
  public void manualPauseSurvivesScrollingAndReturningToSameClip() {
    a.prefs.edit().putBoolean(ImageSettings.AUTO_VIDEO, true).commit();
    album(3);
    paint();
    Fake f = players.get(0);
    f.position = 4567;
    session.video.togglePlay();
    assertFalse(f.playing);
    session.video.motionStarted();
    session.video.motionEnded();
    paint();
    assertFalse(f.playing);
    session.canvas.go(1);
    paint();
    assertTrue(f.playing);
    session.canvas.go(0);
    paint();
    assertFalse(f.playing);
    session.video.togglePlay();
    assertTrue(f.playing);
    assertEquals(4567, f.position);
  }

  @Test
  public void manualPlaybackStaysPausedAfterScrollingWithAutoplayDisabled() {
    album(2);
    paint();
    session.video.togglePlay();
    Fake f = players.get(0);
    assertTrue(f.playing);
    session.canvas.touching = true;
    session.canvas.move(10);
    paint();
    session.canvas.touching = false;
    paint();
    assertFalse(f.playing);
    assertFalse(session.video.pausedByUser);
  }

  @Test
  public void thumbnailGridNeverCreatesPlayersEvenWhenAutoplayIsOn() {
    a.prefs.edit().putBoolean(ImageSettings.AUTO_VIDEO, true).commit();
    album(100000);
    session.canvas.columns = 6;
    session.canvas.setZoom(.16f, 540, 960);
    paint();
    assertTrue(session.canvas.grid());
    assertTrue(players.isEmpty());
    assertFalse(session.video.getViewState().getVisible());
    assertTrue(session.wants.size() <= 128);
    assertTrue(session.rows.size() <= 512);
    session.canvas.setZoom(1, 540, 960);
    paint();
    assertEquals(1, players.size());
  }

  @Test
  public void videosFitVerticallyWithoutMarginCroppingAndImagesKeepTheirOwnGeometry() {
    album(2);
    session.canvas.crop = true;
    session.canvas.mode = PdfReadMode.PAGED;
    paint();
    GalleryCanvas.Cell c = session.canvas.cells.get(0);
    assertEquals(1920, c.content().height(), .1f);
    assertEquals(900f / 2000, c.content().width() / c.content().height(), .001f);
    assertEquals(540, c.content().centerX(), .1f);
    assertEquals(960, c.content().centerY(), .1f);
    assertEquals(PdfMargins.Bounds.FULL, session.canvas.bounds(0));
    row(1, false, 900, 5000);
    session.canvas.go(1);
    paint();
    assertTrue(session.canvas.rowHeight(1) > 1920);
  }

  @Test
  public void doubleTapZoomsVideoAndImagesWhileSingleTapOutsideCenterTogglesControls() {
    album(2);
    paint();
    // Exercise the detector through normal touch delivery.
    doubleTap(540, 960);
    assertTrue(session.video.controlsVisible);
    assertTrue(players.isEmpty());
    assertEquals(1, session.canvas.zoom, .001);
    doubleTap(540, 960);
    assertEquals(2, session.canvas.zoom, .001);
    paint();
    session.video.singleTap(540, 300);
    assertFalse(session.video.controlsVisible);
    session.video.singleTap(540, 300);
    assertTrue(session.video.controlsVisible);
    session.video.singleTap(540, 960);
    assertTrue(players.get(0).playing);
    session.video.singleTap(540, 960);
    assertFalse(players.get(0).playing);
    row(1, false, 1080, 1920);
    session.canvas.go(1);
    paint();
    session.canvas.zoomTo(PageZoom.Mode.WIDTH);
    org.robolectric.shadows.ShadowLooper.idleMainLooper(
        400, java.util.concurrent.TimeUnit.MILLISECONDS);
    paint();
    doubleTap(540, 960);
    assertTrue(session.canvas.zoom > 1);
  }

  public void doubleTap(float x, float y) {
    long t = android.os.SystemClock.uptimeMillis() + 1000;
    int[] actions = {
      MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP
    };
    long[] times = {t, t + 30, t + 90, t + 120};
    for (int i = 0; i < actions.length; i++) {
      MotionEvent e = MotionEvent.obtain(t, times[i], actions[i], x, y, 0);
      session.canvas.touch(e);
      e.recycle();
    }
    org.robolectric.shadows.ShadowLooper.idleMainLooper(
        400, java.util.concurrent.TimeUnit.MILLISECONDS);
  }

  @Test
  public void backgroundReleasesPlayerAndSavesIndependentPositionForEachFile() {
    a.prefs.edit().putBoolean(ImageSettings.AUTO_VIDEO, true).commit();
    album(2);
    paint();
    Fake first = players.get(0);
    first.position = 3210;
    session.canvas.go(1);
    paint();
    first.position = 8765;
    session.savePosition(a.current);
    assertEquals(8765, a.current.videoPosition);
    readerUi.libraryBarrier(a);
    assertEquals(3210, a.store.get("file:///synthetic/0.mp4").videoPosition);
    session.video.active(false);
    assertFalse(first.playing);
    assertEquals(1, first.closes);
    session.video.active(true);
    assertEquals(2, players.size());
    assertEquals(8765, players.get(1).position);
    DocRef restored = DocRef.fromJson(a.current.json());
    assertEquals(8765, restored.videoPosition);
  }

  @Test
  public void resettingVideoProgressStartsAtZeroAndKeepsPauseAndOtherClips() throws Exception {
    album(1);
    paint();
    session.video.togglePlay();
    players.get(0).position = 8765;
    session.video.togglePlay(); // Preserve the explicit pause while resetting only progress.
    a.getLibraryState().getPlayback().put("file:///synthetic/other.mp4",
        new app.reader404.media.PlaybackState(4321, true, false));
    a.savePosition();
    readerUi.libraryBarrier(a);
    ImageReaderSession previous = session;
    a.resetProgress(false);
    long deadline = System.currentTimeMillis() + 8000;
    while (System.currentTimeMillis() < deadline) {
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      if (a.ready && a.readerSession instanceof ImageReaderSession && a.readerSession != previous) break;
      Thread.sleep(10);
    }
    assertTrue(a.ready && a.readerSession instanceof ImageReaderSession && a.readerSession != previous);
    session = (ImageReaderSession) a.readerSession;
    session.active(false);
    session.count = 1;
    row(0, true, 900, 2000);
    sizeViewport();
    session.video.active(true);
    paint();
    assertTrue(session.video.pausedByUser);
    session.video.togglePlay();
    assertEquals(0, players.get(players.size() - 1).position);
    assertEquals(0, a.current.videoPosition);
    assertEquals(4321, a.getLibraryState().getPlayback().get("file:///synthetic/other.mp4").getPosition());
  }

  private void savedNextClip() {
    DocRef saved = new DocRef("file:///synthetic/1.mp4");
    saved.name = "1.mp4";
    saved.mime = "video/mp4";
    saved.videoPosition = 1000;
    a.store.save(saved);
  }

  private void finishPositionLookup() {
    readerUi.libraryBarrier(a);
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
    readerUi.libraryBarrier(a);
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
  }

  @Test
  public void delayedPositionRestoreCannotUndoAnExplicitVideoBookmark() {
    album(2);
    paint();
    savedNextClip();
    synchronized (a.store) {
      session.canvas.go(1);
      paint();
      DocRef target = a.current.copy();
      target.videoPosition = 8000;
      assertTrue(session.openBookmark(new app.reader404.library.ReadingBookmark(
          "bookmark", target, "At eight seconds", "", "media", false, 0, 0, 0)));
      assertEquals(8000, a.current.videoPosition);
    }
    finishPositionLookup();
    assertEquals(8000, a.current.videoPosition);
    paint(); // Apply the bookmark's restored canvas geometry before tapping Play.
    session.video.togglePlay();
    assertEquals(8000, players.get(players.size() - 1).position);
  }

  @Test
  public void delayedPositionRestoreCannotUndoAnExplicitSeek() {
    a.prefs.edit().putBoolean(ImageSettings.AUTO_VIDEO, true).commit();
    album(2);
    paint();
    savedNextClip();
    synchronized (a.store) {
      session.canvas.go(1);
      paint();
      session.video.seek(.4f);
      session.video.seekFinished();
      assertEquals(8000, a.current.videoPosition);
    }
    finishPositionLookup();
    assertEquals(8000, a.current.videoPosition);
    assertEquals(8000, players.get(players.size() - 1).position);
  }

  @Test
  public void playerFailureKeepsGalleryUsableAndDoesNotRetryOnEveryFrame() {
    a.prefs.edit().putBoolean(ImageSettings.AUTO_VIDEO, true).commit();
    album(2);
    paint();
    Fake f = players.get(0);
    f.events.failed();
    for (int i = 0; i < 10; i++) paint();
    assertEquals(1, f.loads);
    assertFalse(f.playing);
    assertFalse(session.video.getViewState().getFailure().isEmpty());
    session.video.togglePlay();
    assertEquals(2, f.loads);
    assertTrue(f.playing);
    f.events.interrupted();
    paint();
    assertFalse(f.playing);
  }

  @Test
  public void endOfClipStaysStoppedAndPlayRestartsFromBeginning() {
    a.prefs.edit().putBoolean(ImageSettings.AUTO_VIDEO, true).commit();
    album(2);
    paint();
    Fake f = players.get(0);
    f.position = f.duration;
    f.playing = false;
    f.ended = true;
    f.events.changed();
    paint();
    assertFalse(session.video.commandedPlay);
    session.video.motionStarted();
    session.video.motionEnded();
    assertFalse(f.playing);
    session.video.togglePlay();
    assertTrue(f.playing);
    assertEquals(0, f.position);
  }

  @Test
  public void completingFolderIndexPreservesManuallyPlayingClipWhenItsOrdinalChanges()
      throws Exception {
    java.io.File directory =
        java.nio.file.Files.createTempDirectory(a.getFilesDir().toPath(), "video-index-").toFile();
    java.io.File clip = new java.io.File(directory, "2.mp4");
    java.nio.file.Files.write(clip.toPath(), new byte[] {0});
    java.nio.file.Files.write(new java.io.File(directory, "1.jpg").toPath(), new byte[] {0});
    java.util.concurrent.CountDownLatch publish = new java.util.concurrent.CountDownLatch(1);
    a.storage =
        new StorageAccess(a) {
          @Override
          public void stream(
              String tree, String path, android.os.CancellationSignal signal, Visitor visitor)
              throws java.io.IOException {
            try {
              if (!publish.await(10, java.util.concurrent.TimeUnit.SECONDS))
                throw new java.io.IOException("Timed out");
            } catch (InterruptedException e) {
              throw new java.io.InterruptedIOException();
            }
            super.stream(tree, path, signal, visitor);
          }
        };
    try {
      DocRef ref = new DocRef(android.net.Uri.fromFile(clip).toString());
      ref.name = clip.getName();
      ref.mime = "video/mp4";
      ref.tree = android.net.Uri.fromFile(directory).toString();
      ref.path = clip.getName();
      a.current = ref;
      session = new ImageReaderSession(a, ref);
      a.readerSession = session;
      a.ready = true;
      session.active(false);
      session.photos.put(
          ref.uri,
          new ImageReaderSession.Photo(
              new ImageCodec.Metadata(900, 1600, 1, false, "video"),
              PdfMargins.Bounds.FULL,
              "",
              20000));
      session.canvas.resize(1080, 1920);
      session.video.active(true);
      paint();
      session.video.togglePlay();
      Fake f = players.get(0);
      f.position = 8000;
      assertTrue(f.playing);
      assertEquals(0, session.canvas.currentPage());
      publish.countDown();
      long until = System.currentTimeMillis() + 7000;
      while (session.index == null && System.currentTimeMillis() < until) {
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        Thread.sleep(10);
      }
      assertNotNull(session.index);
      paint();
      assertEquals(1, session.canvas.currentPage());
      assertEquals(ref.uri, session.video.uri);
      assertTrue(f.playing);
      assertEquals(1, f.loads);
      assertEquals(8000, f.position);
    } finally {
      publish.countDown();
    }
  }

  @Test
  public void disablingAnimationsDoesNotPauseManuallyStartedVideo() {
    album(1);
    paint();
    session.video.togglePlay();
    a.prefs.edit().putBoolean(ImageSettings.AUTO_ANIMATION, false).commit();
    session.settingsChanged();
    paint();
    assertTrue(players.get(0).playing);
    assertFalse(session.animationsEnabled);
  }

  @Test
  public void seekingResumesOnlyPreviouslyPlayingVideoAndMuteIsPersistent() {
    album(1);
    paint();
    session.video.togglePlay();
    Fake f = players.get(0);
    assertTrue(session.video.canSeek());
    session.video.seek(session.video.getViewState().getProgress());
    assertFalse(f.playing);
    session.video.seek(.5f);
    assertEquals(10000, f.position);
    session.video.seekFinished();
    assertTrue(f.playing);
    session.video.togglePlay();
    session.video.seek(session.video.getViewState().getProgress());
    session.video.seek(.25f);
    session.video.seekFinished();
    assertFalse(f.playing);
    assertEquals(5000, f.position);
    session.video.toggleMute();
    assertTrue(f.muted);
    assertTrue(a.prefs.getBoolean("media_muted", false));
    f.seekable = false;
    f.events.changed();
    assertFalse(session.video.canSeek());
  }

  @Test
  public void seekAfterTheEndKeepsChosenPositionWhenPlayIsPressed() {
    a.prefs.edit().putBoolean(ImageSettings.AUTO_VIDEO, true).commit();
    album(1);
    paint();
    Fake f = players.get(0);
    f.position = f.duration;
    f.ended = true;
    f.playing = false;
    f.events.changed();
    session.video.seek(session.video.getViewState().getProgress());
    session.video.seek(.5f);
    session.video.seekFinished();
    paint();
    assertFalse(f.playing);
    session.video.togglePlay();
    assertTrue(f.playing);
    assertEquals(10000, f.position);
  }

  @Test
  public void autoplaySwitchesAreIndependentAndThumbnailFailureDoesNotBlockPlayback() {
    album(1);
    paint();
    assertFalse(session.missing());
    a.prefs
        .edit()
        .putBoolean(ImageSettings.AUTO_VIDEO, true)
        .putBoolean(ImageSettings.AUTO_ANIMATION, false)
        .commit();
    session.settingsChanged();
    paint();
    assertTrue(players.get(0).playing);
    assertFalse(session.animationsEnabled);
    a.prefs
        .edit()
        .putBoolean(ImageSettings.AUTO_VIDEO, false)
        .putBoolean(ImageSettings.AUTO_ANIMATION, true)
        .commit();
    session.settingsChanged();
    paint();
    assertFalse(players.get(0).playing);
    assertTrue(session.animationsEnabled);
  }

  @Test
  public void largeVideoZoomKeepsGpuSurfaceBoundedAndPlayButtonInVisibleArea() {
    album(1);
    paint();
    session.canvas.zoomTo(PageZoom.Mode.WIDTH_4);
    org.robolectric.shadows.ShadowLooper.idleMainLooper(
        500, java.util.concurrent.TimeUnit.MILLISECONDS);
    paint();
    var surface = session.video.getViewState();
    assertTrue(surface.getRenderWidth() <= 4096);
    assertTrue(surface.getRenderHeight() <= 4096);
    assertTrue(
        (long) surface.getRenderWidth() * surface.getRenderHeight() <= 4L * 1024 * 1024 + 4096);
    session.video.singleTap(540, 960);
    assertTrue(players.get(0).playing);
  }

  public void finish(Fake player) {
    player.position = player.duration;
    player.playing = false;
    player.ended = true;
    player.events.changed();
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
  }

  public void playbackAlbum() throws Exception {
    album(4);
    session.foreground = true;
    session.canvas.resize(180, 320);
    session.animationsEnabled = false;
    session.index = DirectoryIndex.build(a, "file:///playback", "",
        new android.os.CancellationSignal(), n -> {}, (signal, visitor) -> {
          for (int i = 3; i >= 0; i--) {
            String suffix = i == 0 || i == 3 ? ".mp4" : i == 1 ? ".jpg" : ".gif";
            visitor.entry(new StorageAccess.Entry(i + suffix,
                suffix.equals(".mp4") ? "video/mp4" : suffix.equals(".gif") ? "image/gif" : "image/jpeg",
                android.net.Uri.parse("file:///synthetic/" + i + suffix), false));
          }
        });
    for (int i = 1; i <= 2; i++) {
      String uri = "file:///synthetic/" + i + (i == 1 ? ".jpg" : ".gif");
      session.rows.put(i, session.index.image(i));
      session.photos.put(uri, new ImageReaderSession.Photo(
          new ImageCodec.Metadata(900, 2000, 1, i == 2, i == 2 ? "gif" : "jpg"),
          PdfMargins.Bounds.FULL, "synthetic", 0));
      session.revisions.put(uri, 0);
    }
    paint();
    session.video.togglePlay();
  }

  public void awaitPage(int page) throws Exception {
    long until = System.currentTimeMillis() + 7000;
    while (session.canvas.currentPage() != page && System.currentTimeMillis() < until) {
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      Thread.sleep(10);
    }
    assertEquals(page, session.canvas.currentPage());
    paint();
    org.robolectric.shadows.ShadowLooper.idleMainLooper(400, java.util.concurrent.TimeUnit.MILLISECONDS);
    paint();
  }

  @Test
  public void repeatSeeksTheSamePlayerAndManualPauseStopsTheChain() {
    a.prefs.edit().putBoolean(ImageSettings.LOOP, true).commit();
    album(2);
    session.foreground = true;
    paint();
    session.video.togglePlay();
    Fake player = players.get(0);
    finish(player);
    assertEquals(0, session.canvas.currentPage());
    assertTrue(player.playing);
    assertEquals(0, player.position);
    assertEquals(1, player.loads);
    session.video.togglePlay();
    org.robolectric.shadows.ShadowLooper.idleMainLooper(30, java.util.concurrent.TimeUnit.SECONDS);
    assertFalse(player.playing);
    assertFalse(session.getPlayback().getRunning());
  }

  @Test
  public void continueShowsStillAndAnimatedImagesForIndependentTimesThenPlaysTheNextVideo()
      throws Exception {
    a.prefs.edit().putBoolean(ImageSettings.CONTINUE, true)
        .putInt(ImageSettings.ANIMATION_TIME, 2000).commit();
    playbackAlbum();
    Fake player = players.get(0);
    finish(player);
    awaitPage(1);
    assertFalse(player.playing);
    org.robolectric.shadows.ShadowLooper.idleMainLooper(999, java.util.concurrent.TimeUnit.MILLISECONDS);
    assertEquals(1, session.canvas.currentPage());
    org.robolectric.shadows.ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.MILLISECONDS);
    awaitPage(2);
    org.robolectric.shadows.ShadowLooper.idleMainLooper(1999, java.util.concurrent.TimeUnit.MILLISECONDS);
    assertEquals(2, session.canvas.currentPage());
    org.robolectric.shadows.ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.MILLISECONDS);
    awaitPage(3);
    assertTrue(player.playing);
    assertEquals("file:///synthetic/3.mp4", player.uri);
    assertEquals(0, player.position);
    assertEquals(1, players.size());
    assertFalse(a.prefs.getBoolean(ImageSettings.AUTO_VIDEO, false));
    GalleryCanvas.Cell cell = session.canvas.cells.stream().filter(c -> c.page() == 3).findFirst().orElseThrow();
    assertEquals(160, cell.content().centerY(), 1);
    finish(player);
    // Reaching the end is confirmed by an asynchronous disk-index lookup.
    long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(7);
    while (session.getPlayback().getRunning() && System.nanoTime() < until) {
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      Thread.sleep(10);
    }
    paint();
    assertFalse(player.playing);
    assertFalse(session.getPlayback().getRunning());
    assertEquals(3, session.canvas.currentPage());
    a.prefs.edit().putBoolean(ImageSettings.LOOP, true).commit();
    session.video.togglePlay();
    finish(player);
    awaitPage(0);
    assertTrue(player.playing);
    assertEquals("file:///synthetic/0.mp4", player.uri);
  }

  @Test
  public void touchingAnIntermediateImageOrLeavingTheReaderCancelsItsDeadline() throws Exception {
    a.prefs.edit().putBoolean(ImageSettings.CONTINUE, true).commit();
    playbackAlbum();
    finish(players.get(0));
    awaitPage(1);
    long time = android.os.SystemClock.uptimeMillis();
    for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
      MotionEvent event = MotionEvent.obtain(time, time + 10, action, 20, 20, 0);
      session.canvas.touch(event);
      event.recycle();
    }
    org.robolectric.shadows.ShadowLooper.idleMainLooper(5, java.util.concurrent.TimeUnit.SECONDS);
    assertEquals(1, session.canvas.currentPage());
    assertFalse(session.getPlayback().getRunning());
    session.go(0);
    paint();
    session.video.togglePlay();
    finish(players.get(0));
    awaitPage(1);
    session.active(false);
    org.robolectric.shadows.ShadowLooper.idleMainLooper(5, java.util.concurrent.TimeUnit.SECONDS);
    assertEquals(1, session.canvas.currentPage());
    assertFalse(session.getPlayback().getRunning());
    assertFalse(players.get(0).playing);
  }
}
