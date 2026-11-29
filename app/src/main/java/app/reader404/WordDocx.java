package app.reader404;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.jsoup.nodes.*;

/** Reads WordprocessingML directly; no desktop XMLBeans, AWT or office installation. */
final class WordDocx {
  record Rel(String target, String type, boolean external) {}
  record Numbering(String id, int level, String format, int start) {}
  record Style(Element paragraph, Element run, String basedOn) {}
  final EbookBook book;
  final Map<String, Map<String, Rel>> relationships = new HashMap<>();
  final Map<String, Style> styles = new HashMap<>();
  final Map<String, Map<Integer, Numbering>> numbering = new HashMap<>();
  final Map<String, Element> notes = new LinkedHashMap<>();
  final Set<String> usedNotes = new HashSet<>();
  final Map<Element, WordBuilder.Lists> cellLists = new IdentityHashMap<>();
  WordBuilder writer;
  Element defaultParagraph, defaultRun;
  String main, normalStyle = "";
  int unique, visited;

  WordDocx(EbookBook book) { this.book = book; }

  void read(File file) throws IOException {
    if (WordDoc.compound(file)) {
      if (WordDoc.encrypted(file)) throw new IOException("word_password");
      new WordDoc(book).read(file);
      return;
    }
    book.encoding = "UTF-8";
    book.openZip(file);
    if (book.entry("/[Content_Types].xml") == null) throw new IOException("word_invalid");
    main = "/word/document.xml";
    for (Rel relation : relations("/").values())
      if (relation.type().endsWith("/officeDocument") && !relation.external()) main = relation.target();
    if (book.entry(main) == null) throw new IOException("word_invalid");
    Document types = xml("/[Content_Types].xml");
    for (Element e : types.getAllElements()) {
      if (local(e).equals("Override")) {
        String path = attr(e, "PartName"), mime = attr(e, "ContentType");
        if (mime.contains("macroEnabled")) throw new IOException("word_unsupported");
        book.mediaTypes.put(BookContent.key(path), mime);
      }
    }
    Map<String, String> defaults = new HashMap<>();
    for (Element e : types.getAllElements()) if (local(e).equals("Default"))
      defaults.put(attr(e, "Extension").toLowerCase(Locale.ROOT), attr(e, "ContentType"));
    for (BookContent.Entry entry : book.entries.values()) {
      String mime = defaults.get(DocumentKind.extension(entry.path()));
      if (mime != null) book.mediaTypes.putIfAbsent(BookContent.key(entry.path()), mime);
    }
    metadata();
    Map<String, Rel> rels = relations(main);
    for (Rel r : rels.values()) {
      if (r.external()) continue;
      if (r.type().endsWith("/styles")) readStyles(r.target());
      else if (r.type().endsWith("/numbering")) readNumbering(r.target());
      else if (r.type().endsWith("/footnotes")) readNotes(r.target(), "f");
      else if (r.type().endsWith("/endnotes")) readNotes(r.target(), "e");
    }
    Document document = xml(main);
    Element body = first(document, "body");
    if (body == null) throw new IOException("word_invalid");
    writer = new WordBuilder(book);
    for (Element block : body.children()) block(block, null, main, 0);
    writer.finish();
    writeNotes();
  }

  Document xml(String path) throws IOException {
    byte[] bytes = book.read(path, BookContent.MEMBER_LIMIT);
    String content = TextCodec.decode(bytes, TextCodec.encoding(bytes));
    if (content.toUpperCase(Locale.ROOT).contains("<!DOCTYPE")) throw new IOException("word_invalid");
    return EbookBook.xml(content);
  }

  Map<String, Rel> relations(String part) throws IOException {
    Map<String, Rel> cached = relationships.get(part);
    if (cached != null) return cached;
    String path = part.equals("/") ? "/_rels/.rels"
        : part.substring(0, part.lastIndexOf('/') + 1) + "_rels/" + part.substring(part.lastIndexOf('/') + 1) + ".rels";
    Map<String, Rel> result = new HashMap<>();
    relationships.put(part, result);
    if (book.entry(path) == null) return result;
    for (Element e : EbookBook.all(xml(path), "Relationship")) {
      String id = attr(e, "Id"), target = attr(e, "Target");
      boolean external = attr(e, "TargetMode").equalsIgnoreCase("External");
      if (!external) {
        try { target = book.resolve(target, part); }
        catch (IOException invalid) { continue; }
      }
      if (!id.isEmpty()) result.put(id, new Rel(target, attr(e, "Type"), external));
    }
    return result;
  }

  void metadata() throws IOException {
    String core = "/docProps/core.xml";
    for (Rel relation : relations("/").values())
      if (relation.type().endsWith("/metadata/core-properties") && !relation.external()) core = relation.target();
    if (book.entry(core) == null) return;
    Document doc = xml(core);
    Element title = first(doc, "title"), creator = first(doc, "creator");
    if (title != null && !title.text().isBlank()) book.title = title.text();
    if (creator != null) book.author = creator.text();
  }

  void readStyles(String path) throws IOException {
    Document doc = xml(path);
    Element defaults = first(doc, "docDefaults");
    if (defaults != null) {
      Element p = first(defaults, "pPrDefault"), r = first(defaults, "rPrDefault");
      defaultParagraph = p == null ? null : child(p, "pPr");
      defaultRun = r == null ? null : child(r, "rPr");
    }
    for (Element e : EbookBook.all(doc, "style")) {
      String id = attr(e, "styleId");
      styles.put(id, new Style(child(e, "pPr"), child(e, "rPr"), val(child(e, "basedOn"))));
      if (attr(e, "type").equals("paragraph") && on(e, "default")) normalStyle = id;
    }
  }

  void readNumbering(String path) throws IOException {
    Document doc = xml(path);
    Map<String, Map<Integer, Numbering>> abstractLists = new HashMap<>();
    for (Element a : EbookBook.all(doc, "abstractNum")) {
      Map<Integer, Numbering> levels = new HashMap<>();
      for (Element level : a.children()) if (local(level).equals("lvl")) {
        int n = integer(attr(level, "ilvl"), 0, 8);
        levels.put(n, new Numbering("", n, val(child(level, "numFmt")), integer(val(child(level, "start")), 1, 1000000)));
      }
      abstractLists.put(attr(a, "abstractNumId"), levels);
    }
    for (Element n : EbookBook.all(doc, "num")) {
      String id = attr(n, "numId");
      Map<Integer, Numbering> levels = new HashMap<>(abstractLists.getOrDefault(val(child(n, "abstractNumId")), Map.of()));
      for (Element override : n.children()) if (local(override).equals("lvlOverride")) {
        int level = integer(attr(override, "ilvl"), 0, 8);
        Numbering before = levels.getOrDefault(level, new Numbering(id, level, "decimal", 1));
        Element full = child(override, "lvl"), start = child(override, "startOverride");
        String format = full == null ? before.format() : val(child(full, "numFmt"));
        levels.put(level, new Numbering(id, level, format,
            start != null ? integer(val(start), 1, 1000000) : before.start()));
      }
      numbering.put(id, levels);
    }
  }

  void readNotes(String path, String prefix) throws IOException {
    for (Element e : EbookBook.all(xml(path), prefix.equals("f") ? "footnote" : "endnote")) {
      String id = attr(e, "id");
      if (!id.startsWith("-") && !id.equals("0") && id.matches("[0-9]{1,8}")) {
        e.attr("data-word-part", path);
        notes.put(prefix + id, e);
      }
    }
  }

  void writeNotes() throws IOException {
    if (usedNotes.isEmpty()) return;
    String path = "/word-notes.html";
    Document doc = Document.createShell("");
    doc.body().appendElement("h1").text(label("Примечания", "Notes"));
    for (var entry : notes.entrySet()) {
      if (!usedNotes.contains(entry.getKey())) continue;
      Element note = doc.body().appendElement("section").id(entry.getKey());
      note.appendElement("h2").text(entry.getKey().substring(1));
      for (Element block : entry.getValue().children()) block(block, note, entry.getValue().attr("data-word-part"), 0);
      cellLists.remove(note);
      book.noteTargets.add(path + "#" + entry.getKey());
      book.noteText.put(path + "#" + entry.getKey(), note.text());
    }
    doc.outputSettings().prettyPrint(false);
    book.page(path, label("Примечания", "Notes"), doc.body().html(), null);
  }

  List<Element> properties(String id, boolean run) {
    List<Element> found = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < 32 && id != null && !id.isEmpty() && seen.add(id); i++) {
      Style style = styles.get(id);
      if (style == null) break;
      Element value = run ? style.run() : style.paragraph();
      if (value != null) found.add(value);
      id = style.basedOn();
    }
    Collections.reverse(found);
    return found;
  }

  List<Element> paragraphProperties(Element paragraph) {
    Element direct = child(paragraph, "pPr");
    String id = direct == null ? "" : val(child(direct, "pStyle"));
    List<Element> result = new ArrayList<>();
    if (defaultParagraph != null) result.add(defaultParagraph);
    result.addAll(properties(id.isEmpty() ? normalStyle : id, false));
    if (direct != null) result.add(direct);
    return result;
  }

  static Element property(List<Element> properties, String name) {
    Element result = null;
    for (Element p : properties) { Element found = child(p, name); if (found != null) result = found; }
    return result;
  }

  int heading(List<Element> properties, Element paragraph) {
    Element outline = property(properties, "outlineLvl");
    if (outline != null) {
      int level = integer(val(outline), 0, 9);
      return level < 6 ? level + 1 : 0;
    }
    String style = val(property(properties, "pStyle"));
    if (style.toLowerCase(Locale.ROOT).matches("heading[1-6]")) return style.charAt(style.length() - 1) - '0';
    return 0;
  }

  WordBuilder.ListSpec list(List<Element> properties) {
    String id = "";
    int level = 0;
    for (Element p : properties) {
      Element num = child(p, "numPr");
      if (num == null) continue;
      Element numId = child(num, "numId"), depth = child(num, "ilvl");
      if (numId != null) id = val(numId);
      if (depth != null) level = integer(val(depth), 0, 8);
    }
    if (id.isEmpty() || id.equals("0")) return null;
    Numbering n = numbering.getOrDefault(id, Map.of()).getOrDefault(level, new Numbering(id, level, "decimal", 1));
    boolean ordered = !n.format().equals("bullet") && !n.format().equals("none");
    String type = switch (n.format()) {
      case "lowerLetter" -> "a"; case "upperLetter" -> "A";
      case "lowerRoman" -> "i"; case "upperRoman" -> "I"; default -> "1";
    };
    return new WordBuilder.ListSpec(id, level, ordered, n.start(), type);
  }

  void block(Element source, Element container, String part, int depth) throws IOException {
    check(depth);
    String name = local(source);
    if (name.equals("p")) {
      List<Element> props = paragraphProperties(source);
      int heading = container == null ? heading(props, source) : 0;
      if (container == null) writer.before(heading);
      Element paragraph = new Element(heading == 0 ? "p" : "h" + heading);
      String align = val(property(props, "jc"));
      if (Arrays.asList("left", "right", "center", "both", "start", "end").contains(align))
        paragraph.attr("style", "text-align:" + (align.equals("both") ? "justify" : align));
      List<Element> run = new ArrayList<>();
      if (defaultRun != null) run.add(defaultRun);
      Element direct = child(source, "pPr");
      String style = direct == null ? "" : val(child(direct, "pStyle"));
      run.addAll(properties(style.isEmpty() ? normalStyle : style, true));
      inline(source, paragraph, part, run, depth + 1);
      if (paragraph.childNodeSize() == 0) paragraph.appendText("\u00a0");
      if (container == null) writer.add(paragraph, heading, list(props));
      else cellLists.computeIfAbsent(container, c -> new WordBuilder.Lists(c, writer.counters)).add(paragraph, list(props));
    } else if (name.equals("tbl")) {
      if (container == null) writer.before(0);
      Element table = table(source, part, depth + 1);
      if (container == null) writer.add(table, 0, null); else cellLists.computeIfAbsent(container, c -> new WordBuilder.Lists(c, writer.counters)).add(table, null);
    } else if (name.equals("sdt")) {
      Element content = child(source, "sdtContent");
      if (content != null) for (Element e : content.children()) block(e, container, part, depth + 1);
    } else if (Arrays.asList("customXml", "ins", "sdtContent").contains(name)) {
      for (Element e : source.children()) block(e, container, part, depth + 1);
    }
  }

  Element table(Element source, String part, int depth) throws IOException {
    check(depth);
    Element table = new Element("table");
    Map<Integer, Element> vertical = new HashMap<>();
    for (Element row : source.children()) if (local(row).equals("tr")) {
      check(depth);
      Element tr = table.appendElement("tr");
      boolean header = child(row, "trPr") != null && child(child(row, "trPr"), "tblHeader") != null;
      int column = 0;
      Set<Element> continued = new HashSet<>();
      for (Element cell : row.children()) if (local(cell).equals("tc")) {
        Element props = child(cell, "tcPr");
        int span = props == null ? 1 : integer(val(child(props, "gridSpan")), 1, 64);
        Element merge = props == null ? null : child(props, "vMerge");
        Element previous = vertical.get(column);
        if (merge != null && !val(merge).equals("restart") && previous != null) {
          if (continued.add(previous)) previous.attr("rowspan", Integer.toString(integer(previous.attr("rowspan"), 1, 100000) + 1));
          column += span;
          continue;
        }
        Element td = tr.appendElement(header ? "th" : "td");
        if (span > 1) td.attr("colspan", Integer.toString(span));
        for (int i = column; i < column + span; i++) {
          if (merge != null && val(merge).equals("restart")) vertical.put(i, td); else vertical.remove(i);
        }
        for (Element content : cell.children()) block(content, td, part, depth + 1);
        cellLists.remove(td);
        column += span;
        if (column > 1024) throw new IOException("word_limit");
      }
    }
    return table;
  }

  void inline(Element source, Element target, String part, List<Element> inherited, int depth) throws IOException {
    check(depth);
    for (Node node : source.childNodes()) {
      if (!(node instanceof Element e)) continue;
      String name = local(e);
      if (Arrays.asList("pPr", "rPr", "sdtPr", "del", "moveFrom", "instrText", "delText", "fldChar", "proofErr").contains(name)) continue;
      switch (name) {
        case "r" -> {
          List<Element> props = new ArrayList<>(inherited);
          Element direct = child(e, "rPr");
          String style = direct == null ? "" : val(child(direct, "rStyle"));
          props.addAll(properties(style, true));
          if (direct != null) props.add(direct);
          if (enabled(property(props, "vanish")) || enabled(property(props, "webHidden"))) continue;
          Element span = target.appendElement("span");
          String css = runCss(props);
          if (!css.isEmpty()) span.attr("style", css);
          inline(e, span, part, props, depth + 1);
        }
        case "t" -> target.appendText(e.wholeText());
        case "tab" -> target.appendText("\u00a0\u00a0\u00a0\u00a0");
        case "br", "cr" -> target.appendElement("br");
        case "noBreakHyphen" -> target.appendText("\u2011");
        case "softHyphen" -> target.appendText("\u00ad");
        case "bookmarkStart" -> {
          String bookmark = attr(e, "name"), id = "word-bookmark-" + (++unique);
          target.appendElement("span").id(id);
          if (part.equals(main)) writer.bookmark(bookmark, id);
          else book.wordTargets.putIfAbsent(bookmark, new BookContent.Target("/word-notes.html", id));
        }
        case "hyperlink" -> {
          String href = attr(e, "anchor");
          if (!href.isEmpty()) href = "#" + href;
          else {
            Rel relation = relations(part).get(attr(e, "id"));
            href = relation == null ? "" : WordBuilder.safeLink(relation.target());
          }
          Element destination = href.isEmpty() ? target : target.appendElement("a").attr("href", href);
          inline(e, destination, part, inherited, depth + 1);
        }
        case "footnoteReference", "endnoteReference" -> {
          String id = (name.equals("footnoteReference") ? "f" : "e") + attr(e, "id");
          if (notes.containsKey(id)) {
            usedNotes.add(id);
            target.appendElement("a").attr("href", "/word-notes.html#" + id)
                .appendElement("sup").text(attr(e, "id"));
          }
        }
        case "footnoteRef", "endnoteRef" -> { }
        case "drawing", "pict" -> image(e, target, part, inherited, depth + 1);
        case "AlternateContent" -> {
          Element choice = child(e, "Choice");
          if (choice == null) choice = child(e, "Fallback");
          if (choice != null) inline(choice, target, part, inherited, depth + 1);
        }
        case "sdt" -> {
          Element content = child(e, "sdtContent");
          if (content != null) inline(content, target, part, inherited, depth + 1);
        }
        case "oMath", "oMathPara" -> target.appendChild(math(e, name.equals("oMathPara")));
        case "sym" -> {
          try { target.appendText(String.valueOf((char) Integer.parseInt(attr(e, "char"), 16))); }
          catch (NumberFormatException ignored) { }
        }
        default -> inline(e, target, part, inherited, depth + 1);
      }
    }
  }

  String runCss(List<Element> props) {
    StringBuilder css = new StringBuilder();
    if (enabled(property(props, "b"))) css.append("font-weight:bold;");
    if (enabled(property(props, "i"))) css.append("font-style:italic;");
    Element underline = property(props, "u");
    boolean u = underline != null && !Arrays.asList("none", "0", "false").contains(val(underline));
    boolean strike = enabled(property(props, "strike")) || enabled(property(props, "dstrike"));
    if (u || strike) css.append("text-decoration:").append(u ? "underline " : "").append(strike ? "line-through" : "").append(';');
    String vertical = val(property(props, "vertAlign"));
    if (vertical.equals("superscript") || vertical.equals("subscript"))
      css.append("vertical-align:").append(vertical.equals("superscript") ? "super" : "sub").append(";font-size:.75em;");
    Element size = property(props, "sz");
    if (size != null && !vertical.equals("superscript") && !vertical.equals("subscript"))
      css.append("font-size:").append(integer(val(size), 12, 192) / 2f).append("pt;");
    return css.toString();
  }

  void image(Element source, Element target, String part, List<Element> inherited, int depth) throws IOException {
    check(depth);
    String id = "";
    for (Element e : source.getAllElements()) {
      if (local(e).equals("blip") && !attr(e, "embed").isEmpty()) { id = attr(e, "embed"); break; }
      if (local(e).equals("imagedata") && !attr(e, "id").isEmpty()) id = attr(e, "id");
    }
    String alt = "";
    Element info = first(source, "docPr");
    if (info != null) alt = attr(info, "descr");
    boolean shown = false;
    Rel relation = relations(part).get(id);
    if (relation != null && !relation.external() && book.entry(relation.target()) != null) {
      String ext = DocumentKind.extension(relation.target());
      if (Arrays.asList("png", "jpg", "jpeg", "gif", "webp", "svg", "bmp", "avif").contains(ext)) {
        shown = true;
        Element image = target.appendElement("img").attr("loading", "lazy").attr("decoding", "async").attr("src", relation.target()).attr("alt", alt);
        Element extent = first(source, "extent");
        if (extent != null) {
          try {
            double width = Double.parseDouble(attr(extent, "cx")) / 9525d;
            if (Double.isFinite(width) && width > 0) image.attr("style", "width:" + Math.min(4096, Math.round(width)) + "px;max-width:100%;height:auto");
          } catch (NumberFormatException ignored) { }
        }
      }
    }
    List<Element> boxes = EbookBook.all(source, "txbxContent");
    if (!shown && boxes.isEmpty()) target.appendElement("span").addClass("word-missing-image")
        .text("[" + (alt.isBlank() ? label("Рисунок", "Drawing") : alt) + "]");
    for (Element box : boxes)
      for (Element p : box.children()) if (local(p).equals("p")) {
        target.appendElement("br"); inline(p, target, part, inherited, depth + 1);
      }
  }

  Element math(Element source, boolean display) throws IOException {
    Element root = new Element("math").attr("xmlns", "http://www.w3.org/1998/Math/MathML")
        .attr("display", display ? "block" : "inline").attr("aria-label", source.text());
    root.appendChild(mathNode(source, 0));
    return root;
  }

  Element mathNode(Element source, int depth) throws IOException {
    check(depth);
    String name = local(source);
    if (name.endsWith("Pr")) return new Element("mrow");
    if (name.equals("t")) return new Element(source.wholeText().matches("[0-9.,]+") ? "mn" : "mi").text(source.wholeText());
    if (name.equals("f")) return mathPair(source, "mfrac", "num", "den", depth);
    if (name.equals("sSup")) return mathPair(source, "msup", "e", "sup", depth);
    if (name.equals("sSub")) return mathPair(source, "msub", "e", "sub", depth);
    if (name.equals("sSubSup")) {
      Element out = mathPair(source, "msubsup", "e", "sub", depth);
      Element sup = child(source, "sup"); out.appendChild(sup == null ? new Element("mrow") : mathNode(sup, depth + 1)); return out;
    }
    if (name.equals("rad")) {
      Element degree = child(source, "deg"), base = child(source, "e");
      boolean square = degree == null || degree.text().isEmpty();
      Element out = new Element(square ? "msqrt" : "mroot");
      out.appendChild(base == null ? new Element("mrow") : mathNode(base, depth + 1));
      if (!square) out.appendChild(mathNode(degree, depth + 1)); return out;
    }
    Element out = new Element("mrow");
    if (name.equals("d")) out.appendElement("mo").text("(");
    for (Element e : source.children()) if (!local(e).endsWith("Pr")) out.appendChild(mathNode(e, depth + 1));
    if (name.equals("d")) out.appendElement("mo").text(")");
    return out;
  }

  Element mathPair(Element source, String tag, String first, String second, int depth) throws IOException {
    Element out = new Element(tag), a = child(source, first), b = child(source, second);
    out.appendChild(a == null ? new Element("mrow") : mathNode(a, depth + 1));
    out.appendChild(b == null ? new Element("mrow") : mathNode(b, depth + 1)); return out;
  }

  void check(int depth) throws IOException {
    BookContent.check();
    if (depth > 64 || ++visited > 500000) throw new IOException("word_limit");
  }

  static String local(Element e) { return EbookBook.local(e); }
  static Element child(Element e, String name) { return e == null ? null : EbookBook.child(e, name); }
  static Element first(Element e, String name) {
    if (e == null) return null;
    for (Element candidate : e.getAllElements()) if (local(candidate).equals(name)) return candidate;
    return null;
  }
  static String attr(Element e, String name) {
    if (e == null) return "";
    for (Attribute a : e.attributes()) {
      String n = a.getKey();
      if (n.substring(n.indexOf(':') + 1).equalsIgnoreCase(name)) return a.getValue();
    }
    return "";
  }
  static String val(Element e) { return attr(e, "val"); }
  static boolean on(Element e, String attribute) { return !Arrays.asList("", "false", "off", "0").contains(attr(e, attribute).toLowerCase(Locale.ROOT)); }
  static boolean enabled(Element e) { return e != null && !Arrays.asList("false", "off", "0", "none").contains(val(e).toLowerCase(Locale.ROOT)); }
  static int integer(String text, int minimum, int maximum) {
    try { return Math.max(minimum, Math.min(maximum, Integer.parseInt(text))); }
    catch (NumberFormatException ignored) { return minimum; }
  }
  static String label(String ru, String en) { return Locale.getDefault().getLanguage().equals("ru") ? ru : en; }
}
