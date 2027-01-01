package app.reader404.ui;

import app.reader404.MainActivity;
import app.reader404.reader.AppPalette;
import app.reader404.reader.ReadingTheme;
import app.reader404.reader.ReadingThemeTest;

import static org.junit.Assert.*;

import android.net.Uri;
import android.webkit.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, shadows = ActivityTest.Workers.class)
public class ReadingThemeActivityTest {
  @org.junit.Rule public final ReaderUiRule readerUi = new ReaderUiRule();

  public org.robolectric.android.controller.ActivityController<MainActivity> controller;
  public MainActivity app;

  @Before
  public void setup() {
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    app = controller.get();
    app.prefs.edit().clear().commit();
  }

  @After
  public void close() {
    controller.pause().stop().destroy();
  }

  public void await(java.util.function.BooleanSupplier done) throws Exception {
    long end = System.currentTimeMillis() + 8000;
    while (System.currentTimeMillis() < end) {
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      if (done.getAsBoolean()) return;
      Thread.sleep(10);
    }
    fail("Timed out");
  }

  @Test
  public void localHtmlThemeWorksWithJavaScriptOffAndRestoresOriginalOnUncheck() throws Exception {
    File file = new File(app.getFilesDir(), "author-theme.html");
    byte[] source =
        ReadingThemeTest.AUTHOR.replace("windows-1251", "UTF-8").getBytes(StandardCharsets.UTF_8);
    Files.write(file.toPath(), source);
    app.prefs
        .edit()
        .putBoolean("javascript", false)
        .putBoolean(ReadingTheme.WEB, true)
        .putString(ReadingTheme.KEY, "night_blue")
        .commit();
    app.openUri(Uri.fromFile(file), "text/html");
    await(() -> app.page != null);
    var response = app.server.intercept(Uri.parse(app.page.getUrl()));
    assertEquals(200, response.getStatusCode());
    String themed = new String(response.getData().readAllBytes(), StandardCharsets.UTF_8);
    assertTrue(themed.contains("#142132"));
    assertFalse(app.page.getSettings().getJavaScriptEnabled());
    assertEquals(WebSettings.FORCE_DARK_OFF, app.page.getSettings().getForceDark());
    app.page.getWebViewClient().onPageFinished(app.page, app.page.getUrl());
    var old = app.page;
    app.prefs.edit().putBoolean(ReadingTheme.WEB, false).apply();
    ReadingThemeUi.refresh(app);
    await(() -> app.page != null && app.page != old);
    var original = app.server.intercept(Uri.parse(app.page.getUrl()));
    assertArrayEquals(source, original.getData().readAllBytes());
    assertArrayEquals(source, Files.readAllBytes(file.toPath()));
    assertFalse(app.page.getSettings().getJavaScriptEnabled());
    assertFalse(ReadingTheme.override(app.prefs, "html"));
    assertFalse(ReadingTheme.override(app.prefs, "chm"));
  }

  @Test
  public void themedXhtmlIsServedAsHtmlAfterParsingAndKeepsOriginalBytes() throws Exception {
    File file = new File(app.getFilesDir(), "themed.xhtml");
    String source =
        "<?xml version='1.0'?><html"
            + " xmlns='http://www.w3.org/1999/xhtml'><head><title>XHTML</title></head><body><p>Page</p><img"
            + " src='picture.png' /></body></html>";
    Files.writeString(file.toPath(), source);
    app.prefs.edit().putBoolean(ReadingTheme.WEB, true).commit();
    app.openUri(Uri.fromFile(file), "application/xhtml+xml");
    await(() -> app.page != null);
    var response = app.server.intercept(Uri.parse(app.page.getUrl()));
    assertEquals("text/html", response.getMimeType());
    assertTrue(
        new String(response.getData().readAllBytes(), StandardCharsets.UTF_8)
            .contains("picture.png"));
    assertEquals(source, Files.readString(file.toPath()));
  }

  @Test
  public void chmScrollBackgroundFollowsTheWebThemeSwitchAcrossReloads() throws Exception {
    File file = new File(app.getFilesDir(), "transparent-chapter.chm");
    Files.copy(
        Path.of("../testdata/chm/manual-cp1251.chm"),
        file.toPath(),
        StandardCopyOption.REPLACE_EXISTING);
    app.prefs.edit()
        .putString(ReadingTheme.KEY, "night_blue")
        .putBoolean(ReadingTheme.WEB, false)
        .putBoolean("book_scroll", true)
        .apply();
    app.openUri(Uri.fromFile(file), "application/vnd.ms-htmlhelp");
    await(() -> app.readerSession instanceof BookReaderSession);
    var reader = (BookReaderSession) app.readerSession;
    assertScrollBackground(reader, "#ffffff");
    app.prefs.edit().putBoolean(ReadingTheme.WEB, true).apply();
    reader.reloadReading();
    assertScrollBackground(reader, "#142132");
    app.prefs.edit().putBoolean(ReadingTheme.WEB, false).apply();
    reader.reloadReading();
    assertScrollBackground(reader, "#ffffff");
  }

  private void assertScrollBackground(BookReaderSession reader, String color) throws IOException {
    Uri uri = Uri.parse(reader.view.getUrl());
    assertEquals("/__reader404__/scroll.html", uri.getPath());
    try (InputStream data = reader.intercept(uri).getData()) {
      String html = new String(data.readAllBytes(), StandardCharsets.UTF_8);
      assertTrue("Expected scroll background " + color, html.contains("background:" + color + "}"));
    }
  }

  @Test
  public void chmCheckboxThemesPresentationOnlyAndPersistsAcrossReloads() throws Exception {
    File file = new File(app.getFilesDir(), "author.chm");
    Files.copy(
        Path.of("../testdata/chm/putty-0.83.chm"),
        file.toPath(),
        StandardCopyOption.REPLACE_EXISTING);
    app.openUri(Uri.fromFile(file), "application/vnd.ms-htmlhelp");
    await(() -> app.readerSession instanceof BookReaderSession);
    var reader = (BookReaderSession) app.readerSession;
    reader.view.getWebViewClient().onPageFinished(reader.view, reader.view.getUrl());
    assertNull(reader.book.readerStyle);
    String original = reader.book.source(app.current.chmPath);
    app.prefs.edit().putBoolean(ReadingTheme.WEB, true).apply();
    reader.withPosition(reader::reloadReading);
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300));
    await(() -> reader.book.readerStyle != null);
    assertTrue(ReadingTheme.override(app.prefs, "chm"));
    assertEquals(original, reader.book.source(app.current.chmPath));
    assertTrue(
        reader.book.renderedHtml(app.current.chmPath).contains("background-image:none!important"));
    app.prefs.edit().putBoolean(ReadingTheme.WEB, false).apply();
    reader.withPosition(reader::reloadReading);
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300));
    await(() -> reader.book.readerStyle == null);
    assertEquals(original, reader.book.source(app.current.chmPath));
  }

  @Test
  public void nightPageThemeDoesNotSwitchLightInterfaceOrLoseMarkdownColors() throws Exception {
    File file = new File(app.getFilesDir(), "theme.md");
    Files.writeString(file.toPath(), "# Theme\n\nMath $x^2$\n");
    app.prefs.edit().putString(ReadingTheme.KEY, "night_blue").commit();
    app.openUri(Uri.fromFile(file), "text/markdown");
    await(() -> app.readerSession instanceof BookReaderSession);
    var reader = (BookReaderSession) app.readerSession;
    assertEquals(AppPalette.forMode(app.dark), app.palette);
    assertTrue(reader.book.readerCss.contains("--md-dark:1"));
    assertTrue(reader.book.readerCss.contains("#142132"));
    assertEquals(WebSettings.FORCE_DARK_OFF, reader.view.getSettings().getForceDark());
    app.prefs.edit().putString(ReadingTheme.KEY, "black_white").commit();
    reader.reloadReading();
    assertTrue(reader.book.readerCss.contains("#ffffff"));
    assertTrue(reader.book.readerCss.contains("--md-dark:0"));
  }
}
