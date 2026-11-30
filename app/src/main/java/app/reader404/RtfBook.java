package app.reader404;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.rtfparserkit.parser.*;
import com.rtfparserkit.parser.standard.StandardRtfParser;
import com.rtfparserkit.rtf.*;
import org.jsoup.nodes.*;

/** RTF character decoding is delegated to Parser Kit; this listener writes bounded book chapters. */
final class RtfBook extends RtfListenerAdaptor {
  static final class Field { String instruction = ""; }
  static final class Picture { String type = ""; final StringBuilder hex = new StringBuilder(); ByteArrayOutputStream binary; }
  static final class ListDef { int id = -1; final List<Integer> formats = new ArrayList<>(), starts = new ArrayList<>(); }
  static final class ListOverride { int id = -1, list = -1; }
  static final class State implements Cloneable {
    String destination = "text", captureType = "", link = "", align = "";
    boolean bold, italic, underline, strike, hidden, deleted, inTable;
    int vertical, outline = 9, style = -1, list = -1, level, start = 1;
    StringBuilder capture; Field field; Picture picture; ListDef definition; ListOverride override;
    State copy() { try { return (State) clone(); } catch (CloneNotSupportedException impossible) { throw new AssertionError(impossible); } }
  }
  final EbookBook book;
  final Deque<State> stack = new ArrayDeque<>();
  final Map<Integer, Integer> outlineStyles = new HashMap<>(), listOverrides = new HashMap<>();
  final Map<Integer, ListDef> definitions = new HashMap<>();
  final Map<String, Element> notes = new LinkedHashMap<>();
  final StringBuilder pending = new StringBuilder();
  State state = new State(); WordBuilder writer;
  Element paragraph, table, row, cell;
  int paragraphHeading, paragraphList = -1, paragraphLevel, events, textCharacters, unique, imageNumber, cells, tableRows;
  String paragraphAlign = "";
  RtfBook(EbookBook book) { this.book = book; }

  void read(File file) throws IOException {
    if (file.length() > OfficeDocument.INPUT_LIMIT) throw new IOException("document_limit");
    byte[] bytes = TextCodec.read(new FileInputStream(file), OfficeDocument.INPUT_LIMIT); validate(bytes); book.encoding = "UTF-8";
    try {
      new StandardRtfParser().parse(new RtfStreamSource(new ByteArrayInputStream(bytes)), this);
      flushText(); finishParagraph(); finishTable(); writer().finish(); OfficeDocument.notes(book, notes);
    } catch (UncheckedIOException failure) { throw failure.getCause(); }
    catch (IllegalArgumentException | NoSuchElementException invalid) { throw new IOException("document_invalid", invalid); }
  }
  /** Validate groups and binary lengths before the upstream parser can allocate or recurse. */
  static void validate(byte[] data) throws IOException {
    String header = new String(data, 0, Math.min(64, data.length), StandardCharsets.US_ASCII).trim();
    if (!header.startsWith("{\\rtf1") || header.length() > 6 && Character.isDigit(header.charAt(6))) throw new IOException("document_invalid");
    int depth = 0, commands = 0, steps = 0; boolean ended = false;
    for (int i = 0; i < data.length;) {
      if ((++steps & 4095) == 0) BookContent.check();
      int c = data[i++] & 255;
      if (ended) { if (c > 32) throw new IOException("document_invalid"); continue; }
      if (c == '{') { if (++depth > 64) throw new IOException("document_limit"); }
      else if (c == '}') { if (--depth < 0) throw new IOException("document_invalid"); if (depth == 0) ended = true; }
      else if (c == '\\') {
        if (++commands > 2000000 || i >= data.length) throw new IOException("document_limit");
        int start = i; c = data[i++] & 255;
        if (c == '\'') {
          if (i + 2 > data.length || Character.digit((char)data[i], 16) < 0 || Character.digit((char)data[i+1], 16) < 0) throw new IOException("document_invalid"); i += 2;
        } else if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z') {
          while (i < data.length && (data[i] >= 'a' && data[i] <= 'z' || data[i] >= 'A' && data[i] <= 'Z')) i++;
          if (i - start > 64) throw new IOException("document_limit");
          String command = new String(data, start, i-start, StandardCharsets.US_ASCII); boolean negative = i < data.length && data[i] == '-'; if (negative) i++;
          long n = 0; boolean parameter = false;
          while (i < data.length && data[i] >= '0' && data[i] <= '9') { parameter = true; n = n * 10 + data[i++] - '0'; if (n > Integer.MAX_VALUE) throw new IOException("document_limit"); }
          if (i < data.length && data[i] == ' ') i++;
          if (command.equals("bin")) { if (!parameter || negative || n > OfficeDocument.IMAGE_LIMIT || n > data.length-i) throw new IOException("document_limit"); i += (int)n; }
          if (command.equals("uc") && (negative || n > 16)) throw new IOException("document_limit");
        }
      }
    }
    if (depth != 0 || !ended) throw new IOException("document_invalid");
  }
  interface Action { void run() throws IOException; }
  void perform(Action action) { try { if (++events > 4000000) throw new IOException("document_limit"); BookContent.check(); action.run(); } catch (IOException e) { throw new UncheckedIOException(e); } }
  WordBuilder writer() { if (writer == null) writer = new WordBuilder(book); return writer; }
  @Override public void processGroupStart() { perform(() -> { flushText(); stack.push(state); state = state.copy(); }); }
  @Override public void processGroupEnd() { perform(() -> {
    flushText(); if (stack.isEmpty()) throw new IOException("document_invalid"); State parent = stack.pop();
    if (state.capture != null && state.capture != parent.capture) capture(state.captureType, state.capture.toString());
    if (state.picture != null && state.picture != parent.picture) picture(state.picture);
    if (state.destination.equals("stylesheet") && state.style >= 0 && state.style != parent.style) outlineStyles.put(state.style, state.outline);
    if (state.definition != null && state.definition != parent.definition && state.definition.id >= 0) definitions.put(state.definition.id, state.definition);
    if (state.override != null && state.override != parent.override && state.override.id >= 0) listOverrides.put(state.override.id, state.override.list);
    state = parent;
  }); }
  @Override public void processString(String text) { perform(() -> {
    if ((textCharacters += text.length()) > 16 * 1024 * 1024) throw new IOException("document_limit");
    if (state.capture != null) { state.capture.append(text); if (state.capture.length() > 1000000) throw new IOException("document_limit"); }
    else if (state.picture != null) { state.picture.hex.append(text); if (state.picture.hex.length() > OfficeDocument.IMAGE_LIMIT * 2L + 100000) throw new IOException("document_limit"); }
    else if (state.destination.equals("text") && !state.hidden && !state.deleted) { pending.append(text); if (pending.length() > 4096 && !Character.isHighSurrogate(pending.charAt(pending.length()-1))) flushText(); }
  }); }
  @Override public void processBinaryBytes(byte[] data) { perform(() -> {
    if (state.picture != null) {
      if (state.picture.binary == null) state.picture.binary = new ByteArrayOutputStream();
      if (state.picture.binary.size() + data.length > OfficeDocument.IMAGE_LIMIT) throw new IOException("document_limit"); state.picture.binary.write(data);
    }
  }); }
  @Override public void processCommand(Command command, int value, boolean hasParameter, boolean optional) { perform(() -> command(command, value, hasParameter, optional)); }

  void command(Command command, int n, boolean parameter, boolean optional) throws IOException {
    String name = command.getCommandName(); flushText();
    if (name.equals("*")) { state.destination = "skip"; return; }
    if (state.destination.equals("skip")) return;
    if (command.getCommandType() == CommandType.Destination || optional) {
      switch (name) {
        case "rtf" -> { }
        case "info" -> state.destination = "info";
        case "title", "author" -> { if (state.destination.equals("info")) captureStart(name); else state.destination = "skip"; }
        case "stylesheet" -> state.destination = "stylesheet";
        case "listtable" -> state.destination = "listtable";
        case "listoverridetable" -> state.destination = "overrides";
        case "list" -> { if (state.destination.equals("listtable")) state.definition = new ListDef(); }
        case "listlevel" -> { if (state.definition != null && state.definition.formats.size() < 9) { state.definition.formats.add(0); state.definition.starts.add(1); } }
        case "listoverride" -> { if (state.destination.equals("overrides")) state.override = new ListOverride(); }
        case "field" -> { if (state.destination.equals("text")) state.field = new Field(); }
        case "fldinst" -> { if (state.field != null) captureStart("instruction"); else state.destination = "skip"; }
        case "fldrslt" -> { if (state.field != null) state.link = hyperlink(state.field.instruction); }
        case "pict" -> { if (state.destination.equals("text")) { state.picture = new Picture(); state.destination = "picture"; } }
        case "shppict" -> { }
        case "bkmkstart" -> { if (state.destination.equals("text")) captureStart("bookmark"); }
        case "footnote" -> {
          if (state.destination.equals("text")) {
            String id = "n" + (++unique); ensureParagraph(); paragraph.appendElement("a").attr("href", "/office-notes.html#" + id).appendElement("sup").text("" + unique); captureStart("note:" + id);
          }
        }
        default -> state.destination = "skip";
      }
      return;
    }
    if (state.destination.equals("stylesheet")) { if (name.equals("s")) state.style = n; else if (name.equals("outlinelevel")) state.outline = n; return; }
    if (state.destination.equals("listtable") || state.destination.equals("overrides")) {
      if (name.equals("listid")) { if (state.definition != null) state.definition.id = n; if (state.override != null) state.override.list = n; }
      else if (name.equals("ls") && state.override != null) state.override.id = n;
      else if (state.definition != null && !state.definition.formats.isEmpty()) {
        int last = state.definition.formats.size()-1; if (name.equals("levelnfc")) state.definition.formats.set(last, n); else if (name.equals("levelstartat")) state.definition.starts.set(last, Math.max(1,n));
      }
      return;
    }
    if (state.picture != null) { if (name.equals("pngblip")) state.picture.type = "png"; else if (name.equals("jpegblip")) state.picture.type = "jpg"; return; }
    if (state.capture != null) { if (name.equals("par") || name.equals("line")) state.capture.append('\n'); else if (name.equals("tab")) state.capture.append('\t'); return; }
    if (!state.destination.equals("text")) return;
    boolean on = !parameter || n != 0;
    switch (name) {
      case "nonshppict" -> state.destination = "skip";
      case "b" -> state.bold = on;
      case "i" -> state.italic = on;
      case "ul", "ulw", "uld", "uldb" -> state.underline = on;
      case "ulnone" -> state.underline = false;
      case "strike", "striked" -> state.strike = on;
      case "v" -> state.hidden = on;
      case "deleted" -> state.deleted = on;
      case "super" -> state.vertical = 1;
      case "sub" -> state.vertical = -1;
      case "nosupersub" -> state.vertical = 0;
      case "plain" -> { state.bold = state.italic = state.underline = state.strike = state.hidden = state.deleted = false; state.vertical = 0; }
      case "pard" -> { state.outline = 9; state.list = -1; state.level = 0; state.inTable = false; state.align = ""; }
      case "s" -> state.outline = outlineStyles.getOrDefault(n, 9);
      case "outlinelevel" -> state.outline = n;
      case "ql" -> state.align = "left";
      case "qr" -> state.align = "right";
      case "qc" -> state.align = "center";
      case "qj" -> state.align = "justify";
      case "ls" -> state.list = n;
      case "ilvl" -> state.level = Math.max(0, Math.min(8,n));
      case "par", "sect", "page" -> finishParagraph();
      case "line" -> { ensureParagraph(); paragraph.appendElement("br"); }
      case "tab" -> pending.append("\u00a0\u00a0\u00a0\u00a0");
      case "intbl" -> state.inTable = on;
      case "trowd" -> { finishParagraph(); if (row != null) finishRow(); if (table == null) { writer().before(0); table = new Element("table"); tableRows = 0; } row = new Element("tr"); state.inTable = true; }
      case "cell", "nestcell" -> finishCell();
      case "row", "nestrow" -> finishRow();
      default -> { }
    }
  }
  void captureStart(String type) { state.captureType = type; state.capture = new StringBuilder(); state.destination = "capture"; }
  void capture(String type, String text) throws IOException {
    switch (type) {
      case "title" -> { if (!text.isBlank()) book.title = text.trim(); }
      case "author" -> book.author = text.trim();
      case "instruction" -> { if (state.field != null) state.field.instruction = text; }
      case "bookmark" -> { String name = text.trim(); if (!name.isEmpty()) { ensureParagraph(); String id = "rtf-anchor-" + (++unique); paragraph.appendElement("span").id(id); writer().bookmark(name, id); } }
      default -> { if (type.startsWith("note:")) notes.put(type.substring(5), new Element("p").text(text)); }
    }
  }
  static String hyperlink(String instruction) {
    java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?is)^\\s*HYPERLINK\\s+(?:\\\\l\\s+)?(?:\"([^\"]*)\"|(\\S+))").matcher(instruction);
    if (!m.find()) return ""; String target = m.group(1) != null ? m.group(1) : m.group(2);
    if (instruction.matches("(?is)^\\s*HYPERLINK\\s+\\\\l.*")) target = "#" + target;
    return WordBuilder.safeLink(target);
  }
  void flushText() throws IOException {
    if (pending.length() == 0) return; ensureParagraph(); Element target = paragraph;
    if (!state.link.isEmpty()) target = target.appendElement("a").attr("href", state.link);
    String css = (state.bold ? "font-weight:bold;" : "") + (state.italic ? "font-style:italic;" : "")
        + (state.underline || state.strike ? "text-decoration:" + (state.underline ? "underline " : "") + (state.strike ? "line-through" : "") + ";" : "");
    if (!css.isEmpty()) target = target.appendElement("span").attr("style", css);
    if (state.vertical != 0) target = target.appendElement(state.vertical > 0 ? "sup" : "sub");
    target.appendText(WordBuilder.clean(pending.toString())); pending.setLength(0);
  }
  void ensureParagraph() throws IOException {
    if (paragraph != null) return;
    boolean tabular = state.inTable || row != null;
    if (!tabular) finishTable();
    paragraphHeading = state.outline >= 0 && state.outline <= 5 && !tabular ? state.outline + 1 : 0;
    paragraphList = state.list; paragraphLevel = state.level; paragraphAlign = state.align;
    if (!tabular) writer().before(paragraphHeading);
    paragraph = new Element(paragraphHeading > 0 ? "h" + paragraphHeading : "p"); if (!paragraphAlign.isEmpty()) paragraph.attr("style", "text-align:" + paragraphAlign);
  }
  void finishParagraph() throws IOException {
    flushText(); if (paragraph == null) return;
    if (state.inTable || row != null) { ensureCell(); cell.appendChild(paragraph); }
    else {
      WordBuilder.ListSpec list = null;
      if (paragraphList >= 0) {
        ListDef definition = definitions.get(listOverrides.getOrDefault(paragraphList, paragraphList)); int format = 0, start = 1;
        if (definition != null && definition.formats.size() > paragraphLevel) { format = definition.formats.get(paragraphLevel); start = definition.starts.get(paragraphLevel); }
        list = new WordBuilder.ListSpec("rtf-list-"+paragraphList, paragraphLevel, format != 23, start, switch (format) { case 1 -> "I"; case 2 -> "i"; case 3 -> "A"; case 4 -> "a"; default -> "1"; });
      }
      writer().add(paragraph, paragraphHeading, list);
    }
    paragraph = null;
  }
  void ensureCell() throws IOException {
    if (table == null) { writer().before(0); table = new Element("table"); tableRows = 0; }
    if (row == null) row = new Element("tr"); if (cell == null) { if (++cells > 10000) throw new IOException("document_limit"); cell = new Element("td"); }
  }
  void finishCell() throws IOException { finishParagraph(); ensureCell(); row.appendChild(cell); cell = null; }
  void finishRow() throws IOException {
    finishParagraph(); if (row == null) return; if (cell != null) { row.appendChild(cell); cell = null; }
    if (++tableRows > 512) throw new IOException("document_limit"); table.appendChild(row); row = null; state.inTable = false;
  }
  void finishTable() throws IOException {
    if (table == null) return; if (row != null) finishRow(); Element finished = table; table = null;
    writer().before(0); writer().add(finished, 0, null);
  }
  void picture(Picture picture) throws IOException {
    byte[] bytes;
    if (picture.binary != null) bytes = picture.binary.toByteArray();
    else {
      ByteArrayOutputStream out = new ByteArrayOutputStream(); int high = -1;
      for (int i = 0; i < picture.hex.length(); i++) {
        char c = picture.hex.charAt(i); if (Character.isWhitespace(c)) continue; int n = Character.digit(c,16);
        if (n < 0) { out.reset(); break; } if (high < 0) high = n; else { out.write(high*16+n); high = -1; }
      }
      bytes = out.toByteArray();
    }
    ensureParagraph(); paragraph.appendChild(OfficeDocument.image(book, bytes, picture.type, ++imageNumber, ""));
  }
}
