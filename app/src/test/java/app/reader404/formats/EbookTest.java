package app.reader404.formats;

import app.reader404.reader.DocumentKind;
import app.reader404.reader.ReaderPosition;
import app.reader404.storage.DocRef;

import static org.junit.Assert.*;

import android.content.Context;
import android.os.CancellationSignal;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class EbookTest {
  public Context context;
  public final List<EbookBook> opened = new ArrayList<>();

  public static File fixture(String name) {
    return new File("../testdata/books/" + name);
  }

  @Before
  public void setup() {
    context = RuntimeEnvironment.getApplication();
  }

  @After
  public void close() {
    for (var book : opened) book.close();
    Thread.interrupted();
  }

  public EbookBook book(String name) throws Exception {
    return book(name, "");
  }

  public EbookBook book(String name, String forced) throws Exception {
    File file = File.createTempFile("book-fixture-", ".data", context.getCacheDir());
    Files.copy(
        fixture(name).toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    EbookBook b =
        new EbookBook(
            file, name, EbookBook.format(name, DocumentKind.mime(name)), key -> forced, null);
    opened.add(b);
    return b;
  }

  @Test
  public void relativeFileKeepsTemporaryDataBesideTheBookUntilClose() throws Exception {
    File file = Files.createTempFile(new File(".").toPath(), "local-book-", ".txt")
        .getFileName().toFile();
    try {
      Files.writeString(file.toPath(), "Chapter one");
      File data;
      try (EbookBook book = new EbookBook(file, file.getName(), "txt", key -> "", null)) {
        data = book.data;
        assertTrue(data.isDirectory());
        assertEquals(file.getAbsoluteFile().getParentFile(), data.getParentFile());
        assertTrue(book.html(book.home).contains("Chapter one"));
      }
      assertFalse(data.exists());
    } finally {
      Files.deleteIfExists(file.toPath());
    }
  }

  @Test
  public void epub3UsesSpineOrderMetadataAndNestedNavigation() throws Exception {
    EbookBook b = book("reader3.epub");
    assertEquals("EPUB Контроль", b.title);
    assertEquals("Иван Читатель", b.author);
    assertEquals(2, b.chapters.size());
    assertTrue(b.chapters.get(0).endsWith("two.xhtml"));
    assertTrue(b.chapters.get(1).endsWith("глава 1.xhtml"));
    assertEquals(2, b.contents.size());
    assertEquals(1, b.contents.get(1).depth());
    assertEquals("part", b.contents.get(1).target().fragment());
    assertArrayEquals(
        Files.readAllBytes(fixture("assets/pixel.png").toPath()), b.read(b.cover, 1000));
  }

  @Test
  public void epub2UsesNcxWhenNoNavigationManifestProperty() throws Exception {
    EbookBook b = book("reader2.epub");
    assertEquals("Вторая глава", b.contents.get(0).title());
    assertEquals("Первая глава", b.contents.get(1).title());
    assertEquals(1, b.contents.get(1).depth());
  }

  @Test
  public void epubRelativeUnicodeResourcesAndOriginalSource() throws Exception {
    EbookBook b = book("reader3.epub");
    var target = b.target("глава%201.xhtml#part", b.home);
    assertEquals(b.chapters.get(1), target.path());
    assertEquals("part", target.fragment());
    assertTrue(b.source(b.home).contains("epub:type=\"noteref\""));
    assertTrue(b.plainText(b.home).contains("Москва, ёжик"));
  }

  @Test
  public void epubFootnotesAreRecognizedAfterRenderingAndReadAsPopupText() throws Exception {
    EbookBook b = book("reader3.epub");
    b.renderedHtml(b.home);
    var note = b.target("глава%201.xhtml#note", b.home);
    assertTrue(b.isNote(note));
    assertEquals("Текст сноски EPUB.", b.note(note));
  }

  @Test
  public void fb2DecodesWindows1251MetadataNestedSectionsAndImages() throws Exception {
    EbookBook b = book("reader.fb2");
    assertEquals("Контрольная книга", b.title);
    assertEquals("Иван Читатель", b.author);
    assertEquals(2, b.chapters.size());
    assertEquals(3, b.contents.size());
    assertEquals("Вложенный раздел", b.contents.get(1).title());
    assertEquals(1, b.contents.get(1).depth());
    assertTrue(b.plainText(b.home).contains("Москва, ёжик"));
    assertTrue(b.source(b.home).contains("l:href"));
    assertNotNull(b.entry(b.cover));
  }

  @Test
  public void fb2FootnotesStayOutsideMainChapterOrderAndOpenByReference() throws Exception {
    EbookBook b = book("reader.fb2");
    var note = b.target("/note-1.html#note1", b.home);
    assertTrue(b.isNote(note));
    assertTrue(b.note(note).contains("Примечание"));
    assertTrue(b.html(b.home).contains("note-1.html#note1"));
    assertFalse(b.chapters.contains(note.path()));
  }

  @Test
  public void zippedFb2HasSameReadingText() throws Exception {
    EbookBook a = book("reader.fb2"), b = book("reader.fb2.zip");
    assertEquals(a.title, b.title);
    assertEquals(a.chapters.size(), b.chapters.size());
    assertEquals(a.plainText(a.home), b.plainText(b.home));
  }

  @Test
  public void markdownRendersGfmAndRetainsLiteralSource() throws Exception {
    EbookBook b = book("reader.md");
    assertEquals(2, b.chapters.size());
    assertEquals("Первая глава", b.title);
    String html = b.html(b.home);
    assertFalse(org.jsoup.Jsoup.parse(html).select("table").isEmpty());
    assertTrue(html.contains("type=\"checkbox\""));
    assertTrue(html.contains("<del>"));
    assertTrue(html.contains("language-java"));
    assertTrue(b.source(b.home).contains("**Жирный**"));
    assertTrue(b.plainText(b.home).contains("ORCHID505"));
  }

  @Test
  public void markdownCrossChapterHeadingLinkIsRewritten() throws Exception {
    EbookBook b = book("reader.md");
    String html = b.renderedHtml(b.home);
    assertTrue(html.contains("chapter-00002.html#"));
    assertEquals("Вторая глава", b.contents.get(1).title());
  }

  @Test
  public void generatedBooksCannotExecuteAuthoredScriptsOrEvents() throws Exception {
    EbookBook b = book("reader.md");
    String html = b.renderedHtml(b.chapters.get(1));
    assertFalse(html.contains("<script>"));
    assertFalse(html.contains("onerror="));
    assertTrue(b.source(b.chapters.get(1)).contains("window.evil"));
  }

  @Test
  public void txtSplitsIntoBoundedReadablePartsAndKeepsText() throws Exception {
    EbookBook b = book("reader.txt");
    assertTrue(b.chapters.size() > 2);
    assertTrue(b.html(b.home).contains("plain-text"));
    assertTrue(b.plainText(b.home).contains("Москва, ёжик"));
    for (String path : b.chapters) {
      assertTrue(b.source(path).length() <= 60000);
      assertFalse(b.source(path).contains("<span class='line'>"));
    }
  }

  @Test
  public void plainWindows1251TextAndManualEncodingBothWork() throws Exception {
    for (String forced : Arrays.asList("", "windows-1251")) {
      EbookBook b = book("reader-cp1251.txt", forced);
      assertTrue(b.plainText(b.home).contains("Москва, ёжик"));
    }
  }

  @Test
  public void fullBookSearchUsesBothEpubAndFb2Chapters() throws Exception {
    for (String name : Arrays.asList("reader3.epub", "reader.fb2", "reader.md")) {
      EbookBook b = book(name);
      try (ChmSearchIndex index = new ChmSearchIndex(context, b.searchIdentity())) {
        var state = index.build(b, b::plainText, () -> false, s -> {});
        assertTrue(name, state.complete());
        assertEquals(name, 2, index.search("ORCHID505", new CancellationSignal()).size());
      }
    }
  }

  @Test
  public void differentAdaptersHaveSeparateSearchIdentity() throws Exception {
    assertNotEquals(book("reader.fb2").searchIdentity(), book("reader.fb2.zip").searchIdentity());
    EbookBook auto = book("reader-cp1251.txt"), forced = book("reader-cp1251.txt", "windows-1251");
    assertNotEquals(auto.searchIdentity(), forced.searchIdentity());
  }

  @Test
  public void corruptZipTraversalEntitiesDrmAndFixedLayoutAreRejected() throws Exception {
    for (String name :
        Arrays.asList(
            "broken.epub",
            "traversal.epub",
            "entity.fb2",
            "drm.epub",
            "fixed.epub",
            "multiple.fb2.zip")) {
      Exception failure = assertThrows(name, Exception.class, () -> book(name));
      if (name.equals("drm.epub")) assertEquals("book_drm", failure.getMessage());
      if (name.equals("fixed.epub")) assertEquals("book_fixed_layout", failure.getMessage());
      if (name.startsWith("multiple")) assertEquals("book_multiple", failure.getMessage());
    }
  }

  @Test
  public void failedOpeningRemovesGeneratedFiles() throws Exception {
    int before = context.getCacheDir().listFiles(f -> f.getName().startsWith("book-data-")).length;
    assertThrows(Exception.class, () -> book("drm.epub"));
    assertEquals(
        before, context.getCacheDir().listFiles(f -> f.getName().startsWith("book-data-")).length);
  }

  @Test
  public void streamsMatchWholeReadsAndCloseReleasesTemporaryDirectory() throws Exception {
    EbookBook b = book("reader3.epub");
    assertArrayEquals(b.read(b.cover, 1000), b.stream(b.cover).readAllBytes());
    assertTrue(b.data.isDirectory());
    b.close();
    assertFalse(b.data.exists());
    assertThrows(IOException.class, () -> b.read(b.home, 10000));
  }

  @Test
  public void cancelledPreparationAndReadsRemainCancellable() throws Exception {
    EbookBook b = book("reader.fb2");
    Thread.currentThread().interrupt();
    try {
      assertThrows(java.util.concurrent.CancellationException.class, () -> b.read(b.home, 10000));
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  public void rendererAddsStableParagraphAnchorsAndReaderStyles() throws Exception {
    EbookBook b = book("reader.fb2");
    b.readerCss = "body{margin:24px}";
    String html = b.renderedHtml(b.home);
    assertTrue(html.contains("data-reader-anchor=\"0\""));
    assertTrue(html.contains("body{margin:24px}"));
    assertEquals(html, b.renderedHtml(b.home));
  }

  @Test
  public void positionSerializationRejectsUnsafeAnchorsAndClampsOffsets() throws Exception {
    DocRef ref = new DocRef("content://books/test.epub");
    assertTrue(
        ReaderPosition.apply(
            "\"{\\\"anchor\\\":\\\"12\\\",\\\"offset\\\":0.25,\\\"ratio\\\":0.6}\"", ref));
    assertEquals("12", ref.bookAnchor);
    assertEquals(.25f, ref.bookOffset, 0);
    assertTrue(ReaderPosition.restore(ref).contains("12"));
    DocRef copy = ref.copy();
    assertEquals(ref.bookAnchor, copy.bookAnchor);
    assertEquals(ref.bookProgress, copy.bookProgress, 0);
    ReaderPosition.apply("{\"anchor\":\"x');evil()\",\"offset\":100,\"ratio\":-5}", ref);
    assertEquals("", ref.bookAnchor);
    assertEquals(1, ref.bookOffset, 0);
    assertEquals(0, ref.bookProgress, 0);
    assertFalse(ReaderPosition.apply("null", ref));
  }

  @Test
  public void newBookFormatsAreRecognizedWithoutReclassifyingSourceCode() {
    for (String name :
        Arrays.asList("a.epub", "a.fb2", "a.fb2.zip", "a.md", "a.markdown", "a.txt")) {
      assertTrue(name, DocumentKind.supported(name));
      assertTrue(name, DocumentKind.ebook(name, DocumentKind.mime(name)));
    }
    assertFalse(DocumentKind.ebook("a.js", "text/plain"));
    assertFalse(DocumentKind.ebook("a.css", "text/plain"));
  }

  @Test
  public void epubFontObfuscationWorksForBothFullAndStreamedReads() throws Exception {
    EbookBook b = book("fonts.epub");
    byte[] expected = Files.readAllBytes(fixture("font-original.bin").toPath());
    assertArrayEquals(expected, b.read("/OPS/fonts/test.ttf", 2000));
    try (InputStream in = b.stream("/OPS/fonts/test.ttf")) {
      assertArrayEquals(expected, in.readAllBytes());
    }
  }

  @Test
  public void markdownNeighbourImagesKeepTheirOriginalRelativePath() throws Exception {
    File source = File.createTempFile("relative-", ".md", context.getCacheDir());
    Files.writeString(
        source.toPath(), "# Heading\n\n![image](../images/pixel.png)", StandardCharsets.UTF_8);
    List<String> requested = new ArrayList<>();
    EbookBook b =
        new EbookBook(
            source,
            "relative.md",
            "md",
            id -> "",
            new EbookBook.Neighbours() {
              public InputStream open(String path) throws IOException {
                requested.add(path);
                return new FileInputStream(fixture("assets/pixel.png"));
              }

              public DocRef document(String path) {
                return new DocRef("content://books/" + path);
              }
            });
    opened.add(b);
    String html = b.renderedHtml(b.home);
    String src = org.jsoup.Jsoup.parse(html).selectFirst("img").attr("src");
    BookContent.Target target = b.target(src, b.home);
    assertNotNull(b.entry(target.path()));
    assertArrayEquals(
        Files.readAllBytes(fixture("assets/pixel.png").toPath()), b.read(target.path(), 1000));
    assertTrue(requested.contains("../images/pixel.png"));
  }

  @Test
  public void epubManifestMediaTypeSupportsChaptersWithoutExtension() throws Exception {
    EbookBook b = book("extensionless.epub");
    assertTrue(b.home.endsWith("/two"));
    assertTrue(b.isPage(b.home));
    assertEquals("application/xhtml+xml", b.mime(b.home));
    assertTrue(b.plainText(b.home).contains("Москва"));
  }

  @Test
  public void textPartBoundaryDoesNotSplitAnEmojiSurrogatePair() throws Exception {
    String source = "x".repeat(59999) + "😀" + "y".repeat(60000);
    File file = File.createTempFile("emoji-", ".txt", context.getCacheDir());
    Files.writeString(file.toPath(), source, StandardCharsets.UTF_8);
    EbookBook book = new EbookBook(file, "emoji.txt", "txt", id -> "", null);
    opened.add(book);
    StringBuilder restored = new StringBuilder();
    for (String part : book.chapters) restored.append(book.source(part));
    assertEquals(source, restored.toString());
  }
}
