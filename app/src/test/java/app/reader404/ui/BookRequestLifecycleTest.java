package app.reader404.ui;

import static org.junit.Assert.*;
import android.net.Uri;
import android.os.Looper;
import android.webkit.*;
import app.reader404.MainActivity;
import app.reader404.formats.BookContent;
import app.reader404.formats.EbookTest;
import app.reader404.reader.DocumentKind;
import java.io.*;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Collections;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

/** Production Activity, book/session, navigation and dialogs; only event delivery is controlled. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, qualifiers = "en", shadows = {ActivityTest.Workers.class, ChmActivityTest.ScaledWeb.class})
public class BookRequestLifecycleTest {
  @Rule public final ReaderUiRule readerUi = new ReaderUiRule();
  private org.robolectric.android.controller.ActivityController<MainActivity> controller;
  private MainActivity app;
  private BookReaderSession reader;
  private CountDownLatch release;

  @Before public void start() throws Exception {
    controller = Robolectric.buildActivity(MainActivity.class).setup(); app = controller.get();
    app.prefs.edit().putBoolean("book_scroll", false).putBoolean("book_paged", false).apply();
    reader = open("reader3.epub");
  }
  @After public void stop() throws Exception {
    if (release != null) release.countDown();
    if (reader != null && !reader.closed) drain(reader);
    controller.pause().stop().destroy();
  }
  private void await(BooleanSupplier done) throws Exception {
    long until = System.currentTimeMillis() + 10000;
    while (System.currentTimeMillis() < until) {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      if (done.getAsBoolean()) return;
      Thread.sleep(5);
    }
    fail("Visible book did not settle");
  }
  private BookReaderSession open(String name) throws Exception {
    File target = new File(app.getFilesDir(), name);
    Files.copy(EbookTest.fixture(name).toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    app.openUri(Uri.fromFile(target), DocumentKind.mime(name));
    await(() -> app.readerSession instanceof BookReaderSession && name.equals(app.current.name));
    BookReaderSession current = (BookReaderSession) app.readerSession;
    current.intercept(Uri.parse(app.page.getUrl()));
    finish(); return current;
  }
  private void finish() {
    app.page.getWebViewClient().onPageFinished(app.page, app.page.getUrl());
    assertTrue(app.ready);
  }
  private void secondChapter() {
    BookContent.Target target = reader.book.contents.get(1).target();
    assertNotEquals(app.current.chmPath, target.path());
    assertFalse(target.fragment().isEmpty());
    reader.open(target, "");
    assertEquals(target.path(), app.current.chmPath);
  }
  private String leaveAnUnfinishedLoadUsingTheNextChapterArrow() throws Exception {
    reader.reloadReading();
    assertFalse(app.ready);
    String retired = app.page.getUrl();
    String target = reader.book.chapters.get(1);
    reader.turn(1);
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
    await(() -> !reader.chapterPending && target.equals(app.current.chmPath));
    assertFalse(app.ready);
    return retired;
  }

  private WebResourceResponse notFound() {
    return new WebResourceResponse("text/plain", "UTF-8", 404, "Not found", Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
  }
  private ExecutorService worker(BookReaderSession owner) { return ReflectionHelpers.getField(owner, "contentWorker"); }
  private void holdWorker() throws Exception {
    CountDownLatch entered = new CountDownLatch(1); release = new CountDownLatch(1);
    worker(reader).submit(() -> { entered.countDown(); assertTrue(release.await(15, TimeUnit.SECONDS)); return null; });
    assertTrue(entered.await(5, TimeUnit.SECONDS));
  }
  private void drain(BookReaderSession owner) throws Exception {
    worker(owner).submit(() -> {}).get(15, TimeUnit.SECONDS);
    Shadows.shadowOf(Looper.getMainLooper()).idle();
  }
  private void note() throws Exception {
    BookContent.Target target = reader.book.target("глава%201.xhtml#note", app.current.chmPath);
    assertTrue(reader.book.isNote(target));
    reader.open(target, "");
  }

  @Test public void latePreviousChapterHttpErrorMustNotInvalidateTheFinishedCurrentChapter() throws Exception {
    String retired = leaveAnUnfinishedLoadUsingTheNextChapterArrow();
    finish();
    app.page.getWebViewClient().onReceivedHttpError(app.page, ActivityTest.sourceRequest(retired), notFound());
    System.out.println("VISIBLE_LATE_ERROR ready="+app.ready+" failed="+reader.pageFailed+" chapter="+app.current.chmPath+" prompt="+(app.getPrompt()!=null));
    assertTrue("A retired chapter error must not put the already loaded current chapter into an error state", app.ready);
    assertFalse(reader.pageFailed); assertNull(app.getPrompt());
  }
  @Test public void latePreviousChapterErrorMustNotPreventTheCurrentChapterFromFinishing() throws Exception {
    String retired = leaveAnUnfinishedLoadUsingTheNextChapterArrow();
    app.page.getWebViewClient().onReceivedHttpError(app.page, ActivityTest.sourceRequest(retired), notFound());
    app.page.getWebViewClient().onPageFinished(app.page, app.page.getUrl());
    System.out.println("VISIBLE_LATE_ERROR_DURING_LOAD ready="+app.ready+" failed="+reader.pageFailed);
    assertTrue("The correct current chapter completion must remain usable after a retired error", app.ready);
    assertFalse(reader.pageFailed);
  }
  @Test public void currentChapterHttpErrorStillReportsTheRealFailure() throws Exception {
    app.page.getWebViewClient().onReceivedHttpError(app.page, ActivityTest.sourceRequest(app.page.getUrl()), notFound());
    assertFalse(app.ready); assertTrue(reader.pageFailed); assertNotNull(app.getPrompt());
  }
  @Test public void staleSubresourceErrorDoesNotFailTheNewChapter() throws Exception {
    String retired = app.page.getUrl(); secondChapter(); finish();
    app.page.getWebViewClient().onReceivedHttpError(app.page, ActivityTest.sourceRequest(retired+"/style.css", false, "GET"), notFound());
    assertTrue(app.ready); assertFalse(reader.pageFailed); assertNull(app.getPrompt());
  }
  @Test public void closedPreviousBookClientCannotInvalidateAnotherBook() throws Exception {
    WebView retired = app.page; WebViewClient oldClient = retired.getWebViewClient(); String oldUrl = retired.getUrl();
    BookReaderSession current = open("reader.fb2");
    oldClient.onReceivedHttpError(retired, ActivityTest.sourceRequest(oldUrl), notFound());
    assertTrue(app.ready); assertFalse(current.pageFailed); assertNull(app.getPrompt());
  }

  @Test public void delayedFootnoteMustNotOpenAfterTheReaderMovedToAnotherChapter() throws Exception {
    holdWorker(); note(); assertNull(reader.getDialog());
    secondChapter(); finish();
    String current = app.current.chmPath;
    release.countDown(); drain(reader);
    System.out.println("LATE_FOOTNOTE_AFTER_CHAPTER chapter="+current+" dialog="+reader.getDialog());
    assertNull("A queued note from the previous reading context must not appear over another chapter", reader.getDialog());
  }
  @Test public void delayedFootnoteMustNotReplaceNewerReadingSettings() throws Exception {
    holdWorker(); note(); reader.readingSettings();
    BookDialog expected = reader.getDialog(); assertTrue(expected instanceof BookDialog.Choices);
    release.countDown(); drain(reader);
    System.out.println("LATE_FOOTNOTE_AFTER_SETTINGS dialog="+reader.getDialog());
    assertSame("An older note request must not dismiss a newer user dialog", expected, reader.getDialog());
  }
  @Test public void normalFootnoteStillOpensAndKeepsTheCurrentChapter() throws Exception {
    String current = app.current.chmPath; note();
    await(() -> reader.getDialog() instanceof BookDialog.Text);
    assertEquals(current, app.current.chmPath);
    assertTrue(((BookDialog.Text) reader.getDialog()).getText().contains("Текст сноски EPUB"));
  }
  @Test public void aQueuedNoteFromAClosedBookDoesNotAppearInItsReplacement() throws Exception {
    holdWorker(); note(); BookReaderSession retired = reader;
    BookReaderSession current = open("reader.fb2");
    release.countDown(); await(() -> retired.getReleased().isCompleted());
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertSame(current, app.readerSession); assertNull(current.getDialog());
    assertEquals("reader.fb2", app.current.name);
  }
  @Test public void retryingTheSameChapterRejectsRetiredClientsAndAddresses() throws Exception {
    reader.reloadReading();
    var retired = app.page.getWebViewClient();
    String address = app.page.getUrl();
    reader.reloadReading();
    assertNotEquals(address, app.page.getUrl());
    retired.onPageFinished(app.page, app.page.getUrl());
    assertFalse(app.ready);
    app.page.getWebViewClient().onPageFinished(app.page, address);
    assertFalse(app.ready);
    app.page.getWebViewClient().onReceivedHttpError(app.page, ActivityTest.sourceRequest(address), notFound());
    assertFalse(reader.pageFailed);
    finish();
  }

  @Test public void retiredScrollWrapperErrorCannotFailItsReplacement() throws Exception {
    app.prefs.edit().putBoolean("book_scroll", true).apply();
    reader.reloadReading();
    String retired = app.page.getUrl();
    reader.reloadReading();
    assertNotEquals(retired, app.page.getUrl());
    app.page.getWebViewClient().onReceivedHttpError(app.page, ActivityTest.sourceRequest(retired), notFound());
    assertFalse(reader.pageFailed);
    finish();
  }

}
