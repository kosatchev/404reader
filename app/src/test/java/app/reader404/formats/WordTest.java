package app.reader404.formats;

import app.reader404.reader.AppPalette;
import app.reader404.reader.BookStyle;
import app.reader404.reader.DocumentKind;

import static org.junit.Assert.*;
import android.content.Context;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class WordTest {
  public final List<EbookBook> opened = new ArrayList<>();
  public Context context;
  @Before public void setup() { context = RuntimeEnvironment.getApplication(); }
  @After public void close() { for (EbookBook b : opened) b.close(); Thread.interrupted(); }
  public static File fixture(String name) { return new File("../testdata/word/" + name); }
  public EbookBook book(String name) throws Exception {
    File file = File.createTempFile("word-test-", ".data", context.getCacheDir());
    Files.copy(fixture(name).toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
    EbookBook book = new EbookBook(file, name, EbookBook.format(name, DocumentKind.mime(name)), f -> "", null);
    opened.add(book); return book;
  }
  public String all(EbookBook b) throws Exception {
    StringBuilder text = new StringBuilder();
    for (String page : b.chapters) text.append(b.html(page));
    return text.toString();
  }

  @Test public void docFieldLinksHandleBothUrlGroupsAndMissingTargets() {
    String url = "https://example.org/doc";
    assertEquals(url, WordDoc.fieldLink("HYPERLINK \"" + url + "\""));
    assertEquals(url, WordDoc.fieldLink("HYPERLINK " + url));
    assertEquals("#chapter", WordDoc.fieldLink("HYPERLINK \\l \"chapter\""));
    assertEquals("", WordDoc.fieldLink("HYPERLINK"));
    assertEquals("", WordDoc.fieldLink("HYPERLINK \"\""));
  }

  @Test public void docxMetadataHeadingsAndUnicodeArePreserved() throws Exception {
    EbookBook b = book("reader.docx");
    assertEquals("Word Контроль", b.title); assertEquals("Иван Читатель", b.author);
    assertEquals(3, b.chapters.size()); assertEquals(2, b.contents.size());
    assertTrue(b.plainText(b.home).contains("Москва, ёжик ORCHIDWORD101"));
    assertTrue(b.plainText(b.chapters.get(1)).contains("ORCHIDWORD202"));
    assertEquals("Вторая глава", b.contents.get(1).title());
  }
  @Test public void docxFormattingNestedListsTablesAndMergedCells() throws Exception {
    EbookBook b = book("reader.docx"); Document doc = Jsoup.parse(b.html(b.home));
    assertTrue(doc.select("span[style*=font-weight:bold]").text().contains("Жирный"));
    assertFalse(doc.select("span[style*=font-style:italic]").isEmpty());
    assertFalse(doc.select("span[style*=line-through]").isEmpty());
    assertEquals(1, doc.select("ol > li > ul").size());
    assertEquals(2, doc.select("ol > li").size());
    assertEquals(2, doc.select("table").size());
    assertEquals(1, doc.select("td[rowspan=2]").size());
    assertEquals(1, doc.select("td[colspan=2]").size());
    assertTrue(doc.select("th").text().contains("Имя"));
  }
  @Test public void embeddedPictureAndCrossChapterLinksRemainLocal() throws Exception {
    EbookBook b = book("reader.docx"); Document doc = Jsoup.parse(b.renderedHtml(b.home));
    Element image = doc.selectFirst("img"); assertNotNull(image);
    BookContent.Target picture = b.target(image.attr("src"), b.home);
    assertArrayEquals(Files.readAllBytes(new File("../testdata/books/assets/pixel.png").toPath()), b.read(picture.path(), 100000));
    assertEquals("image/png", b.mime(picture.path()));
    Element link = doc.select("a").stream().filter(a -> a.text().equals("Ко второй главе")).findFirst().orElseThrow();
    BookContent.Target second = b.target(link.attr("href"), b.home);
    assertEquals(b.chapters.get(1), second.path());
    assertNotNull(Jsoup.parse(b.html(second.path())).getElementById(second.fragment()));
    assertTrue(doc.select("a[href=https://example.com/word]").size() == 1);
    assertFalse(doc.outerHtml().contains("javascript:"));
  }
  @Test public void footnotesAndEndnotesUseSharedNotePopupTargets() throws Exception {
    EbookBook b = book("reader.docx");
    BookContent.Target foot = b.target("/word-notes.html#f1", b.home), end = b.target("/word-notes.html#e2", b.home);
    assertTrue(b.isNote(foot)); assertTrue(b.isNote(end));
    assertTrue(b.note(foot).contains("FOOTNOTE101")); assertTrue(b.note(end).contains("ENDNOTE202"));
    assertTrue(b.plainText("/word-notes.html").contains("Текст сноски"));
  }
  @Test public void hiddenDeletedAndInstructionTextAreNotShownAndTextBoxIsRetained() throws Exception {
    String text = all(book("reader.docx"));
    assertFalse(text.contains("HIDDENWORD")); assertFalse(text.contains("DELETEDWORD"));
    assertTrue(text.contains("INSERTEDWORD")); assertTrue(text.contains("TEXTBOX101"));
  }
  @Test public void basicOfficeEquationsBecomeMathml() throws Exception {
    String html = all(book("reader.docx")); assertTrue(html.contains("<math"));
    assertTrue(html.contains("<mfrac>")); assertTrue(html.contains("<msup>"));
  }
  @Test public void strictOoxmlAndUtf16XmlAreDecoded() throws Exception {
    for (String name : List.of("strict.docx", "utf16.docx")) {
      EbookBook b = book(name); assertTrue(b.plainText(b.home).contains("Москва, ёжик"));
      assertEquals(3, b.chapters.size());
    }
  }
  @Test public void longDocumentsSplitWithoutLosingTheEndAndEmptyDocumentOpens() throws Exception {
    EbookBook b = book("large.docx"); assertTrue(b.chapters.size() > 1);
    assertTrue(b.plainText(b.chapters.get(b.chapters.size()-1)).contains("END999"));
    EbookBook empty = book("empty.docx"); assertEquals(1, empty.chapters.size());
  }
  @Test public void malformedAndTraversalPackagesAreRejectedAndCachesAreRemoved() throws Exception {
    for (String name : List.of("missing-main.docx", "entity.docx", "traversal.docx")) {
      File file = File.createTempFile("word-invalid-", ".data", context.getCacheDir());
      Files.copy(fixture(name).toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
      Set<String> before = new HashSet<>(Arrays.asList(file.getParentFile().list()));
      try { new EbookBook(file, name, "docx", f -> "", null); fail(name); }
      catch (IOException expected) { }
      assertEquals(before, new HashSet<>(Arrays.asList(file.getParentFile().list())));
    }
  }
  @Test public void realBinaryDocParagraphsListsTablesPicturesAndFieldsOpen() throws Exception {
    for (String name : List.of("simple.doc", "Lists.doc", "simple-table.doc", "PngPicture.doc", "footnote.doc", "hyperlink.doc", "HeaderFooterUnicode.doc", "table-merges.doc", "Word95.doc")) {
      EbookBook b = book(name); String html = all(b);
      assertFalse(name, b.chapters.isEmpty()); assertFalse(name, Jsoup.parse(html).text().isBlank());
      System.out.println("WORD_DOC " + name + " text=" + Jsoup.parse(html).text().substring(0, Math.min(120, Jsoup.parse(html).text().length())));
      if (name.equals("simple-table.doc") || name.equals("table-merges.doc")) assertTrue(name, html.contains("<table>"));
      if (name.equals("PngPicture.doc")) assertTrue(name, html.contains("<img"));
      if (name.equals("Lists.doc")) assertTrue(name, html.contains("<ol") || html.contains("<ul"));
      if (name.equals("footnote.doc")) assertFalse(name, b.noteTargets.isEmpty());
      if (name.equals("hyperlink.doc")) assertTrue(name, html.contains("<a href="));
    }
  }
  @Test public void generatedWordMarkupUsesSharedThemeAnchorsAndReadableSource() throws Exception {
    EbookBook b = book("reader.docx");
    b.readerCss = BookStyle.css(context.getSharedPreferences("word-style", 0), AppPalette.forMode(true), true);
    String html = b.renderedHtml(b.home);
    assertTrue(html.contains("data-reader-anchor")); assertTrue(html.contains("word-document"));
    assertTrue(html.contains("data-reader-style")); assertTrue(b.source(b.home).contains("<html"));
  }
  @Test public void encryptedOoxmlContainerGetsSpecificError() throws Exception {
    File file = File.createTempFile("word-encrypted-", ".docx", context.getCacheDir());
    try (org.apache.poi.poifs.filesystem.POIFSFileSystem fs = new org.apache.poi.poifs.filesystem.POIFSFileSystem()) {
      fs.createDocument(new ByteArrayInputStream(new byte[16]), "EncryptionInfo");
      fs.createDocument(new ByteArrayInputStream(new byte[16]), "EncryptedPackage");
      try (OutputStream out = new FileOutputStream(file)) { fs.writeFilesystem(out); }
    }
    try { new EbookBook(file, "secret.docx", "docx", f -> "", null); fail(); }
    catch (IOException expected) { assertEquals("word_password", expected.getMessage()); }
  }
  @Test public void binaryDocKeepsCyrillicAfterWordPieceTableWriting() throws Exception {
    File file = File.createTempFile("word-cyrillic-", ".doc", context.getCacheDir());
    try (InputStream in = new FileInputStream(fixture("simple.doc")); org.apache.poi.hwpf.HWPFDocument doc = new org.apache.poi.hwpf.HWPFDocument(in)) {
      String before = doc.getRange().text();
      doc.getRange().replaceText(before, "Москва, ёжик — Кириллица ORCHIDWORD303\r");
      try (OutputStream out = new FileOutputStream(file)) { doc.write(out); }
    }
    EbookBook b = new EbookBook(file, "кириллица.doc", "doc", f -> "", null); opened.add(b);
    assertTrue(b.plainText(b.home).contains("Москва, ёжик — Кириллица ORCHIDWORD303"));
  }

  @Test public void docAndDocxWithSwappedExtensionsAreDetectedByContainer() throws Exception {
    for (String name : List.of("reader.docx", "simple.doc")) {
      File file = File.createTempFile("word-swapped-", ".data", context.getCacheDir());
      Files.copy(fixture(name).toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
      EbookBook b = new EbookBook(file, name.endsWith("docx") ? "renamed.doc" : "renamed.docx",
          name.endsWith("docx") ? "doc" : "docx", f -> "", null); opened.add(b);
      assertFalse(b.plainText(b.home).isBlank());
    }
  }

  @Test public void oversizedBinaryAndExpandedZipAreRejectedBeforeConversion() throws Exception {
    File binary = File.createTempFile("word-large-", ".doc", context.getCacheDir());
    try (RandomAccessFile file = new RandomAccessFile(binary, "rw")) { file.setLength(WordDoc.INPUT_LIMIT + 1); }
    try { new EbookBook(binary, "large.doc", "doc", f -> "", null); fail(); }
    catch (IOException expected) { assertEquals("word_limit", expected.getMessage()); }
    File zip = File.createTempFile("word-expanded-", ".docx", context.getCacheDir());
    try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(new FileOutputStream(zip))) {
      out.putNextEntry(new java.util.zip.ZipEntry("word/document.xml"));
      byte[] block = new byte[32768];
      for (int i = 0; i < 1025; i++) out.write(block);
      out.closeEntry();
    }
    try { new EbookBook(zip, "expanded.docx", "docx", f -> "", null); fail(); }
    catch (IOException expected) { assertEquals("book_limit", expected.getMessage()); }
  }

  @Test public void wordCreatedDocxSamplesRetainTextTablesPicturesAndFootnotes() throws Exception {
    org.json.JSONObject provenance = new org.json.JSONObject(Files.readString(fixture("provenance.json").toPath()));
    org.json.JSONArray files = provenance.getJSONArray("files");
    for (int i = 0; i < files.length(); i++) {
      var entry = files.getJSONObject(i); String name = entry.getString("file");
      if (!name.endsWith(".docx")) continue;
      EbookBook b = book(name); String html = all(b), text = Jsoup.parse(html).text();
      String expected = entry.getString("sampleText").trim().replaceAll("\\s+", " ");
      assertTrue(name + " retains Word text", text.contains(expected));
      if (entry.getInt("tables") > 0) assertTrue(name, html.contains("<table"));
      if (entry.getInt("pictures") > 0) assertTrue(name, html.contains("<img"));
      if (entry.getInt("notes") > 0) assertFalse(name, b.noteTargets.isEmpty());
    }
  }

  @Test public void wordExtensionsAndMimeOnlyNamesRouteToBookReader() {
    for (String name : List.of("a.doc", "a.DOCX")) { assertTrue(DocumentKind.supported(name)); assertTrue(DocumentKind.ebook(name, "application/octet-stream")); }
    assertTrue(DocumentKind.ebook("opaque", "application/msword"));
    assertEquals("docx", EbookBook.format("opaque", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"));
    assertFalse(DocumentKind.word("book.pdf", "application/pdf"));
  }
}
