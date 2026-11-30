package app.reader404;

import android.net.Uri;
import android.webkit.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Only user-granted trees and the selected standalone URI are served. No JS bridge. */
final class SiteServer {
  static final String SUFFIX = ".site.reader404.invalid";
  final StorageAccess storage;
  final Map<String, String> trees = new java.util.concurrent.ConcurrentHashMap<>();
  volatile DocRef single;
  volatile boolean network;
  volatile ReadingStyle readingStyle;
  volatile String archiveFile = "";
  volatile Runnable missingLocal;

  SiteServer(StorageAccess s) {
    storage = s;
  }

  static String treeHost(String tree) {
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-256").digest(tree.getBytes(StandardCharsets.UTF_8));
      StringBuilder out = new StringBuilder("t");
      for (int i = 0; i < 12; i++) out.append(String.format(Locale.ROOT, "%02x", hash[i]));
      return out + SUFFIX;
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  String url(DocRef r) {
    if (r.uri.startsWith("http:") || r.uri.startsWith("https:")) return r.uri;
    String host;
    if (r.tree.isEmpty()) {
      single = r.copy();
      host = "single" + SUFFIX;
    } else {
      host = treeHost(r.tree);
      trees.put(host, r.tree);
    }
    String path = r.tree.isEmpty() ? r.name : r.path;
    return new Uri.Builder()
        .scheme("https")
        .authority(host)
        .encodedPath("/" + Uri.encode(path, "/"))
        .fragment(r.fragment.isEmpty() ? null : r.fragment)
        .build()
        .toString();
  }

  boolean internal(Uri u) {
    return u.getHost() != null && u.getHost().endsWith(SUFFIX);
  }

  DocRef reference(Uri u) throws IOException {
    String path = SafePaths.normalize(u.getPath() == null ? "" : u.getPath());
    DocRef r;
    if (("single" + SUFFIX).equals(u.getHost())) {
      DocRef s = single;
      if (s == null || !path.equals(s.name)) {
        Runnable callback = missingLocal;
        if (callback != null) callback.run();
        throw new FileNotFoundException();
      }
      r = s.copy();
    } else {
      String tree = trees.get(u.getHost());
      if (tree == null) throw new FileNotFoundException();
      Uri uri = storage.resolve(tree, path);
      r = new DocRef(uri.toString());
      r.tree = tree;
      r.path = path;
      r.name = storage.name(uri);
      r.mime = storage.mime(uri);
    }
    r.fragment = u.getFragment() == null ? "" : u.getFragment();
    return r;
  }

  WebResourceResponse intercept(Uri u) {
    try {
      if (internal(u)) {
        DocRef r = reference(u);
        Uri uri = Uri.parse(r.uri);
        String mime = DocumentKind.mime(r.name);
        if (mime.equals("application/octet-stream") && !r.mime.isEmpty()) mime = r.mime;
        String encoding = null;
        InputStream in = storage.open(uri);
        ReadingStyle theme = readingStyle;
        if (theme != null && (mime.equals("text/html") || mime.equals("application/xhtml+xml"))) {
          try {
            byte[] original = TextCodec.read(in, BookContent.HTML_LIMIT);
            in =
                new ByteArrayInputStream(
                    theme.html(TextCodec.decode(original)).getBytes(StandardCharsets.UTF_8));
            encoding = "UTF-8";
            mime = "text/html";
          } catch (IOException tooLargeOrUnknownEncoding) {
            in = storage.open(uri); // Native DOM styling remains available for larger pages.
          }
        }
        if (encoding == null
            && (mime.startsWith("text/")
                || mime.contains("xml")
                || mime.contains("json")
                || mime.contains("javascript"))) {
          BufferedInputStream buffered = new BufferedInputStream(in);
          buffered.mark(8192);
          byte[] b = DocumentLoader.readHead(buffered, 8192);
          buffered.reset();
          encoding = TextCodec.encoding(b);
          in = buffered;
        }
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "no-store");
        headers.put("X-Content-Type-Options", "nosniff");
        if (!network)
          headers.put(
              "Content-Security-Policy",
              "default-src 'self' data: blob: 'unsafe-inline' 'unsafe-eval'; connect-src 'none';"
                  + " worker-src 'none'; frame-src 'self' data: blob:; form-action 'none'; base-uri"
                  + " 'self'");
        return new WebResourceResponse(mime, encoding, 200, "OK", headers, in);
      }
      if ("file".equals(u.getScheme())) {
        if (!archiveFile.isEmpty() && archiveFile.equals(u.getPath())) return null;
        return denied();
      }
      if ("content".equals(u.getScheme())) return denied();
      if (("http".equals(u.getScheme()) || "https".equals(u.getScheme())) && !network)
        return denied();
      return null;
    } catch (Exception e) {
      return denied();
    }
  }

  static WebResourceResponse denied() {
    return new WebResourceResponse(
        "text/plain",
        "UTF-8",
        403,
        "Access denied",
        Collections.singletonMap("Cache-Control", "no-store"),
        new ByteArrayInputStream(new byte[0]));
  }
}
