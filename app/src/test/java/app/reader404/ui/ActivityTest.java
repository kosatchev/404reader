package app.reader404.ui;

import app.reader404.DirectoryAdapter;
import app.reader404.MainActivity;
import app.reader404.R;
import app.reader404.SourceViewClient;
import app.reader404.WebReaderSession;
import app.reader404.formats.SiteServer;
import app.reader404.formats.TextCodec;
import app.reader404.library.BookmarkStore;
import app.reader404.reader.AppPalette;
import app.reader404.reader.DocumentKind;
import app.reader404.storage.DirectoryIndex;
import app.reader404.storage.DocRef;
import app.reader404.storage.StorageAccess;

import static org.junit.Assert.*;

import android.app.AlertDialog;
import android.content.*;
import android.net.Uri;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, shadows = ActivityTest.Workers.class)
public class ActivityTest {
  @Implements(ServiceWorkerController.class)
  public static class Workers {
    @Implementation
    protected static ServiceWorkerController getInstance() {
      return new ServiceWorkerController() {
        public final ServiceWorkerWebSettings settings =
            new ServiceWorkerWebSettings() {
              public int cache;
              public boolean content, file, network;

              public void setCacheMode(int mode) {
                cache = mode;
              }

              public int getCacheMode() {
                return cache;
              }

              public void setAllowContentAccess(boolean value) {
                content = value;
              }

              public boolean getAllowContentAccess() {
                return content;
              }

              public void setAllowFileAccess(boolean value) {
                file = value;
              }

              public boolean getAllowFileAccess() {
                return file;
              }

              public void setBlockNetworkLoads(boolean value) {
                network = value;
              }

              public boolean getBlockNetworkLoads() {
                return network;
              }
            };

        public ServiceWorkerWebSettings getServiceWorkerWebSettings() {
          return settings;
        }

        public void setServiceWorkerClient(ServiceWorkerClient client) {}
      };
    }
  }

  public ActivityController<MainActivity> controller;
  public MainActivity a;

  @Before
  public void start() {
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    a = controller.get();
  }

  @After
  public void stop() {
    AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
    if (dialog != null && dialog.isShowing()) dialog.dismiss();
    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    controller.pause().stop().destroy();
  }

  public void await(java.util.function.BooleanSupplier condition) throws Exception {
    long until = System.currentTimeMillis() + 5000;
    while (System.currentTimeMillis() < until) {
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      if (condition.getAsBoolean()) return;
      Thread.sleep(10);
    }
    fail("Asynchronous document operation did not complete");
  }

  public static WebResourceRequest sourceRequest(String url) {
    return sourceRequest(url, true, "GET");
  }

  public static WebResourceRequest sourceRequest(String url, boolean mainFrame, String method) {
    return new WebResourceRequest() {
      public Uri getUrl() {
        return Uri.parse(url);
      }

      public boolean isForMainFrame() {
        return mainFrame;
      }

      public boolean isRedirect() {
        return false;
      }

      public boolean hasGesture() {
        return false;
      }

      public String getMethod() {
        return method;
      }

      public java.util.Map<String, String> getRequestHeaders() {
        return java.util.Collections.emptyMap();
      }
    };
  }

  @Test
  public void localDocumentAndInspectorUseSeparateRestrictedViews() throws Exception {
    a.prefs.edit().putInt("theme", 2).apply();
    a.applyTheme();
    java.io.File file = new java.io.File(a.getFilesDir(), "reader.html");
    String html =
        "<!doctype html><meta charset='utf-8'><title>Reader"
            + " test</title><p>Привет</p><script>window.test=1</script>";
    java.nio.file.Files.write(
        file.toPath(), html.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    a.openUri(Uri.fromFile(file), "text/html");
    await(() -> a.page != null);
    assertTrue(a.page.getUrl().startsWith("https://single.site.reader404.invalid/"));
    assertTrue(a.page.getSettings().getBlockNetworkLoads());
    assertFalse(a.page.getSettings().getUseWideViewPort());
    assertFalse(a.page.getSettings().getLoadWithOverviewMode());
    assertFalse(a.page.getSettings().supportZoom());
    assertTrue(a.readerSession instanceof WebReaderSession);
    assertNotNull(((WebReaderSession) a.readerSession).textZoom);
    assertFalse(a.page.getSettings().getAllowFileAccess());
    assertFalse(a.page.getSettings().getAllowContentAccess());
    WebResourceResponse response = a.server.intercept(Uri.parse(a.page.getUrl()));
    assertEquals(200, response.getStatusCode());
    assertTrue(
        response
            .getResponseHeaders()
            .get("Content-Security-Policy")
            .contains("connect-src 'none'"));
    assertEquals(
        html, TextCodec.decode(TextCodec.read(response.getData(), TextCodec.SOURCE_LIMIT)));
    assertEquals(
        403,
        a.server
            .intercept(Uri.parse("https://single.site.reader404.invalid/other.html"))
            .getStatusCode());
    a.page.getWebViewClient().onPageFinished(a.page, a.page.getUrl());
    a.toggleSource();
    await(() -> a.code != null);
    assertTrue(a.code.getSettings().getJavaScriptEnabled());
    assertEquals(WebSettings.FORCE_DARK_OFF, a.code.getSettings().getForceDark());
    assertTrue(a.code.getSettings().getBlockNetworkLoads());
    assertEquals(html, a.sourceText);
    WebResourceResponse inspectorResponse =
        a.code
            .getWebViewClient()
            .shouldInterceptRequest(
                a.code, sourceRequest("https://inspector.reader404.invalid/source.html"));
    assertEquals(
        "The inspector must serve its own document instead of returning HTTP 403",
        200,
        inspectorResponse.getStatusCode());
    assertEquals(SourceViewClient.DOCUMENT_URL, a.code.getUrl());
    assertEquals("text/html", inspectorResponse.getMimeType());
    assertEquals("UTF-8", inspectorResponse.getEncoding());
    String rendered =
        TextCodec.decode(TextCodec.read(inspectorResponse.getData(), 16 * 1024 * 1024));
    assertTrue(rendered.contains("Привет"));
    assertFalse(rendered.contains("<script>"));
    a.code.getWebViewClient().onPageFinished(a.code, SourceViewClient.DOCUMENT_URL);
    a.copySource();
    android.content.ClipboardManager clipboard =
        (android.content.ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
    assertEquals(html, clipboard.getPrimaryClip().getItemAt(0).getText().toString());
    a.onBackPressed();
    assertFalse(a.sourceOpen);
    assertTrue(a.ready);
  }

  @Test
  public void inspectorOnlyServesItsOwnMainDocument() throws Exception {
    SourceViewClient client =
        new SourceViewClient(
            "<pre>Код</pre>".getBytes(java.nio.charset.StandardCharsets.UTF_8), () -> {}, () -> {});
    for (WebResourceRequest request :
        java.util.Arrays.asList(
            sourceRequest("https://example.org/source.html"),
            sourceRequest("file:///source.html"),
            sourceRequest("content://documents/source.html"),
            sourceRequest("https://inspector.reader404.invalid/other.html"),
            sourceRequest(SourceViewClient.DOCUMENT_URL, false, "GET"),
            sourceRequest(SourceViewClient.DOCUMENT_URL, true, "POST"))) {
      assertEquals(403, client.shouldInterceptRequest(null, request).getStatusCode());
    }
    WebResourceResponse allowed =
        client.shouldInterceptRequest(null, sourceRequest(SourceViewClient.DOCUMENT_URL));
    assertEquals(200, allowed.getStatusCode());
    assertEquals("<pre>Код</pre>", TextCodec.decode(TextCodec.read(allowed.getData(), 1024)));
    assertEquals("no-store", allowed.getResponseHeaders().get("Cache-Control"));
    assertTrue(
        allowed.getResponseHeaders().get("Content-Security-Policy").contains("default-src 'none'"));
  }

  @Test
  public void inspectorBecomesReadyAfterServingItsDocumentOnce() {
    java.util.concurrent.atomic.AtomicInteger ready =
        new java.util.concurrent.atomic.AtomicInteger();
    java.util.concurrent.atomic.AtomicInteger errors =
        new java.util.concurrent.atomic.AtomicInteger();
    SourceViewClient client =
        new SourceViewClient(new byte[0], ready::incrementAndGet, errors::incrementAndGet);
    client.onPageFinished(null, SourceViewClient.DOCUMENT_URL);
    assertEquals(0, ready.get());
    client.shouldInterceptRequest(null, sourceRequest(SourceViewClient.DOCUMENT_URL));
    client.onPageFinished(null, SourceViewClient.DOCUMENT_URL);
    client.onPageFinished(null, SourceViewClient.DOCUMENT_URL);
    client.onReceivedHttpError(
        null, sourceRequest(SourceViewClient.DOCUMENT_URL, false, "GET"), SiteServer.denied());
    assertEquals(1, ready.get());
    assertEquals(0, errors.get());
  }

  @Test
  public void inspectorHttpErrorKeepsPageAndDoesNotEnableCopy() throws Exception {
    java.io.File file = new java.io.File(a.getFilesDir(), "source-error.html");
    java.nio.file.Files.write(
        file.toPath(), "<p>Still readable</p>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    a.openUri(Uri.fromFile(file), "text/html");
    await(() -> a.page != null);
    WebView page = a.page;
    page.getWebViewClient().onPageFinished(page, page.getUrl());
    a.toggleSource();
    await(() -> a.code != null);
    WebView source = a.code;
    WebViewClient client = source.getWebViewClient();
    client.shouldInterceptRequest(source, sourceRequest(SourceViewClient.DOCUMENT_URL));
    client.onReceivedHttpError(
        source, sourceRequest(SourceViewClient.DOCUMENT_URL), SiteServer.denied());
    client.onPageFinished(source, SourceViewClient.DOCUMENT_URL);
    assertSame(page, a.page);
    assertTrue(a.ready);
    assertFalse(a.sourceReady);
    assertFalse(a.copyButton.isEnabled());
    assertNull(a.code);
  }

  @Test
  public void standaloneTextUsesTheServedInspectorDocument() throws Exception {
    for (String extension : new String[] {"css", "js"}) {
      java.io.File file = new java.io.File(a.getFilesDir(), "standalone." + extension);
      String original =
          extension.equals("css") ? "body { color: #087f74; }" : "window.mustNotExecute = true;";
      java.nio.file.Files.write(
          file.toPath(), original.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      a.openUri(Uri.fromFile(file), DocumentKind.mime(file.getName()));
      await(() -> a.code != null && a.current.name.equals(file.getName()));
      assertEquals(
          200,
          a.code
              .getWebViewClient()
              .shouldInterceptRequest(a.code, sourceRequest(a.code.getUrl()))
              .getStatusCode());
      a.code.getWebViewClient().onPageFinished(a.code, a.code.getUrl());
      assertTrue(a.ready);
      assertTrue(a.sourceReady);
      assertTrue(a.standalone);
      assertNull(a.page);
      assertEquals(original, a.sourceText);
      assertTrue(a.code.getSettings().getJavaScriptEnabled());
    }
  }

  @Test
  public void welcomeAndTabsAreUsable() {
    assertNull(a.current);
    assertEquals(4, a.bottom.getChildCount());
    assertFalse(a.prefs.getBoolean("network", false));
    assertFalse(a.prefs.getBoolean("autohide", false));
    for (String screen : new String[] {"folders", "bookmarks", "history", "home", "home"}) {
      a.showScreen(screen);
      assertEquals(1, a.body.getChildCount());
      assertEquals(4, a.bottom.getChildCount());
    }
  }

  @Test
  public void aliasesShareBookmarkAndPosition() {
    DocRef tree = new DocRef("content://documents/tree/root/document/site%2Findex.html");
    DocRef direct = new DocRef("content://documents/document/site%2Findex.html");
    assertEquals(tree.id(), direct.id());
    tree.y = 137;
    tree.name = "index.html";
    a.store.places.add(tree, "Place", "", BookmarkStore.kind(tree), false, 0, -1);
    a.store.places.add(direct, "Place", "", BookmarkStore.kind(direct), false, 0, -1);
    assertEquals(1, a.store.documents(false).size());
    tree.y = 137;
    a.store.save(tree);
    assertEquals(137, a.store.get(direct.uri).y, 0);
    a.store.visited(tree);
    a.store.clearHistory();
    assertTrue(a.store.places.contains(tree));
    assertEquals(137, a.store.get(tree.id()).y, 0);
  }

  @Test
  public void deletionRequiresConfirmationAndKeepsDocument() {
    DocRef r = new DocRef("content://documents/document/readme");
    r.name = "Readme";
    a.store.places.add(r, "Place", "", BookmarkStore.kind(r), false, 0, -1);
    a.store.visited(r);
    a.showScreen("bookmarks");
    android.widget.ListView books = a.body.findViewWithTag("bookmark-books");
    books.performItemClick(null, 0, 0);
    android.widget.ListView list = a.body.findViewWithTag("bookmark-places");
    LinearLayout row = (LinearLayout) list.getAdapter().getView(0, null, list);
    row.getChildAt(row.getChildCount() - 1).performClick();
    AlertDialog cancel = ShadowAlertDialog.getLatestAlertDialog();
    assertTrue(cancel.isShowing());
    cancel.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    assertTrue(a.store.places.contains(r));
    row.getChildAt(row.getChildCount() - 1).performClick();
    ShadowAlertDialog.getLatestAlertDialog()
        .getButton(DialogInterface.BUTTON_POSITIVE)
        .performClick();
    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    assertFalse(a.store.places.contains(r));
    assertEquals(1, a.store.documents(true).size());
    assertNotNull(a.store.get(r.id()));
  }

  @Test
  public void oneBackRestoresOrdinaryReading() {
    a.current = new DocRef("content://documents/document/page");
    a.ready = true;
    a.sourceOpen = true;
    a.expanded = true;
    a.finding = true;
    a.panelsHidden = true;
    a.sourceLayout();
    a.updateHeader();
    a.onBackPressed();
    assertFalse(a.finding);
    assertFalse(a.sourceOpen);
    assertFalse(a.expanded);
    assertFalse(a.panelsHidden);
    assertNotNull(a.current);
    assertEquals(View.VISIBLE, a.header.getVisibility());
  }

  @Test
  public void unsafeExternalUriDoesNotReplaceDocument() {
    a.handleIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("javascript:alert(1)")));
    assertNull(a.current);
    assertTrue(a.store.documents(true).isEmpty());
    assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing());
  }

  @Test
  public void filteredFolderRowsFitAndroidListView() throws Exception {
    a.folderList = new ListView(a);
    DirectoryIndex index =
        DirectoryIndex.build(
            a,
            "file:///test-list-view",
            "",
            new android.os.CancellationSignal(),
            n -> {},
            (cancel, visitor) -> {
              visitor.entry(
                  new StorageAccess.Entry(
                      "images", "", Uri.parse("content://documents/images"), true));
              visitor.entry(
                  new StorageAccess.Entry(
                      "index.html", "text/html", Uri.parse("content://documents/index"), false));
            });
    a.directoryAdapter = new DirectoryAdapter(a, index, row -> {}, null);
    a.folderList.setAdapter(a.directoryAdapter);
    a.directoryAdapter.filter("INDEX", () -> {});
    await(() -> a.directoryAdapter.getCount() == 1);
    View row = a.directoryAdapter.getView(0, null, a.folderList);
    assertTrue(row.getLayoutParams() instanceof AbsListView.LayoutParams);
    a.folderList.measure(
        View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
    a.folderList.layout(0, 0, 360, 600);
  }

  @Test
  public void themeChangesRetainLibrary() {
    DocRef r = new DocRef("content://documents/document/readme");
    r.name = "Readme";
    a.store.places.add(r, "Place", "", BookmarkStore.kind(r), false, 0, -1);
    for (int theme : new int[] {1, 2, 0}) {
      a.prefs.edit().putInt("theme", theme).apply();
      a.applyTheme();
      assertEquals(a.isDark(), a.dark);
      AppPalette palette = AppPalette.forMode(a.dark);
      assertEquals(palette.background(), a.bg);
      assertEquals(palette.foreground(), a.fg);
      assertEquals(palette.accent(), a.accent);
      android.util.TypedValue color = new android.util.TypedValue();
      assertTrue(a.getTheme().resolveAttribute(android.R.attr.colorAccent, color, true));
      assertEquals(palette.accent(), color.data);
      assertEquals(1, a.store.documents(false).size());
    }
  }

  public static void assertNoVisibleLabels(View view) {
    assertFalse("Bottom tabs must contain icons only", view instanceof TextView);
    if (view instanceof ViewGroup group) {
      for (int i = 0; i < group.getChildCount(); i++) assertNoVisibleLabels(group.getChildAt(i));
    }
  }

  @Test
  public void iconOnlyTabsRemainAccessibleAndNavigate() {
    int[] names = {R.string.home, R.string.folders, R.string.bookmarks, R.string.history};
    String[] destinations = {"home", "folders", "bookmarks", "history"};
    for (int i = 0; i < names.length; i++) {
      View tab = a.bottom.getChildAt(i);
      assertNoVisibleLabels(tab);
      assertEquals(a.getString(names[i]), tab.getContentDescription());
      assertEquals(a.getString(names[i]), tab.getTooltipText());
      assertTrue(tab.isClickable());
      assertTrue(tab.isFocusable());
      assertTrue(tab.getMinimumHeight() >= a.dp(48));
      tab.performClick();
      assertEquals(destinations[i], a.screen);
      View selected = a.bottom.getChildAt(i);
      android.view.accessibility.AccessibilityNodeInfo info =
          selected.createAccessibilityNodeInfo();
      assertTrue(info.isSelected());
      assertTrue(info.isCheckable());
      assertTrue(info.isChecked());
      info.recycle();
    }
  }

  @Test
  public void launcherHasAdaptiveLayers() {
    assertTrue(
        a.getDrawable(R.mipmap.ic_launcher)
            instanceof android.graphics.drawable.AdaptiveIconDrawable);
    android.graphics.drawable.AdaptiveIconDrawable icon =
        (android.graphics.drawable.AdaptiveIconDrawable) a.getDrawable(R.mipmap.ic_launcher);
    assertNotNull(icon.getForeground());
    assertNotNull(icon.getBackground());
  }
}
