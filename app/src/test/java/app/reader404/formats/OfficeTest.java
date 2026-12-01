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
public class OfficeTest {
  public Context context; public final List<EbookBook> opened = new ArrayList<>();
  @Before public void setup() { context = RuntimeEnvironment.getApplication(); }
  @After public void close() { for (var b : opened) b.close(); Thread.interrupted(); }
  public static File fixture(String name) { return new File("../testdata/office/"+name); }
  public EbookBook book(String name) throws Exception {
    File copy=File.createTempFile("office-test-", ".data", context.getCacheDir()); Files.copy(fixture(name).toPath(),copy.toPath(),StandardCopyOption.REPLACE_EXISTING);
    var b=new EbookBook(copy,name,EbookBook.format(name,DocumentKind.mime(name)), f->"",null);opened.add(b);return b;
  }
  public String all(EbookBook b) throws Exception { StringBuilder html=new StringBuilder();for(String page:b.chapters)html.append(b.html(page));return html.toString(); }
  public void invalid(String name, String message) throws Exception {
    File copy=File.createTempFile("office-invalid-", ".data", context.getCacheDir()); Files.copy(fixture(name).toPath(),copy.toPath(),StandardCopyOption.REPLACE_EXISTING);
    Set<String> before=new HashSet<>(Arrays.asList(context.getCacheDir().list()));
    try {new EbookBook(copy,name,EbookBook.format(name,DocumentKind.mime(name)),f->"",null);fail(name);}catch(IOException e){if(message!=null)assertEquals(name,message,e.getMessage());}
    assertEquals(name,before,new HashSet<>(Arrays.asList(context.getCacheDir().list())));
  }
  @Test public void odtAndFlatXmlKeepMetadataUnicodeHeadingsAndInheritedStyles() throws Exception {
    for(String name:List.of("reader.odt","reader.fodt","utf16.fodt","aliases.fodt")){
      EbookBook b=book(name);assertEquals(name,"OpenDocument Проверка",b.title);assertEquals("Русский Автор",b.author);
      assertTrue(b.plainText(b.home).contains("Москва, ёжик 😊 ODT101"));assertEquals(2,b.contents.size());
      Document doc=Jsoup.parse(b.html(b.home));assertFalse(doc.select("span[style*=font-weight:bold]").isEmpty());assertFalse(doc.select("span[style*=font-style:italic]").isEmpty());assertTrue(doc.html().contains("underline"));
      assertTrue(all(b).contains("ODT202"));
    }
  }
  @Test public void odtNestedListsMergedCellsAndRepeats() throws Exception {
    Document doc=Jsoup.parse(all(book("reader.odt")));assertEquals(1,doc.select("ol[start=3]").size());assertEquals(1,doc.select("ol ul").size());assertEquals(2,doc.select("th").size());assertEquals(1,doc.select("td[colspan=2]").size());assertEquals(4,doc.select("td p:containsOwn(Повтор)").size());
  }
  @Test public void odtImagesLinksNotesAndAnchorsStayInTheBook() throws Exception {
    for(String name:List.of("reader.odt","reader.fodt")){
      EbookBook b=book(name);Document doc=Jsoup.parse(b.renderedHtml(b.home));Element image=doc.selectFirst("img");assertNotNull(image);var target=b.target(image.attr("src"),b.home);assertEquals("image/png",b.mime(target.path()));assertArrayEquals(Files.readAllBytes(new File("../testdata/books/assets/pixel.png").toPath()),b.read(target.path(),10000));
      Element link=doc.select("a").stream().filter(a->a.text().equals("Вторая глава")).findFirst().orElseThrow();target=b.target(link.attr("href"),b.home);assertEquals(b.chapters.get(1),target.path());assertNotNull(Jsoup.parse(b.html(target.path())).getElementById(target.fragment()));
      assertEquals(1,b.noteTargets.size());assertTrue(b.noteText.values().iterator().next().contains("ODTNOTE101"));assertFalse(doc.html().contains("javascript:"));
    }
  }
  @Test public void odtRejectsMalformedUnsafeEncryptedAndAmplifiedInputs() throws Exception {
    for(String name:List.of("entity.fodt","broken.fodt","traversal.odt"))invalid(name,null);
    invalid("password.odt","document_password");invalid("repeats.fodt","document_limit");invalid("spreadsheet.fodt","document_unsupported");
  }
  @Test public void odtExternalImagesAreNotFetchedAndLongBooksSplit() throws Exception {
    assertFalse(all(book("external.fodt")).contains("https://example.org/remote.png"));EbookBook b=book("large.fodt");assertTrue(b.chapters.size()>1);assertTrue(all(b).contains("ODTEND799"));
  }
  @Test public void rtfUnicodeFormattingMetadataStylesAndHeadings() throws Exception {
    EbookBook b=book("reader.rtf");assertEquals("RTF Проверка",b.title);assertEquals("Русский Автор",b.author);assertTrue(b.plainText(b.home).contains("Москва, ёжик 😊 RTF101"));assertEquals(2,b.contents.size());String html=all(b);assertTrue(html.contains("RTF202"));assertTrue(html.contains("font-weight:bold"));assertTrue(html.contains("font-style:italic"));assertTrue(html.contains("underline"));assertFalse(html.contains("HIDDENRTF"));assertFalse(html.contains("DELETEDRTF"));assertFalse(html.contains("HIDDENGROUP"));
  }
  @Test public void rtfListsTablesPicturesFieldsBookmarksAndNotes() throws Exception {
    EbookBook b=book("reader.rtf");Document doc=Jsoup.parse(b.renderedHtml(b.home));assertEquals(2,doc.select("ul>li").size());assertEquals(1,doc.select("table").size());assertEquals(2,doc.select("tr").size());assertEquals(4,doc.select("td").size());assertNotNull(doc.selectFirst("img"));assertEquals(1,doc.select("a[href=https://example.org/rtf]").size());
    Element link=doc.select("a").stream().filter(a->a.text().equals("Ко второй главе")).findFirst().orElseThrow();var target=b.target(link.attr("href"),b.home);assertEquals(b.chapters.get(1),target.path());assertNotNull(Jsoup.parse(b.html(target.path())).getElementById(target.fragment()));assertEquals(1,b.noteTargets.size());assertTrue(b.noteText.values().iterator().next().contains("RTFNOTE101"));
  }
  @Test public void rtfLiteralAndEscapedLegacyCodePagesDecode() throws Exception {
    assertTrue(all(book("cp1251.rtf")).contains("Привет, ёжик. Кириллица"));assertTrue(all(book("cp932.rtf")).contains("日本語"));
  }
  @Test public void rtfBinaryPicturesAreNotParsedAsBracesOrControlWords() throws Exception {
    EbookBook b=book("binary.rtf");Document d=Jsoup.parse(all(b));assertTrue(d.text().contains("before"));assertTrue(d.text().contains("after"));Element image=d.selectFirst("img");assertNotNull(image);var target=b.target(image.attr("src"),b.home);assertArrayEquals(Files.readAllBytes(new File("../testdata/books/assets/pixel.png").toPath()),b.read(target.path(),10000));
  }
  @Test(timeout=25000) public void longUnicodeRtfIsLinearSplitsAndRetainsItsEnd() throws Exception {
    EbookBook b=book("large.rtf");assertTrue(b.chapters.size()>1);assertTrue(all(b).contains("RTFEND3999"));assertFalse(b.plainText(b.home).contains("?"));assertEquals(1,book("empty.rtf").chapters.size());
  }
  @Test public void rtfRejectsUnbalancedGroupsInvalidHeadersAndBinaryAllocationAttacks() throws Exception {
    for(String name:List.of("broken.rtf","bin-limit.rtf","deep.rtf","not-rtf.rtf"))invalid(name,null);
  }
  @Test public void extensionsAndMimeOnlyNamesRouteToCorrectAdapters() {
    for(String ext:List.of("rtf","odt","fodt")){assertTrue(DocumentKind.supported("file."+ext));assertTrue(DocumentKind.ebook("file."+ext,"application/octet-stream"));assertEquals(ext,EbookBook.format("opaque",DocumentKind.mime("file."+ext)));}
    assertEquals("rtf",EbookBook.format("opaque","text/rtf"));assertFalse(DocumentKind.supported("x.ods"));
  }
  @Test public void newDocumentHtmlUsesSharedThemeAndReaderAnchors() throws Exception {
    for(String name:List.of("reader.rtf","reader.odt","reader.fodt")){
      var b=book(name);b.readerCss=BookStyle.css(context.getSharedPreferences("office-style",0),AppPalette.forMode(true),true);String html=b.renderedHtml(b.home);assertTrue(html.contains("word-document"));assertTrue(html.contains("data-reader-anchor"));assertTrue(html.contains("data-reader-style"));
    }
  }
  @Test public void realApacheTikaDocumentsRetainIndependentlyVerifiedBodyText() throws Exception {
    for (String[] sample : new String[][] {
      {"testRTF.rtf", "indexation Word"}, {"testRTF-ms932.rtf", "こんにちは"},
      {"testRTFHyperlinkAndStyles.rtf", "Ripped Romaine"},
      {"testODFwithOOo3.odt", "Test Document"},
      {"testODTStyles2.odt", "Vredegerecht Name"}, {"testODTStyles3.odt", "Marleen Vrolix"}
    }) {
      String text = Jsoup.parse(all(book(sample[0]))).text();
      assertTrue(sample[0] + ": " + text, text.contains(sample[1]));
    }
  }

  @Test public void independentlyConvertedReadingSamplesKeepTextTablesAndPictures() throws Exception {
    for (String ext : List.of("rtf", "odt", "fodt")) {
      EbookBook cosmos = book("pandoc-cosmos." + ext);
      String html = all(cosmos); assertTrue(ext, Jsoup.parse(html).text().contains("Восход Земли"));
      assertTrue(ext, Jsoup.parse(html).select("img").size() >= 2);
      EbookBook curves = book("pandoc-curves." + ext); String content = all(curves);
      assertTrue(ext, Jsoup.parse(content).text().contains("Циклоида"));
      assertFalse(ext, Jsoup.parse(content).select("table").isEmpty());
    }
  }

  @Test public void oversizedInputIsRejectedBeforeParsingAndCancellationIsHonored() throws Exception {
    File large = File.createTempFile("office-large-", ".data", context.getCacheDir());
    try (RandomAccessFile out = new RandomAccessFile(large,"rw")) { out.setLength(OfficeDocument.INPUT_LIMIT+1L); }
    for (String format : List.of("rtf", "odt", "fodt")) {
      try { new EbookBook(large,"large."+format,format,f->"",null); fail(format); }
      catch (IOException expected) { assertEquals("document_limit",expected.getMessage()); }
    }
    byte[] rtf = Files.readAllBytes(fixture("large.rtf").toPath());
    Thread.currentThread().interrupt();
    try { RtfBook.validate(rtf); fail(); }
    catch (java.util.concurrent.CancellationException expected) { }
    finally { Thread.interrupted(); }
  }

  @Test public void styledLongParagraphNeverSplitsASurrogatePairAcrossMarkup() throws Exception {
    String content = "{\\rtf1\\uc1\\b " + "\\u-10179?\\u-8704?".repeat(6000) + "}";
    File file = File.createTempFile("office-emoji-", ".rtf", context.getCacheDir()); Files.writeString(file.toPath(), content);
    EbookBook b = new EbookBook(file,"emoji.rtf","rtf",f->"",null); opened.add(b);
    String text = Jsoup.parse(all(b)).text(); assertEquals(6000, text.codePoints().filter(c->c==0x1f600).count());
  }
  @Test public void repeatedOdtImageUsesOneResourceAndPreservesEveryIllustration() throws Exception {
    File file = File.createTempFile("office-repeat-", ".odt", context.getCacheDir());
    try (var in = new java.util.zip.ZipFile(fixture("reader.odt")); var out = new java.util.zip.ZipOutputStream(new FileOutputStream(file))) {
      for (var list = in.entries(); list.hasMoreElements();) {
        var entry = list.nextElement(); byte[] data = in.getInputStream(entry).readAllBytes();
        if (entry.getName().equals("content.xml")) {
          String xml = new String(data,java.nio.charset.StandardCharsets.UTF_8);
          int start = xml.indexOf("<draw:frame"), end = xml.indexOf("</draw:frame>",start)+"</draw:frame>".length();
          String image = xml.substring(start,end); xml=xml.substring(0,start)+image.repeat(20)+xml.substring(end); data=xml.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
        out.putNextEntry(new java.util.zip.ZipEntry(entry.getName()));out.write(data);out.closeEntry();
      }
    }
    EbookBook b = new EbookBook(file,"repeat.odt","odt",f->"",null);opened.add(b);Document doc=Jsoup.parse(all(b));
    assertEquals(20,doc.select("img").size());assertEquals(1,doc.select("img").stream().map(e->e.attr("src")).distinct().count());
  }

  @Test public void readingRtfSampleLinksResolveToBookmarksInTheirActualChapters() throws Exception {
    EbookBook book = book("pandoc-cosmos.rtf");
    int links = 0;
    Path exported = Path.of("../.cache/rtf-links/rendered");
    Files.createDirectories(exported);
    for (String page : book.chapters) {
      String html = book.renderedHtml(page);
      Files.writeString(exported.resolve(page.substring(1)), html);
      for (Element link : Jsoup.parse(html).select("a[href]")) {
        BookContent.Target target = book.target(link.attr("href"), page);
        if (target == null || target.fragment().isEmpty()) continue;
        assertNotNull(link.text() + " -> " + link.attr("href"),
            Jsoup.parse(book.html(target.path())).getElementById(target.fragment()));
        links++;
      }
    }
    assertEquals(6, links);
    for (var entry : book.entries.values()) {
      if (!book.mime(entry.path()).startsWith("image/")) continue;
      Path target = exported.resolve(entry.path().substring(1));
      Files.createDirectories(target.getParent());
      Files.write(target, book.read(entry.path(), OfficeDocument.IMAGE_LIMIT));
    }
  }

}
