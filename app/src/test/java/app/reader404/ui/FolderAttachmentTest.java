package app.reader404.ui;

import static org.junit.Assert.*;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Looper;
import androidx.activity.result.ActivityResult;
import app.reader404.MainActivity;
import app.reader404.R;
import app.reader404.reader.ReaderPosition;
import java.time.Duration;
import app.reader404.storage.FolderGrant;
import java.io.File;
import java.nio.file.Files;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import kotlin.Pair;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

/** Actual picker callback/retained folder command/UI delivery; only URI resolution is delayed. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, qualifiers = "en", shadows = {ActivityTest.Workers.class, FolderAttachmentTest.CaptureWeb.class})
public class FolderAttachmentTest {
  /** Model the DOM capture at the browser boundary before the navigation timeout. */
  @org.robolectric.annotation.Implements(android.webkit.WebView.class)
  public static class CaptureWeb extends ChmActivityTest.ScaledWeb {
    String position;
    @org.robolectric.annotation.Implementation
    @Override public void evaluateJavascript(String script, android.webkit.ValueCallback<String> callback) {
      super.evaluateJavascript(script, callback);
      if (position != null && ReaderPosition.CAPTURE.equals(script) && callback != null)
        callback.onReceiveValue(position);
    }
  }

  @Rule public final ReaderUiRule readerUi = new ReaderUiRule();
  private org.robolectric.android.controller.ActivityController<MainActivity> controller;
  private MainActivity app;
  private FolderGrant grant;
  private final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
  private File input;

  @Before public void start() throws Exception {
    controller = Robolectric.buildActivity(MainActivity.class).setup(); app = controller.get();
    app.prefs.edit().putBoolean("book_paged", false).putBoolean("book_scroll", false).apply();
    input = new File(app.getFilesDir(), "reading.html");
    Files.writeString(input.toPath(), "<!doctype html><meta charset='utf-8'><link rel='stylesheet' href='style.css'>" +
        "<p>Reading position and folder attachment.</p>".repeat(100));
    Files.writeString(new File(app.getFilesDir(), "style.css").toPath(), "p { margin: 40px 0; }");
    app.openUri(Uri.fromFile(input), "text/html");
    await(() -> app.page != null && app.readerSession instanceof WebReaderSession);
    finishHtml();

    // Bind the ordinary lifecycle collector to the same production command with its test resolver.
    controller.pause().stop();
    FolderGrant previous = app.getLibraryState().getFolderGrant();
    previous.close();
    kotlinx.coroutines.BuildersKt.<kotlin.Unit>runBlocking(kotlin.coroutines.EmptyCoroutineContext.INSTANCE,
        (scope, continuation) -> previous.awaitClosed(continuation));
    grant = new FolderGrant(app.storage, app.getLibraryState().getLibrary(), (uri, document) -> {
      entered.countDown();
      try { assertTrue(release.await(30, TimeUnit.SECONDS)); }
      catch (InterruptedException error) { throw new AssertionError(error); }
      return new Pair<>("Reader shelf", document == null ? null : document.name);
    });
    ReflectionHelpers.setField(app.getLibraryState(), "folderGrant", grant);
    controller.restart().start().resume();
    assertSame(grant, app.getLibraryState().getFolderGrant());
  }
  @After public void stop() { release.countDown(); controller.pause().stop().destroy(); }
  private void await(BooleanSupplier done) throws Exception {
    long until = System.currentTimeMillis() + 12000;
    while (System.currentTimeMillis() < until) {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      if (done.getAsBoolean()) return;
      Thread.sleep(5);
    }
    fail("Folder attachment did not settle");
  }
  private void attach() throws Exception {
    app.savePosition(); readerUi.libraryBarrier(app);
    app.server.intercept(Uri.parse(app.page.getUrl()).buildUpon().path("/style.css").build());
    await(() -> app.getHintVisible());
    readerUi.choose(app.getString(R.string.open_folder));
    assertTrue(app.attachFolder);
    app.pickedTree(new ActivityResult(Activity.RESULT_OK, new Intent().setData(Uri.fromFile(app.getFilesDir()))));
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    assertTrue(app.ready); assertEquals("home", app.screen);
  }
  private boolean delivered() {
    Set<?> jobs = ReflectionHelpers.getField(grant, "jobs");
    return jobs.isEmpty() && grant.getChanges().getValue() == null;
  }

  private void finishHtml() throws Exception {
    app.page.getWebViewClient().onPageFinished(app.page, app.page.getUrl());
    await(() -> app.ready);
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200));
  }

  @Test public void connectingAFolderWhileReadingMustKeepTheNewerScrollPosition() throws Exception {
    app.savePosition(); assertEquals(0f, app.current.y, 0f);
    attach();
    app.page.scrollTo(0, 700); app.savePosition(); readerUi.libraryBarrier(app);
    assertEquals(700f, app.current.y, 0f);
    assertEquals(700f, app.store.get(app.current.id()).y, 0f);
    var previous = app.page;
    release.countDown();
    await(() -> delivered() && app.page != null && app.page != previous && app.readerSession instanceof WebReaderSession);
    finishHtml(); readerUi.libraryBarrier(app);
    System.out.println("HTML_ATTACH_AFTER_READING before=700 after=" + app.current.y
        + " view=" + app.page.getScrollY() + " saved=" + app.store.get(app.current.id()).y);
    assertEquals("Connecting a folder must not restore the scroll position captured before resolution", 700f, app.current.y, 0f);
    assertEquals(700f, app.store.get(app.current.id()).y, 0f);
  }

  @Test public void connectingAFolderWithoutMovingStillKeepsTheSavedScroll() throws Exception {
    app.page.scrollTo(0, 200); app.savePosition(); readerUi.libraryBarrier(app);
    assertEquals(200f, app.current.y, 0f);
    attach(); var previous = app.page;
    release.countDown();
    await(() -> delivered() && app.page != null && app.page != previous && app.readerSession instanceof WebReaderSession);
    finishHtml(); readerUi.libraryBarrier(app);
    assertEquals(200f, app.current.y, 0f);
    assertEquals(200f, app.store.get(app.current.id()).y, 0f);
    assertEquals(Uri.fromFile(app.getFilesDir()).toString(), app.current.tree);
    assertEquals(input.getName(), app.current.path);
  }

  @Test public void aLateFolderAttachmentMustNotInterruptAnotherArticleOpenedByTheUser() throws Exception {
    attach();
    File second = new File(app.getFilesDir(), "second.html");
    Files.writeString(second.toPath(), "<!doctype html><p>Another article.</p>");
    var previous = app.page;
    app.openUri(Uri.fromFile(second), "text/html");
    await(() -> app.page != null && app.readerSession instanceof WebReaderSession && app.page != previous);
    finishHtml(); String current = app.current.id();
    assertEquals("home", app.screen);
    release.countDown(); await(this::delivered);
    readerUi.libraryBarrier(app);
    assertEquals(current, app.current.id());
    assertEquals(1, app.store.folders().size());
    System.out.println("HTML_ATTACH_AFTER_NEW_ARTICLE current=" + app.current.name + " screen=" + app.screen);
    assertEquals("The accepted folder can be saved without moving the new article to Folders", "home", app.screen);
  }

  @Test public void connectingAMarkdownFolderCapturesTheLiveParagraphBeforeReloading() throws Exception {
    File markdown = new File(app.getFilesDir(), "field-notes.md");
    Files.writeString(markdown.toPath(), "# Field notes\n\n" + "A documented observation.\n\n".repeat(100) + "[Local notes](style.css)\n");
    app.openUri(Uri.fromFile(markdown), "text/markdown");
    await(() -> app.readerSession instanceof BookReaderSession && app.page != null);
    finishHtml();
    BookReaderSession reader = (BookReaderSession) app.readerSession;
    app.current.bookAnchor = "1"; app.current.bookProgress = .1f;
    attach();
    var previous = app.page;
    CaptureWeb browser = (CaptureWeb) Shadows.shadowOf(previous);
    browser.position = org.json.JSONObject.quote(new org.json.JSONObject()
        .put("anchor", "23").put("offset", .25).put("ratio", .7).toString());
    app.main.removeCallbacks(reader.captureRun);
    release.countDown();
    await(() -> delivered() && app.readerSession instanceof BookReaderSession && app.readerSession != reader && app.page != previous);
    finishHtml(); readerUi.libraryBarrier(app);
    assertEquals("23", app.current.bookAnchor);
    assertEquals(.25f, app.current.bookOffset, 0f);
    assertEquals(.7f, app.current.bookProgress, 0f);
    assertEquals(Uri.fromFile(app.getFilesDir()).toString(), app.current.tree);
  }
}
