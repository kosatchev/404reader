package app.reader404;

import java.io.*;
import java.util.*;
import org.commonmark.Extension;
import org.commonmark.ext.autolink.AutolinkExtension;
import org.commonmark.ext.footnotes.FootnotesExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.*;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.*;
import org.commonmark.parser.*;
import org.commonmark.parser.beta.*;
import org.commonmark.parser.beta.Scanner;
import org.commonmark.parser.block.*;
import org.commonmark.renderer.html.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;

/** Markdown keeps its literal source; trusted renderers receive only escaped notation. */
final class MarkdownBook {
  static final int SOURCE_LIMIT = 2 * 1024 * 1024, MATH_LIMIT = 32768, BLOCK_LIMIT = 65536;

  static void read(EbookBook book, String source) throws IOException {
    if (source.length() > SOURCE_LIMIT) throw new IOException("book_limit");
    for (String line : source.split("\n", -1)) {
      int nesting = 0;
      for (int i = 0; i < line.length(); i++) {
        char c = line.charAt(i);
        if (c == '>') nesting++;
        else if (c != ' ' && c != '\t') break;
      }
      if (nesting > 64) throw new IOException("book_limit");
    }
    List<Extension> extensions =
        List.of(
            TablesExtension.create(),
            StrikethroughExtension.create(),
            TaskListItemsExtension.create(),
            AutolinkExtension.create(),
            FootnotesExtension.create());
    Parser parser =
        Parser.builder()
            .extensions(extensions)
            .includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
            .customInlineContentParserFactory(new MathInlineFactory())
            .customBlockParserFactory(new MathBlockFactory())
            .build();
    Node root = parser.parse(source);
    int nodes = 0, depth = 0;
    Node cursor = root;
    while (cursor != null) {
      BookContent.check();
      if (++nodes > 100000 || depth > 64) throw new IOException("book_limit");
      if (cursor.getFirstChild() != null) {
        cursor = cursor.getFirstChild();
        depth++;
      } else {
        while (cursor != null && cursor.getNext() == null) {
          cursor = cursor.getParent();
          depth--;
        }
        if (cursor != null) cursor = cursor.getNext();
      }
    }
    List<Integer> lines = new ArrayList<>();
    lines.add(0);
    for (int i = 0; i < source.length(); i++) if (source.charAt(i) == '\n') lines.add(i + 1);
    HtmlRenderer renderer =
        HtmlRenderer.builder()
            .extensions(extensions)
            .attributeProviderFactory(
                context ->
                    (node, tag, attrs) -> {
                      var spans = node.getSourceSpans();
                      if (node.getParent() == root && !spans.isEmpty())
                        attrs.put("data-md-line", Integer.toString(spans.get(0).getLineIndex()));
                      if (node instanceof TableBlock && !spans.isEmpty()) {
                        var last = spans.get(spans.size() - 1);
                        int begin = lines.get(spans.get(0).getLineIndex()),
                            end =
                                lines.get(last.getLineIndex())
                                    + last.getColumnIndex()
                                    + last.getLength();
                        if (end - begin <= BLOCK_LIMIT)
                          attrs.put("data-md-table-source", source.substring(begin, end));
                      }
                    })
            .nodeRendererFactory(context -> new MathRenderer(context))
            .build();
    String rendered = renderer.render(root);
    if (rendered.length() > BookContent.HTML_LIMIT) throw new IOException("book_limit");
    var dom = Jsoup.parseBodyFragment(rendered);
    StringBuilder body = new StringBuilder();
    int part = 1, start = 0;
    String label = book.title;
    for (Element child : new ArrayList<>(dom.body().children())) {
      BookContent.check();
      boolean heading = child.normalName().matches("h[12]");
      if (body.length() > 0
          && (heading || body.length() > 180000 && !child.hasAttr("data-footnotes"))) {
        int end = source.length();
        try {
          end = lines.get(Integer.parseInt(child.attr("data-md-line")));
        } catch (Exception ignored) {
        }
        end = Math.max(start, Math.min(source.length(), end));
        book.markdownPage(part++, label, body.toString(), source.substring(start, end));
        body.setLength(0);
        start = end;
      }
      if (heading) {
        label = visibleText(child);
        if (part == 1 && body.length() == 0) book.title = label;
      }
      body.append(child.outerHtml());
    }
    book.markdownPage(part, label, body.toString(), source.substring(start));
  }

  static String visibleText(Element e) {
    Element copy = e.clone();
    copy.select("[hidden],.md-toolbar").remove();
    return copy.text();
  }

  static void blocks(org.jsoup.nodes.Document doc) {
    for (Element quote : doc.select("blockquote")) {
      Element p = quote.children().first();
      if (p == null
          || !p.normalName().equals("p")
          || p.childNodeSize() == 0
          || !(p.childNode(0) instanceof TextNode text)) continue;
      var match =
          java.util.regex.Pattern.compile(
                  "^\\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)\\](?:\\s|$)",
                  java.util.regex.Pattern.CASE_INSENSITIVE)
              .matcher(text.getWholeText());
      if (match.find()) {
        String type = match.group(1).toLowerCase(Locale.ROOT);
        text.text(text.getWholeText().substring(match.end()));
        quote.addClass("md-callout").addClass("md-" + type);
        quote
            .prependElement("strong")
            .addClass("md-callout-title")
            .attr("data-md-callout", type)
            .text(type.toUpperCase(Locale.ROOT));
      }
    }
    for (Element table : new ArrayList<>(doc.select("table"))) {
      String raw = table.attr("data-md-table-source");
      table.removeAttr("data-md-table-source");
      Element wrap =
          new Element("section")
              .addClass("md-block")
              .addClass("md-table")
              .attr("data-md-kind", "table");
      table.before(wrap);
      wrap.appendElement("div").addClass("md-view").appendChild(table);
      raw(wrap, raw.isEmpty() ? table.text() : raw);
    }
    for (Element pre : new ArrayList<>(doc.select("pre"))) {
      if (pre.closest(".md-block") != null) continue;
      Element code = pre.selectFirst("code");
      if (code == null) continue;
      Element wrap =
          new Element("section")
              .addClass("md-block")
              .addClass("md-code")
              .attr("data-md-kind", "code")
              .attr(
                  "data-md-language", code.className().replaceFirst(".*language-([^ ]+).*", "$1"));
      pre.before(wrap);
      wrap.appendElement("div").addClass("md-view").appendChild(pre);
      raw(wrap, code.wholeText());
    }
    int id = 0;
    for (Element block : doc.select(".md-block")) {
      block.attr("data-md-id", Integer.toString(id++));
      boolean inline = block.normalName().equals("span");
      Element bar = new Element(inline ? "span" : "div").addClass("md-toolbar");
      bar.appendElement("a")
          .attr("href", MarkdownAssets.ORIGIN + "action/open/" + block.attr("data-md-id"))
          .attr("data-md-label", "open")
          .text("Open");
      bar.appendElement("a")
          .attr("href", MarkdownAssets.ORIGIN + "action/copy/" + block.attr("data-md-id"))
          .attr("data-md-label", "copy")
          .text("Copy");
      if (block.hasClass("md-code"))
        bar.appendElement("button")
            .attr("type", "button")
            .attr("data-md-wrap", "true")
            .attr("data-md-label", "wrap")
            .text("Wrap");
      block.appendChild(bar);
    }
  }

  static void raw(Element block, String source) {
    block.appendElement("textarea").addClass("md-raw").attr("hidden", "").text("\u2060" + source);
  }

  static void math(
      HtmlNodeRendererContext context, String source, boolean display, Node node, String kind) {
    HtmlWriter out = context.getWriter();
    boolean inlineNode = node instanceof MathInline;
    String tag = inlineNode ? "span" : "section";
    Map<String, String> attrs = new LinkedHashMap<>();
    attrs.put("class", "md-block md-" + kind + (display ? "" : " md-inline"));
    attrs.put("data-md-kind", kind);
    attrs.put("data-md-display", Boolean.toString(display));
    out.tag(tag, context.extendAttributes(node, tag, attrs));
    out.tag(inlineNode ? "span" : "div", Map.of("class", "md-view"));
    out.tag(display && !inlineNode ? "pre" : "code");
    out.text(source);
    out.tag(display && !inlineNode ? "/pre" : "/code");
    out.tag(inlineNode ? "/span" : "/div");
    out.tag("textarea", Map.of("class", "md-raw", "hidden", ""));
    out.text("\u2060" + source);
    out.tag("/textarea");
    out.tag("/" + tag);
  }

  static final class MathRenderer implements org.commonmark.renderer.NodeRenderer {
    final HtmlNodeRendererContext context;

    MathRenderer(HtmlNodeRendererContext context) {
      this.context = context;
    }

    public Set<Class<? extends Node>> getNodeTypes() {
      return Set.of(MathInline.class, MathBlock.class, FencedCodeBlock.class);
    }

    public void render(Node node) {
      if (node instanceof MathInline m) math(context, m.expression, m.display, node, "math");
      else if (node instanceof MathBlock m)
        math(
            context,
            (m.closed ? "" : "$$\n") + m.expression,
            true,
            node,
            m.closed ? "math" : "code");
      else if (node instanceof FencedCodeBlock code) {
        String language = code.getInfo().trim().split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (language.equals("math") || language.equals("mermaid"))
          math(context, code.getLiteral(), true, node, language);
        else {
          var out = context.getWriter();
          out.tag("pre", context.extendAttributes(node, "pre", new LinkedHashMap<>()));
          out.tag("code", language.isEmpty() ? Map.of() : Map.of("class", "language-" + language));
          out.text(code.getLiteral());
          out.tag("/code");
          out.tag("/pre");
          out.line();
        }
      }
    }
  }

  // Delimiter rules adapted from TUInk CommonmarkMarkdownParser (Apache-2.0), 2026-11-30.
  // UI/model ownership stays in 404reader; no TUInk runtime is required.
  static final class MathInline extends CustomNode {
    final String expression;
    final boolean display;

    MathInline(String text, boolean display) {
      expression = text;
      this.display = display;
    }
  }

  static final class MathInlineFactory implements InlineContentParserFactory {
    int work;

    public Set<Character> getTriggerCharacters() {
      return Set.of('$');
    }

    public InlineContentParser create() {
      return state -> {
        Scanner scanner = state.scanner();
        Position start = scanner.position();
        scanner.next();
        boolean display = scanner.peek() == '$';
        if (display) scanner.next();
        Position body = scanner.position();
        if (!display && (Character.isWhitespace(scanner.peek()) || scanner.peek() == Scanner.END))
          return ParsedInline.none();
        int braces = 0, steps = 0;
        while (scanner.peek() != Scanner.END) {
          if (++steps > MATH_LIMIT || ++work > SOURCE_LIMIT * 16) return ParsedInline.none();
          BookContent.check();
          char c = scanner.peek();
          if (!display && (c == '\n' || c == '`')) return ParsedInline.none();
          if (c == '\\') {
            scanner.next();
            if (scanner.peek() != Scanner.END) scanner.next();
            continue;
          }
          if (c == '{') braces++;
          else if (c == '}' && braces > 0) braces--;
          if (c == '$' && braces == 0) {
            Position end = scanner.position();
            int previous = scanner.peekPreviousCodePoint();
            scanner.next();
            if (display) {
              if (scanner.peek() != '$') continue;
              scanner.next();
            } else if (Character.isWhitespace(previous)
                || Character.isDigit(scanner.peekCodePoint())) return ParsedInline.none();
            String expression = scanner.getSource(body, end).getContent();
            if (expression.isEmpty()) return ParsedInline.none();
            return ParsedInline.of(new MathInline(expression, display), scanner.position());
          }
          scanner.next();
        }
        return ParsedInline.none();
      };
    }
  }

  static final class MathBlock extends CustomBlock {
    final StringBuilder expression = new StringBuilder();
    boolean closed;
  }

  static final class MathBlockFactory extends AbstractBlockParserFactory {
    public BlockStart tryStart(ParserState state, MatchedBlockParser matched) {
      int i = state.getNextNonSpaceIndex();
      String line = state.getLine().getContent().toString();
      if (state.getIndent() >= 4 || !line.substring(i).trim().equals("$$"))
        return BlockStart.none();
      return BlockStart.of(new MathBlockParser()).atIndex(line.length());
    }
  }

  static final class MathBlockParser extends AbstractBlockParser {
    final MathBlock block = new MathBlock();
    boolean opening = true;
    int lines;

    public Block getBlock() {
      return block;
    }

    public BlockContinue tryContinue(ParserState state) {
      BookContent.check();
      String line = state.getLine().getContent().toString();
      if (line.substring(state.getNextNonSpaceIndex()).trim().equals("$$")) {
        block.closed = true;
        return BlockContinue.finished();
      }
      return BlockContinue.atIndex(state.getIndex());
    }

    public void addLine(SourceLine line) {
      if (opening) {
        opening = false;
        return;
      }
      if (lines++ > 0) block.expression.append('\n');
      block.expression.append(line.getContent());
    }
  }
}
