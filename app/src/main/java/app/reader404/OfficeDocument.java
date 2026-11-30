package app.reader404;

import java.io.*;
import java.util.*;
import javax.xml.parsers.SAXParserFactory;
import org.jsoup.nodes.*;
import org.xml.sax.*;
import org.xml.sax.helpers.DefaultHandler;

/** Shared bounded resources for RTF and OpenDocument; no office suite or desktop APIs. */
final class OfficeDocument {
  static final int INPUT_LIMIT = 32 * 1024 * 1024, IMAGE_LIMIT = 8 * 1024 * 1024;
  static boolean format(String format) { return Arrays.asList("rtf", "odt", "fodt").contains(format); }

  static Document xml(byte[] bytes) throws IOException {
    String text = TextCodec.decode(bytes, TextCodec.encoding(bytes));
    if (text.toUpperCase(Locale.ROOT).contains("<!DOCTYPE") || text.toUpperCase(Locale.ROOT).contains("<!ENTITY")) throw new IOException("document_invalid");
    try {
      SAXParserFactory factory = SAXParserFactory.newInstance(); factory.setNamespaceAware(true);
      factory.newSAXParser().parse(new InputSource(new StringReader(text)), new DefaultHandler() {
        int depth, nodes, chars;
        @Override public void startElement(String uri, String local, String name, org.xml.sax.Attributes attrs) throws SAXException {
          if (++depth > 64 || ++nodes > 100000 || Thread.currentThread().isInterrupted()) throw new SAXException("document_limit");
        }
        @Override public void endElement(String uri, String local, String name) { depth--; }
        @Override public void characters(char[] data, int start, int length) throws SAXException {
          if ((chars += length) > 16 * 1024 * 1024 || Thread.currentThread().isInterrupted()) throw new SAXException("document_limit");
        }
        @Override public void error(SAXParseException error) throws SAXException { throw error; }
        @Override public void fatalError(SAXParseException error) throws SAXException { throw error; }
      });
    } catch (Exception invalid) {
      if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
      throw new IOException("document_limit".equals(invalid.getMessage()) ? "document_limit" : "document_invalid", invalid);
    }
    return EbookBook.xml(text);
  }

  static Element image(EbookBook book, byte[] bytes, String extension, int number, String alt) throws IOException {
    if (bytes.length > IMAGE_LIMIT || number > 2048) throw new IOException("document_limit");
    String ext = extension.toLowerCase(Locale.ROOT);
    if (!Arrays.asList("png", "jpg", "jpeg", "gif", "webp", "svg").contains(ext))
      return new Element("span").addClass("word-missing-image").text("[" + (alt.isBlank() ? WordDocx.label("Рисунок", "Drawing") : alt) + "]");
    if (!ext.equals("svg")) {
      android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options(); bounds.inJustDecodeBounds = true;
      android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
      if (bounds.outWidth > 0 && bounds.outHeight > 0 && (long)bounds.outWidth * bounds.outHeight > 64L * 1024 * 1024) throw new IOException("document_limit");
    } else xml(bytes);
    String path = "/office-images/" + number + "." + ext;
    book.put(path, bytes); book.mediaTypes.put(BookContent.key(path), DocumentKind.mime(path));
    return new Element("img").attr("src", path).attr("alt", alt).attr("loading", "lazy").attr("decoding", "async");
  }

  static void notes(EbookBook book, Map<String, Element> notes) throws IOException {
    if (notes.isEmpty()) return;
    String path = "/office-notes.html"; Element body = new Element("div").addClass("word-document");
    body.appendElement("h1").text(WordDocx.label("Примечания", "Notes"));
    for (var entry : notes.entrySet()) {
      Element section = body.appendElement("section").id(entry.getKey());
      section.appendChild(entry.getValue()); book.noteTargets.add(path + "#" + entry.getKey()); book.noteText.put(path + "#" + entry.getKey(), section.text());
    }
    book.page(path, WordDocx.label("Примечания", "Notes"), body.outerHtml(), null);
  }

  static int number(String value, int fallback, int max) {
    try { return Math.max(0, Math.min(max, Integer.parseInt(value))); } catch (NumberFormatException ignored) { return fallback; }
  }
}
