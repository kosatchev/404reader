package app.reader404.ui;

import app.reader404.BookReaderSession;
import app.reader404.CodeLayout;
import app.reader404.Glyph;
import app.reader404.MainActivity;
import app.reader404.R;
import app.reader404.formats.EbookTest;
import app.reader404.library.BookmarkStore;
import app.reader404.reader.ReadingSwipe;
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
  }

  public void finish() {
    reader.view.getWebViewClient().onPageFinished(reader.view, reader.view.getUrl());
  }

  @After
  public void stop() {
    controller.pause().stop().destroy();
  }

  public View headerArrow(String direction) {
    return a.header.findViewWithTag("document-" + direction);
  }

  @Test
  public void headerHistoryStopsAtBothDocumentBoundsEvenWithOtherFilesInTheAppRoute() {
    a.navigation.entries.add(0, new DocRef("file:///earlier.pdf"));
    a.navigation.index++;
    a.navigation.entries.add(new DocRef("file:///later.pdf"));
    String id = a.current.id();
    a.updateHeader();
    assertFalse(headerArrow("back").isEnabled());
    assertFalse(headerArrow("forward").isEnabled());
    int epoch = a.loadEpoch;
    a.moveInDocument(-1);
    a.moveInDocument(1);
    assertEquals(epoch, a.loadEpoch);
    assertEquals(id, a.current.id());
    reader.step(1);
    idle();
    finish();
    assertTrue(headerArrow("back").isEnabled());
    headerArrow("back").performClick();
    finish();
    assertEquals(0, reader.navIndex);
    assertFalse(headerArrow("back").isEnabled());
    assertTrue(headerArrow("forward").isEnabled());
    headerArrow("forward").performClick();
    finish();
    assertEquals(1, reader.navIndex);
    assertFalse(headerArrow("forward").isEnabled());
    a.moveInDocument(1);
    assertSame(reader, a.readerSession);
    assertEquals(id, a.current.id());
    assertEquals(epoch, a.loadEpoch);
  }

  @Test
  public void bookmarkModeOnlyChangesTheLowerArrowsAndSwipes() {
    String first = a.current.chmPath;
    reader.step(1);
    idle();
    finish();
    a.bookmarks.mode(true);
    assertTrue(a.store.places.list(a.current).isEmpty());
    assertTrue(headerArrow("back").isEnabled());
    assertEquals(a.s(R.string.document_back), headerArrow("back").getContentDescription());
    headerArrow("back").performClick();
    finish();
    assertEquals(first, a.current.chmPath);
    assertTrue(a.bookmarks.mode());
    assertFalse(headerArrow("back").isEnabled());
    assertTrue(headerArrow("forward").isEnabled());
  }

  @Test
  public void headerHistoryIgnoresClicksDuringChapterLoading() {
    reader.step(1);
    idle();
    assertFalse(a.ready);
    int index = reader.navIndex;
    a.moveInDocument(-1);
    assertEquals(index, reader.navIndex);
    finish();
    assertTrue(headerArrow("back").isEnabled());
  }

  @Test
  public void fullScreenHidesAllToolbarsAndBackExitsWithoutNavigating() {
    String chapter = a.current.chmPath;
    int route = reader.navIndex;
    a.display.set(true);
    assertTrue(a.display.active());
    assertEquals(View.GONE, a.header.getVisibility());
    assertEquals(View.GONE, a.bottom.getVisibility());
    assertEquals(View.GONE, reader.toolbar.getVisibility());
    assertEquals(View.VISIBLE, a.display.exit.getVisibility());
    assertTrue(
        (a.getWindow().getDecorView().getSystemUiVisibility() & View.SYSTEM_UI_FLAG_FULLSCREEN)
            != 0);
    a.onBackPressed();
    assertFalse(a.display.active());
    assertEquals(chapter, a.current.chmPath);
    assertEquals(route, reader.navIndex);
    assertEquals(View.VISIBLE, reader.toolbar.getVisibility());
  }

  @Test
  public void fullScreenFabCanBeDisabledAndHintDisappears() {
    a.display.set(true);
    var menu = reader.tools(reader.root);
    menu.getMenu().performIdentifierAction(R.string.fullscreen_exit_button, 0);
    assertEquals(View.GONE, a.display.exit.getVisibility());
    a.display.hint("Chapter Two");
    assertEquals("Chapter Two", a.display.caption.getText().toString());
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(1900));
    assertEquals(View.GONE, a.display.caption.getVisibility());
    a.onBackPressed();
    assertFalse(a.display.active());
  }

  @Test
  public void documentTabAndHeaderClearlyShowReadingAndPickerMovedToMenu() {
    assertEquals(a.s(R.string.home), a.bottom.getChildAt(0).getContentDescription());
    assertEquals(
        "file",
        ((Glyph)
                ((android.widget.FrameLayout)
                        ((android.widget.LinearLayout) a.bottom.getChildAt(0)).getChildAt(0))
                    .getChildAt(0))
            .kind);
    for (int i = 0; i < a.header.getChildCount(); i++)
      if (a.header.getChildAt(i) instanceof Glyph glyph) assertNotEquals("open", glyph.kind);
    a.menu(a.header);
    var menu = org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu().getMenu();
    assertNotNull(menu.findItem(12));
    assertNull(menu.findItem(R.string.reset_all_progress));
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
  public void horizontalSwipeHonorsNestedPanAndTurnsOnlyWithSufficientDistance() {
    int[] turns = {0};
    ReadingSwipe swipe = new ReadingSwipe(reader.view, turnsValue -> turns[0] += turnsValue);
    long t = android.os.SystemClock.uptimeMillis();
    float d = a.getResources().getDisplayMetrics().density;
    MotionEvent down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 200 * d, 100 * d, 0);
    swipe.touch(down);
    down.recycle();
    var callback = Shadows.shadowOf(reader.view).getLastEvaluatedJavascriptCallback();
    callback.onReceiveValue("true");
    MotionEvent up = MotionEvent.obtain(t, t + 180, MotionEvent.ACTION_UP, 40 * d, 110 * d, 0);
    swipe.touch(up);
    up.recycle();
    assertEquals(0, turns[0]);
    down = MotionEvent.obtain(t + 800, t + 800, MotionEvent.ACTION_DOWN, 200 * d, 100 * d, 0);
    swipe.touch(down);
    down.recycle();
    Shadows.shadowOf(reader.view).getLastEvaluatedJavascriptCallback().onReceiveValue("false");
    up = MotionEvent.obtain(t + 800, t + 980, MotionEvent.ACTION_UP, 40 * d, 110 * d, 0);
    swipe.touch(up);
    up.recycle();
    assertEquals(1, turns[0]);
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
