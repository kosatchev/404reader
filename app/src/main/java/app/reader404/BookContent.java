package app.reader404;

import android.net.Uri;
import java.io.*;
import java.nio.charset.*;
import java.util.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;

/** One offline HTML namespace shared by CHM, EPUB, FB2, Markdown and plain-text readers. */
abstract class BookContent implements AutoCloseable {
  static final int MEMBER_LIMIT = 32 * 1024 * 1024, HTML_LIMIT = 4 * 1024 * 1024;

  record Entry(String path, long length) {}

  record Target(String path, String fragment) {}

  record Topic(String title, Target target, int depth) {}

  final String fingerprint, host, forcedEncoding;
  final Map<String, Entry> entries = new LinkedHashMap<>();
  final Map<String, String> labels = new java.util.concurrent.ConcurrentHashMap<>();
  final List<Topic> contents = new ArrayList<>(), index = new ArrayList<>();
  final List<String> chapters = new ArrayList<>();
  final String format;
  String title, encoding = "windows-1252", home, homeFragment = "", author = "", cover = "";
  volatile String readerCss = "";
  volatile ReadingStyle readerStyle;
  final String readerNonce = java.util.UUID.randomUUID().toString();
  String readerLanguage = java.util.Locale.getDefault().getLanguage();
  volatile boolean closed;

  BookContent(
      File file, String name, String format, java.util.function.Function<String, String> preference)
      throws IOException {
    this(file, name, format, preference, null);
  }

  BookContent(
      File file,
      String name,
      String format,
      java.util.function.Function<String, String> preference,
      String originalFingerprint)
      throws IOException {
    if (file.length() > DocumentLoader.PDF_LIMIT) throw new IOException("book_limit");
    fingerprint =
        originalFingerprint == null
            ? OcrModels.hash(file, () -> Thread.currentThread().isInterrupted())
            : originalFingerprint;
    this.format = format;
    host = "b" + fingerprint.substring(0, 24) + "." + format + ".reader404.invalid";
    forcedEncoding = ChmTextCodec.option(preference.apply(fingerprint));
    title = name;
  }

  abstract byte[] read(String path, int limit) throws IOException;

  InputStream stream(String path) throws IOException {
    return new ByteArrayInputStream(read(path, MEMBER_LIMIT));
  }

  String mime(String path) {
    return DocumentKind.mime(path);
  }

  boolean isPage(String path) {
    return readable(path) || chapters.contains(path);
  }

  String note(Target target) throws IOException {
    return null;
  }

  boolean isNote(Target target) {
    return false;
  }

  void decorate(Document doc, String path) throws IOException {}

  @Override
  public abstract void close();

  static String key(String path) {
    return path.toLowerCase(Locale.ROOT);
  }

  static boolean readable(String path) {
    return Arrays.asList("html", "htm", "xhtml", "xht", "shtml", "txt")
        .contains(DocumentKind.extension(path));
  }

  static void check() {
    if (Thread.currentThread().isInterrupted())
      throw new java.util.concurrent.CancellationException();
  }

  Entry entry(String path) {
    return entries.get(key(path));
  }

  String label(String path) {
    return labels.getOrDefault(key(path), path.substring(path.lastIndexOf('/') + 1));
  }

  String firstExtension(String extension) {
    for (Entry e : entries.values())
      if (DocumentKind.extension(e.path()).equals(extension)) return e.path();
    return "";
  }

  List<String> searchChapters() {
    return chapters;
  }

  String searchIdentity() {
    return fingerprint + ":" + forcedEncoding + (format.equals("md") ? ":markdown-013" : "");
  }

  String decode(byte[] bytes) throws IOException {
    return ChmTextCodec.decode(bytes, encoding, forcedEncoding);
  }

  String source(String path) throws IOException {
    return decode(read(path, TextCodec.SOURCE_LIMIT));
  }

  String html(String path) throws IOException {
    return decode(read(path, HTML_LIMIT));
  }

  String plainText(String path) throws IOException {
    if (DocumentKind.extension(path).equals("txt")) return html(path);
    Document doc = Jsoup.parse(html(path));
    doc.select("script,style,noscript,object,iframe,[hidden],[aria-hidden=true]").remove();
    for (Element element : doc.select("[style]"))
      if (element.attr("style").replace(" ", "").toLowerCase(Locale.ROOT).contains("display:none"))
        element.remove();
    return doc.body().text();
  }

  static String normalize(String path) throws IOException {
    if (path.length() > 4096 || path.chars().anyMatch(c -> c < 32))
      throw new IOException("chm_path");
    Deque<String> parts = new ArrayDeque<>();
    for (String part : path.replace('\\', '/').split("/")) {
      if (part.isEmpty() || part.equals(".")) continue;
      if (part.equals("..")) {
        if (parts.isEmpty()) throw new IOException("chm_path");
        parts.removeLast();
      } else parts.addLast(part);
    }
    return "/" + String.join("/", parts);
  }

  String unescape(String raw) throws IOException {
    StringBuilder result = new StringBuilder();
    for (int i = 0; i < raw.length(); ) {
      if (raw.charAt(i) != '%') {
        result.append(raw.charAt(i++));
        continue;
      }
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      while (i + 2 < raw.length() && raw.charAt(i) == '%') {
        try {
          bytes.write(Integer.parseInt(raw.substring(i + 1, i + 3), 16));
        } catch (NumberFormatException e) {
          throw new IOException("chm_path", e);
        }
        i += 3;
      }
      if (bytes.size() == 0) throw new IOException("chm_path");
      try {
        result.append(TextCodec.decode(bytes.toByteArray(), "UTF-8"));
      } catch (IOException e) {
        result.append(ChmTextCodec.decode(bytes.toByteArray(), encoding, forcedEncoding));
      }
    }
    return result.toString();
  }

  Target target(String address, String from) throws IOException {
    String raw = address.trim().replace('\\', '/');
    int separator = raw.indexOf("::");
    if (separator >= 0) raw = raw.substring(separator + 2);
    Uri uri = Uri.parse(raw);
    if (uri.getScheme() != null) {
      if (!"https".equals(uri.getScheme()) || !host.equals(uri.getHost())) return null;
    } else if (uri.getHost() != null) return null;
    String encodedPath = uri.getEncodedPath();
    String path = encodedPath == null || encodedPath.isEmpty() ? from : unescape(encodedPath);
    if (!path.startsWith("/")) path = from.substring(0, from.lastIndexOf('/') + 1) + path;
    path = normalize(path);
    Entry entry = entry(path);
    if (entry != null) path = entry.path();
    return new Target(
        path, uri.getEncodedFragment() == null ? "" : unescape(uri.getEncodedFragment()));
  }

  String url(Target target) {
    return new Uri.Builder()
        .scheme("https")
        .authority(host)
        .path(target.path())
        .fragment(target.fragment().isEmpty() ? null : target.fragment())
        .build()
        .toString();
  }

  String renderedHtml(String path) throws IOException {
    Document doc = Jsoup.parse(html(path));
    doc.outputSettings().charset(StandardCharsets.UTF_8).prettyPrint(false);
    doc.select("meta[charset]").attr("charset", "UTF-8");
    for (Element meta : doc.select("meta[http-equiv]"))
      if (meta.attr("http-equiv").equalsIgnoreCase("content-type"))
        meta.attr("content", "text/html; charset=UTF-8");
    doc.head().prependElement("meta").attr("charset", "UTF-8");
    doc.select("base").remove();
    // Windows help controls do not have an Android implementation.
    doc.select("object[type=application/x-oleobject],object[type=text/sitemap]").remove();
    for (Element element : doc.getAllElements()) {
      for (String attribute : new String[] {"href", "src", "poster", "data"}) {
        if (!element.hasAttr(attribute)) continue;
        String value = element.attr(attribute);
        if (!value.contains("::") && !value.contains("\\")) continue;
        try {
          Target target = target(value, path);
          if (target != null) element.attr(attribute, url(target));
        } catch (IOException ignored) {
          element.removeAttr(attribute);
        }
      }
    }
    if (!format.equals("chm")) {
      doc.select(
              "script,iframe,frame,object,embed,form,base,meta[http-equiv=refresh],meta[http-equiv=content-security-policy]")
          .remove();
      for (Element element : doc.getAllElements())
        for (Attribute attribute : new ArrayList<Attribute>(element.attributes().asList())) {
          String name = attribute.getKey().toLowerCase(Locale.ROOT),
              value = attribute.getValue().trim().toLowerCase(Locale.ROOT);
          if (name.startsWith("on")
              || name.equals("srcdoc")
              || ((name.equals("href") || name.endsWith(":href") || name.equals("src"))
                  && value.startsWith("javascript:"))) element.removeAttr(attribute.getKey());
        }
    }
    decorate(doc, path);
    int anchor = 0;
    for (Element element : doc.select("p,li,h1,h2,h3,h4,h5,h6,blockquote,pre,img,.md-block"))
      element.attr("data-reader-anchor", String.valueOf(anchor++));
    if (!readerCss.isEmpty())
      doc.head().appendElement("style").attr("data-reader-style", "true").text(readerCss);
    ReadingStyle theme = readerStyle;
    if (theme != null) theme.apply(doc);
    return doc.outerHtml();
  }
}
