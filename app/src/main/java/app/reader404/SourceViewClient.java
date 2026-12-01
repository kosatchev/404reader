package app.reader404;

import app.reader404.formats.SiteServer;

import android.net.Uri;
import android.net.http.SslError;
import android.webkit.SslErrorHandler;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.ByteArrayInputStream;
import java.util.HashMap;
import java.util.Map;

/** Serves one rendered source document from memory, with no network or file access. */
public final class SourceViewClient extends WebViewClient {
  public static final String DOCUMENT_URL = "https://inspector.reader404.invalid/source.html";
  private final byte[] html;
  private final Runnable onReady;
  private final Runnable onError;
  private volatile boolean served;
  private boolean failed, completed;

  // The caller transfers ownership of these prepared, immutable bytes.
  public SourceViewClient(byte[] html, Runnable onReady, Runnable onError) {
    this.html = html;
    this.onReady = onReady;
    this.onError = onError;
  }

  private static boolean document(String url) {
    return url != null
        && DOCUMENT_URL.equals(Uri.parse(url).buildUpon().fragment(null).build().toString());
  }

  @Override
  public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
    return true;
  }

  @Override
  public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
    if (!request.isForMainFrame()
        || !"GET".equals(request.getMethod())
        || !document(request.getUrl().toString())) {
      return SiteServer.denied();
    }
    Map<String, String> headers = new HashMap<>();
    headers.put("Cache-Control", "no-store");
    headers.put("X-Content-Type-Options", "nosniff");
    headers.put(
        "Content-Security-Policy",
        "default-src 'none'; script-src 'none'; style-src 'unsafe-inline'; base-uri 'none';"
            + " form-action 'none'; frame-ancestors 'none'");
    served = true;
    return new WebResourceResponse(
        "text/html", "UTF-8", 200, "OK", headers, new ByteArrayInputStream(html));
  }

  @Override
  public void onPageFinished(WebView view, String url) {
    if (served && !failed && !completed && document(url)) {
      completed = true;
      onReady.run();
    }
  }

  private void fail() {
    if (failed) return;
    failed = true;
    onError.run();
  }

  @Override
  public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
    if (request.isForMainFrame()) fail();
  }

  @Override
  public void onReceivedHttpError(
      WebView view, WebResourceRequest request, WebResourceResponse response) {
    if (request.isForMainFrame()) fail();
  }

  @Override
  public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
    handler.cancel();
    fail();
  }
}
