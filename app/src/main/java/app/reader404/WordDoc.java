package app.reader404;

import java.io.*;
import java.util.*;
import java.util.regex.*;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.hwpf.*;
import org.apache.poi.hwpf.usermodel.*;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.jsoup.nodes.Element;

/** Binary Word reader. Never calls AWT/imageio or the desktop WordToHtmlConverter. */
final class WordDoc {
  static final long INPUT_LIMIT = 64L * 1024 * 1024;
  final EbookBook book;
  final Set<Integer> pictures = new HashSet<>();
  final Deque<Field> fields = new ArrayDeque<>();
  HWPFDocument document;
  WordBuilder writer;
  int units, imageNumber;

  static final class Field {
    final StringBuilder instruction = new StringBuilder();
    boolean result;
    String link = "";
  }

  WordDoc(EbookBook book) { this.book = book; }

  static boolean compound(File file) throws IOException {
    try (InputStream in = new FileInputStream(file)) {
      byte[] header = DocumentLoader.readHead(in, 8);
      return Arrays.equals(header, new byte[]{(byte)0xd0,(byte)0xcf,0x11,(byte)0xe0,(byte)0xa1,(byte)0xb1,0x1a,(byte)0xe1});
    }
  }

  static boolean encrypted(File file) throws IOException {
    try (POIFSFileSystem fs = new POIFSFileSystem(file, true)) {
      return fs.getRoot().hasEntry("EncryptedPackage") || fs.getRoot().hasEntry("EncryptionInfo");
    }
  }

  void read(File file) throws IOException {
    if (file.length() > INPUT_LIMIT) throw new IOException("word_limit");
    if (!compound(file)) {
      try (InputStream in = new FileInputStream(file)) {
        byte[] header = DocumentLoader.readHead(in, 4);
        if (header.length >= 2 && header[0] == 'P' && header[1] == 'K') { new WordDocx(book).read(file); return; }
      }
      throw new IOException("word_invalid");
    }
    book.encoding = "UTF-8";
    HWPFDocumentCore.setMaxRecordLength(32 * 1024 * 1024);
    try (POIFSFileSystem fs = new POIFSFileSystem(file, true)) {
      if (fs.getRoot().hasEntry("EncryptedPackage") || fs.getRoot().hasEntry("EncryptionInfo")) throw new IOException("word_password");
      try (HWPFDocument doc = new HWPFDocument(fs)) {
        document = doc;
        if (doc.getText().length() > 16 * 1024 * 1024) throw new IOException("word_limit");
        if (doc.getSummaryInformation() != null) {
          String title = doc.getSummaryInformation().getTitle(), author = doc.getSummaryInformation().getAuthor();
          if (title != null && !title.isBlank()) book.title = title;
          if (author != null) book.author = author;
        }
        writer = new WordBuilder(book);
        range(doc.getRange(), null, -1, 0);
        // Floating raster pictures have no inline character; retain them in a final section.
        boolean caption = false;
        for (Picture picture : doc.getPicturesTable().getAllPictures()) {
          if (pictures.contains(picture.getStartOffset())) continue;
          Element image = picture(picture);
          if (image == null) continue;
          if (!caption) {
            writer.before(1);
            writer.add(new Element("h1").text(WordDocx.label("Изображения", "Images")), 1, null);
            caption = true;
          }
          writer.add(new Element("p").appendChild(image), 0, null);
        }
        writer.finish();
        writeNotes();
      }
    } catch (EncryptedDocumentException encrypted) { throw new IOException("word_password", encrypted); }
    catch (OldWordFileFormatException old) { readOld(file); }
    catch (IllegalArgumentException | IndexOutOfBoundsException invalid) { throw new IOException("word_invalid", invalid); }
  }

  void readOld(File file) throws IOException {
    // Word 6/95 exposes text through HWPFOldDocument, without reliable modern layout properties.
    try (POIFSFileSystem fs = new POIFSFileSystem(file, true); HWPFOldDocument old = new HWPFOldDocument(fs)) {
      String text = old.getDocumentText();
      if (text.length() > 16 * 1024 * 1024) throw new IOException("word_limit");
      writer = new WordBuilder(book);
      for (String paragraph : text.split("\\r")) {
        writer.before(0);
        writer.add(new Element("p").text(WordBuilder.clean(Range.stripFields(paragraph))), 0, null);
      }
      writer.finish();
    } catch (EncryptedDocumentException encrypted) { throw new IOException("word_password", encrypted); }
  }

  void range(Range range, Element container, int tableLevel, int depth) throws IOException {
    check(depth);
    int count = range.numParagraphs();
    if (count > 100000) throw new IOException("word_limit");
    WordBuilder.Lists lists = container == null ? null : new WordBuilder.Lists(container, writer.counters);
    for (int i = 0; i < count; i++) {
      check(depth);
      Paragraph p = range.getParagraph(i);
      if (p.isInTable() && p.getTableLevel() > tableLevel) {
        Table table = range.getTable(p);
        if (container == null) writer.before(0);
        Element html = table(table, depth + 1);
        if (container == null) writer.add(html, 0, null); else lists.add(html, null);
        int end = table.getEndOffset();
        while (i + 1 < count && range.getParagraph(i + 1).getStartOffset() < end) i++;
      } else {
        int heading = container == null && p.getLvl() >= 0 && p.getLvl() <= 5 ? p.getLvl() + 1 : 0;
        if (container == null) writer.before(heading);
        Element paragraph = new Element(heading > 0 ? "h" + heading : "p");
        bookmark(p, paragraph, container == null);
        runs(p, paragraph);
        if (paragraph.childNodeSize() == 0) paragraph.appendText("\u00a0");
        if (container == null) writer.add(paragraph, heading, list(p)); else lists.add(paragraph, list(p));
      }
    }
  }

  WordBuilder.ListSpec list(Paragraph p) {
    if (!p.isInList()) return null;
    int level = Math.max(0, Math.min(8, p.getIlvl())), format = 0, start = 1;
    try {
      HWPFList list = p.getList();
      format = list.getNumberFormat((char) level);
      start = Math.max(1, list.getStartAt((char) level));
    } catch (IllegalArgumentException | IllegalStateException ignored) { }
    String type = switch (format) { case 1 -> "I"; case 2 -> "i"; case 3 -> "A"; case 4 -> "a"; default -> "1"; };
    return new WordBuilder.ListSpec(Integer.toString(p.getIlfo()), level, format != 23, start, type);
  }

  void bookmark(Paragraph paragraph, Element target, boolean main) {
    Bookmarks bookmarks = document.getBookmarks();
    if (!main || bookmarks == null) return;
    Map<Integer, List<Bookmark>> found = bookmarks.getBookmarksStartedBetween(paragraph.getStartOffset(), paragraph.getEndOffset());
    for (List<Bookmark> at : found.values()) for (Bookmark bookmark : at) {
      String id = "word-doc-bookmark-" + bookmark.getStart();
      target.appendElement("span").id(id);
      writer.bookmark(bookmark.getName(), id);
    }
  }

  Element table(Table table, int depth) throws IOException {
    check(depth);
    if (table.numRows() > 20000) throw new IOException("word_limit");
    Element html = new Element("table");
    Map<Integer, Element> vertical = new HashMap<>();
    for (int r = 0; r < table.numRows(); r++) {
      TableRow row = table.getRow(r);
      if (row.numCells() > 1024) throw new IOException("word_limit");
      Element tr = html.appendElement("tr"), previous = null;
      Set<Element> continued = new HashSet<>();
      for (int c = 0; c < row.numCells(); c++) {
        TableCell cell = row.getCell(c);
        if (cell.isMerged() && !cell.isFirstMerged() && previous != null) {
          previous.attr("colspan", Integer.toString(WordDocx.integer(previous.attr("colspan"), 1, 1024) + 1));
          continue;
        }
        Element above = vertical.get(c);
        if (cell.isVerticallyMerged() && !cell.isFirstVerticallyMerged() && above != null) {
          if (continued.add(above)) above.attr("rowspan", Integer.toString(WordDocx.integer(above.attr("rowspan"), 1, 20000) + 1));
          continue;
        }
        Element td = tr.appendElement("td");
        if (cell.isFirstVerticallyMerged()) vertical.put(c, td); else vertical.remove(c);
        range(cell, td, table.getTableLevel(), depth + 1);
        previous = td;
      }
    }
    return html;
  }

  Element picture(Picture picture) throws IOException {
    pictures.add(picture.getStartOffset());
    String extension = picture.suggestFileExtension().toLowerCase(Locale.ROOT);
    if (!Arrays.asList("png", "jpg", "jpeg", "gif", "bmp").contains(extension)) return null;
    byte[] data = picture.getContent();
    if (data.length == 0) return null;
    String path = "/word-images/" + (++imageNumber) + "." + extension;
    book.put(path, data);
    return new Element("img").attr("loading", "lazy").attr("decoding", "async").attr("src", path).attr("alt", WordDocx.label("Рисунок", "Image"));
  }

  void runs(Paragraph p, Element target) throws IOException {
    if (p.numCharacterRuns() > 100000) throw new IOException("word_limit");
    for (int n = 0; n < p.numCharacterRuns(); n++) {
      check(0);
      CharacterRun run = p.getCharacterRun(n);
      if (run.isMarkedDeleted() || run.isVanished()) continue;
      if (document.getPicturesTable().hasPicture(run)) {
        Picture picture = document.getPicturesTable().extractPicture(run, true);
        if (picture != null) { Element image = picture(picture); if (image != null) target.appendChild(image); }
      }
      StringBuilder css = new StringBuilder();
      if (run.isBold()) css.append("font-weight:bold;");
      if (run.isItalic()) css.append("font-style:italic;");
      if (run.isStrikeThrough() || run.isDoubleStrikeThrough()) css.append("text-decoration:line-through;");
      else if (run.getUnderlineCode() != 0) css.append("text-decoration:underline;");
      if (run.isSmallCaps()) css.append("font-variant:small-caps;");
      if (run.isCapitalized()) css.append("text-transform:uppercase;");
      int sub = run.getSubSuperScriptIndex();
      if (sub == 1 || sub == 2) css.append("vertical-align:").append(sub == 1 ? "super" : "sub").append(";font-size:.75em;");
      else css.append("font-size:").append(Math.max(12, Math.min(192, run.getFontSize())) / 2f).append("pt;");
      Element styled = target.appendElement("span").attr("style", css.toString());
      String text = run.text();
      Element destination = styled;
      String lastLink = "";
      StringBuilder visible = new StringBuilder();
      for (int i = 0; i < text.length(); i++) {
        char ch = text.charAt(i);
        if (ch == 0x13) { flush(visible, destination); if (fields.size() > 64) throw new IOException("word_limit"); fields.push(new Field()); continue; }
        if (ch == 0x14) {
          flush(visible, destination);
          if (!fields.isEmpty()) { Field f = fields.peek(); f.result = true; f.link = fieldLink(f.instruction.toString()); }
          continue;
        }
        if (ch == 0x15) { flush(visible, destination); if (!fields.isEmpty()) fields.pop(); continue; }
        if (!fields.isEmpty() && !fields.peek().result) {
          if (fields.peek().instruction.length() < 4096) fields.peek().instruction.append(ch);
          continue;
        }
        String link = "";
        for (Field f : fields) if (f.result && !f.link.isEmpty()) { link = f.link; break; }
        if (!link.equals(lastLink)) {
          flush(visible, destination);
          destination = link.isEmpty() ? styled : styled.appendElement("a").attr("href", link);
          lastLink = link;
        }
        if (ch == 2) {
          flush(visible, destination);
          String note = noteId(run.getStartOffset() + i);
          if (!note.isEmpty()) destination.appendElement("a").attr("href", "/word-notes.html#" + note)
              .appendElement("sup").text(note.substring(1));
        } else if (ch == '\u000b' || ch == '\f') { flush(visible, destination); destination.appendElement("br"); }
        else if (ch == '\t') visible.append("\u00a0\u00a0\u00a0\u00a0");
        else if (ch == 0x1e) visible.append("\u2011");
        else if (ch == 0x1f) visible.append("\u00ad");
        else if (ch >= 32 && ch != 0x7f) visible.append(ch);
      }
      flush(visible, destination);
    }
  }

  static void flush(StringBuilder text, Element destination) {
    if (text.length() > 0) { destination.appendText(text.toString()); text.setLength(0); }
  }

  static String fieldLink(String instruction) {
    if (!instruction.trim().toUpperCase(Locale.ROOT).startsWith("HYPERLINK")) return "";
    Matcher local = Pattern.compile("(?i)\\\\l\\s+\"([^\"]+)\"").matcher(instruction);
    if (local.find()) return "#" + local.group(1);
    Matcher external = Pattern.compile("(?i)HYPERLINK\\s+(?:\"([^\"]+)\"|(\\S+))").matcher(instruction);
    return external.find() ? WordBuilder.safeLink(external.group(1) == null ? external.group(2) : external.group(1)) : "";
  }

  String noteId(int anchor) {
    int index = document.getFootnotes().getNoteIndexByAnchorPosition(anchor);
    if (index >= 0) return "f" + (index + 1);
    index = document.getEndnotes().getNoteIndexByAnchorPosition(anchor);
    return index < 0 ? "" : "e" + (index + 1);
  }

  void writeNotes() throws IOException {
    if (document.getFootnotes().getNotesCount() + document.getEndnotes().getNotesCount() == 0) return;
    Element body = new Element("div");
    String label = WordDocx.label("Примечания", "Notes"), path = "/word-notes.html";
    body.appendElement("h1").text(label);
    for (boolean foot : new boolean[]{true, false}) {
      Notes notes = foot ? document.getFootnotes() : document.getEndnotes();
      Range all = foot ? document.getFootnoteRange() : document.getEndnoteRange();
      if (notes.getNotesCount() > 20000) throw new IOException("word_limit");
      for (int i = 0; i < notes.getNotesCount(); i++) {
        String id = (foot ? "f" : "e") + (i + 1);
        Element note = body.appendElement("section").id(id);
        note.appendElement("h2").text(Integer.toString(i + 1));
        fields.clear();
        range(new Range(all.getStartOffset() + notes.getNoteTextStartOffset(i),
            all.getStartOffset() + notes.getNoteTextEndOffset(i), document), note, -1, 0);
        book.noteTargets.add(path + "#" + id);
        book.noteText.put(path + "#" + id, note.text());
      }
    }
    book.page(path, label, body.html(), null);
  }

  void check(int depth) throws IOException {
    BookContent.check();
    if (depth > 32 || ++units > 500000) throw new IOException("word_limit");
  }
}
