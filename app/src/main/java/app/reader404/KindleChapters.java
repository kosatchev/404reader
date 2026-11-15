package app.reader404;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.jsoup.select.*;

/** Splits legacy single-flow books without losing nested styles, anchors or resources. */
final class KindleChapters {
  final EbookBook book;
  int serial;

  KindleChapters(EbookBook book) {
    this.book = book;
  }

  void prepare() throws IOException {
    List<String> chapters = new ArrayList<>();
    for (String path : new ArrayList<>(book.chapters)) {
      BookContent.check();
      String html = book.decode(book.read(path, BookContent.MEMBER_LIMIT));
      boolean single = book.chapters.size() == 1;
      if (html.length() < 180000
          && !html.toLowerCase(Locale.ROOT).contains("mbp:pagebreak")
          && !(single && Jsoup.parse(html).select("h1,h2").size() > 1)) {
        chapters.add(path);
        continue;
      }
      Document document = Jsoup.parse(html);
      Split split = new Split(path, document, single);
      try {
        NodeTraversor.traverse(split, document.body());
        split.finish();
      } catch (UncheckedIOException failure) {
        throw failure.getCause();
      }
      if (split.parts.isEmpty()) {
        chapters.add(path);
        continue;
      }
      book.kindleTargets.put(
          BookContent.key(path) + "#", new BookContent.Target(split.parts.get(0), ""));
      chapters.addAll(split.parts);
      int search = book.searchPages.indexOf(path);
      if (search >= 0) {
        book.searchPages.remove(search);
        book.searchPages.addAll(search, split.parts);
      }
    }
    book.chapters.clear();
    book.chapters.addAll(chapters);
    for (int i = 0; i < book.contents.size(); i++) {
      var topic = book.contents.get(i);
      var target = book.kindleTarget(topic.target());
      book.contents.set(i, new BookContent.Topic(topic.title(), target, topic.depth()));
      book.labels.putIfAbsent(BookContent.key(target.path()), topic.title());
    }
  }

  final class Split implements NodeVisitor {
    final String original;
    final Document template;
    final boolean headings;
    final List<String> parts = new ArrayList<>();
    final List<Element> ancestors = new ArrayList<>(), copies = new ArrayList<>();
    Document current;
    String path, label = "";
    int characters;
    boolean meaningful;

    Split(String path, Document template, boolean headings) {
      original = path;
      this.template = template;
      this.headings = headings;
      start();
    }

    void start() {
      if (book.chapters.size() + serial > 20000)
        throw new UncheckedIOException(new IOException("book_limit"));
      String parent = original.substring(0, original.lastIndexOf('/') + 1);
      do {
        path = parent + "reader404-part-" + (++serial) + ".xhtml";
      } while (book.entry(path) != null);
      current = Document.createShell("");
      current.outputSettings().prettyPrint(false).charset(StandardCharsets.UTF_8);
      current.head().html(template.head().html());
      current.body().attributes().addAll(template.body().attributes());
      copies.clear();
      for (Element ancestor : ancestors) {
        Element clone = ancestor.shallowClone();
        parent().appendChild(clone);
        copies.add(clone);
      }
      characters = 0;
      meaningful = false;
      label = "";
    }

    Element parent() {
      return copies.isEmpty() ? current.body() : copies.get(copies.size() - 1);
    }

    void boundary() {
      if (meaningful) {
        finish();
        start();
      }
    }

    void finish() {
      if (!meaningful) return;
      String title = label.isEmpty() ? book.label(original) + " · " + (parts.size() + 1) : label;
      current.title(title);
      byte[] bytes = current.outerHtml().getBytes(StandardCharsets.UTF_8);
      if (bytes.length > BookContent.HTML_LIMIT)
        throw new UncheckedIOException(new IOException("book_limit"));
      try {
        book.put(path, bytes);
      } catch (IOException failure) {
        throw new UncheckedIOException(failure);
      }
      book.kindleOriginals.put(BookContent.key(path), original);
      book.pagePaths.add(BookContent.key(path));
      book.mediaTypes.put(BookContent.key(path), "application/xhtml+xml");
      book.labels.put(BookContent.key(path), title);
      parts.add(path);
    }

    void anchor(String id) {
      if (!id.isEmpty())
        book.kindleTargets.putIfAbsent(
            BookContent.key(original) + "#" + id, new BookContent.Target(path, id));
    }

    @Override
    public void head(Node node, int depth) {
      BookContent.check();
      if (node == template.body()) return;
      if (depth > 256) throw new UncheckedIOException(new IOException("book_limit"));
      if (node instanceof Element element) {
        String tag = element.normalName();
        if (tag.equals("mbp:pagebreak")
            || headings && (tag.equals("h1") || tag.equals("h2"))
            || characters >= 180000 && (tag.equals("p") || tag.matches("h[1-6]|div|li|pre")))
          boundary();
        Element clone = element.shallowClone();
        parent().appendChild(clone);
        ancestors.add(element);
        copies.add(clone);
        anchor(element.id());
        anchor(element.attr("name"));
        if (tag.equals("img") || tag.equals("svg")) meaningful = true;
        if (label.isEmpty() && tag.matches("h[1-6]")) {
          String text = element.text();
          label = text.substring(0, Math.min(text.length(), 160));
        }
      } else if (node instanceof TextNode text) {
        String value = text.getWholeText();
        for (int at = 0; at < value.length(); ) {
          if (characters >= 180000) boundary();
          int end = Math.min(value.length(), at + 45000);
          if (end < value.length() && Character.isHighSurrogate(value.charAt(end - 1))) end--;
          String piece = value.substring(at, end);
          parent().appendChild(new TextNode(piece));
          characters += piece.length();
          if (!piece.trim().isEmpty()) meaningful = true;
          at = end;
        }
      } else parent().appendChild(node.clone());
    }

    @Override
    public void tail(Node node, int depth) {
      if (node instanceof Element && node != template.body()) {
        ancestors.remove(ancestors.size() - 1);
        copies.remove(copies.size() - 1);
      }
    }
  }
}
