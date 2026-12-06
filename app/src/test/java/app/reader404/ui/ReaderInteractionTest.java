package app.reader404.ui;

import app.reader404.MainActivity;
import app.reader404.R;
import app.reader404.formats.BookContent;
import app.reader404.formats.EbookTest;
import app.reader404.library.BookmarkStore;
import app.reader404.reader.ReadingHintOptions;
import app.reader404.storage.DocRef;

import static org.junit.Assert.*;

import android.app.*;
import android.net.Uri;
import android.view.*;
import android.webkit.*;
import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 29,
    shadows = {
      ActivityTest.Workers.class,
      ChmActivityTest.ScaledWeb.class,
      ReaderInteractionTest.Prompt.class
    })
public class ReaderInteractionTest {
  @org.junit.Rule public final ReaderUiRule readerUi = new ReaderUiRule();

  @Implements(JsPromptResult.class)
  public static class Prompt {
    public String value;

    @Implementation
    protected void confirm(String value) {
      this.value = value;
    }
  }

  public org.robolectric.android.controller.ActivityController<MainActivity> controller;
  public MainActivity a;
  public BookReaderSession reader;

  @Before
  public void start() throws Exception {
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    a = controller.get();
    File target = new File(a.getFilesDir(), "reader.fb2");
    Files.copy(
        EbookTest.fixture("reader.fb2").toPath(),
        target.toPath(),
        StandardCopyOption.REPLACE_EXISTING);
    a.openUri(Uri.fromFile(target), "application/x-fictionbook+xml");
    await(() -> a.readerSession instanceof BookReaderSession);
    reader = (BookReaderSession) a.readerSession;
    finish();
  }

  public void await(java.util.function.BooleanSupplier yes) throws Exception {
    long end = System.currentTimeMillis() + 9000;
    while (System.currentTimeMillis() < end) {
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      if (yes.getAsBoolean()) return;
      Thread.sleep(10);
    }
    fail("Timed out");
  }

  public void idle() {
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
    readerUi.awaitChapter(reader);
  }

  @Test
  public void fullscreenConsumesLongPressButOrdinaryReadingKeepsTextSelection() {
    assertFalse(ActivityTest.consumesLongClick(reader.view));
    a.display.set(true);
    assertTrue(ActivityTest.consumesLongClick(reader.view));
    assertFalse(a.getWorkspace().getValue().getSourceVisible());
    a.display.set(false);
    assertFalse(ActivityTest.consumesLongClick(reader.view));
  }

  public void finish() {
    reader.view.getWebViewClient().onPageFinished(reader.view, reader.view.getUrl());
  }

  @After
  public void stop() {
    controller.pause().stop().destroy();
  }

  @Test
  public void directNavigationCancelsAPendingChapterPositionLookup() throws Exception {
    String second = reader.book.chapters.get(1);
    reader.open(new BookContent.Target(second, ""), "");
    DocRef target = a.current.copy();
    target.chmPath = second;
    target.fragment = "explicit-anchor";
    reader.load(target, true, false, "");
    assertFalse(reader.chapterPending);
    finish();
    idle();
    assertEquals(second, a.current.chmPath);
    assertEquals("explicit-anchor", a.current.fragment);
    assertTrue(a.canMoveInDocument(-1));
  }

  @Test
  public void headerHistoryStopsAtBothDocumentBoundsEvenWithOtherFilesInTheAppRoute() {
    a.getNavigation().entries.add(0, new DocRef("file:///earlier.pdf"));
    a.getNavigation().index++;
    a.getNavigation().entries.add(new DocRef("file:///later.pdf"));
    String id = a.current.id();
    a.updateHeader();
    assertFalse(a.canMoveInDocument(-1));
    assertFalse(a.canMoveInDocument(1));
    int epoch = a.loadEpoch;
    a.moveInDocument(-1);
    a.moveInDocument(1);
    assertEquals(epoch, a.loadEpoch);
    assertEquals(id, a.current.id());
    reader.open(new BookContent.Target(reader.book.chapters.get(1), ""), "");
    idle();
    finish();
    assertTrue(a.canMoveInDocument(-1));
    a.moveInDocument(-1);
    finish();
    assertEquals(0, reader.getNavIndex());
    assertFalse(a.canMoveInDocument(-1));
    assertTrue(a.canMoveInDocument(1));
    a.moveInDocument(1);
    finish();
    assertEquals(1, reader.getNavIndex());
    assertFalse(a.canMoveInDocument(1));
    a.moveInDocument(1);
    assertSame(reader, a.readerSession);
    assertEquals(id, a.current.id());
    assertEquals(epoch, a.loadEpoch);
  }

  @Test
  public void bookmarkModeOnlyChangesTheLowerArrows() {
    String first = a.current.chmPath;
    reader.open(new BookContent.Target(reader.book.chapters.get(1), ""), "");
    idle();
    finish();
    a.bookmarks.mode(true);
    assertTrue(a.store.places.list(a.current).isEmpty());
    assertTrue(a.canMoveInDocument(-1));
    a.moveInDocument(-1);
    finish();
    assertEquals(first, a.current.chmPath);
    assertTrue(a.bookmarks.mode());
    assertFalse(a.canMoveInDocument(-1));
    assertTrue(a.canMoveInDocument(1));
  }

  @Test
  public void headerHistoryIgnoresClicksDuringChapterLoading() {
    reader.open(new BookContent.Target(reader.book.chapters.get(1), ""), "");
    idle();
    assertFalse(a.ready);
    int index = reader.getNavIndex();
    a.moveInDocument(-1);
    assertEquals(index, reader.getNavIndex());
    finish();
    assertTrue(a.canMoveInDocument(-1));
  }

  @Test
  public void ordinaryChapterTurnsDoNotCreateJumpHistory() {
    reader.step(1);
    idle();
    finish();
    assertEquals(reader.book.chapters.get(1), a.current.chmPath);
    assertFalse(a.canMoveInDocument(-1));
    assertFalse(a.canMoveInDocument(1));
    reader.step(-1);
    idle();
    finish();
    assertEquals(reader.book.chapters.get(0), a.current.chmPath);
    assertFalse(a.canMoveInDocument(-1));
  }

  @Test
  public void systemBackReturnsToTheOriginWithoutReplayingEitherHistory() {
    reader.open(new BookContent.Target(reader.book.chapters.get(1), ""), "");
    idle();
    finish();
    a.getNavigation().entries.add(0, new DocRef("file:///earlier.pdf"));
    a.getNavigation().index++;
    a.returnScreen = "history";
    String chapter = a.current.chmPath;
    String id = a.current.id();
    int route = reader.getNavIndex();
    assertTrue(a.canMoveInDocument(-1));
    a.getOnBackPressedDispatcher().onBackPressed();
    assertEquals("history", a.screen);
    assertEquals(id, a.current.id());
    assertEquals(chapter, a.current.chmPath);
    assertEquals(route, reader.getNavIndex());
    assertEquals("", a.returnScreen);
    a.getOnBackPressedDispatcher().onBackPressed();
    assertTrue(a.isFinishing());
  }

  @Test
  public void fullScreenHidesAllToolbarsAndBackExitsWithoutNavigating() {
    String chapter = a.current.chmPath;
    int route = reader.getNavIndex();
    a.display.set(true);
    assertTrue(a.display.active());
    assertFalse(a.getWorkspace().getValue().getShowChrome());
    assertFalse(reader.getFooter().getVisible());
    assertTrue(a.display.overlayState().getShowExit());
    assertTrue(
        (a.getWindow().getDecorView().getSystemUiVisibility() & View.SYSTEM_UI_FLAG_FULLSCREEN)
            != 0);
    a.getOnBackPressedDispatcher().onBackPressed();
    assertFalse(a.display.active());
    assertEquals(chapter, a.current.chmPath);
    assertEquals(route, reader.getNavIndex());
    assertTrue(reader.getFooter().getVisible());
  }

  @Test
  public void fullScreenFabCanBeDisabledAndHintDisappears() {
    a.prefs.edit().putBoolean(ReadingHintOptions.ENABLED, true)
        .putString(ReadingHintOptions.FIELDS, "chapter").putInt(ReadingHintOptions.DURATION, 750).apply();
    a.display.set(true);
    assertNotNull(ReaderToolEntry.find(reader.tools(), R.string.fullscreen_exit_button));
    a.setBooleanPreference(ReaderDisplay.EXIT_FAB, false, false);
    a.display.refresh();
    assertFalse(a.display.overlayState().getShowExit());
    a.display.hint();
    assertEquals(reader.book.label(a.current.chmPath), a.display.overlayState().getCaption());
    assertTrue(a.display.overlayState().getCaptionVisible());
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(800));
    assertFalse(a.display.overlayState().getCaptionVisible());
    a.getOnBackPressedDispatcher().onBackPressed();
    assertFalse(a.display.active());
  }

  @Test
  public void positionHintIsOffByDefaultAndDisablingItKeepsDocumentProgress() {
    a.display.set(true);
    a.display.hint();
    assertFalse(a.display.overlayState().getCaptionVisible());
    assertNotNull(a.display.overlayState().getProgress());
    a.prefs.edit().putBoolean(ReadingHintOptions.ENABLED, true)
        .putString(ReadingHintOptions.FIELDS, "file").apply();
    a.display.hint();
    assertTrue(a.display.overlayState().getCaptionVisible());
    assertEquals(a.current.name, a.display.overlayState().getCaption());
    a.prefs.edit().putBoolean(ReadingHintOptions.ENABLED, false).apply();
    a.display.refresh();
    assertFalse(a.display.overlayState().getCaptionVisible());
    assertNotNull(a.display.overlayState().getProgress());
  }

  @Test
  public void positionHintUsesTheActualChapterInsteadOfBookmarkNavigationText() {
    a.prefs.edit().putBoolean(ReadingHintOptions.ENABLED, true)
        .putString(ReadingHintOptions.FIELDS, "chapter").apply();
    a.bookmarks.mode(true);
    a.display.set(true);
    a.display.hint();
    assertTrue(a.display.overlayState().getCaptionVisible());
    assertEquals(reader.book.label(a.current.chmPath), a.display.overlayState().getCaption());
    assertNotEquals(reader.getFooter().getTitle(), a.display.overlayState().getCaption());
  }

  @Test
  public void documentTabAndHeaderClearlyShowReadingAndPickerMovedToMenu() {
    var menu = a.tools();
    assertNotNull(ReaderToolEntry.find(menu, 12));
    assertNull(ReaderToolEntry.find(menu, R.string.reset_all_progress));
  }

  @Test
  public void swipingBetweenChaptersRestoresEachStoredParagraph() {
    assertTrue(reader.book.chapters.size() > 1);
    String first = a.current.chmPath;
    reader.view.scrollTo(0, 360);
    a.current.bookAnchor = "3";
    a.current.bookOffset = .4f;
    reader.step(1);
    idle();
    reader.view.scrollTo(0, 0);
    finish();
    String second = a.current.chmPath;
    assertNotEquals(first, second);
    reader.view.scrollTo(0, 800);
    a.current.bookAnchor = "9";
    reader.step(-1);
    idle();
    assertEquals(first, a.current.chmPath);
    assertEquals("3", a.current.bookAnchor);
    assertEquals(.4f, a.current.bookOffset, 0);
    assertTrue(reader.restorePosition);
    assertEquals("9", a.store.chapter(a.current, second).bookAnchor);
  }

  @Test
  public void resetDoesNotGetUndoneByOldReaderCallbacks() throws Exception {
    reader.view.scrollTo(0, 360);
    a.current.bookAnchor = "3";
    a.store.places.add(a.current, "Place", "", BookmarkStore.kind(a.current), false, 0, -1);
    a.savePosition();
    BookReaderSession old = reader;
    a.resetProgress(false);
    await(() -> a.readerSession instanceof BookReaderSession && a.readerSession != old);
    reader = (BookReaderSession) a.readerSession;
    finish();
    idle();
    assertEquals("", a.current.bookAnchor);
    assertEquals(reader.book.home, a.current.chmPath);
    assertTrue(a.store.places.contains(a.current));
    assertEquals(0, a.store.get(a.current.id()).bookProgress, 0);
  }

  @Test
  public void continuousTextDoesNotNavigateChaptersByHorizontalSwipe() {
    assertFalse(reader.getTextPages().getActive());
    String chapter = a.current.chmPath;
    reader.getTextPages().turn(1);
    assertEquals(chapter, a.current.chmPath);
  }

  @Test
  public void codeWrapRespectsDisabledSystemAnimations() throws Exception {
    var scale =
        android.animation.ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
    scale.setAccessible(true);
    try {
      scale.invoke(null, 0f);
      reader.view.layout(0, 0, 1080, 2000);
      WrapTransition.evaluate(reader.view, CodeLayout.TOGGLE, null);
      assertEquals(CodeLayout.TOGGLE, Shadows.shadowOf(reader.view).getLastEvaluatedJavascript());
      assertFalse(WrapTransition.active.containsKey(reader.view));
    } finally {
      scale.invoke(null, 1f);
    }
  }

  @Test
  public void codeWrapCapturesOnlyBoundedViewportAndReleasesOnCancel() throws Exception {
    var scale =
        android.animation.ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
    scale.setAccessible(true);
    scale.invoke(null, 1f);
    WebView captured =
        new WebView(a) {
          @Override
          public void draw(android.graphics.Canvas canvas) {
            canvas.drawColor(android.graphics.Color.WHITE);
          }
        };
    try {
      // ShadowWebView does not delegate layout to its platform provider.
      org.robolectric.util.ReflectionHelpers.setField(captured, "mRight", 1080);
      org.robolectric.util.ReflectionHelpers.setField(captured, "mBottom", 2400);
      WrapTransition.evaluate(captured, CodeLayout.TOGGLE, null);
      var transition = WrapTransition.active.get(captured);
      assertNotNull(transition);
      assertTrue(
          (long) transition.bitmap.getWidth() * transition.bitmap.getHeight()
              <= WrapTransition.MAX_PIXELS);
      WrapTransition.cancel(captured);
      assertNull(transition.cover);
      assertNull(transition.bitmap);
      assertFalse(WrapTransition.active.containsKey(captured));
    } finally {
      WrapTransition.cancel(captured);
      captured.destroy();
    }
  }
}
