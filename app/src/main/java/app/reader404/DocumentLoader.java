package app.reader404;

import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.util.*;
import java.util.regex.*;

/** Prepares local documents away from the UI thread; the caller owns the result. */
final class DocumentLoader {
  static final long PDF_LIMIT = 256L * 1024 * 1024;

  interface PdfFactory {
    PdfEngine open(File file, String password) throws Exception;
  }

  final Context context;
  final StorageAccess storage;
  final LibraryStore store;
  final PdfFactory factory;

  DocumentLoader(Context context, StorageAccess storage, LibraryStore store, PdfFactory factory) {
    this.context = context;
    this.storage = storage;
    this.store = store;
    this.factory = factory;
  }

  record Prepared(
      DocRef ref,
      boolean text,
      boolean archive,
      boolean dependencies,
      File cache,
      PdfEngine pdf,
      ChmBook chm) {
    void discard() {
      if (pdf != null) pdf.close();
      if (chm != null) chm.close();
      if (cache != null) cache.delete();
    }
  }

  void copyPdf(Uri uri, File target) throws Exception {
    copyContainer(uri, target, true);
  }

  void copyContainer(Uri uri, File target, boolean pdf) throws Exception {
    String invalid = pdf ? "pdf_invalid" : "chm_invalid";
    java.net.HttpURLConnection connection = null;
    InputStream input;
    if ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) {
      java.net.URL url = new java.net.URL(uri.toString());
      for (int redirects = 0; ; redirects++) {
        if (!Arrays.asList("http", "https").contains(url.getProtocol()))
          throw new IOException(invalid);
        connection = (java.net.HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(20000);
        connection.setInstanceFollowRedirects(false);
        int status = connection.getResponseCode();
        if (status >= 300 && status < 400) {
          String location = connection.getHeaderField("Location");
          connection.disconnect();
          if (location == null || redirects >= 5) throw new IOException(invalid);
          url = new java.net.URL(url, location);
          continue;
        }
        if (status != 200) {
          connection.disconnect();
          throw new IOException(invalid);
        }
        break;
      }
      input = connection.getInputStream();
    } else input = storage.open(uri);
    try (InputStream in = input;
        OutputStream out = new FileOutputStream(target)) {
      byte[] head = readHead(in, 1024);
      boolean magic =
          !pdf
              && head.length >= 4
              && head[0] == 'I'
              && head[1] == 'T'
              && head[2] == 'S'
              && head[3] == 'F';
      for (int i = 0; i + 5 <= head.length; i++)
        if (pdf
            && head[i] == '%'
            && head[i + 1] == 'P'
            && head[i + 2] == 'D'
            && head[i + 3] == 'F'
            && head[i + 4] == '-') {
          magic = true;
          break;
        }
      if (!magic) throw new IOException(invalid);
      out.write(head);
      long total = head.length;
      byte[] buffer = new byte[32768];
      int n;
      while ((n = in.read(buffer)) != -1) {
        if (Thread.interrupted()) throw new InterruptedException();
        total += n;
        if (total > PDF_LIMIT) throw new IOException(pdf ? "pdf_limit" : "chm_limit");
        out.write(buffer, 0, n);
      }
    } finally {
      if (connection != null) connection.disconnect();
    }
  }

  Prepared prepare(DocRef ref, int epoch, String password) throws Exception {
    DocRef r = ref.copy();
    r.title = "";
    Uri uri = Uri.parse(r.uri);
    if (!r.tree.isEmpty() && "content".equals(uri.getScheme())) {
      uri = storage.resolve(r.tree, r.path);
      r.uri = uri.toString();
    }
    if (!"http".equals(uri.getScheme()) && !"https".equals(uri.getScheme())) {
      r.name = storage.name(uri);
      if (r.mime.isEmpty()) r.mime = storage.mime(uri);
    }
    if (DocumentKind.pdf(r.name, r.mime)
        || DocumentKind.extension(uri.getLastPathSegment() == null ? "" : uri.getLastPathSegment())
            .equals("pdf")) {
      boolean remote = "http".equals(uri.getScheme()) || "https".equals(uri.getScheme());
      if (r.name.isEmpty()) r.name = remote ? uri.getLastPathSegment() : storage.name(uri);
      r.mime = "application/pdf";
      File file = File.createTempFile("pdf-" + epoch + "-", ".pdf", context.getCacheDir());
      try {
        copyPdf(uri, file);
        PdfEngine engine = factory.open(file, password);
        if (!engine.title().isEmpty()) r.title = engine.title();
        return new Prepared(r, false, false, false, file, engine, null);
      } catch (Exception | LinkageError e) {
        file.delete();
        if (e instanceof LinkageError) throw new IOException("pdf_engine", e);
        throw e;
      }
    }
    if (DocumentKind.chm(r.name, r.mime)
        || DocumentKind.extension(uri.getLastPathSegment() == null ? "" : uri.getLastPathSegment())
            .equals("chm")) {
      if (r.name.isEmpty()) r.name = uri.getLastPathSegment();
      r.mime = "application/vnd.ms-htmlhelp";
      File file = File.createTempFile("chm-" + epoch + "-", ".chm", context.getCacheDir());
      ChmBook book = null;
      try {
        copyContainer(uri, file, false);
        book =
            new ChmBook(
                file,
                r.name,
                fingerprint ->
                    context
                        .getSharedPreferences("preferences", Context.MODE_PRIVATE)
                        .getString("chm_encoding_" + fingerprint, ""));
        r.title = book.title;
        if (r.chmPath.isEmpty() || book.entry(r.chmPath) == null) {
          r.chmPath = book.home;
          r.fragment = book.homeFragment;
          r.x = r.y = r.codeY = 0;
        }
        return new Prepared(r, false, false, false, file, null, book);
      } catch (Exception e) {
        if (book != null) book.close();
        file.delete();
        if (e instanceof java.util.concurrent.CancellationException
            || e instanceof SecurityException) throw e;
        throw new IOException(
            e.getMessage() != null
                    && (e.getMessage().equals("chm_no_pages") || e.getMessage().equals("chm_limit"))
                ? e.getMessage()
                : "chm_invalid",
            e);
      }
    }
    if ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) {
      if (r.name.isEmpty()) r.name = uri.getHost();
      return new Prepared(r, false, false, false, null, null, null);
    }
    String ext = DocumentKind.extension(r.name);
    boolean isArchive = DocumentKind.archive(r.name, r.mime),
        isText = DocumentKind.text(r.name, r.mime);
    if (!isArchive
        && !DocumentKind.supported(r.name)
        && !Arrays.asList(
                "text/html",
                "application/xhtml+xml",
                "application/xml",
                "text/xml",
                "image/svg+xml",
                "text/plain",
                "text/css",
                "text/javascript",
                "application/javascript",
                "application/json")
            .contains(r.mime)) throw new IOException("unsupported");
    byte[] head;
    try (InputStream in = storage.open(uri)) {
      head = readHead(in, 8192);
    }
    String encoding = TextCodec.encoding(head);
    String sample = new String(head, java.nio.charset.Charset.forName(encoding));
    if (!encoding.startsWith("UTF-16") && sample.indexOf(0) >= 0)
      throw new IOException("unsupported");
    File cache = null;
    if (isArchive) {
      byte[] bytes;
      try {
        bytes = TextCodec.read(storage.open(uri), TextCodec.ARCHIVE_LIMIT);
      } catch (IOException e) {
        if ("limit".equals(e.getMessage())) throw new IOException("archive_limit");
        throw e;
      }
      if (!TextCodec.isArchive(bytes)) throw new IOException("archive");
      cache = new File(context.getCacheDir(), "archive-" + epoch + ".mht");
      try (FileOutputStream out = new FileOutputStream(cache)) {
        out.write(bytes);
      }
    }
    if (r.tree.isEmpty() && "content".equals(uri.getScheme()))
      for (LibraryStore.Folder f : store.folders()) {
        String path = storage.relative(f.uri(), uri);
        if (path != null) {
          r.tree = f.uri();
          r.path = path;
          break;
        }
      }
    Matcher title = Pattern.compile("(?is)<title\\b[^>]*>(.*?)</title>").matcher(sample);
    if (!isArchive && title.find())
      r.title =
          android.text.Html.fromHtml(title.group(1), android.text.Html.FROM_HTML_MODE_LEGACY)
              .toString()
              .trim();
    return new Prepared(
        r,
        isText,
        isArchive,
        !isText && !isArchive && r.tree.isEmpty() && TextCodec.localDependencies(sample),
        cache,
        null,
        null);
  }

  static byte[] readHead(InputStream in, int limit) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] b = new byte[Math.min(8192, limit)];
    int n;
    while (out.size() < limit && (n = in.read(b, 0, Math.min(b.length, limit - out.size()))) != -1)
      out.write(b, 0, n);
    return out.toByteArray();
  }
}
