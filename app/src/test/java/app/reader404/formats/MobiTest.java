package app.reader404.formats;

import app.reader404.reader.DocumentKind;

import static org.junit.Assert.*;

import android.content.Context;
import android.os.CancellationSignal;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.jsoup.Jsoup;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

/** Uses EPUBs produced by the real native engine, verified against upstream golden parts. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class MobiTest {
  public Context context;
  public final List<EbookBook> books = new ArrayList<>();

  public static File original(String name) {
    return new File("../testdata/kindle/" + name);
  }

  public static File decoded(String name) {
    return new File("../testdata/kindle/decoded/" + name + ".epub");
  }

  @Before
  public void start() {
    context = RuntimeEnvironment.getApplication();
  }

  @After
  public void close() {
    for (EbookBook b : books) b.close();
    Thread.interrupted();
  }

  public EbookBook open(String name) throws Exception {
    File file = File.createTempFile("kindle-test-", ".epub", context.getCacheDir());
    Files.copy(decoded(name).toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
    String fingerprint =
        OcrModels.hash(
            name.startsWith("sample-")
                ? new File("../third_party/libmobi/tests/samples/" + name + ".mobi")
                : original(name + ".mobi"),
            () -> false);
    return model(file, fingerprint);
  }

  public EbookBook model(File file, String fingerprint) throws Exception {
    EbookBook b = new EbookBook(file, "Kindle book", "epub", key -> "", null, fingerprint);
    books.add(b);
    return b;
  }

  public EbookBook modified(String html) throws Exception {
    File file = File.createTempFile("kindle-modified-", ".epub", context.getCacheDir());
    try (ZipFile zip = new ZipFile(decoded("reader"));
        ZipOutputStream out = new ZipOutputStream(new FileOutputStream(file))) {
      var entries = zip.entries();
      while (entries.hasMoreElements()) {
        ZipEntry e = entries.nextElement();
        out.putNextEntry(new ZipEntry(e.getName()));
        out.write(
            e.getName().endsWith("part00000.html")
                ? html.getBytes(StandardCharsets.UTF_8)
                : zip.getInputStream(e).readAllBytes());
        out.closeEntry();
      }
    }
    return model(file, OcrModels.hash(original("reader.mobi"), () -> false));
  }

  @Test
  public void kindleExtensionsAndMimeRouteToBooks() {
    for (String name : new String[] {"book.mobi", "book.AZW3", "book.azw"}) {
      assertTrue(DocumentKind.supported(name));
      assertTrue(DocumentKind.ebook(name, ""));
      assertTrue(DocumentKind.kindle(name, ""));
    }
    assertTrue(DocumentKind.ebook("download", "application/x-mobipocket-ebook"));
    assertFalse(DocumentKind.supported("book.kfx"));
    assertFalse(DocumentKind.kindle("page.html", "text/html"));
  }

  @Test
  public void legacyMobiReadsRussianMetadataAndSections() throws Exception {
    EbookBook b = open("reader");
    assertEquals("Kindle Контроль", b.title);
    assertEquals("Иван Читатель", b.author);
    assertEquals(2, b.chapters.size());
    assertTrue(b.plainText(b.home).contains("Москва, ёжик, KINDLE606. 😀"));
    assertTrue(b.plainText(b.chapters.get(1)).contains("Second KINDLE606"));
  }

  @Test
  public void palmdocCompressionRetainsSameTextAndResource() throws Exception {
    EbookBook a = open("reader"), b = open("palmdoc");
    assertEquals(a.chapters.size(), b.chapters.size());
    for (int i = 0; i < a.chapters.size(); i++)
      assertEquals(a.plainText(a.chapters.get(i)), b.plainText(b.chapters.get(i)));
    assertArrayEquals(a.read(a.cover, 10000), b.read(b.cover, 10000));
  }

  @Test
  public void windows1252IsConvertedToUnicode() throws Exception {
    EbookBook b = open("cp1252");
    assertEquals("Kindle café", b.title);
    assertEquals("René Reader", b.author);
    assertTrue(b.plainText(b.home).contains("Résumé, café, naïve"));
  }

  @Test
  public void nativeUtf8IgnoresStaleHtmlCharsetAndSourceStaysReadable() throws Exception {
    EbookBook b =
        modified(
            "<html><head><meta charset='windows-1252'></head><body><p>Москва, café"
                + " 😀</p></body></html>");
    assertTrue(b.plainText(b.home).contains("Москва, café 😀"));
    assertTrue(b.source(b.home).contains("Москва, café 😀"));
    assertTrue(b.renderedHtml(b.home).contains("charset=\"UTF-8\""));
  }

  @Test
  public void fileposLinksLeadToAnchorInSplitChapter() throws Exception {
    EbookBook b = open("reader");
    var doc = Jsoup.parse(b.renderedHtml(b.home));
    var target = b.target(doc.selectFirst("a[href]").attr("href"), b.home);
    assertEquals(b.chapters.get(1), target.path());
    assertFalse(target.fragment().isEmpty());
    assertNotNull(Jsoup.parse(b.html(target.path())).getElementById(target.fragment()));
  }

  @Test
  public void mobiImagesAndCoverMatchTheInputResource() throws Exception {
    EbookBook b = open("reader");
    var img = Jsoup.parse(b.html(b.home)).selectFirst("img");
    var target = b.target(img.attr("src"), b.home);
    assertArrayEquals(
        Files.readAllBytes(new File("../testdata/site/assets/pixel.png").toPath()),
        b.read(target.path(), 10000));
    assertEquals(target.path(), b.cover);
  }

  @Test
  public void hybridMobiPrefersKf8AndKeepsNestedNcx() throws Exception {
    EbookBook b = open("sample-ncx");
    assertEquals(3, b.chapters.size());
    assertEquals(4, b.contents.size());
    assertEquals("Test chapter 1", b.contents.get(0).title());
    assertEquals(1, b.contents.get(2).depth());
    var target = b.contents.get(2).target();
    assertNotNull(Jsoup.parse(b.html(target.path())).getElementById(target.fragment()));
  }

  @Test
  public void kf8CssAndObfuscatedFontAreReconstructed() throws Exception {
    EbookBook b = open("sample-obfuscated-fonts");
    String font = b.firstExtension("otf"), css = b.firstExtension("css");
    assertFalse(font.isEmpty());
    assertFalse(css.isEmpty());
    assertArrayEquals("OTTO".getBytes(StandardCharsets.US_ASCII), b.stream(font).readNBytes(4));
    assertTrue(new String(b.read(css, 10000), StandardCharsets.UTF_8).contains("@font-face"));
    assertTrue(b.html(b.home).contains("flow00001.css"));
  }

  @Test
  public void huffCdicKeepsImagesAndChaptersReadable() throws Exception {
    EbookBook b = open("sample-unicode-huffdic");
    assertTrue(b.chapters.size() >= 2);
    assertFalse(b.cover.isEmpty());
    assertTrue(b.plainText(b.home).contains("libmobi"));
    assertTrue(b.read(b.cover, 1000000).length > 100);
  }

  @Test
  public void inspectionRetainsReconstructedHtmlButReadingRemovesScripts() throws Exception {
    EbookBook b = open("reader");
    String end = b.chapters.get(b.chapters.size() - 1);
    assertTrue(b.source(end).contains("window.bad"));
    assertFalse(b.renderedHtml(end).contains("window.bad"));
    assertTrue(b.renderedHtml(b.home).contains("data-reader-anchor"));
  }

  @Test
  public void splittingLargeSingleFlowKeepsAllTextSearchableAndNoBrokenSurrogates()
      throws Exception {
    String body =
        "<html><head><style>#main{color:red}</style></head><body><div id='main'><p>"
            + "Москва 😀 KINDLE606 ".repeat(22000)
            + " END606</p></div></body></html>";
    EbookBook b = modified(body);
    assertTrue(b.chapters.size() > 1);
    assertTrue(b.plainText(b.chapters.get(b.chapters.size() - 1)).contains("END606"));
    for (String path : b.chapters) {
      String html = b.html(path);
      assertFalse(html.contains("\uFFFD"));
      assertNotNull(Jsoup.parse(html).getElementById("main"));
      assertTrue(html.contains("#main{color:red}"));
    }
    try (ChmSearchIndex index = new ChmSearchIndex(context, b.searchIdentity())) {
      var state = index.build(b, b::plainText, () -> false, s -> {});
      assertTrue(state.complete());
      assertEquals(0, state.failed());
      assertEquals(b.chapters.size(), index.search("KINDLE606", new CancellationSignal()).size());
    }
  }

  @Test
  public void originalFingerprintAndChapterNamesAreStableOnReopen() throws Exception {
    EbookBook a = open("reader"), b = open("reader");
    assertEquals(OcrModels.hash(original("reader.mobi"), () -> false), a.fingerprint);
    assertEquals(a.fingerprint, b.fingerprint);
    assertEquals(a.chapters, b.chapters);
    assertEquals(a.host, b.host);
  }

  @Test
  public void splitTargetsIncludeAnchorsFromOtherNestedParts() throws Exception {
    EbookBook b =
        modified(
            "<html><body><div id='wrap'><h1>First</h1><a href='#note'>Note</a><p>First text</p><h2"
                + " id='note'>Second</h2><p>Last</p></div></body></html>");
    assertEquals(2, b.chapters.size());
    var target = b.target("#note", b.home);
    assertEquals(b.chapters.get(1), target.path());
    assertEquals("note", target.fragment());
    assertTrue(b.renderedHtml(b.home).contains(b.url(target)));
  }

  @Test
  public void closingBookDeletesItsGeneratedParts() throws Exception {
    EbookBook b = open("reader");
    assertTrue(b.data.isDirectory());
    b.close();
    assertFalse(b.data.exists());
    try {
      b.read(b.home, 1000);
      fail();
    } catch (IOException expected) {
      assertEquals("closed", expected.getMessage());
    }
  }
  @Test
  public void generatedChaptersPreserveContentsGroupsThatHaveNoLink() throws Exception {
    EbookBook b = open("reader");
    b.contents.add(0, new BookContent.Topic("Part I", null, 0));
    new KindleChapters(b).prepare();
    assertEquals("Part I", b.contents.get(0).title());
    assertNull(b.contents.get(0).target());
    assertTrue(b.plainText(b.home).length() > 0);
    assertTrue(b.contents.stream().skip(1).anyMatch(topic -> topic.target() != null));
  }

}
