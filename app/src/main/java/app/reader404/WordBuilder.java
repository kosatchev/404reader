package app.reader404;

import java.io.IOException;
import java.util.*;
import org.jsoup.nodes.*;

/** Bounded chapter writer shared by OOXML and binary Word. */
final class WordBuilder {
  record ListSpec(String id, int level, boolean ordered, int start, String type) {}
  final EbookBook book;
  final Map<String, Integer> counters = new HashMap<>();
  Document page = Document.createShell("");
  Lists lists;
  int number = 1, heading, textSize, blocks, images;
  String label;

  WordBuilder(EbookBook book) {
    this.book = book;
    label = book.title;
    lists = new Lists(page.body(), counters);
  }

  String path() { return String.format(Locale.ROOT, "/word-part-%05d.html", number); }

  void before(int headingLevel) throws IOException {
    BookContent.check();
    if (!page.body().children().isEmpty() && (headingLevel > 0 && headingLevel <= 2 || textSize > 160000 || blocks >= 256 || images >= 32)) flush();
  }

  void add(Element block, int headingLevel, ListSpec list) throws IOException {
    BookContent.check();
    if (headingLevel > 0) {
      String text = block.text();
      if (!text.isBlank()) {
        if (page.body().children().isEmpty()) label = text;
        String id = block.id().isEmpty() ? "word-heading-" + (++heading) : block.id();
        block.id(id);
        book.contents.add(new BookContent.Topic(text, new BookContent.Target(path(), id), Math.min(5, headingLevel - 1)));
      }
    }
    blocks++;
    images += block.getElementsByTag("img").size();
    lists.add(block, list);
    textSize += block.text().length() + 1;
    if (textSize > BookContent.HTML_LIMIT || book.contents.size() > 20000) throw new IOException("word_limit");
  }

  void bookmark(String name, String id) {
    if (!name.isEmpty()) book.wordTargets.putIfAbsent(name, new BookContent.Target(path(), id));
  }

  void flush() throws IOException {
    if (page.body().children().isEmpty()) return;
    page.outputSettings().prettyPrint(false);
    String body = "<div class='word-document'>" + page.body().html() + "</div>";
    book.page(path(), label, body, null);
    number++;
    page = Document.createShell("");
    lists = new Lists(page.body(), counters);
    textSize = blocks = images = 0;
    label = book.title + " · " + number;
  }

  void finish() throws IOException {
    if (book.chapters.isEmpty() && page.body().children().isEmpty()) page.body().appendElement("p").text("\u00a0");
    flush();
  }

  static final class Lists {
    final Element root;
    final Map<String, Integer> counters;
    final List<Element> levels = new ArrayList<>();
    String identity = "";
    Lists(Element root, Map<String, Integer> counters) { this.root = root; this.counters = counters; }

    void add(Element block, ListSpec spec) {
      if (spec == null) {
        levels.clear(); identity = ""; root.appendChild(block); return;
      }
      int depth = Math.max(0, Math.min(8, spec.level()));
      String identityNow = spec.id();
      if (!identity.equals(identityNow)) { levels.clear(); identity = identityNow; }
      while (levels.size() > depth + 1) levels.remove(levels.size() - 1);
      while (levels.size() <= depth) {
        Element parent = root;
        if (!levels.isEmpty()) {
          Element previous = levels.get(levels.size() - 1);
          parent = previous.children().last();
          if (parent == null || !parent.normalName().equals("li")) parent = previous.appendElement("li").attr("style", "list-style:none");
        }
        Element list = parent.appendElement(spec.ordered() ? "ol" : "ul");
        if (spec.ordered()) {
          int start = counters.getOrDefault(spec.id() + ":" + levels.size(), Math.max(1, spec.start()));
          if (start != 1) list.attr("start", Integer.toString(start));
          if (Arrays.asList("1", "a", "A", "i", "I").contains(spec.type())) list.attr("type", spec.type());
        }
        levels.add(list);
      }
      levels.get(depth).appendElement("li").appendChild(block);
      String key = spec.id() + ":" + depth;
      counters.put(key, counters.getOrDefault(key, Math.max(1, spec.start())) + 1);
      for (int i = depth + 1; i < 9; i++) counters.remove(spec.id() + ":" + i);
    }
  }

  static String safeLink(String value) {
    String link = value.trim();
    if (link.startsWith("#")) return link;
    try {
      String scheme = new java.net.URI(link).getScheme();
      if (scheme != null && Arrays.asList("http", "https", "mailto", "tel").contains(scheme.toLowerCase(Locale.ROOT))) return link;
    } catch (java.net.URISyntaxException ignored) { }
    return "";
  }

  static String clean(String text) {
    StringBuilder result = new StringBuilder(text.length());
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '\t') result.append('\u00a0').append('\u00a0').append('\u00a0').append('\u00a0');
      else if (c == '\u000b' || c == '\f') result.append('\n');
      else if (c >= 32 && c != 0x7f || c == '\n') result.append(c);
    }
    return result.toString();
  }

  static final String CSS = ".word-document table{border-collapse:collapse;margin-block:1em}"
      + ".word-document td,.word-document th{border:1px solid currentColor;padding:.3em .5em;vertical-align:top}"
      + ".word-document p{white-space:pre-wrap;overflow-wrap:anywhere}.word-document img{max-width:100%;height:auto}"
      + ".word-document .word-note{font-size:.85em}.word-document .word-missing-image{font-style:italic}";
}
