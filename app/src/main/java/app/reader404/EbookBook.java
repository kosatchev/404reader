package app.reader404;

import java.io.*;
import java.nio.charset.*;
import java.nio.file.Files;
import java.util.*;
import java.util.function.Function;
import java.util.zip.*;
import org.commonmark.Extension;
import org.commonmark.ext.autolink.AutolinkExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.*;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.jsoup.nodes.Document;

/** Bounded adapters to the same private HTML namespace used by the CHM reader. */
final class EbookBook extends BookContent {
  static final long EXPANDED_LIMIT = 128L * 1024 * 1024;
  final File data;
  final Map<String, File> files = new LinkedHashMap<>(), sources = new HashMap<>();
  final Map<String, ZipEntry> zipped = new LinkedHashMap<>();
  final Map<String, String> noteText = new java.util.concurrent.ConcurrentHashMap<>();
  final Set<String> noteTargets = java.util.concurrent.ConcurrentHashMap.newKeySet();
  final Map<String, String> externalPaths = new java.util.concurrent.ConcurrentHashMap<>();
  final Map<String, Target> wordTargets = new HashMap<>();
  final Map<String, Target> markdownTargets = new HashMap<>();
  final Set<String> markdownIds = new HashSet<>();
  final List<String> searchPages = new ArrayList<>();
  final Map<String, byte[]> fontKeys = new HashMap<>();
  final Map<String, Integer> fontLimits = new HashMap<>();
  final Set<String> pagePaths = new HashSet<>();
  final Map<String, String> mediaTypes = new HashMap<>();
  final Map<String, Target> kindleTargets = new HashMap<>();
  final Map<String, String> kindleOriginals = new HashMap<>();
  final boolean kindle;
  ZipFile zip;
  long generatedBytes;

  interface Neighbours {
    InputStream open(String path) throws IOException;

    DocRef document(String path) throws IOException;

    default String remoteBase() {
      return "";
    }
  }

  final Neighbours neighbours;

  EbookBook(
      File file,
      String name,
      String format,
      Function<String, String> preference,
      Neighbours neighbours)
      throws IOException {
    this(file, name, format, preference, neighbours, null);
  }

  EbookBook(
      File file,
      String name,
      String format,
      Function<String, String> preference,
      Neighbours neighbours,
      String originalFingerprint)
      throws IOException {
    super(file, name, format, preference, originalFingerprint);
    this.neighbours = neighbours;
    kindle = originalFingerprint != null;
    data = Files.createTempDirectory(file.getParentFile().toPath(), "book-data-").toFile();
    try {
      switch (format) {
        case "rtf" -> new RtfBook(this).read(file);
        case "odt", "fodt" -> new OdtBook(this).read(file);
        case "docx" -> new WordDocx(this).read(file);
        case "doc" -> new WordDoc(this).read(file);
        case "txt" -> text(file);
        case "md" -> markdown(file);
        case "fb2" -> fb2(TextCodec.read(new FileInputStream(file), 32 * 1024 * 1024));
        case "fb2zip" -> {
          openZip(file);
          List<String> books = new ArrayList<>();
          for (var e : zipped.entrySet())
            if (DocumentKind.extension(e.getValue().getName()).equals("fb2")) books.add(e.getKey());
          if (books.size() != 1)
            throw new IOException(books.isEmpty() ? "book_invalid" : "book_multiple");
          fb2(read(books.get(0), 32 * 1024 * 1024));
        }
        case "epub" -> {
          openZip(file);
          epub();
          if (kindle) new KindleChapters(this).prepare();
        }
        default -> throw new IOException("book_invalid");
      }
      if (chapters.isEmpty()) throw new IOException("book_no_pages");
      if (chapters.size() > 20000 || contents.size() > 20000) throw new IOException("book_limit");
      home = chapters.get(0);
      if (contents.isEmpty())
        for (String chapter : chapters)
          contents.add(new Topic(label(chapter), new Target(chapter, ""), 0));
      check();
    } catch (IOException | RuntimeException | Error failure) {
      close();
      throw failure;
    }
  }

  static String format(String name, String mime) {
    String ext = DocumentKind.extension(name);
    if (DocumentKind.richText(name, mime)) {
      if (ext.equals("rtf") || mime.equals("application/rtf") || mime.equals("text/rtf") || mime.equals("application/x-rtf")) return "rtf";
      return ext.equals("fodt") || mime.equals("application/vnd.oasis.opendocument.text-flat-xml") ? "fodt" : "odt";
    }
    if (DocumentKind.word(name, mime)) return ext.equals("docx") || mime.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document") ? "docx" : "doc";
    if (ext.equals("epub") || mime.equals("application/epub+zip")) return "epub";
    if (ext.equals("fb2") || mime.equals("application/x-fictionbook+xml")) return "fb2";
    if (ext.equals("zip") || ext.equals("fbz")) return "fb2zip";
    if (ext.equals("md") || ext.equals("markdown") || mime.equals("text/markdown")) return "md";
    return "txt";
  }

  @Override
  String mime(String path) {
    return mediaTypes.getOrDefault(key(path), super.mime(path));
  }

  @Override
  boolean isPage(String path) {
    return pagePaths.contains(key(path)) || super.isPage(path);
  }

  @Override
  List<String> searchChapters() {
    return searchPages.isEmpty() ? chapters : searchPages;
  }

  @Override
  String searchIdentity() {
    return format + ":" + super.searchIdentity();
  }

  synchronized void put(String path, byte[] bytes) throws IOException {
    check();
    path = normalize(path);
    if (bytes.length > MEMBER_LIMIT || generatedBytes + bytes.length > EXPANDED_LIMIT)
      throw new IOException("book_limit");
    File f = File.createTempFile("member-", ".data", data);
    Files.write(f.toPath(), bytes);
    files.put(key(path), f);
    entries.put(key(path), new Entry(path, bytes.length));
    generatedBytes += bytes.length;
  }

  void page(String path, String label, String body, String source) throws IOException {
    if (chapters.size() >= 20000) throw new IOException("book_limit");
    String html =
        "<!doctype html><html><head><meta charset='utf-8'><title>"
            + CodeRenderer.escape(label)
            + "</title></head><body>"
            + body
            + "</body></html>";
    if (html.getBytes(StandardCharsets.UTF_8).length > HTML_LIMIT)
      throw new IOException("book_limit");
    put(path, html.getBytes(StandardCharsets.UTF_8));
    chapters.add(path);
    labels.put(key(path), label);
    if (source != null) {
      File f = File.createTempFile("source-", ".data", data);
      byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
      if (generatedBytes + bytes.length > EXPANDED_LIMIT) throw new IOException("book_limit");
      Files.write(f.toPath(), bytes);
      sources.put(key(path), f);
      generatedBytes += bytes.length;
    }
  }

  @Override
  synchronized byte[] read(String path, int limit) throws IOException {
    check();
    if (closed) throw new IOException("closed");
    Entry e = entry(path);
    if (e == null) throw new FileNotFoundException(path);
    if (e.length() > limit) throw new IOException("book_limit");
    File f = files.get(key(e.path()));
    if (f != null) return TextCodec.read(new FileInputStream(f), limit);
    ZipEntry z = zipped.get(key(e.path()));
    if (z != null) return unmask(e.path(), TextCodec.read(zip.getInputStream(z), limit));
    if (neighbours != null) return TextCodec.read(neighbours.open(externalPath(e.path())), limit);
    throw new FileNotFoundException(path);
  }

  @Override
  synchronized InputStream stream(String path) throws IOException {
    if (closed) throw new IOException("closed");
    Entry e = entry(path);
    if (e == null) throw new FileNotFoundException(path);
    if (e.length() > MEMBER_LIMIT) throw new IOException("book_limit");
    File f = files.get(key(e.path()));
    if (f != null) return new FileInputStream(f);
    ZipEntry z = zipped.get(key(e.path()));
    if (z != null) return bounded(fontStream(e.path(), zip.getInputStream(z)), MEMBER_LIMIT);
    if (neighbours != null) return bounded(neighbours.open(externalPath(e.path())), MEMBER_LIMIT);
    throw new FileNotFoundException(path);
  }

  static InputStream bounded(InputStream in, int limit) {
    return new FilterInputStream(in) {
      int remaining = limit;

      @Override
      public int read() throws IOException {
        check();
        int b = super.read();
        if (b >= 0 && --remaining < 0) throw new IOException("book_limit");
        return b;
      }

      @Override
      public int read(byte[] b, int off, int len) throws IOException {
        check();
        int n = super.read(b, off, Math.min(len, Math.max(1, remaining)));
        if (n > 0 && (remaining -= n) < 0) throw new IOException("book_limit");
        return n;
      }
    };
  }

  @Override
  Entry entry(String path) {
    Entry entry = super.entry(path);
    if (entry != null || neighbours == null || !(format.equals("md") || format.equals("txt")))
      return entry;
    try {
      String safe = normalize(path);
      if (DocumentKind.extension(safe).matches("md|markdown")) return new Entry(safe, 0);
      try (InputStream in = neighbours.open(externalPath(safe))) {
        if (in != null) return new Entry(safe, 0);
      }
    } catch (IOException ignored) {
    }
    return null;
  }

  DocRef linkedDocument(Target target) throws IOException {
    return neighbours != null
            && DocumentKind.extension(target.path()).matches("md|markdown")
            && !files.containsKey(key(target.path()))
        ? neighbours.document(externalPath(target.path()))
        : null;
  }

  String externalPath(String path) {
    return externalPaths.getOrDefault(key(path), path);
  }

  Target initialFragment(String fragment) {
    return format.equals("md") ? markdownTargets.get(fragment) : null;
  }

  Target kindleTarget(Target target) {
    if (target == null) return null;
    String path = target.path();
    if (!target.fragment().isEmpty()) path = kindleOriginals.getOrDefault(key(path), path);
    Target found = kindleTargets.get(key(path) + "#" + target.fragment());
    if (found != null) return found;
    Target first = kindleTargets.get(key(path) + "#");
    return first == null ? target : new Target(first.path(), target.fragment());
  }

  @Override
  Target target(String address, String from) throws IOException {
    return kindleTarget(super.target(address, from));
  }

  @Override
  String decode(byte[] bytes) throws IOException {
    // libmobi already converts text flows to UTF-8; old HTML charset tags can remain.
    return kindle || format.equals("doc") || format.equals("docx") || OfficeDocument.format(format) ? TextCodec.decode(bytes, "UTF-8") : super.decode(bytes);
  }

  @Override
  String source(String path) throws IOException {
    File f = sources.get(key(path));
    return f == null
        ? super.source(path)
        : TextCodec.decode(TextCodec.read(new FileInputStream(f), TextCodec.SOURCE_LIMIT), "UTF-8");
  }

  @Override
  String html(String path) throws IOException {
    return files.containsKey(key(path))
        ? TextCodec.decode(read(path, HTML_LIMIT), "UTF-8")
        : super.html(path);
  }

  @Override
  boolean isNote(Target t) {
    return noteTargets.contains(t.path() + "#" + t.fragment());
  }

  @Override
  String note(Target t) throws IOException {
    String k = t.path() + "#" + t.fragment();
    String text = noteText.get(k);
    if (text != null) return text;
    Element element = Jsoup.parse(html(t.path())).getElementById(t.fragment());
    return element == null ? null : element.text();
  }

  @Override
  void decorate(Document doc, String path) throws IOException {
    if (format.equals("docx") || format.equals("doc") || OfficeDocument.format(format)) {
      doc.head().appendElement("style").text(WordBuilder.CSS);
      for (Element link : doc.select("a[href^=#]")) {
        Target destination = wordTargets.get(unescape(link.attr("href").substring(1)));
        if (destination != null) link.attr("href", url(destination));
      }
    }
    if (kindle)
      for (Element link : doc.select("a[href],area[href]")) {
        Target target = target(link.attr("href"), path);
        if (target != null) link.attr("href", url(target));
      }
    if (format.equals("md"))
      for (Element a : doc.select("a[href^=#]")) {
        Target target = markdownTargets.get(unescape(a.attr("href").substring(1)));
        if (target != null) a.attr("href", url(target));
      }
    if (format.equals("md"))
      for (Element element : doc.select("[src],[href]"))
        for (String attribute : Arrays.asList("src", "href")) {
          if (!element.hasAttr(attribute)) continue;
          String ref = element.attr(attribute);
          android.net.Uri uri = android.net.Uri.parse(ref);
          if (ref.startsWith("#") || ref.startsWith("//") || uri.getScheme() != null) continue;
          if (neighbours != null && !neighbours.remoteBase().isEmpty()) {
            element.attr(
                attribute,
                new java.net.URL(new java.net.URL(neighbours.remoteBase()), ref).toString());
            continue;
          }
          String raw = uri.getEncodedPath();
          if (raw == null || raw.isEmpty()) continue;
          raw = unescape(raw).replace('\\', '/');
          String name = raw.substring(raw.lastIndexOf('/') + 1);
          if (name.isEmpty()) continue;
          String virtual = "/_external/" + SiteServer.treeHost(raw) + "/" + name;
          externalPaths.put(key(virtual), raw);
          element.attr(
              attribute,
              url(new Target(virtual, uri.getFragment() == null ? "" : uri.getFragment())));
        }
    if (format.equals("epub"))
      for (Element a : doc.select("a[href]")) {
        if (a.attr("epub:type").contains("noteref") || a.attr("role").equals("doc-noteref")) {
          Target t = target(a.attr("href"), path);
          if (t != null) noteTargets.add(t.path() + "#" + t.fragment());
        }
      }
  }

  byte[] unmask(String path, byte[] data) {
    byte[] key = fontKeys.get(key(path));
    if (key != null)
      for (int i = 0; i < Math.min(data.length, fontLimits.get(key(path))); i++)
        data[i] ^= key[i % key.length];
    return data;
  }

  InputStream fontStream(String path, InputStream in) {
    byte[] key = fontKeys.get(key(path));
    if (key == null) return in;
    int limit = fontLimits.get(key(path));
    return new FilterInputStream(in) {
      int position;

      @Override
      public int read() throws IOException {
        int b = super.read();
        if (b >= 0) {
          if (position < limit) b ^= key[position % key.length] & 255;
          position++;
        }
        return b;
      }

      @Override
      public int read(byte[] b, int off, int len) throws IOException {
        int n = super.read(b, off, len);
        for (int i = 0; i < n; i++, position++)
          if (position < limit) b[off + i] ^= key[position % key.length];
        return n;
      }
    };
  }

  void openZip(File file) throws IOException {
    try {
      zip = new ZipFile(file);
    } catch (ZipException invalidNames) {
      zip = new ZipFile(file, Charset.forName("IBM866"));
    }
    long total = 0;
    int count = 0;
    Enumeration<? extends ZipEntry> list = zip.entries();
    while (list.hasMoreElements()) {
      check();
      ZipEntry e = list.nextElement();
      if (++count > 20000) throw new IOException("book_limit");
      String path = normalize("/" + e.getName());
      if (e.isDirectory()) continue;
      if (e.getSize() < 0 || e.getSize() > MEMBER_LIMIT || (total += e.getSize()) > EXPANDED_LIMIT)
        throw new IOException("book_limit");
      if (zipped.putIfAbsent(key(path), e) != null) throw new IOException("book_invalid");
      entries.put(key(path), new Entry(path, e.getSize()));
    }
  }

  static Document xml(String content) throws IOException {
    if (content.toUpperCase(Locale.ROOT).contains("<!ENTITY"))
      throw new IOException("book_invalid");
    Document doc = Jsoup.parse(content, "", org.jsoup.parser.Parser.xmlParser());
    if (doc.getAllElements().size() > 100000) throw new IOException("book_limit");
    return doc;
  }

  static String local(Element e) {
    String n = e.tagName();
    return n.substring(n.indexOf(':') + 1);
  }

  static List<Element> all(Element root, String name) {
    List<Element> out = new ArrayList<>();
    for (Element e : root.getAllElements()) if (local(e).equalsIgnoreCase(name)) out.add(e);
    return out;
  }

  static Element child(Element root, String name) {
    for (Element e : root.children()) if (local(e).equalsIgnoreCase(name)) return e;
    return null;
  }

  static String value(Element root, String name) {
    Element e = child(root, name);
    return e == null ? "" : e.text();
  }

  static String href(Element e) {
    for (Attribute a : e.attributes())
      if (a.getKey().equals("href") || a.getKey().endsWith(":href")) return a.getValue();
    return "";
  }

  String resolve(String path, String from) throws IOException {
    Target t = target(path, from);
    if (t == null) throw new IOException("book_invalid");
    return t.path();
  }

  void epub() throws IOException {
    if (!new String(read("/mimetype", 100), StandardCharsets.US_ASCII)
        .trim()
        .equals("application/epub+zip")) throw new IOException("book_invalid");
    Document container = xml(decode(read("/META-INF/container.xml", 1024 * 1024)));
    List<Element> roots = all(container, "rootfile");
    if (roots.isEmpty()) throw new IOException("book_invalid");
    String opf = resolve(roots.get(0).attr("full-path"), "/");
    Document pkg = xml(decode(read(opf, 4 * 1024 * 1024)));
    List<Element> packages = all(pkg, "package");
    if (packages.isEmpty()) throw new IOException("book_invalid");
    Element pack = packages.get(0),
        meta = child(pack, "metadata"),
        manifest = child(pack, "manifest"),
        spine = child(pack, "spine");
    if (meta == null || manifest == null || spine == null) throw new IOException("book_invalid");
    String named = value(meta, "title");
    if (!named.isEmpty()) title = named;
    List<String> authors = new ArrayList<>();
    for (Element e : all(meta, "creator")) authors.add(e.text());
    author = String.join(", ", authors);
    for (Element e : all(meta, "meta"))
      if (e.attr("property").equals("rendition:layout") && e.text().equals("pre-paginated"))
        throw new IOException("book_fixed_layout");
    Map<String, String> ids = new LinkedHashMap<>();
    String navigation = "", ncx = "";
    for (Element item : manifest.children())
      if (local(item).equals("item")) {
        String path = resolve(item.attr("href"), opf);
        ids.put(item.attr("id"), path);
        mediaTypes.put(key(path), item.attr("media-type"));
        if (item.attr("media-type").equals("application/xhtml+xml")
            || item.attr("media-type").equals("text/html")) pagePaths.add(key(path));
        String props = " " + item.attr("properties") + " ";
        if (props.contains(" nav ")) navigation = path;
        if (props.contains(" cover-image ")) cover = path;
        if (item.attr("media-type").equals("application/x-dtbncx+xml")) ncx = path;
      }
    if (cover.isEmpty())
      for (Element e : all(meta, "meta"))
        if (e.attr("name").equalsIgnoreCase("cover"))
          cover = ids.getOrDefault(e.attr("content"), "");
    for (Element ref : spine.children())
      if (local(ref).equals("itemref") && !ref.attr("linear").equals("no")) {
        if (ref.attr("properties").contains("rendition:layout-pre-paginated"))
          throw new IOException("book_fixed_layout");
        String path = ids.get(ref.attr("idref"));
        if (path == null || entry(path) == null || !pagePaths.contains(key(path)))
          throw new IOException("book_invalid");
        chapters.add(path);
      }
    if (entry("/META-INF/encryption.xml") != null) {
      Document enc = xml(decode(read("/META-INF/encryption.xml", 1024 * 1024)));
      String unique = "";
      for (Element id : all(meta, "identifier"))
        if (id.id().equals(pack.attr("unique-identifier")))
          unique = id.text().replaceAll("\\s", "");
      for (Element encrypted : all(enc, "EncryptedData")) {
        List<Element> methods = all(encrypted, "EncryptionMethod"),
            refs = all(encrypted, "CipherReference");
        if (methods.size() != 1 || refs.size() != 1) throw new IOException("book_drm");
        String algorithm = methods.get(0).attr("Algorithm"),
            path = resolve(refs.get(0).attr("URI"), "/");
        if (!DocumentKind.extension(path).matches("ttf|otf|woff|woff2"))
          throw new IOException("book_drm");
        byte[] key;
        int limit;
        try {
          if (algorithm.equals("http://www.idpf.org/2008/embedding") && !unique.isEmpty()) {
            key =
                java.security.MessageDigest.getInstance("SHA-1")
                    .digest(unique.getBytes(StandardCharsets.UTF_8));
            limit = 1040;
          } else if (algorithm.equals("http://ns.adobe.com/pdf/enc#RC")) {
            java.util.UUID id =
                java.util.UUID.fromString(unique.replaceFirst("(?i)^urn:uuid:", ""));
            key =
                java.nio.ByteBuffer.allocate(16)
                    .putLong(id.getMostSignificantBits())
                    .putLong(id.getLeastSignificantBits())
                    .array();
            limit = 1024;
          } else throw new IOException("book_drm");
        } catch (java.security.NoSuchAlgorithmException | IllegalArgumentException invalid) {
          throw new IOException("book_drm", invalid);
        }
        fontKeys.put(key(path), key);
        fontLimits.put(key(path), limit);
      }
    }
    if (!navigation.isEmpty()) {
      Document nav = Jsoup.parse(html(navigation));
      for (Element n : nav.select("nav")) {
        String type = n.attr("epub:type");
        if (!type.contains("toc") && !n.attr("role").equals("doc-toc")) continue;
        for (Element a : n.select("a[href]")) {
          Target t = target(a.attr("href"), navigation);
          if (t == null || entry(t.path()) == null) continue;
          int depth = 0;
          for (Element p : a.parents())
            if (p.tagName().equals("ol") || p.tagName().equals("ul")) depth++;
          contents.add(new Topic(a.text(), t, Math.max(0, depth - 1)));
          labels.putIfAbsent(key(t.path()), a.text());
        }
        break;
      }
    }
    if (contents.isEmpty() && !ncx.isEmpty()) {
      Document toc = xml(decode(read(ncx, 4 * 1024 * 1024)));
      for (Element point : all(toc, "navPoint")) {
        Element label = child(point, "navLabel"), content = child(point, "content");
        if (label == null || content == null) continue;
        Target t = target(content.attr("src"), ncx);
        if (t == null || entry(t.path()) == null) continue;
        int depth = 0;
        for (Element p : point.parents()) if (local(p).equals("navPoint")) depth++;
        contents.add(new Topic(label.text(), t, depth));
        labels.putIfAbsent(key(t.path()), label.text());
      }
    }
    searchPages.addAll(chapters);
    for (String path : ids.values())
      if (pagePaths.contains(key(path)) && !path.equals(navigation) && !searchPages.contains(path))
        searchPages.add(path);
    for (String path : chapters)
      if (!labels.containsKey(key(path))) {
        String text =
            kindle && entry(path).length() > HTML_LIMIT ? "" : Jsoup.parse(html(path)).title();
        labels.put(key(path), text.isEmpty() ? path.substring(path.lastIndexOf('/') + 1) : text);
      }
  }

  void text(File file) throws IOException {
    if (file.length() > 64L * 1024 * 1024) throw new IOException("book_limit");
    byte[] head;
    try (InputStream in = new FileInputStream(file)) {
      head = DocumentLoader.readHead(in, 32768);
    }
    String charset =
        !forcedEncoding.isEmpty() ? forcedEncoding : ChmTextCodec.detect(head, "windows-1252");
    if (TextCodec.bom(head)) charset = TextCodec.encoding(head);
    if (file.length() > head.length && charset.equalsIgnoreCase("windows-1252"))
      for (int cut = 1; cut <= 3 && cut < head.length; cut++) {
        try {
          TextCodec.decode(Arrays.copyOf(head, head.length - cut), "UTF-8");
          charset = "UTF-8";
          break;
        } catch (IOException ignored) {
        }
      }
    try (Reader reader = new InputStreamReader(new FileInputStream(file), charset)) {
      char[] block = new char[8192];
      StringBuilder pending = new StringBuilder();
      int n, part = 0;
      while ((n = reader.read(block)) != -1) {
        check();
        pending.append(block, 0, n);
        while (pending.length() >= 60000) {
          int end = pending.lastIndexOf("\n", 60000);
          if (end < 30000) end = 60000;
          if (end < pending.length()
              && end > 0
              && Character.isHighSurrogate(pending.charAt(end - 1))
              && Character.isLowSurrogate(pending.charAt(end))) end--;
          writeText(++part, pending.substring(0, end));
          pending.delete(0, end);
        }
      }
      if (pending.length() > 0 || part == 0) writeText(++part, pending.toString());
    }
  }

  void writeText(int number, String text) throws IOException {
    if (text.startsWith("\uFEFF")) text = text.substring(1);
    String body = CodeRenderer.escape(text.replace("\r\n", "\n").replace('\r', '\n'));
    StringBuilder paragraphs = new StringBuilder("<div class='plain-text'>");
    for (String paragraph : body.split("\n\\s*\n", -1))
      paragraphs.append("<p>").append(paragraph).append("</p>");
    body = paragraphs.append("</div>").toString();
    String path = String.format(Locale.ROOT, "/part-%05d.html", number);
    page(path, title + " · " + number, body, text);
  }

  void markdown(File file) throws IOException {
    String source = decode(TextCodec.read(new FileInputStream(file), 8 * 1024 * 1024));
    List<Extension> extensions =
        Arrays.asList(
            TablesExtension.create(),
            StrikethroughExtension.create(),
            TaskListItemsExtension.create(),
            AutolinkExtension.create());
    Parser parser =
        Parser.builder()
            .extensions(extensions)
            .includeSourceSpans(IncludeSourceSpans.BLOCKS)
            .build();
    HtmlRenderer renderer = HtmlRenderer.builder().extensions(extensions).build();
    org.commonmark.node.Node doc = parser.parse(source);
    List<Integer> lineStarts = new ArrayList<>();
    lineStarts.add(0);
    for (int i = 0; i < source.length(); i++) if (source.charAt(i) == '\n') lineStarts.add(i + 1);
    StringBuilder body = new StringBuilder();
    int part = 1, start = 0, lastEnd = 0;
    String label = title;
    for (org.commonmark.node.Node node = doc.getFirstChild(); node != null; node = node.getNext()) {
      check();
      int nodeStart = lastEnd;
      List<SourceSpan> spans = node.getSourceSpans();
      if (!spans.isEmpty()) nodeStart = lineStarts.get(spans.get(0).getLineIndex());
      if (body.length() > 0
          && (node instanceof Heading h && h.getLevel() <= 2 || body.length() > 180000)) {
        markdownPage(part++, label, body.toString(), source.substring(start, nodeStart));
        body.setLength(0);
        start = nodeStart;
      }
      if (node instanceof Heading h && h.getLevel() <= 2) {
        label = plainHeading(h);
        if (part == 1 && body.length() == 0) title = label;
      }
      body.append(renderer.render(node));
      lastEnd = nodeStart;
    }
    markdownPage(part, label, body.toString(), source.substring(start));
  }

  static String plainHeading(org.commonmark.node.Node h) {
    StringBuilder b = new StringBuilder();
    h.accept(
        new AbstractVisitor() {
          @Override
          public void visit(Text text) {
            b.append(text.getLiteral());
          }

          @Override
          public void visit(Code code) {
            b.append(code.getLiteral());
          }
        });
    return b.toString();
  }

  void markdownPage(int number, String label, String body, String source) throws IOException {
    String path = String.format(Locale.ROOT, "/chapter-%05d.html", number);
    Document doc = Jsoup.parseBodyFragment(body);
    Set<String> used = markdownIds;
    for (Element h : doc.select("h1,h2,h3,h4,h5,h6")) {
      String slug =
          h.text().toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}_ -]", "").replace(' ', '-');
      if (slug.isEmpty()) slug = "section";
      String id = slug;
      int suffix = 1;
      while (!used.add(id)) id = slug + "-" + suffix++;
      h.attr("id", id);
      markdownTargets.putIfAbsent(id, new Target(path, id));
      contents.add(
          new Topic(
              h.text(), new Target(path, id), Integer.parseInt(h.tagName().substring(1)) - 1));
    }
    page(path, label, doc.body().html(), source);
  }

  void fb2(byte[] bytes) throws IOException {
    Document doc = xml(decode(bytes));
    List<Element> roots = all(doc, "FictionBook");
    if (roots.isEmpty()) throw new IOException("book_invalid");
    Element root = roots.get(0),
        description = child(root, "description"),
        info = description == null ? null : child(description, "title-info");
    if (info != null) {
      String name = value(info, "book-title");
      if (!name.isEmpty()) title = name;
      List<String> names = new ArrayList<>();
      for (Element a : info.children())
        if (local(a).equals("author")) {
          String nameText =
              (value(a, "first-name") + " " + value(a, "middle-name") + " " + value(a, "last-name"))
                  .trim()
                  .replaceAll(" +", " ");
          if (nameText.isEmpty()) nameText = value(a, "nickname");
          names.add(nameText);
        }
      author = String.join(", ", names);
    }
    Map<String, String> images = new HashMap<>();
    int imageNumber = 0;
    for (Element binary : all(root, "binary")) {
      check();
      String mime = binary.attr("content-type");
      String extension =
          mime.contains("png")
              ? "png"
              : mime.contains("svg") ? "svg" : mime.contains("gif") ? "gif" : "jpg";
      String path = "/images/" + (++imageNumber) + "." + extension;
      byte[] image;
      try {
        image = Base64.getMimeDecoder().decode(binary.text());
      } catch (IllegalArgumentException bad) {
        throw new IOException("book_invalid", bad);
      }
      put(path, image);
      images.put(binary.id(), path);
    }
    if (info != null) {
      Element cp = child(info, "coverpage");
      if (cp != null)
        for (Element img : all(cp, "image")) {
          cover = images.getOrDefault(href(img).replaceFirst("^#", ""), "");
          break;
        }
    }
    Map<Element, List<Element>> introductions = new IdentityHashMap<>();
    List<Element> sections = new ArrayList<>(), notes = new ArrayList<>();
    for (Element body : root.children())
      if (local(body).equals("body")) {
        boolean note =
            body.attr("name").equalsIgnoreCase("notes")
                || body.attr("name").equalsIgnoreCase("comments");
        List<Element> children = new ArrayList<>();
        for (Element child : body.children())
          if (local(child).equals("section")) children.add(child);
        if (children.isEmpty()) children.add(body);
        else if (!note) {
          List<Element> intro = new ArrayList<>();
          for (Element e : body.children()) if (!local(e).equals("section")) intro.add(e);
          introductions.put(children.get(0), intro);
        }
        (note ? notes : sections).addAll(children);
      }
    Map<String, Target> ids = new HashMap<>();
    Map<Element, String> paths = new IdentityHashMap<>();
    int number = 0;
    for (Element section : sections) {
      String path = String.format(Locale.ROOT, "/chapter-%05d.html", ++number);
      paths.put(section, path);
      for (Element e : section.getAllElements())
        if (!e.id().isEmpty()) ids.put(e.id(), new Target(path, e.id()));
    }
    int noteNumber = 0;
    for (Element section : notes) {
      String path = "/note-" + (++noteNumber) + ".html";
      paths.put(section, path);
      for (Element e : section.getAllElements())
        if (!e.id().isEmpty()) {
          Target t = new Target(path, e.id());
          ids.put(e.id(), t);
          noteTargets.add(path + "#" + e.id());
          noteText.put(path + "#" + e.id(), section.text());
        }
    }
    for (Element section : sections) {
      String path = paths.get(section);
      String label = value(section, "title");
      if (label.isEmpty()) label = title + " · " + (chapters.size() + 1);
      StringBuilder intro = new StringBuilder();
      for (Element e : introductions.getOrDefault(section, Collections.emptyList()))
        intro.append(fbHtml(e, images, ids, 0));
      page(path, label, intro + fbHtml(section, images, ids, 0), section.outerHtml());
      for (Element sub : all(section, "section")) {
        String subTitle = value(sub, "title");
        if (!subTitle.isEmpty()) {
          int depth = 0;
          for (Element parent : sub.parents()) {
            if (parent == section) break;
            if (local(parent).equals("section")) depth++;
          }
          contents.add(
              new Topic(subTitle, new Target(path, sub.id()), sub == section ? 0 : depth + 1));
        }
      }
    }
    for (Element note : notes) {
      String path = paths.get(note);
      String body = fbHtml(note, images, ids, 0);
      put(
          path,
          ("<html><meta charset='utf-8'><body>" + body + "</body></html>")
              .getBytes(StandardCharsets.UTF_8));
    }
  }

  String fbHtml(
      org.jsoup.nodes.Node node, Map<String, String> images, Map<String, Target> ids, int depth)
      throws IOException {
    if (depth > 64) throw new IOException("book_limit");
    if (node instanceof TextNode t) return CodeRenderer.escape(t.text());
    if (!(node instanceof Element e)) return "";
    check();
    String tag = local(e),
        mapped =
            switch (tag) {
              case "section", "body" -> "section";
              case "title", "subtitle" -> "h2";
              case "p" -> "p";
              case "emphasis" -> "em";
              case "strong" -> "strong";
              case "strikethrough" -> "s";
              case "cite", "epigraph" -> "blockquote";
              case "code" -> "code";
              case "sup", "sub", "table", "tr", "td", "th" -> tag;
              case "a" -> "a";
              default -> "div";
            };
    if (tag.equals("image")) {
      String src = images.get(href(e).replaceFirst("^#", ""));
      return src == null ? "" : "<img src='" + CodeRenderer.escape(src) + "' alt=''>";
    }
    if (tag.equals("empty-line")) return "<br>";
    if (tag.equals("title") || tag.equals("subtitle"))
      return "<h2"
          + (e.id().isEmpty() ? "" : " id='" + CodeRenderer.escape(e.id()) + "'")
          + ">"
          + CodeRenderer.escape(e.text())
          + "</h2>";
    StringBuilder out = new StringBuilder("<" + mapped);
    if (!e.id().isEmpty()) out.append(" id='").append(CodeRenderer.escape(e.id())).append("'");
    if (tag.equals("a")) {
      String ref = href(e);
      Target t = ref.startsWith("#") ? ids.get(ref.substring(1)) : null;
      out.append(" href='").append(CodeRenderer.escape(t == null ? ref : url(t))).append("'");
    }
    for (String attr : Arrays.asList("colspan", "rowspan"))
      if (e.attr(attr).matches("[1-9][0-9]?"))
        out.append(" ").append(attr).append("='").append(e.attr(attr)).append("'");
    out.append('>');
    for (org.jsoup.nodes.Node child : e.childNodes())
      out.append(fbHtml(child, images, ids, depth + 1));
    return out.append("</").append(mapped).append('>').toString();
  }

  @Override
  public synchronized void close() {
    if (closed) return;
    closed = true;
    if (zip != null)
      try {
        zip.close();
      } catch (IOException ignored) {
      }
    delete(data);
  }

  static void delete(File dir) {
    File[] files = dir.listFiles();
    if (files != null) for (File f : files) if (f.isFile()) f.delete();
    dir.delete();
  }
}
