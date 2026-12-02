package app.reader404.ui;

import app.reader404.MainActivity;
import app.reader404.R;
import app.reader404.formats.BookContent;
import app.reader404.formats.EbookBook;
import app.reader404.formats.OfficeTest;
import app.reader404.reader.DocumentKind;

import static org.junit.Assert.*;

import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.nio.file.*;
import java.util.function.BooleanSupplier;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 29,
    shadows = {ActivityTest.Workers.class, ChmActivityTest.ScaledWeb.class})
public class OfficeActivityTest {
  @org.junit.Rule public final ReaderUiRule readerUi = new ReaderUiRule();

  public MainActivity app;
  public ActivityController<MainActivity> controller;

  @Before
  public void setup() {
    Context c = RuntimeEnvironment.getApplication();
    c.getSharedPreferences("reader", 0).edit().clear().commit();
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    app = controller.get();
  }

  @After
  public void close() {

    controller.pause().stop().destroy();
  }

  public void await(BooleanSupplier condition) throws Exception {
    long until = System.currentTimeMillis() + 10000;
    while (System.currentTimeMillis() < until) {
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      if (condition.getAsBoolean()) return;
      Thread.sleep(10);
    }
    fail("Document operation timed out");
  }

  public BookReaderSession open(String name, String mime) throws Exception {
    File target = new File(app.getFilesDir(), name);
    Files.copy(
        OfficeTest.fixture(name).toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
    app.openUri(Uri.fromFile(target), mime);
    await(() -> app.readerSession instanceof BookReaderSession && app.current.name.equals(name));
    var r = (BookReaderSession) app.readerSession;
    r.intercept(Uri.parse(app.page.getUrl()));
    app.page.getWebViewClient().onPageFinished(app.page, app.page.getUrl());
    return r;
  }

  @Test
  public void allFormatsUseSharedReaderDocumentMarkupAndHideEncodingOverride() throws Exception {
    for (String name : new String[] {"reader.rtf", "reader.odt", "reader.fodt"}) {
      var r = open(name, DocumentKind.mime(name));
      assertTrue(app.ready);
      assertTrue(r.isFormattedDocument());
      assertEquals(Integer.valueOf(R.string.word_markup), r.getFooter().getSourceLabel());
      assertNull(ReaderToolEntry.find(r.tools(), 11));
      app.toggleSource();
      await(() -> app.sourceText != null && app.sourceText.contains("<html"));
      app.closeSource();
    }
  }

  @Test
  public void headingsResourcesNotesAndBookmarksUseExistingNavigation() throws Exception {
    for (String name : new String[] {"reader.rtf", "reader.odt", "reader.fodt"}) {
      var r = open(name, DocumentKind.mime(name));
      var response = r.intercept(Uri.parse(app.page.getUrl()));
      assertTrue(
          response
              .getResponseHeaders()
              .get("Content-Security-Policy")
              .contains("script-src 'none'"));
      String image =
          r.book.entries.values().stream()
              .map(BookContent.Entry::path)
              .filter(p -> p.endsWith(".png") && p.contains("office-images"))
              .findFirst()
              .orElseThrow();
      assertEquals(
          200,
          r.intercept(Uri.parse(r.book.url(new BookContent.Target(image, "")))).getStatusCode());
      r.open(r.book.contents.get(1).target(), "");
      app.savePosition();
      app.store.places.add(app.current, "Second section", "", "text", false, 0, -1);
      assertTrue(
          app.store.places.list(app.current).stream()
              .anyMatch(b -> b.ref().chmPath.equals(app.current.chmPath)));
      assertFalse(((EbookBook) r.book).noteTargets.isEmpty());
    }
  }

  @Test
  public void mimeOnlyOpenDocumentAndRtfAreAccepted() throws Exception {
    for (String name : new String[] {"reader.rtf", "reader.odt", "reader.fodt"}) {
      File target = new File(app.getFilesDir(), "opaque-" + name);
      Files.copy(
          OfficeTest.fixture(name).toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
      String opaque = target.getName();
      File noExtension = new File(app.getFilesDir(), "opaque-" + DocumentKind.extension(name));
      Files.copy(target.toPath(), noExtension.toPath(), StandardCopyOption.REPLACE_EXISTING);
      app.openUri(Uri.fromFile(noExtension), DocumentKind.mime(name));
      await(
          () ->
              app.readerSession instanceof BookReaderSession
                  && app.current.name.equals(noExtension.getName()));
      assertEquals(
          DocumentKind.extension(name), ((BookReaderSession) app.readerSession).book.format);
    }
  }

  @Test
  public void encryptedOdtShowsSpecificError() throws Exception {
    File target = new File(app.getFilesDir(), "password.odt");
    Files.copy(
        OfficeTest.fixture("password.odt").toPath(),
        target.toPath(),
        StandardCopyOption.REPLACE_EXISTING);
    app.openUri(Uri.fromFile(target), DocumentKind.mime(target.getName()));
    await(
        () ->
            app.getPrompt() != null);
    assertEquals(
        app.s(R.string.document_password),
        ReaderTestDialogs.message(app));
  }

  @Test
  public void rtfLinksNavigateToTheRightChapterAndBackRestoresTheReadingPosition()
      throws Exception {
    for (String name : new String[] {"reader.rtf", "pandoc-cosmos.rtf"}) {
      var reader = open(name, DocumentKind.mime(name));
      String origin = app.current.chmPath;
      if (name.equals("pandoc-cosmos.rtf")) {
        for (String page : reader.book.chapters)
          if (reader.book.html(page).contains("#p0")) {
            origin = page;
            break;
          }
        reader.open(new BookContent.Target(origin, ""), "");
        readerUi.awaitChapter(reader);
        reader.view.getWebViewClient().onPageFinished(reader.view, reader.view.getUrl());
      }
      var links = org.jsoup.Jsoup.parse(reader.book.renderedHtml(origin)).select("a[href]");
      int followed = 0;
      for (var link : links) {
        var target = reader.book.target(link.attr("href"), origin);
        if (target == null || target.fragment().isEmpty() || reader.book.isNote(target)) continue;
        assertNotNull(
            name + ": " + link.text(),
            org.jsoup.Jsoup.parse(reader.book.html(target.path()))
                .getElementById(target.fragment()));
        int position = 180 + followed * 20;
        app.page.scrollTo(0, position);
        app.savePosition();
        assertTrue(
            reader
                .view
                .getWebViewClient()
                .shouldOverrideUrlLoading(
                    reader.view, MarkdownActivityTest.request(reader.book.url(target), true)));
        assertEquals(target.path(), app.current.chmPath);
        assertEquals(target.fragment(), app.current.fragment);
        app.page.scrollTo(0, 0);
        readerUi.awaitChapter(reader);
        reader.view.getWebViewClient().onPageFinished(reader.view, reader.view.getUrl());
        assertTrue(reader.canNavigate(-1));
        reader.navigate(-1);
        readerUi.awaitChapter(reader);
        reader.view.getWebViewClient().onPageFinished(reader.view, reader.view.getUrl());
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(300));
        assertEquals(origin, app.current.chmPath);
        assertEquals(position, app.page.getScrollY());
        followed++;
      }
      assertEquals(name, name.equals("reader.rtf") ? 1 : 6, followed);
    }
  }
}
