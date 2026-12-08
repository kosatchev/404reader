package app.reader404.formats;

import app.reader404.reader.AppPalette;
import app.reader404.reader.BookStyle;
import app.reader404.reader.PageZoom;
import app.reader404.ui.CodeLayout;
import app.reader404.ui.TextZoomController;

import static org.junit.Assert.*;

import android.net.Uri;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.jsoup.Jsoup;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class MarkdownTest {
  public final List<EbookBook> books = new ArrayList<>();

  public EbookBook book(String source) throws Exception {
    var c = RuntimeEnvironment.getApplication();
    File f = File.createTempFile("md-test-", ".md", c.getCacheDir());
    Files.writeString(f.toPath(), source);
    var b = new EbookBook(f, "reader.md", "md", x -> "", null);
    books.add(b);
    return b;
  }

  public String fixture() throws Exception {
    return Files.readString(Path.of("../testdata/books/markdown-extended.md"));
  }

  @After
  public void close() {
    books.forEach(EbookBook::close);
  }

  @Test
  public void searchNavigationFixtureUsesTheActualMarkdownMarkupAndPackagedEngines() throws Exception {
    var b = book(Files.readString(Path.of("../testdata/books/search-navigation.md")));
    assertEquals(1, b.chapters.size());
    var html = b.renderedHtml(b.home);
    var doc = Jsoup.parse(html);
    assertEquals(2, doc.select(".md-code").size());
    assertEquals(1, doc.select(".md-table").size());
    assertFalse(doc.select("script[src$=reader.js]").isEmpty());
    Path target = Path.of("build/reports/rendered-search/markdown-navigation.html");
    Files.createDirectories(target.getParent());
    Files.writeString(target, html);
  }

  @Test
  public void allFiveFeaturesAndOriginalSourceSurviveChapterSplitting() throws Exception {
    String source = fixture();
    var b = book(source);
    assertEquals(2, b.chapters.size());
    StringBuilder combined = new StringBuilder();
    for (String path : b.chapters) combined.append(b.source(path));
    assertEquals(source, combined.toString());
    var d = Jsoup.parse(b.html(b.home));
    assertEquals(3, d.select(".md-math").size());
    assertEquals(2, d.select(".md-mermaid").size());
    assertEquals(1, d.select(".md-table").size());
    assertEquals(1, d.select(".md-code").size());
    assertEquals(5, d.select(".md-callout").size());
    assertFalse(d.select(".md-toolbar [data-md-action]").isEmpty());
    for (var link : d.select(".md-toolbar [data-md-action]"))
      assertTrue(java.util.List.of("open", "copy").contains(link.attr("data-md-action")));
    assertTrue(d.text().contains("Цена $5 и $10"));
  }

  @Test
  public void currencyEscapesCodeAndUnclosedDelimitersStayLiteral() throws Exception {
    var b =
        book(
            "# Test\n\n"
                + "Цена $5 и $10. `value $x$` \\$5. Формула $x^2$.\n\n"
                + "```text\n"
                + "$$x$$\n"
                + "```\n\n"
                + "$$\n"
                + "unclosed\n");
    var d = Jsoup.parse(b.html(b.home));
    assertEquals(1, d.select(".md-math").size());
    assertEquals("x^2", d.selectFirst(".md-math .md-raw").wholeText().substring(1));
    assertTrue(d.text().contains("$$x$$"));
    assertTrue(b.source(b.home).contains("$$\nunclosed"));
  }

  @Test
  public void footnotesUseSharedBookPopupAndCrossChapterTargets() throws Exception {
    var b = book(fixture());
    String last = b.chapters.get(1);
    var doc = Jsoup.parse(b.html(last));
    var note = doc.selectFirst("[data-footnotes] li[id]");
    assertNotNull(note);
    var target = new BookContent.Target(last, note.id());
    assertTrue(b.isNote(target));
    assertTrue(b.note(target).contains("Кинетическая энергия"));
    String first = b.renderedHtml(b.home);
    assertTrue(first.contains(b.url(target)));
    assertTrue(b.note(target).indexOf("↩") == -1);
  }

  @Test
  public void sourceCodeWhitespaceAndEscapedHtmlRemainExactInCopyPayload() throws Exception {
    String code = "\n  <script>evil()</script>\n\tline  \n";
    var b = book("```html\n" + code + "```\n");
    var d = Jsoup.parse(b.html(b.home));
    assertEquals(code, d.selectFirst(".md-code .md-raw").wholeText().substring(1));
    assertEquals(0, d.select("script").size());
  }

  @Test
  public void onlyPackagedNonceScriptsAreAddedAfterDocumentSanitizing() throws Exception {
    var b = book(fixture());
    var doc = Jsoup.parse(b.renderedHtml(b.chapters.get(1)));
    assertEquals(4, doc.select("script").size());
    for (var script : doc.select("script")) {
      assertEquals(b.readerNonce, script.attr("nonce"));
      assertTrue(script.attr("src").startsWith(MarkdownAssets.ORIGIN));
      assertEquals("", script.data());
    }
    assertEquals(0, doc.select("[onerror]").size());
    assertTrue(b.source(b.chapters.get(1)).contains("window.authored"));
  }

  @Test
  public void inputAndNestingHaveExplicitBounds() throws Exception {
    for (String source :
        List.of("a".repeat(MarkdownBook.SOURCE_LIMIT + 1), ">".repeat(65) + " depth"))
      try {
        book(source);
        fail();
      } catch (IOException expected) {
        assertEquals("book_limit", expected.getMessage());
      }
  }

  @Test
  public void trustedAssetsHaveCorrectMimeCorsAndNoPathEscape() throws Exception {
    var c = RuntimeEnvironment.getApplication();
    for (String f :
        List.of(
            "reader.js",
            "reader.css",
            "katex/katex.min.js",
            "mermaid.min.js",
            "highlight.min.js",
            "katex/fonts/KaTeX_Main-Regular.woff2")) {
      var r = MarkdownAssets.intercept(c, Uri.parse(MarkdownAssets.ORIGIN + f));
      assertEquals(f, 200, r.getStatusCode());
      assertEquals("*", r.getResponseHeaders().get("Access-Control-Allow-Origin"));
      r.getData().close();
    }
    for (String f : List.of("../NOTICE_MARKDOWN.txt", "upstream.json", "missing.js"))
      assertEquals(
          403, MarkdownAssets.intercept(c, Uri.parse(MarkdownAssets.ORIGIN + f)).getStatusCode());
  }

  @Test
  public void exportProductionHtmlForBrowserAcceptance() throws Exception {
    var b = book(fixture());
    var c = RuntimeEnvironment.getApplication();
    b.readerCss =
        BookStyle.css(PageZoom.preferences(c), AppPalette.forMode(false), true)
            + MarkdownAssets.css(AppPalette.forMode(false))
            + TextZoomController.REFLOW;
    b.readerLanguage = "ru";
    Path dir = Path.of("../.cache/md-research");
    Files.createDirectories(dir);
    for (int i = 0; i < b.chapters.size(); i++)
      Files.writeString(dir.resolve("chapter" + i + ".html"), b.renderedHtml(b.chapters.get(i)));
    Files.writeString(
        dir.resolve("expanded-table.html"),
        MarkdownAssets.expandedDocument(
            Jsoup.parse(b.html(b.home)).selectFirst(".md-table .md-view").html(),
            AppPalette.forMode(false)));
    Files.writeString(
        dir.resolve("source.html"),
        CodeRenderer.render(
            "// Заголовок\nconst message = \"" + "слово ".repeat(90) + "\";\n\treturn message;\n",
            false));
    Files.writeString(dir.resolve("code-toggle.js"), CodeLayout.TOGGLE);
    StringBuilder longJson = new StringBuilder("{\n");
    for (int line = 0; line < 1100; line++)
      longJson
          .append("  \"field_")
          .append(line)
          .append("\": \"")
          .append("длинное значение ".repeat(12))
          .append("\",\n");
    longJson.append("  \"end\": true\n}\n");
    Files.writeString(
        dir.resolve("long-json.html"), CodeRenderer.render(longJson.toString(), false));
    String fence = String.valueOf((char) 96).repeat(3);
    StringBuilder mdJson = new StringBuilder("[\n");
    for (int line = 0; line < 1100; line++)
      mdJson.append("  \"").append(line).append(": ").append("word ".repeat(8)).append("\",\n");
    mdJson.append("  \"done\"\n]\n");
    var numbered = book(fence + "json\n" + mdJson + fence + "\n");
    numbered.readerCss =
        BookStyle.css(PageZoom.preferences(c), AppPalette.forMode(false), true)
            + MarkdownAssets.css(AppPalette.forMode(false))
            + TextZoomController.REFLOW;
    numbered.readerLanguage = "ru";
    Files.writeString(dir.resolve("long-json-md.html"), numbered.renderedHtml(numbered.home));

    String codeHtml =
        "<section class='md-code'><pre><code class='hljs md-lines'><span class='md-line'"
            + " data-line='1'><span class='hljs-comment'>// заголовок</span></span>\n"
            + "<span class='md-line' data-line='2'><span class='hljs-keyword'>const</span> message"
            + " = &quot;"
            + "слово ".repeat(90)
            + "&quot;;</span>\n"
            + "<span class='md-line' data-line='3'>  return message;</span>\n"
            + "<span class='md-line' data-line='4'></span></code></pre></section>";
    Files.writeString(
        dir.resolve("expanded-code.html"),
        MarkdownAssets.expandedDocument(codeHtml, AppPalette.forMode(false))
            .replace("</style>", CodeStyles.CSS + "</style>"));

    var wide =
        book(
            "# Спектр и большая матрица\n\n"
                + "$$\n"
                + "\\begin{pmatrix}1 & 2 & 3 & 4 & 5 & 6 & 7 & 8 \\\\ 8 & 7 & 6 & 5 & 4 & 3 & 2 &"
                + " 1\\end{pmatrix} + \\sum_{k=1}^{100} \\frac{\\sin(kx)}{k^2} = \\int_0^{2\\pi}"
                + " f(x)e^{-inx}\\,dx\n"
                + "$$\n\n"
                + "```python\n"
                + "# Многострочный токен сохраняет подсветку и номера\n"
                + "text = \"\"\"первая строка\n"
                + "вторая строка\"\"\"\n"
                + "result = [\""
                + "длинное слово ".repeat(70)
                + "\"]\n```\n");
    wide.readerCss =
        BookStyle.css(PageZoom.preferences(c), AppPalette.forMode(false), true)
            + MarkdownAssets.css(AppPalette.forMode(false))
            + TextZoomController.REFLOW;
    wide.readerLanguage = "ru";
    Files.writeString(dir.resolve("large.html"), wide.renderedHtml(wide.home));
    b.readerCss =
        BookStyle.css(PageZoom.preferences(c), AppPalette.forMode(true), true)
            + MarkdownAssets.css(AppPalette.forMode(true))
            + TextZoomController.REFLOW;
    Files.writeString(dir.resolve("night.html"), b.renderedHtml(b.home));
  }

  @Test
  public void headingMathIsNotDuplicatedByHiddenCopyData() throws Exception {
    var b = book("# Energy $x^2$\n\nBody.\n");
    assertEquals("Energy x^2", b.title);
    assertEquals("Energy x^2", b.contents.get(0).title());
  }

  @Test
  public void legacyMarkdownIndexIsNotReusedAfterSemanticRenderingChanged() throws Exception {
    var b = book(fixture());
    var context = RuntimeEnvironment.getApplication();
    try (var old = new ChmSearchIndex(context, b.fingerprint + ":" + b.forcedEncoding)) {
      assertTrue(old.build(b, b::plainText, () -> false, state -> {}).complete());
    }
    try (var current = new ChmSearchIndex(context, b.searchIdentity())) {
      assertFalse(current.state().complete());
      assertEquals(0, current.state().indexed());
      assertTrue(current.build(b, b::plainText, () -> false, state -> {}).complete());
      assertFalse(
          current.search("Кинетическая энергия", new android.os.CancellationSignal()).isEmpty());
    }
  }
}
