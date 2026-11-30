package app.reader404;

import static org.junit.Assert.*;

import android.app.*;
import android.net.Uri;
import android.view.*;
import android.webkit.WebView;
import android.widget.*;
import java.io.*;
import java.nio.file.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 29,
    shadows = {ActivityTest.Workers.class, ReaderInteractionTest.Prompt.class})
public class MarkdownActivityTest {
  org.robolectric.android.controller.ActivityController<MainActivity> controller;
  MainActivity a;
  BookReaderSession reader;

  @Before
  public void setup() throws Exception {
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    a = controller.get();
    File f = new File(a.getFilesDir(), "markdown-extended.md");
    Files.copy(
        Path.of("../testdata/books/markdown-extended.md"),
        f.toPath(),
        StandardCopyOption.REPLACE_EXISTING);
    a.openUri(Uri.fromFile(f), "text/markdown");
    await(() -> a.readerSession instanceof BookReaderSession);
    reader = (BookReaderSession) a.readerSession;
    reader.view.getWebViewClient().onPageFinished(reader.view, reader.view.getUrl());
  }

  void await(java.util.function.BooleanSupplier yes) throws Exception {
    long end = System.currentTimeMillis() + 6000;
    while (System.currentTimeMillis() < end) {
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      if (yes.getAsBoolean()) return;
      Thread.sleep(10);
    }
    fail("Timed out");
  }

  @After
  public void close() {
    controller.pause().stop().destroy();
  }

  static android.webkit.WebResourceRequest request(String url, boolean main) {
    return (android.webkit.WebResourceRequest)
        java.lang.reflect.Proxy.newProxyInstance(
            MarkdownActivityTest.class.getClassLoader(),
            new Class[] {android.webkit.WebResourceRequest.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "getUrl" -> Uri.parse(url);
                  case "isForMainFrame", "hasGesture" -> main;
                  case "isRedirect" -> false;
                  case "getMethod" -> "GET";
                  case "getRequestHeaders" -> java.util.Map.of();
                  default -> null;
                });
  }

  static String expandedHtml(WebView web) {
    try {
      var response =
          web.getWebViewClient()
              .shouldInterceptRequest(web, request(MarkdownAssets.EXPANDED_URL, true));
      assertEquals(200, response.getStatusCode());
      return new String(response.getData().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  @Test
  public void nativeExpandedViewHasPinchZoomSourceCopyAndIndependentPosition() {
    String chapter = a.current.chmPath;
    float y = a.current.y;
    MarkdownAssets.viewer(
        reader,
        "a\tb\n1\t2",
        "<table><tr><th>A</th><th>B</th></tr><tr><td>1</td><td>2</td></tr></table><script>evil()</script>");
    Dialog d = reader.toolDialog;
    assertTrue(d.isShowing());
    LinearLayout root =
        (LinearLayout)
            ((android.view.ViewGroup) d.findViewById(android.R.id.content)).getChildAt(0);
    WebView web = (WebView) root.getChildAt(1);
    assertFalse(web.getSettings().getJavaScriptEnabled());
    assertTrue(web.getSettings().supportZoom());
    assertFalse(web.getSettings().getAllowFileAccess());
    assertTrue(web.getSettings().getBlockNetworkLoads());
    LinearLayout bar = (LinearLayout) root.getChildAt(0);
    bar.getChildAt(1).performClick();
    assertEquals(View.VISIBLE, root.getChildAt(2).getVisibility());
    bar.getChildAt(2).performClick();
    assertEquals(
        "a\tb\n1\t2",
        ((android.content.ClipboardManager)
                a.getSystemService(android.content.Context.CLIPBOARD_SERVICE))
            .getPrimaryClip()
            .getItemAt(0)
            .getText());
    assertTrue(reader.dismissTransientUI());
    assertEquals(chapter, a.current.chmPath);
    assertEquals(y, a.current.y, 0);
  }

  @Test
  public void mdFootnoteUsesPopupAcrossChapters() throws Exception {
    var b = (EbookBook) reader.book;
    var note =
        org.jsoup.Jsoup.parse(b.html(b.chapters.get(1))).selectFirst("[data-footnotes] li[id]");
    String before = a.current.chmPath;
    reader.open(new BookContent.Target(b.chapters.get(1), note.id()), "");
    await(() -> reader.toolDialog != null && reader.toolDialog.isShowing());
    assertEquals(before, a.current.chmPath);
  }

  @Test
  public void typographyReloadKeepsMdThemeAndCsp() {
    reader.reloadReading();
    assertTrue(reader.book.readerCss.contains("--md-dark"));
    var r = reader.intercept(Uri.parse(reader.view.getUrl()));
    assertEquals(200, r.getStatusCode());
    assertTrue(
        r.getResponseHeaders()
            .get("Content-Security-Policy")
            .contains("nonce-" + reader.book.readerNonce));
    assertEquals(
        200, reader.intercept(Uri.parse(MarkdownAssets.ORIGIN + "reader.js")).getStatusCode());
    assertTrue(MarkdownAssets.action(reader, Uri.parse("reader404-md:/not-a-host")));
  }

  @Test
  public void httpsTableAndCodeActionsOpenNativeViewerAndKeepSourceLiteral() throws Exception {
    for (String kind : new String[] {"table", "code"}) {
      assertTrue(MarkdownAssets.action(reader, Uri.parse(MarkdownAssets.ORIGIN + "action/open/4")));
      var callback = Shadows.shadowOf(reader.view).getLastEvaluatedJavascriptCallback();
      String html =
          kind.equals("table")
              ? "<table><tr><td>Wide table</td></tr></table>"
              : "<pre><code>code</code></pre>";
      var payload =
          new org.json.JSONObject()
              .put("kind", kind)
              .put("source", "long source\n  second line")
              .put("html", html);
      callback.onReceiveValue(org.json.JSONObject.quote(payload.toString()));
      assertNotNull(reader.toolDialog);
      LinearLayout root =
          (LinearLayout)
              ((ViewGroup) reader.toolDialog.findViewById(android.R.id.content)).getChildAt(0);
      WebView web = (WebView) root.getChildAt(1);
      String document = expandedHtml(web);
      assertTrue(document.contains("script-src 'none'"));
      assertFalse(document.contains("<script>"));
      assertTrue(
          kind.equals("table")
              ? document.contains("Wide table")
              : document.contains("class='line'"));
      if (kind.equals("code")) assertTrue(web.getSettings().getJavaScriptEnabled());
      assertTrue(reader.dismissTransientUI());
    }
  }

  @Test
  public void delayedBlockCallbackCannotOpenAfterPageChanges() throws Exception {
    MarkdownAssets.action(reader, Uri.parse(MarkdownAssets.ORIGIN + "action/open/1"));
    var callback = Shadows.shadowOf(reader.view).getLastEvaluatedJavascriptCallback();
    reader.loadToken++;
    callback.onReceiveValue(
        org.json.JSONObject.quote("{\"source\":\"old\",\"html\":\"<table></table>\"}"));
    assertNull(reader.toolDialog);
  }

  @Test
  public void expandedCodeKeepsLanguageHighlightingAndSourceLineNumbers() {
    MarkdownAssets.viewer(
        reader,
        "return value",
        "<pre><code class='hljs md-lines'><span class='md-line' data-line='1'><span"
            + " class='hljs-keyword'>return</span> value</span></code></pre>",
        "code");
    LinearLayout root =
        (LinearLayout)
            ((ViewGroup) reader.toolDialog.findViewById(android.R.id.content)).getChildAt(0);
    WebView web = (WebView) root.getChildAt(1);
    String document = expandedHtml(web);
    assertTrue(document.contains("hljs-keyword"));
    assertTrue(document.contains("md-line"));
    assertTrue(document.contains("body.code-wrap .md-line"));
    assertTrue(document.contains("script-src 'none'"));
    assertTrue(web.getSettings().getJavaScriptEnabled());
  }

  @Test
  public void expandUsesNativePromptWithoutNavigatingAndServesTheViewerFromMemory()
      throws Exception {
    String url = reader.view.getUrl();
    for (String kind : new String[] {"table", "code", "math", "mermaid"}) {
      var result =
          org.robolectric.util.ReflectionHelpers.callConstructor(
              android.webkit.JsPromptResult.class);
      String html =
          kind.equals("table")
              ? "<table><tr><td>Содержимое</td></tr></table>"
              : kind.equals("mermaid")
                  ? "<svg viewBox='0 0 20 20'><text>Схема</text></svg>"
                  : "<pre><code>text</code></pre>";
      var payload =
          new org.json.JSONObject()
              .put("action", "open")
              .put("id", "0")
              .put("kind", kind)
              .put("source", "  точный\tисходник\n")
              .put("html", html)
              .toString();
      assertTrue(
          reader
              .view
              .getWebChromeClient()
              .onJsPrompt(reader.view, url, "reader404-md-v1", payload, result));
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      assertEquals(url, reader.view.getUrl());
      assertNotNull(reader.toolDialog);
      LinearLayout root =
          (LinearLayout)
              ((ViewGroup) reader.toolDialog.findViewById(android.R.id.content)).getChildAt(0);
      WebView web = (WebView) root.getChildAt(1);
      assertEquals(MarkdownAssets.EXPANDED_URL, web.getUrl());
      assertTrue(expandedHtml(web).contains("script-src 'none'"));
      assertEquals(
          200,
          web.getWebViewClient()
              .shouldInterceptRequest(
                  web,
                  request(MarkdownAssets.ORIGIN + "katex/fonts/KaTeX_Main-Regular.woff2", false))
              .getStatusCode());
      assertEquals(
          403,
          web.getWebViewClient()
              .shouldInterceptRequest(web, request("https://example.com/external.css", false))
              .getStatusCode());
      reader.dismissTransientUI();
    }
  }

  @Test
  public void nativePromptRejectsDifferentOriginOrInactiveChapter() throws Exception {
    for (String url :
        new String[] {
          "https://example.com/chapter.html", MarkdownAssets.ORIGIN + "expanded.html"
        }) {
      var result =
          org.robolectric.util.ReflectionHelpers.callConstructor(
              android.webkit.JsPromptResult.class);
      assertTrue(
          MarkdownAssets.prompt(
              reader,
              url,
              "reader404-md-v1",
              "{\"action\":\"open\",\"id\":\"0\",\"html\":\"<table></table>\"}",
              result));
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      assertNull(reader.toolDialog);
    }
  }
}
