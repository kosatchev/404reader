package app.reader404.ui;

import app.reader404.ChmReaderSession;
import app.reader404.MainActivity;
import app.reader404.formats.ChmBook;
import app.reader404.formats.ChmTest;
import app.reader404.formats.SiteServer;
import app.reader404.storage.DocRef;

import static org.junit.Assert.*;

import android.app.AlertDialog;
import android.net.Uri;
import android.webkit.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 29,
    shadows = {ActivityTest.Workers.class, ChmActivityTest.ScaledWeb.class})
public class ChmActivityTest {
  @org.robolectric.annotation.Implements(WebView.class)
  public static class ScaledWeb extends org.robolectric.shadows.ShadowWebView {
    @org.robolectric.annotation.Implementation
    protected float getScale() {
      return 1f;
    }
  }

  public org.robolectric.android.controller.ActivityController<MainActivity> controller;
  public MainActivity a;

  @Before
  public void start() {
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    a = controller.get();
  }

  @After
  public void close() {
    AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
    if (dialog != null && dialog.isShowing()) dialog.dismiss();
    controller.pause().stop().destroy();
  }

  public void await(java.util.function.BooleanSupplier done) throws Exception {
    long end = System.currentTimeMillis() + 7000;
    while (System.currentTimeMillis() < end) {
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      if (done.getAsBoolean()) return;
      Thread.sleep(10);
    }
    fail("CHM operation timed out");
  }

  public ChmReaderSession open() throws Exception {
    File file = new File(a.getFilesDir(), "book.chm");
    Files.copy(
        ChmTest.fixture("manual-cp1251.chm").toPath(),
        file.toPath(),
        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    a.open(new DocRef(Uri.fromFile(file).toString()), true, true, false);
    await(() -> a.readerSession instanceof ChmReaderSession);
    finish();
    return (ChmReaderSession) a.readerSession;
  }

  public void finish() {
    a.page.getWebViewClient().onPageFinished(a.page, a.page.getUrl());
  }

  @Test
  public void bookOpensAndServesHtmlStylesAndPicturesOffline() throws Exception {
    ChmReaderSession reader = open();
    assertTrue(a.ready);
    assertEquals("Контрольная книга 404", a.current.title);
    for (String path : new String[] {"/index.htm", "/Assets/style.css", "/Assets/pixel.png"}) {
      WebResourceResponse response =
          reader.intercept(Uri.parse(reader.book.url(new ChmBook.Target(path, ""))));
      assertEquals(path, 200, response.getStatusCode());
      assertTrue(response.getData().readAllBytes().length > 0);
    }
    assertFalse(a.page.getSettings().getAllowFileAccess());
    assertFalse(a.page.getSettings().getAllowContentAccess());
    assertTrue(a.page.getSettings().getBlockNetworkLoads());
    assertEquals(1, a.store.documents(true).size());
  }

  @Test
  public void chapterBackForwardAndSavedPositionUseBookLocalRoute() throws Exception {
    ChmReaderSession r = open();
    r.open(r.book.index.get(0).target(), "");
    finish();
    assertEquals("term", a.current.fragment);
    assertTrue(r.canNavigate(-1));
    r.navigate(-1);
    finish();
    assertEquals("/index.htm", a.current.chmPath);
    assertTrue(r.canNavigate(1));
    r.navigate(1);
    finish();
    assertEquals("/chapters/Глава два.htm", a.current.chmPath);
    assertEquals("term", a.current.fragment);
    a.page.scrollTo(0, 140);
    a.savePosition();
    DocRef saved = a.store.get(a.current.id());
    assertEquals(a.current.chmPath, saved.chmPath);
    assertEquals("term", saved.fragment);
    assertTrue(saved.y > 0);
  }

  @Test
  public void sourcePanelCopiesChapterHtmlAndRefreshesOnNavigation() throws Exception {
    ChmReaderSession r = open();
    a.toggleSource();
    await(() -> a.sourceText != null && a.sourceText.contains("Русская книга"));
    assertEquals(r.book.source("/index.htm"), a.sourceText);
    assertTrue(a.code.getSettings().getJavaScriptEnabled());
    r.open(r.book.index.get(0).target(), "");
    finish();
    await(() -> a.sourceText != null && a.sourceText.contains("ms-its:manual"));
    assertEquals(r.book.source(a.current.chmPath), a.sourceText);
  }

  @Test
  public void localResourceBoundaryAndNetworkPreferenceAreEnforced() throws Exception {
    ChmReaderSession r = open();
    for (String url :
        new String[] {"file:///etc/passwd", "content://else/file", "https://evil.example/a"})
      assertEquals(403, r.intercept(Uri.parse(url)).getStatusCode());
    assertEquals(
        404, r.intercept(Uri.parse("https://" + r.book.host + "/missing.htm")).getStatusCode());
    WebResourceResponse own = r.intercept(Uri.parse(a.page.getUrl()));
    assertTrue(
        own.getResponseHeaders().get("Content-Security-Policy").contains("object-src 'none'"));
    a.prefs.edit().putBoolean("network", true).apply();
    assertNull(r.intercept(Uri.parse("https://example.org/a")));
    assertEquals(403, r.intercept(Uri.parse("file:///etc/passwd")).getStatusCode());
  }

  @Test
  public void bookSearchBuildsShowsRussianMatchesAndHighlightsChosenChapter() throws Exception {
    ChmReaderSession r = open();
    r.searchDialog();
    r.bookQuery.setText("МОСКВА");
    await(() -> !r.indexing && r.results.size() == 2);
    r.searchResults.performItemClick(null, 0, 0);
    finish();
    assertTrue(a.finding);
    assertEquals("МОСКВА", a.searchInput.getText().toString());
    await(() -> !r.searchVisible);
  }

  @Test
  public void loaderCopiesContainerAndDiscardsAllTemporaryResources() throws Exception {
    File file = new File(a.getFilesDir(), "prepare.chm");
    Files.copy(
        ChmTest.fixture("manual-utf8.chm").toPath(),
        file.toPath(),
        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    var prepared = a.loader.prepare(new DocRef(Uri.fromFile(file).toString()), 99, null);
    assertNotNull(prepared.chm());
    assertNull(prepared.pdf());
    assertEquals("/index.htm", prepared.ref().chmPath);
    assertNotEquals(file, prepared.cache());
    assertTrue(prepared.cache().isFile());
    prepared.discard();
    assertFalse(prepared.cache().exists());
    assertTrue(file.isFile());
    assertTrue(prepared.chm().closed);
  }

  @Test
  public void loaderRejectsWrongMagicAndRemovesFailedCopy() throws Exception {
    File file = new File(a.getFilesDir(), "bad.chm");
    Files.writeString(file.toPath(), "Not a CHM", StandardCharsets.UTF_8);
    int before = a.getCacheDir().listFiles(f -> f.getName().startsWith("chm-")).length;
    Exception error =
        assertThrows(
            Exception.class,
            () -> a.loader.prepare(new DocRef(Uri.fromFile(file).toString()), 100, null));
    assertEquals("chm_invalid", error.getMessage());
    assertEquals(before, a.getCacheDir().listFiles(f -> f.getName().startsWith("chm-")).length);
  }

  @Test
  public void reopeningContainerKeepsChapterAndAnchor() throws Exception {
    ChmReaderSession r = open();
    r.open(r.book.index.get(0).target(), "");
    finish();
    a.savePosition();
    a.openUri(Uri.parse(a.current.uri), "application/vnd.ms-htmlhelp");
    await(() -> a.readerSession != r && a.readerSession instanceof ChmReaderSession);
    finish();
    assertEquals("/chapters/Глава два.htm", a.current.chmPath);
    assertEquals("term", a.current.fragment);
  }

  @Test
  public void mainFrameFailureCannotBeCommittedAsSuccessful() throws Exception {
    ChmReaderSession r = open();
    r.open(r.book.index.get(0).target(), "");
    a.page
        .getWebViewClient()
        .onReceivedHttpError(
            a.page, ActivityTest.sourceRequest(a.page.getUrl()), SiteServer.denied());
    finish();
    assertFalse(a.ready);
  }

  @Test
  public void chapterAndCodeButtonsDoNotOverlapAtNarrowWidths() throws Exception {
    ChmReaderSession r = open();
    assertEquals(android.view.View.GONE, a.sourceButton.getVisibility());
    for (int width : new int[] {320, 360, 600}) {
      r.root.measure(
          android.view.View.MeasureSpec.makeMeasureSpec(
              a.dp(width), android.view.View.MeasureSpec.EXACTLY),
          android.view.View.MeasureSpec.makeMeasureSpec(
              a.dp(560), android.view.View.MeasureSpec.EXACTLY));
      r.root.layout(0, 0, a.dp(width), a.dp(560));
      assertTrue(r.chapter.getWidth() > 0);
      assertTrue(r.chapter.getRight() <= r.next.getLeft());
      assertTrue(r.next.getRight() <= r.source.getLeft());
      assertTrue(r.source.getRight() <= a.dp(width));
    }
    r.source.performClick();
    assertTrue(a.sourceOpen);
    await(() -> a.code != null);
  }

  @Test
  public void mobileWidthKeepsGestureZoomAndSourceRemainsFixed() throws Exception {
    ChmReaderSession r = open();
    WebSettings w = r.view.getSettings();
    assertFalse(w.getUseWideViewPort());
    assertFalse(w.getLoadWithOverviewMode());
    assertFalse(w.supportZoom());
    assertFalse(w.getBuiltInZoomControls());
    r.textZoom.animateTo(150);
    org.robolectric.shadows.ShadowLooper.idleMainLooper(
        500, java.util.concurrent.TimeUnit.MILLISECONDS);
    assertEquals(150, w.getTextZoom());
    assertFalse(w.getDisplayZoomControls());
    assertEquals(WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING, w.getLayoutAlgorithm());
    r.source.performClick();
    await(() -> a.code != null);
    assertFalse(a.code.getSettings().supportZoom());
  }

  @Test
  public void encodingChoicePersistsForBookAndReloadsCorrectSource() throws Exception {
    ChmReaderSession r = open();
    r.encoding();
    AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
    dialog.getListView().performItemClick(null, 1, 1);
    await(() -> a.readerSession != r && a.readerSession instanceof ChmReaderSession);
    finish();
    ChmReaderSession changed = (ChmReaderSession) a.readerSession;
    assertEquals("windows-1251", changed.book.forcedEncoding);
    assertEquals("Контрольная книга 404", a.current.title);
    assertTrue(changed.book.source(a.current.chmPath).contains("Москва"));
  }
}
