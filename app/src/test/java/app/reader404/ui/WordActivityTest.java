package app.reader404.ui;

import app.reader404.MainActivity;
import app.reader404.R;
import app.reader404.formats.BookContent;
import app.reader404.formats.WordTest;
import app.reader404.reader.DocumentKind;

import static org.junit.Assert.*;

import android.app.AlertDialog;
import android.net.Uri;
import java.io.*;
import java.nio.file.*;
import java.util.function.BooleanSupplier;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 29,
    shadows = {ActivityTest.Workers.class, ChmActivityTest.ScaledWeb.class})
public class WordActivityTest {
  @org.junit.Rule public final ReaderUiRule readerUi = new ReaderUiRule();

  public org.robolectric.android.controller.ActivityController<MainActivity> controller;
  public MainActivity a;

  @Before
  public void start() {
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    a = controller.get();
  }

  @After
  public void stop() {

    controller.pause().stop().destroy();
  }

  public void await(BooleanSupplier done) throws Exception {
    long until = System.currentTimeMillis() + 9000;
    while (System.currentTimeMillis() < until) {
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      if (done.getAsBoolean()) return;
      Thread.sleep(10);
    }
    fail("Word operation timed out");
  }

  public BookReaderSession open(String name) throws Exception {
    File target = new File(a.getFilesDir(), name);
    Files.copy(
        WordTest.fixture(name).toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
    a.openUri(Uri.fromFile(target), DocumentKind.mime(name));
    await(() -> a.readerSession instanceof BookReaderSession && a.current.name.equals(name));
    BookReaderSession reader = (BookReaderSession) a.readerSession;
    reader.intercept(Uri.parse(a.page.getUrl()));
    a.page.getWebViewClient().onPageFinished(a.page, a.page.getUrl());
    return reader;
  }

  @Test
  public void docAndDocxOpenInSharedReaderAndOfferDocumentMarkup() throws Exception {
    for (String name : new String[] {"reader.docx", "simple.doc"}) {
      BookReaderSession reader = open(name);
      assertTrue(a.ready);
      assertTrue(reader.isWord());
      assertFalse(a.standalone);
      assertEquals(Integer.valueOf(R.string.word_markup), reader.getFooter().getSourceLabel());
      assertNull(ReaderToolEntry.find(reader.tools(), 11));
      a.toggleSource();
      await(() -> a.sourceText != null && a.sourceText.contains("<html"));
      a.closeSource();
    }
  }

  @Test
  public void wordResourcesNotesAndHeadingsUseTheExistingNavigation() throws Exception {
    BookReaderSession reader = open("reader.docx");
    var response =
        reader.intercept(
            Uri.parse(reader.book.url(new BookContent.Target("/word/media/pixel.png", ""))));
    assertEquals(200, response.getStatusCode());
    assertEquals("image/png", response.getMimeType());
    assertArrayEquals(
        Files.readAllBytes(new File("../testdata/books/assets/pixel.png").toPath()),
        response.getData().readAllBytes());
    var page = reader.intercept(Uri.parse(a.page.getUrl()));
    assertTrue(
        page.getResponseHeaders().get("Content-Security-Policy").contains("script-src 'none'"));
    reader.open(reader.book.contents.get(1).target(), "");
    assertEquals(reader.book.chapters.get(1), a.current.chmPath);
    a.savePosition();
    a.store.places.add(a.current, "Word second chapter", "", "text", false, 0, -1);
    assertTrue(
        a.store.places.list(a.current).stream()
            .anyMatch(b -> b.ref().chmPath.equals(a.current.chmPath)));
  }

  @Test
  public void opaqueFileNameUsesItsWordMimeType() throws Exception {
    File target = new File(a.getFilesDir(), "opaque-word-file");
    Files.copy(
        WordTest.fixture("reader.docx").toPath(),
        target.toPath(),
        StandardCopyOption.REPLACE_EXISTING);
    a.openUri(
        Uri.fromFile(target),
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
    await(
        () ->
            a.readerSession instanceof BookReaderSession
                && a.current.name.equals(target.getName()));
    BookReaderSession reader = (BookReaderSession) a.readerSession;
    assertEquals("docx", reader.book.format);
    assertTrue(reader.book.plainText(reader.book.home).contains("Москва"));
  }

  @Test
  public void invalidWordShowsWordSpecificError() throws Exception {
    File file = new File(a.getFilesDir(), "broken.docx");
    Files.writeString(file.toPath(), "not a Word file");
    a.openUri(Uri.fromFile(file), DocumentKind.mime(file.getName()));
    await(
        () ->
            a.getPrompt() != null);
    assertEquals(
        a.s(R.string.word_invalid),
        ReaderTestDialogs.message(a));
  }
}
