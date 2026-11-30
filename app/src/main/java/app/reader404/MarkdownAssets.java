package app.reader404;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.json.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;

/** Only packaged, nonce-authorized scripts execute. Documents never receive a Java bridge. */
final class MarkdownAssets {
  static final String ORIGIN = "https://markdown.reader404.invalid/";

  static boolean owns(Uri uri) {
    return "https".equals(uri.getScheme()) && "markdown.reader404.invalid".equals(uri.getHost());
  }

  static WebResourceResponse intercept(android.content.Context context, Uri uri) {
    try {
      if (!owns(uri)) return SiteServer.denied();
      String path = uri.getPath();
      if (path == null
          || !path.matches("/[a-zA-Z0-9_./-]+")
          || Arrays.asList(path.split("/")).contains("..")
          || !path.matches(".*\\.(js|css|woff2?|ttf)$")) return SiteServer.denied();
      String mime =
          path.endsWith(".js")
              ? "application/javascript"
              : path.endsWith(".css")
                  ? "text/css"
                  : path.endsWith(".ttf")
                      ? "font/ttf"
                      : path.endsWith(".woff2") ? "font/woff2" : "font/woff";
      return new WebResourceResponse(
          mime,
          mime.startsWith("font/") ? null : "UTF-8",
          200,
          "OK",
          Map.of(
              "Access-Control-Allow-Origin",
              "*",
              "Cache-Control",
              "max-age=86400",
              "X-Content-Type-Options",
              "nosniff"),
          context.getAssets().open("md" + path));
    } catch (IOException failure) {
      return SiteServer.denied();
    }
  }

  static void decorate(Document doc, BookContent book) {
    doc.select("html").attr("lang", book.readerLanguage);
    doc.body().addClass("reader-md");
    for (String file : List.of("katex/katex.min.css", "reader.css"))
      doc.head().appendElement("link").attr("rel", "stylesheet").attr("href", ORIGIN + file);
    for (String file :
        List.of("katex/katex.min.js", "mermaid.min.js", "highlight.min.js", "reader.js"))
      doc.head()
          .appendElement("script")
          .attr("nonce", book.readerNonce)
          .attr("src", ORIGIN + file)
          .attr("defer", "");
  }

  static String css(AppPalette p) {
    boolean dark = p.dark();
    return "body{--md-dark:"
        + (dark ? 1 : 0)
        + ";--md-accent:"
        + AppPalette.css(p.accent())
        + ";--md-code-bg:"
        + AppPalette.css(p.codeBackground())
        + ";--md-code-fg:"
        + AppPalette.css(p.codeText())
        + ";--md-border:"
        + AppPalette.css(p.outline())
        + ";--md-token:"
        + AppPalette.css(p.codeToken())
        + ";--md-string:"
        + (dark ? "#A8D8B0" : "#387044")
        + ";--md-number:"
        + (dark ? "#E4BC85" : "#9B581A")
        + "}";
  }

  static boolean prompt(
      BookReaderSession reader, String url, String message, String payload, JsPromptResult result) {
    if (!"reader404-md-v1".equals(message)) return false;
    result.confirm("");
    if (url == null) return true;
    if (reader.closed
        || !reader.app.screen.equals("home")
        || !reader.book.format.equals("md")
        || !reader.book.host.equals(Uri.parse(url).getHost())
        || !reader.app.current.chmPath.equals(Uri.parse(url).getPath())) return true;
    int token = reader.loadToken;
    try {
      if (payload == null || payload.length() > 1500000) throw new IllegalArgumentException();
      JSONObject data = new JSONObject(payload);
      String action = data.optString("action"), id = data.optString("id");
      String source = data.optString("source"), html = data.optString("html");
      if (!id.matches("[0-9]{1,6}") || !(action.equals("open") || action.equals("copy")))
        return true;
      if (source.length() > 262144 || html.length() > 1024 * 1024) {
        reader.app.toast(R.string.md_block_limit);
        return true;
      }
      reader.app.main.post(
          () -> {
            if (!reader.active() || token != reader.loadToken) return;
            if (action.equals("copy")) {
              ((android.content.ClipboardManager)
                      reader.app.getSystemService(Context.CLIPBOARD_SERVICE))
                  .setPrimaryClip(ClipData.newPlainText("404reader", source));
              reader.app.toast(R.string.copied);
            } else viewer(reader, source, html, data.optString("kind"));
          });
    } catch (Exception failure) {
      reader.app.toast(R.string.open_error);
    }
    return true;
  }

  static final String EXPANDED_URL = "https://inspector.reader404.invalid/expanded.html";

  static WebViewClient expandedClient(MainActivity app, byte[] document) {
    return new WebViewClient() {
      @Override
      public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
        if (EXPANDED_URL.equals(request.getUrl().toString())
            && request.isForMainFrame()
            && "GET".equals(request.getMethod()))
          return new WebResourceResponse(
              "text/html",
              "UTF-8",
              200,
              "OK",
              Map.of("Cache-Control", "no-store", "X-Content-Type-Options", "nosniff"),
              new ByteArrayInputStream(document));
        return intercept(app, request.getUrl());
      }

      @Override
      public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
        return !(request.isForMainFrame()
            && EXPANDED_URL.equals(request.getUrl().toString())
            && "GET".equals(request.getMethod()));
      }

      @Override
      public void onReceivedSslError(
          WebView view, SslErrorHandler handler, android.net.http.SslError error) {
        handler.cancel();
      }
    };
  }

  static boolean action(BookReaderSession reader, Uri uri) {
    boolean legacy = "reader404-md".equals(uri.getScheme());
    if (!legacy && !(owns(uri) && uri.getPath() != null && uri.getPath().startsWith("/action/")))
      return false;
    if (!reader.book.format.equals("md") || reader.closed) return true;
    var parts = uri.getPathSegments();
    String action = legacy ? uri.getHost() : parts.size() == 3 ? parts.get(1) : "";
    String id = uri.getLastPathSegment();
    if ((!"copy".equals(action) && !"open".equals(action))
        || id == null
        || !id.matches("[0-9]{1,6}")) return true;
    String script =
        "(function(){var b=document.querySelector('[data-md-id=\""
            + id
            + "\"]');if(!b)return null;var"
            + " r=b.querySelector('.md-raw'),v=b.querySelector('.md-view');return"
            + " JSON.stringify({kind:b.getAttribute('data-md-kind'),source:r?r.value.substring(1):'',html:v?v.innerHTML:''})})()";
    int token = reader.loadToken;
    reader.view.evaluateJavascript(
        script,
        value -> {
          if (reader.closed || reader.app.readerSession != reader || token != reader.loadToken)
            return;
          try {
            Object decoded = new JSONTokener(value).nextValue();
            JSONObject data = new JSONObject(String.valueOf(decoded));
            String source = data.optString("source"), html = data.optString("html");
            if (source.length() > 262144 || html.length() > 1024 * 1024) {
              reader.app.toast(R.string.md_block_limit);
              return;
            }
            if ("copy".equals(action)) {
              ((android.content.ClipboardManager)
                      reader.app.getSystemService(Context.CLIPBOARD_SERVICE))
                  .setPrimaryClip(ClipData.newPlainText("404reader", source));
              reader.app.toast(R.string.copied);
            } else viewer(reader, source, html, data.optString("kind"));
          } catch (Exception failure) {
            reader.app.toast(R.string.open_error);
          }
        });
    return true;
  }

  static void viewer(BookReaderSession reader, String source, String html) {
    viewer(reader, source, html, "");
  }

  static void viewer(BookReaderSession reader, String source, String html, String kind) {
    var app = reader.app;
    if (reader.toolDialog != null && reader.toolDialog.isShowing()) reader.toolDialog.dismiss();
    Document safe = Jsoup.parseBodyFragment(html);
    safe.select("script,iframe,object,embed,form,base,link,meta").remove();
    for (Element e : safe.getAllElements())
      for (Attribute a : new ArrayList<>(e.attributes().asList()))
        if (a.getKey().toLowerCase(Locale.ROOT).startsWith("on")
            || a.getKey().equalsIgnoreCase("srcdoc")
            || a.getValue().trim().toLowerCase(Locale.ROOT).startsWith("javascript:"))
          e.removeAttr(a.getKey());
    for (Element svg : safe.select("svg")) {
      String[] vb = svg.attr("viewBox").trim().split("[ ,]+");
      if (vb.length == 4)
        try {
          float w = Math.min(8192, Math.max(1, Float.parseFloat(vb[2]))),
              h = Math.min(8192, Math.max(1, Float.parseFloat(vb[3])));
          svg.attr("width", Float.toString(w))
              .attr("height", Float.toString(h))
              .attr("style", "width:" + w + "px;height:" + h + "px;max-width:none");
        } catch (NumberFormatException ignored) {
        }
    }
    Dialog dialog = new Dialog(app, android.R.style.Theme_Material_Light_NoActionBar);
    reader.toolDialog = dialog;
    LinearLayout root = app.column();
    root.setBackgroundColor(app.bg);
    LinearLayout bar = app.row();
    WebView web = new WebView(app);
    WebSettings settings = web.getSettings();
    settings.setJavaScriptEnabled(false);
    settings.setAllowFileAccess(false);
    settings.setAllowContentAccess(false);
    settings.setBlockNetworkLoads(true);
    settings.setSupportZoom(true);
    settings.setBuiltInZoomControls(true);
    settings.setDisplayZoomControls(false);
    settings.setUseWideViewPort(true);
    settings.setLoadWithOverviewMode(false);
    web.setBackgroundColor(ReadingTheme.palette(app).background());
    web.setWebViewClient(
        new WebViewClient() {
          @Override
          public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
            return intercept(app, req.getUrl());
          }

          @Override
          public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            return true;
          }
        });
    WebView raw = new WebView(app);
    app.configure(raw, true);
    byte[] codeDocument;
    try {
      codeDocument =
          CodeRenderer.render(source, ReadingTheme.palette(app))
              .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    } catch (Exception failure) {
      raw.destroy();
      web.destroy();
      app.toast(R.string.md_block_limit);
      return;
    }
    raw.setWebViewClient(
        new SourceViewClient(codeDocument, () -> {}, () -> app.toast(R.string.open_error)));
    raw.loadUrl(SourceViewClient.DOCUMENT_URL);
    raw.setVisibility(android.view.View.GONE);
    bar.addView(app.button(R.string.close, dialog::dismiss));
    bar.addView(
        app.button(
            R.string.md_source,
            () -> {
              boolean show = raw.getVisibility() != android.view.View.VISIBLE;
              raw.setVisibility(show ? android.view.View.VISIBLE : android.view.View.GONE);
              web.setVisibility(show ? android.view.View.GONE : android.view.View.VISIBLE);
            }));
    bar.addView(
        app.button(
            R.string.copy,
            () -> {
              ((android.content.ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE))
                  .setPrimaryClip(ClipData.newPlainText("404reader", source));
              app.toast(R.string.copied);
            }));
    for (int i = 0; i < bar.getChildCount(); i++) {
      android.view.View button = bar.getChildAt(i);
      button.setLayoutParams(new LinearLayout.LayoutParams(0, app.dp(48), 1));
      if (button instanceof TextView text) {
        text.setSingleLine(true);
        text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        text.setMinWidth(0);
        text.setMinimumWidth(0);
      }
    }
    root.addView(bar);
    root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
    root.addView(raw, new LinearLayout.LayoutParams(-1, 0, 1));
    dialog.setContentView(root);
    dialog.setOnDismissListener(
        d -> {
          WrapTransition.cancel(web);
          WrapTransition.cancel(raw);
          web.destroy();
          raw.destroy();
        });
    dialog.show();
    if (dialog.getWindow() != null) dialog.getWindow().setLayout(-1, -1);
    String document;
    if ("code".equals(kind)) {
      CodeLayout.attach(web);
      document =
          safe.select("code.hljs").isEmpty()
              ? new String(codeDocument, java.nio.charset.StandardCharsets.UTF_8)
              : expandedDocument(
                      "<section class='md-code'>" + safe.body().html() + "</section>",
                      ReadingTheme.palette(app))
                  .replace("</style>", CodeLayout.CSS + "</style>");
    } else document = expandedDocument(safe.body().html(), ReadingTheme.palette(app));
    document =
        document.replace(
            "<head>",
            "<head><meta http-equiv='Content-Security-Policy' content=\"default-src 'none';"
                + " script-src 'none'; style-src 'unsafe-inline' "
                + ORIGIN
                + ";font-src "
                + ORIGIN
                + ";img-src data:\">");
    web.setWebViewClient(
        expandedClient(app, document.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    web.loadUrl(EXPANDED_URL);
  }

  static String expandedDocument(String html, AppPalette palette) {
    return "<!doctype html><html><head><meta charset='utf-8'><meta name='viewport'"
               + " content='width=device-width,initial-scale=1,minimum-scale=0.1,maximum-scale=16,user-scalable=yes'><link"
               + " rel='stylesheet' href='"
        + ORIGIN
        + "katex/katex.min.css'>"
        + "<link rel='stylesheet' href='"
        + ORIGIN
        + "reader.css'><style>"
        + "body{margin:16px;background:"
        + AppPalette.css(palette.background())
        + ";color:"
        + AppPalette.css(palette.foreground())
        + ";width:max-content;min-width:calc(100% - 32px);font:18px/1.5 sans-serif}"
        + "table{border-collapse:collapse;table-layout:auto;width:max-content;max-width:none}"
        + "th,td{border:1px solid "
        + AppPalette.css(palette.outline())
        + ";padding:.6em;min-width:7em;max-width:24em;overflow-wrap:anywhere}"
        + "svg{max-width:none!important}.katex{white-space:nowrap}.katex-display{text-align:left}"
        + css(palette)
        + "</style></head><body class='reader-md'>"
        + html
        + "</body></html>";
  }
}
