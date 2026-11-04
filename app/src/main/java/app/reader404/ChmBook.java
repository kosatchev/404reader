package app.reader404;

import android.net.Uri;
import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;
import java.util.regex.*;
import org.jchmlib.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;

/** A single immutable CHM namespace; its files are never extracted into a shared directory. */
final class ChmBook implements AutoCloseable {
  static final int MEMBER_LIMIT = 32 * 1024 * 1024, HTML_LIMIT = 4 * 1024 * 1024;

  record Entry(String path, long length) {}

  record Target(String path, String fragment) {}

  record Topic(String title, Target target, int depth) {}

  final ChmFile decoder;
  final String fingerprint, host, forcedEncoding;
  final Map<String, Entry> entries = new LinkedHashMap<>();
  final Map<String, String> labels = new java.util.concurrent.ConcurrentHashMap<>();
  final List<Topic> contents = new ArrayList<>(), index = new ArrayList<>();
  final List<String> chapters = new ArrayList<>();
  String title, encoding, home, homeFragment = "";
  volatile boolean closed;

  ChmBook(File file, String name) throws IOException {
    this(file, name, fingerprint -> "");
  }

  ChmBook(File file, String name, java.util.function.Function<String, String> encodingPreference)
      throws IOException {
    if (file.length() < 96 || file.length() > DocumentLoader.PDF_LIMIT)
      throw new IOException("chm_invalid");
    fingerprint = OcrModels.hash(file, () -> Thread.currentThread().isInterrupted());
    host = "b" + fingerprint.substring(0, 24) + ".chm.reader404.invalid";
    forcedEncoding = ChmTextCodec.option(encodingPreference.apply(fingerprint));
    decoder = new ChmFile(file.getAbsolutePath());
    try {
      decoder.enumerate(
          ChmFile.CHM_ENUMERATE_ALL,
          unit -> {
            check();
            String path = unit.getPath();
            if (!path.startsWith("/")
                || path.startsWith("/#")
                || path.startsWith("/$")
                || path.endsWith("/")) return;
            try {
              path = normalize(path);
              entries.putIfAbsent(key(path), new Entry(path, unit.getLength()));
            } catch (IOException ignored) {
            }
          });
      if (entries.size() > 50000) throw new IOException("chm_limit");
      Map<Integer, byte[]> metadata = metadata();
      int language = 0;
      byte[] locale = metadata.get(4);
      if (locale != null && locale.length >= 4)
        language = ByteBuffer.wrap(locale).order(ByteOrder.LITTLE_ENDIAN).getInt();
      if (language == 0) {
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
          in.seek(20);
          language = Integer.reverseBytes(in.readInt());
        }
      }
      encoding = EncodingHelper.findEncoding(language);
      if (encoding == null || !Charset.isSupported(encoding)) encoding = "windows-1252";
      // Many Russian books carry the compiler's default English LCID.
      if (ChmTextCodec.western(encoding)) {
        byte[] rawTitle = metadata.get(3);
        if (rawTitle != null && ChmTextCodec.detect(rawTitle, encoding).equals("windows-1251"))
          encoding = "windows-1251";
      }
      if (ChmTextCodec.western(encoding) && forcedEncoding.isEmpty()) {
        int checked = 0;
        for (Entry page : entries.values()) {
          if (!readable(page.path()) || page.length() == 0) continue;
          if (checked++ >= 8) break;
          try {
            ByteBuffer prefix =
                decoder.retrieveObject(
                    decoder.resolveObject(page.path()), 0, Math.min(8192, page.length()));
            if (prefix == null) continue;
            byte[] header = new byte[prefix.remaining()];
            prefix.get(header);
            String declared = TextCodec.declaredEncoding(header);
            if (declared != null
                && !ChmTextCodec.western(declared)
                && !declared.equalsIgnoreCase("UTF-8")) {
              encoding = declared;
              break;
            }
          } catch (RuntimeException ignored) {
          }
        }
      }
      title = metadataText(metadata, 3);
      if (title.isEmpty()) title = name;
      for (Entry entry : entries.values()) if (readable(entry.path())) chapters.add(entry.path());
      if (chapters.isEmpty()) throw new IOException("chm_no_pages");
      if (chapters.size() > 20000) throw new IOException("chm_limit");
      String toc = metadataText(metadata, 0), idx = metadataText(metadata, 1);
      if (toc.isEmpty()) toc = firstExtension("hhc");
      if (idx.isEmpty()) idx = firstExtension("hhk");
      parseMap(toc, contents);
      parseMap(idx, index);
      LinkedHashSet<String> order = new LinkedHashSet<>();
      for (Topic topic : contents)
        if (topic.target() != null && readable(topic.target().path()))
          order.add(topic.target().path());
      order.addAll(chapters);
      chapters.clear();
      chapters.addAll(order);
      String defaultTopic = metadataText(metadata, 2);
      Target start = defaultTopic.isEmpty() ? null : target(defaultTopic, "/");
      home = start != null && entry(start.path()) != null ? start.path() : chapters.get(0);
      if (start != null && home.equals(start.path())) homeFragment = start.fragment();
      if (contents.isEmpty())
        for (String path : chapters) contents.add(new Topic(label(path), new Target(path, ""), 0));
      check();
    } catch (IOException | RuntimeException | Error failure) {
      decoder.close();
      throw failure;
    }
  }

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

  Map<Integer, byte[]> metadata() {
    Map<Integer, byte[]> result = new HashMap<>();
    try {
      ChmUnitInfo system = decoder.resolveObject("/#SYSTEM");
      if (system == null || system.getLength() > 2 * 1024 * 1024) return result;
      ByteBuffer b = decoder.retrieveObject(system);
      if (b == null || b.remaining() < 4) return result;
      b.order(ByteOrder.LITTLE_ENDIAN);
      b.getInt();
      while (b.remaining() >= 4) {
        int type = b.getShort() & 65535, length = b.getShort() & 65535;
        if (length > b.remaining()) break;
        byte[] value = new byte[length];
        b.get(value);
        result.put(type, value);
      }
    } catch (RuntimeException ignored) {
    }
    return result;
  }

  String metadataText(Map<Integer, byte[]> metadata, int type) {
    byte[] bytes = metadata.get(type);
    if (bytes == null) return "";
    int end = 0;
    while (end < bytes.length && bytes[end] != 0) end++;
    try {
      return decode(Arrays.copyOf(bytes, end)).trim();
    } catch (IOException ignored) {
      return "";
    }
  }

  synchronized byte[] read(String path, int limit) throws IOException {
    check();
    if (closed) throw new IOException("closed");
    Entry entry = entry(path);
    if (entry == null) throw new FileNotFoundException(path);
    if (entry.length() < 0 || entry.length() > limit) throw new IOException("chm_limit");
    if (entry.length() == 0) return new byte[0];
    try {
      ByteBuffer buffer = decoder.retrieveObject(decoder.resolveObject(entry.path()));
      if (buffer == null || buffer.remaining() != entry.length())
        throw new IOException("chm_invalid");
      byte[] data = new byte[buffer.remaining()];
      buffer.get(data);
      return data;
    } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
      throw new IOException("chm_invalid", e);
    }
  }

  InputStream stream(String path) throws IOException {
    Entry member = entry(path);
    if (member == null) throw new FileNotFoundException(path);
    if (member.length() > MEMBER_LIMIT) throw new IOException("chm_limit");
    return new InputStream() {
      long position;
      byte[] buffer = new byte[0];
      int at;
      boolean ended;

      boolean fill() throws IOException {
        if (ended) throw new IOException("closed");
        if (at < buffer.length) return true;
        if (position >= member.length()) return false;
        synchronized (ChmBook.this) {
          check();
          if (closed) throw new IOException("closed");
          int amount = (int) Math.min(65536, member.length() - position);
          ByteBuffer bytes =
              decoder.retrieveObject(decoder.resolveObject(member.path()), position, amount);
          if (bytes == null || bytes.remaining() != amount) throw new IOException("chm_invalid");
          buffer = new byte[amount];
          bytes.get(buffer);
          at = 0;
          position += amount;
        }
        return true;
      }

      @Override
      public int read() throws IOException {
        return fill() ? buffer[at++] & 255 : -1;
      }

      @Override
      public int read(byte[] bytes, int offset, int count) throws IOException {
        if (offset < 0 || count < 0 || count > bytes.length - offset)
          throw new IndexOutOfBoundsException();
        if (count == 0) return 0;
        if (!fill()) return -1;
        int n = Math.min(count, buffer.length - at);
        System.arraycopy(buffer, at, bytes, offset, n);
        at += n;
        return n;
      }

      @Override
      public void close() {
        ended = true;
        buffer = new byte[0];
      }
    };
  }

  String searchIdentity() {
    return fingerprint + ":" + forcedEncoding;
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

  void parseMap(String path, List<Topic> result) {
    if (path.isEmpty()) return;
    try {
      Target location = target(path, "/");
      if (location == null || entry(location.path()) == null) return;
      Document doc = Jsoup.parse(decode(read(location.path(), 2 * 1024 * 1024)));
      for (Element object : doc.select("object")) {
        if (result.size() >= 20000) break;
        String name = "";
        List<String> links = new ArrayList<>();
        for (Element param : object.select("param")) {
          if (param.attr("name").equalsIgnoreCase("name")) name = param.attr("value");
          if (param.attr("name").equalsIgnoreCase("local")) links.add(param.attr("value"));
        }
        if (name.isEmpty()) continue;
        int depth = 0;
        for (Element parent : object.parents()) if (parent.tagName().equals("ul")) depth++;
        depth = Math.max(0, Math.min(32, depth - 1));
        if (links.isEmpty()) result.add(new Topic(name, null, depth));
        for (String link : links) {
          Target t = target(link, location.path());
          if (t != null && entry(t.path()) != null) {
            result.add(new Topic(name, t, depth));
            labels.putIfAbsent(key(t.path()), name);
          }
        }
      }
    } catch (IOException | IllegalArgumentException ignored) {
    }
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
    return doc.outerHtml();
  }

  @Override
  public synchronized void close() {
    if (closed) return;
    closed = true;
    try {
      decoder.close();
    } catch (IOException ignored) {
    }
  }
}
