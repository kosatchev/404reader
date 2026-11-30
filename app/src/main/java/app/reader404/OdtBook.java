package app.reader404;

import java.io.*;
import java.util.*;
import org.jsoup.nodes.*;

/** ODT package and FODT single XML adapted to the existing reflowable book model. */
final class OdtBook {
  record Style(String parent, Element paragraph, Element text) {}
  final EbookBook book;
  final Map<String, Style> styles = new HashMap<>();
  final Map<String, Element> listStyles = new HashMap<>();
  final Map<String, Element> notes = new LinkedHashMap<>();
  final Map<String, String> images = new HashMap<>();
  WordBuilder writer;
  int visited, unique, listNumber, imageNumber;
  OdtBook(EbookBook book) { this.book = book; }
  static String local(Element e) { return EbookBook.local(e); }
  static String attr(Element e, String local) { return e == null ? "" : WordDocx.attr(e, local); }
  static Element child(Element e, String name) { return WordDocx.child(e, name); }
  static Element first(Element e, String name) { return WordDocx.first(e, name); }

  void read(File file) throws IOException {
    if (file.length() > OfficeDocument.INPUT_LIMIT) throw new IOException("document_limit");
    book.encoding = "UTF-8";
    Document doc;
    try (InputStream in = new FileInputStream(file)) {
      byte[] head = DocumentLoader.readHead(in, 2);
      if (head.length == 2 && head[0] == 'P' && head[1] == 'K') {
        book.openZip(file);
        if (book.entry("/mimetype") == null || !new String(book.read("/mimetype", 256), java.nio.charset.StandardCharsets.US_ASCII).trim().equals("application/vnd.oasis.opendocument.text")) throw new IOException("document_invalid");
        if (book.entry("/META-INF/manifest.xml") != null) {
          Document manifest = xml("/META-INF/manifest.xml");
          if (first(manifest, "encryption-data") != null) throw new IOException("document_password");
          for (Element e : EbookBook.all(manifest, "file-entry")) {
            String path = attr(e, "full-path"), mime = attr(e, "media-type");
            if (!path.isEmpty() && !path.equals("/")) book.mediaTypes.put(BookContent.key(book.resolve(path, "/")), mime);
          }
        }
        if (book.entry("/content.xml") == null) throw new IOException("document_invalid");
        if (book.entry("/styles.xml") != null) readStyles(xml("/styles.xml"));
        if (book.entry("/meta.xml") != null) metadata(xml("/meta.xml"));
        doc = xml("/content.xml");
      } else doc = OfficeDocument.xml(TextCodec.read(new FileInputStream(file), OfficeDocument.INPUT_LIMIT));
    }
    Element root = doc.children().first();
    String type = root == null ? "" : local(root);
    if (!type.equals("document") && !type.equals("document-content")) throw new IOException("document_invalid");
    if (!attr(root, "mimetype").isEmpty() && !attr(root, "mimetype").equals("application/vnd.oasis.opendocument.text")) throw new IOException("document_unsupported");
    Element body = child(root, "body"), text = body == null ? null : child(body, "text");
    if (text == null) throw new IOException("document_unsupported");
    readStyles(doc); metadata(doc); writer = new WordBuilder(book);
    for (Element e : text.children()) block(e, null, 0);
    writer.finish(); OfficeDocument.notes(book, notes);
  }

  Document xml(String path) throws IOException { return OfficeDocument.xml(book.read(path, BookContent.MEMBER_LIMIT)); }
  void check(int depth) throws IOException { BookContent.check(); if (depth > 48 || ++visited > 500000) throw new IOException("document_limit"); }
  void metadata(Element doc) {
    Element meta = first(doc, "meta"); if (meta == null) return;
    Element title = child(meta, "title"), creator = child(meta, "initial-creator"); if (creator == null) creator = child(meta, "creator");
    if (title != null && !title.text().isBlank()) book.title = title.text();
    if (creator != null) book.author = creator.text();
  }
  void readStyles(Element doc) throws IOException {
    for (Element e : doc.getAllElements()) {
      if (local(e).equals("style")) {
        if (styles.size() >= 10000) throw new IOException("document_limit");
        String family = attr(e, "family"), name = attr(e, "name");
        styles.put(family + ":" + name, new Style(attr(e, "parent-style-name"), child(e, "paragraph-properties"), child(e, "text-properties")));
      } else if (local(e).equals("list-style")) listStyles.put(attr(e, "name"), e);
    }
  }
  String style(Element element, String family) {
    List<Style> chain = new ArrayList<>(); Set<String> seen = new HashSet<>(); String name = attr(element, "style-name");
    for (int i = 0; i < 32 && !name.isEmpty() && seen.add(name); i++) {
      Style style = styles.get(family + ":" + name); if (style == null) break; chain.add(style); name = style.parent();
    }
    Collections.reverse(chain); Map<String, String> properties = new LinkedHashMap<>();
    for (Style style : chain) {
      Element t = style.text(), p = style.paragraph();
      if (t != null) {
        css(properties, "font-weight", attr(t, "font-weight"), "bold|normal|[1-9]00");
        css(properties, "font-style", attr(t, "font-style"), "italic|normal|oblique");
        String underline = attr(t, "text-underline-style"), strike = attr(t, "text-line-through-style");
        if (!underline.isEmpty() || !strike.isEmpty()) properties.put("text-decoration", (underline.equals("none") || underline.isEmpty() ? "" : "underline ") + (strike.equals("none") || strike.isEmpty() ? "" : "line-through"));
        String position = attr(t, "text-position"); if (position.startsWith("super")) properties.put("vertical-align", "super"); else if (position.startsWith("sub")) properties.put("vertical-align", "sub");
      }
      if (p != null) css(properties, "text-align", attr(p, "text-align"), "left|right|center|justify|start|end");
    }
    StringBuilder css = new StringBuilder(); properties.forEach((k, v) -> { if (!v.isBlank()) css.append(k).append(':').append(v.trim()).append(';'); }); return css.toString();
  }
  static void css(Map<String, String> properties, String key, String value, String allowed) { if (value.matches(allowed)) properties.put(key, value); }

  void block(Element e, Element container, int depth) throws IOException {
    check(depth); String name = local(e);
    if (name.equals("p") || name.equals("h")) {
      int heading = name.equals("h") ? Math.max(1, OfficeDocument.number(attr(e, "outline-level"), 1, 6)) : 0;
      if (container == null) writer.before(heading);
      Element p = new Element(heading > 0 ? "h" + heading : "p"); String css = style(e, "paragraph"); if (!css.isEmpty()) p.attr("style", css);
      inline(e, p, depth + 1);
      if (p.childNodeSize() == 0) p.text("\u00a0");
      if (container == null) writer.add(p, heading, null); else container.appendChild(p);
    } else if (name.equals("table")) {
      if (container == null) writer.before(0); Element table = table(e, depth + 1);
      if (container == null) writer.add(table, 0, null); else container.appendChild(table);
    } else if (name.equals("list")) {
      if (container == null) writer.before(0);
      list(e, container, 0, attr(e, "style-name"), "odt-list-" + (++listNumber), depth + 1);
    } else if (name.equals("frame")) {
      if (container == null) writer.before(0); Element p = new Element("div"); frame(e, p, depth + 1);
      if (container == null) writer.add(p, 0, null); else container.appendChild(p);
    } else if (Arrays.asList("section", "list-item", "list-header", "text-box", "table-header-rows", "table-rows").contains(name))
      for (Element c : e.children()) block(c, container, depth + 1);
    // Generated indexes, scripts, forms, tracked deletion content and master-page furniture are not body text.
  }

  void list(Element e, Element container, int level, String inherited, String id, int depth) throws IOException {
    check(depth); String name = attr(e, "style-name"); if (name.isEmpty()) name = inherited;
    Element definition = listStyles.get(name), rule = null;
    if (definition != null) for (Element r : definition.children()) if (OfficeDocument.number(attr(r, "level"), 1, 32) == level + 1) { rule = r; break; }
    boolean ordered = rule != null && local(rule).equals("list-level-style-number");
    String format = rule == null ? "1" : attr(rule, "num-format"); if (!Arrays.asList("1", "a", "A", "i", "I").contains(format)) format = "1";
    int start = rule == null ? 1 : Math.max(1, OfficeDocument.number(attr(rule, "start-value"), 1, 1000000));
    boolean continued = attr(e, "continue-numbering").equals("true");
    String counter = "odt:" + name + ":" + level;
    if (continued) start = writer.counters.getOrDefault(counter, start);
    Element out = container == null ? null : container.appendElement(ordered ? "ol" : "ul");
    if (out != null && ordered) out.attr("start", "" + start).attr("type", format);
    int count = start;
    for (Element item : e.children()) {
      if (local(item).equals("list-header")) { for (Element c : item.children()) block(c, container, depth + 1); continue; }
      if (!local(item).equals("list-item")) continue;
      int explicit = OfficeDocument.number(attr(item, "start-value"), count, 1000000); count = Math.max(1, explicit);
      Element li = out == null ? new Element("div") : out.appendElement("li");
      if (out != null && ordered && !attr(item, "start-value").isEmpty()) li.attr("value", "" + count);
      for (Element c : item.children()) {
        if (local(c).equals("list")) list(c, li, level + 1, name, id, depth + 1); else block(c, li, depth + 1);
      }
      if (container == null) {
        writer.before(0); writer.add(li, 0, new WordBuilder.ListSpec(id, level, ordered, count, format));
      }
      count++;
    }
    writer.counters.put(counter, count);
  }

  Element table(Element e, int depth) throws IOException {
    check(depth); Element out = new Element("table"); int[] budget = {0, 0}; rows(e, out, false, depth + 1, budget); return out;
  }
  void rows(Element e, Element table, boolean header, int depth, int[] budget) throws IOException {
    check(depth);
    for (Element c : e.children()) {
      String name = local(c);
      if (name.equals("table-row")) {
        int repeat = repeats(c, "number-rows-repeated");
        for (int i = 0; i < repeat; i++) {
          check(depth); if (++budget[1] > 10000) throw new IOException("document_limit");
          Element row = table.appendElement("tr");
          for (Element cell : c.children()) {
            if (local(cell).equals("covered-table-cell")) continue;
            if (!local(cell).equals("table-cell")) continue;
            int cells = repeats(cell, "number-columns-repeated");
            for (int j = 0; j < cells; j++) {
              check(depth); if (++budget[0] > 10000) throw new IOException("document_limit");
              Element td = row.appendElement(header ? "th" : "td");
              for (String span : List.of("columns", "rows")) {
                String value = attr(cell, "number-" + span + "-spanned");
                if (!value.isEmpty()) td.attr(span.equals("columns") ? "colspan" : "rowspan", "" + Math.max(1, OfficeDocument.number(value, 1, 1024)));
              }
              for (Element block : cell.children()) block(block, td, depth + 1);
              if (td.children().isEmpty() && !attr(cell, "string-value").isEmpty()) td.text(attr(cell, "string-value"));
            }
          }
        }
      } else if (name.equals("table-header-rows") || name.equals("table-rows") || name.equals("table-row-group")) rows(c, table, header || name.equals("table-header-rows"), depth + 1, budget);
    }
  }
  int repeats(Element e, String key) throws IOException {
    String value = attr(e, key); if (value.isEmpty()) return 1;
    try { int n = Integer.parseInt(value); if (n < 1 || n > 512) throw new IOException("document_limit"); return n; }
    catch (NumberFormatException invalid) { throw new IOException("document_limit", invalid); }
  }

  void inline(Element source, Element target, int depth) throws IOException {
    check(depth);
    for (Node node : source.childNodes()) {
      if (node instanceof TextNode text) { target.appendText(text.getWholeText()); continue; }
      if (!(node instanceof Element e)) continue; String name = local(e);
      switch (name) {
        case "s" -> target.appendText(" ".repeat(Math.max(1, OfficeDocument.number(attr(e, "c"), 1, 4096))));
        case "tab" -> target.appendText("\u00a0\u00a0\u00a0\u00a0");
        case "line-break" -> target.appendElement("br");
        case "span" -> { Element span = target.appendElement("span"); String css = style(e, "text"); if (!css.isEmpty()) span.attr("style", css); inline(e, span, depth + 1); }
        case "a" -> { String link = WordBuilder.safeLink(attr(e, "href")); inline(e, link.isEmpty() ? target : target.appendElement("a").attr("href", link), depth + 1); }
        case "bookmark", "bookmark-start", "reference-mark", "reference-mark-start" -> { String nameAttr = attr(e, "name"); String id = "odt-anchor-" + (++unique); target.appendElement("span").id(id); writer.bookmark(nameAttr, id); }
        case "note" -> note(e, target, depth + 1);
        case "frame" -> frame(e, target, depth + 1);
        case "soft-page-break", "bookmark-end", "reference-mark-end", "annotation", "annotation-end", "change", "change-start", "change-end", "tracked-changes" -> { }
        default -> inline(e, target, depth + 1);
      }
    }
  }
  void note(Element e, Element target, int depth) throws IOException {
    String id = "n" + (++unique); Element citation = child(e, "note-citation"), body = child(e, "note-body");
    target.appendElement("a").attr("href", "/office-notes.html#" + id).appendElement("sup").text(citation == null ? "*" : citation.text());
    Element note = new Element("div"); if (body != null) for (Element block : body.children()) block(block, note, depth + 1);
    notes.put(id, note);
  }
  void frame(Element e, Element target, int depth) throws IOException {
    check(depth); Element image = child(e, "image"); String alt = attr(e, "name"); Element title = child(e, "title"); if (title != null) alt = title.text();
    if (image != null) {
      Element binary = child(image, "binary-data"); String href = attr(image, "href"); byte[] bytes = null; String ext = ""; Element reused = null;
      if (binary != null) {
        String data = binary.wholeText().replaceAll("\\s", ""); if (data.length() > OfficeDocument.IMAGE_LIMIT * 4L / 3 + 4) throw new IOException("document_limit");
        try { bytes = Base64.getDecoder().decode(data); } catch (IllegalArgumentException invalid) { throw new IOException("document_invalid", invalid); }
        String mime = attr(image, "mime-type"); ext = mime.endsWith("jpeg") ? "jpg" : mime.endsWith("svg+xml") ? "svg" : mime.substring(mime.lastIndexOf('/') + 1);
        if (ext.isEmpty()) ext = bytes.length >= 4 && bytes[0] == (byte)0x89 && bytes[1] == 'P' ? "png" : bytes.length >= 2 && bytes[0] == (byte)0xff && bytes[1] == (byte)0xd8 ? "jpg" : "";
      } else if (!href.isEmpty()) {
        try {
          if (new java.net.URI(href).getScheme() == null && !href.startsWith("//")) {
            String path = book.resolve(href, "/content.xml");
            if (images.containsKey(path)) reused = new Element("img").attr("src", images.get(path)).attr("alt", alt).attr("loading", "lazy").attr("decoding", "async");
            else if (book.entry(path) != null) {
              bytes = book.read(path, OfficeDocument.IMAGE_LIMIT); ext = DocumentKind.extension(path);
              reused = OfficeDocument.image(book, bytes, ext, ++imageNumber, alt);
              if (reused.normalName().equals("img")) images.put(path, reused.attr("src"));
            }
          }
        } catch (java.net.URISyntaxException ignored) { }
      }
      if (reused != null) target.appendChild(reused);
      else if (bytes == null) target.appendElement("span").addClass("word-missing-image").text("[" + (alt.isBlank() ? WordDocx.label("Рисунок", "Drawing") : alt) + "]");
      else target.appendChild(OfficeDocument.image(book, bytes, ext, ++imageNumber, alt));
    }
    Element box = child(e, "text-box"); if (box != null) for (Element c : box.children()) block(c, target, depth + 1);
  }
}
