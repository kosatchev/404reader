package app.reader404.formats;

import app.reader404.LibraryStore;
import app.reader404.storage.DocRef;

import static org.junit.Assert.*;

import android.content.Context;
import android.os.CancellationSignal;
import java.io.*;
import java.nio.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.jchmlib.ChmFile;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class ChmTest {
  public Context context;
  public final List<ChmBook> books = new ArrayList<>();
  public final List<ChmSearchIndex> indexes = new ArrayList<>();

  public static File fixture(String name) {
    return new File("../testdata/chm/" + name);
  }

  public ChmBook book(String name) throws Exception {
    ChmBook book = new ChmBook(fixture(name), name);
    books.add(book);
    return book;
  }

  public ChmSearchIndex index(ChmBook book) {
    ChmSearchIndex index = new ChmSearchIndex(context, book.searchIdentity());
    indexes.add(index);
    return index;
  }

  @Before
  public void start() {
    context = RuntimeEnvironment.getApplication();
  }

  @After
  public void close() {
    for (var index : indexes) index.close();
    for (var book : books) book.close();
    Thread.interrupted();
  }

  @Test
  public void utf8BookHasTitleNestedContentsAndKeywordIndex() throws Exception {
    ChmBook b = book("manual-utf8.chm");
    assertEquals("Контрольная книга 404", b.title);
    assertEquals("/index.htm", b.home);
    assertEquals(2, b.chapters.size());
    assertEquals(2, b.contents.size());
    assertEquals(0, b.contents.get(0).depth());
    assertEquals(1, b.contents.get(1).depth());
    assertEquals("Москва", b.index.get(0).title());
    assertEquals("term", b.index.get(0).target().fragment());
  }

  @Test
  public void windows1251UsesSystemLocaleEvenWhenItFollowsTitle() throws Exception {
    ChmBook b = book("manual-cp1251.chm");
    assertEquals("Контрольная книга 404", b.title);
    assertEquals("Начало", b.contents.get(0).title());
    assertTrue(b.source(b.home).contains("Москва, ёжик"));
    assertEquals("/chapters/Глава два.htm", b.index.get(0).target().path());
  }

  @Test
  public void missingTocFallsBackToAllReadingPages() throws Exception {
    ChmBook b = book("no-toc.chm");
    assertTrue(b.index.isEmpty());
    assertEquals(2, b.contents.size());
    assertEquals(
        new HashSet<>(b.chapters),
        new HashSet<>(b.contents.stream().map(t -> t.target().path()).toList()));
  }

  @Test
  public void realHuffmanCompressedPuttyManualOpens() throws Exception {
    ChmBook b = book("putty-0.83.chm");
    assertTrue(b.title.contains("PuTTY"));
    assertTrue(b.chapters.size() > 30);
    assertTrue(b.contents.size() > 30);
    assertTrue(b.plainText(b.home).contains("PuTTY"));
  }

  @Test
  public void caseInsensitiveAndRelativeLinksPreserveAnchors() throws Exception {
    ChmBook b = book("manual-utf8.chm");
    assertEquals(
        new ChmBook.Target("/Assets/style.css", ""),
        b.target("../ASSETS/style.CSS", "/chapters/Глава два.htm"));
    assertEquals(
        new ChmBook.Target("/chapters/Глава два.htm", "term"),
        b.target("chapters/Глава%20два.htm#term", "/index.htm"));
    assertEquals(new ChmBook.Target("/index.htm", "part"), b.target("#part", "/index.htm"));
  }

  @Test
  public void legacyAndBackslashLinksStayInsideBook() throws Exception {
    ChmBook b = book("manual-utf8.chm");
    for (String address :
        List.of(
            "ms-its:renamed.chm::/index.htm",
            "mk:@MSITStore:C:\\old\\book.chm::/index.htm",
            "..\\index.htm"))
      assertEquals("/index.htm", b.target(address, "/chapters/Глава два.htm").path());
  }

  @Test
  public void windows1251EscapedLinksDecodeAndPlusStaysLiteral() throws Exception {
    ChmBook b = book("manual-cp1251.chm");
    assertEquals(
        "/chapters/Глава два.htm",
        b.target("chapters/%C3%EB%E0%E2%E0%20%E4%E2%E0.htm", "/index.htm").path());
    assertEquals("/a+b.htm", b.target("a+b.htm", "/index.htm").path());
  }

  @Test
  public void urlRoundTripEscapesUnicodeAndFragment() throws Exception {
    ChmBook b = book("manual-utf8.chm");
    var t = new ChmBook.Target("/chapters/Глава два.htm", "тема 1");
    assertEquals(t, b.target(b.url(t), "/index.htm"));
    assertFalse(b.url(t).contains(" "));
  }

  @Test
  public void externalOriginsAndLocalFilesystemAreNotBookMembers() throws Exception {
    ChmBook b = book("manual-utf8.chm");
    for (String link :
        List.of(
            "https://evil.example/index.htm",
            "//evil.example/index.htm",
            "file:///etc/passwd",
            "content://provider/a",
            "javascript:alert(1)")) assertNull(link, b.target(link, b.home));
  }

  @Test
  public void traversalControlsAndBrokenEscapesAreRejected() throws Exception {
    ChmBook b = book("manual-utf8.chm");
    for (String link : List.of("../../secret", "/%2e%2e/secret", "/%00a", "/%xx", "/%"))
      assertThrows(link, IOException.class, () -> b.target(link, b.home));
  }

  @Test
  public void resourcesStreamEqualsOriginalAndCloses() throws Exception {
    ChmBook b = book("manual-cp1251.chm");
    for (String path : List.of("/Assets/pixel.png", "/Assets/style.css", "/index.htm")) {
      InputStream input = b.stream(path);
      assertArrayEquals(b.read(path, ChmBook.MEMBER_LIMIT), input.readAllBytes());
      input.close();
      assertThrows(IOException.class, () -> input.read());
    }
  }

  @Test
  public void plaintextOmitsMarkupAndSourceKeepsOriginalLinks() throws Exception {
    ChmBook b = book("manual-utf8.chm");
    String text = b.plainText(b.home);
    assertTrue(text.contains("Москва"));
    assertFalse(text.contains("<h1>"));
    assertFalse(text.contains("#233047"));
    String path = "/chapters/Глава два.htm";
    assertTrue(b.source(path).contains("ms-its:manual.chm::/index.htm"));
    assertFalse(b.renderedHtml(path).contains("ms-its:"));
    assertTrue(b.renderedHtml(path).contains(b.host));
  }

  @Test
  public void readLimitsAndClosedBooksFailPredictably() throws Exception {
    ChmBook b = book("manual-utf8.chm");
    assertThrows(IOException.class, () -> b.read(b.home, 3));
    assertThrows(FileNotFoundException.class, () -> b.read("/missing", 100));
    b.close();
    b.close();
    assertThrows(IOException.class, () -> b.read(b.home, 10000));
  }

  @Test
  public void interruptedDecoderCancelsWithoutClearingThreadFlag() throws Exception {
    ChmBook b = book("manual-utf8.chm");
    Thread.currentThread().interrupt();
    try {
      assertThrows(java.util.concurrent.CancellationException.class, () -> b.read(b.home, 10000));
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  public void brokenHeaderAndTruncationAreRejected() throws Exception {
    assertThrows(IOException.class, () -> book("broken.chm"));
    File cut = File.createTempFile("cut-chm", ".chm", context.getCacheDir());
    Files.write(
        cut.toPath(), Arrays.copyOf(Files.readAllBytes(fixture("manual-utf8.chm").toPath()), 200));
    assertThrows(Exception.class, () -> new ChmFile(cut.toString()));
    cut.delete();
  }

  @Test(timeout = 4000)
  public void directoryCycleCannotHangDecoder() throws Exception {
    byte[] bytes = Files.readAllBytes(fixture("manual-utf8.chm").toPath());
    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(120 + 84 + 16, 0);
    File cycle = File.createTempFile("cycle-chm", ".chm", context.getCacheDir());
    Files.write(cycle.toPath(), bytes);
    assertThrows(Exception.class, () -> new ChmFile(cycle.toString()));
    cycle.delete();
  }

  @Test
  public void unicodeBookSearchReturnsChaptersAndSnippets() throws Exception {
    ChmBook b = book("manual-cp1251.chm");
    ChmSearchIndex i = index(b);
    var state = i.build(b, () -> false, s -> {});
    assertTrue(state.complete());
    assertEquals(2, state.indexed());
    assertEquals(0, state.failed());
    assertEquals(2, i.search("МОСКВА", new CancellationSignal()).size());
    assertEquals(1, i.search("ЁЖИК", new CancellationSignal()).size());
    assertTrue(
        i.search("ORCHID404", new CancellationSignal()).get(0).snippet().contains("ORCHID404"));
    assertTrue(i.search("absent", new CancellationSignal()).isEmpty());
  }

  @Test
  public void cancelledIndexKeepsCompletedPagesAndResumes() throws Exception {
    ChmBook b = book("manual-utf8.chm");
    ChmSearchIndex i = index(b);
    AtomicInteger checks = new AtomicInteger();
    var partial = i.build(b, () -> checks.incrementAndGet() > 2, s -> {});
    assertFalse(partial.complete());
    assertEquals(1, partial.indexed());
    assertEquals(1, i.search("Москва", new CancellationSignal()).size());
    var completed = i.build(b, () -> false, s -> {});
    assertTrue(completed.complete());
    assertEquals(2, completed.indexed());
  }

  @Test
  public void cachedIndexSurvivesReopenAndCanBeRebuilt() throws Exception {
    ChmBook b = book("manual-utf8.chm");
    ChmSearchIndex first = index(b);
    first.build(b, () -> false, s -> {});
    first.close();
    ChmSearchIndex second = index(b);
    assertTrue(second.state().complete());
    assertEquals(2, second.search("Москва", new CancellationSignal()).size());
    second.clearBook();
    assertFalse(second.state().complete());
    assertEquals(0, second.state().indexed());
    assertEquals(2, second.build(b, () -> false, s -> {}).indexed());
  }

  @Test
  public void changedBytesUseDifferentBookOriginAndSearchCache() throws Exception {
    ChmBook a = book("manual-utf8.chm"), b = book("manual-cp1251.chm");
    assertNotEquals(a.host, b.host);
    ChmSearchIndex one = index(a), two = index(b);
    one.build(a, () -> false, s -> {});
    assertEquals(2, one.state().indexed());
    assertEquals(0, two.state().indexed());
    assertTrue(two.search("Москва", new CancellationSignal()).isEmpty());
  }

  @Test
  public void searchCancellationAndPageLimitDoNotDamageReading() throws Exception {
    ChmBook b = book("manual-utf8.chm");
    ChmSearchIndex i = index(b);
    i.build(b, () -> false, s -> {});
    CancellationSignal cancel = new CancellationSignal();
    cancel.cancel();
    assertThrows(android.os.OperationCanceledException.class, () -> i.search("Москва", cancel));
    assertThrows(
        IOException.class,
        () -> i.put("large", "Large", String.join("", Collections.nCopies(300001, "a"))));
    assertTrue(b.plainText(b.home).contains("Русская книга"));
  }

  @Test
  public void failedChapterIsCountedWhileOtherResultsRemainAvailable() throws Exception {
    ChmBook b = book("manual-utf8.chm");
    b.chapters.add("/missing.htm");
    ChmSearchIndex i = index(b);
    var state = i.build(b, () -> false, s -> {});
    assertTrue(state.complete());
    assertEquals(1, state.failed());
    assertEquals(2, state.indexed());
    assertEquals(2, i.search("Москва", new CancellationSignal()).size());
  }

  @Test
  public void docRefPersistsChapterAnchorAndBothScrollPositions() {
    DocRef r = new DocRef("content://books/manual.chm");
    r.chmPath = "/chapter.htm";
    r.fragment = "part";
    r.y = 180;
    r.codeY = 42;
    DocRef copy = r.copy();
    assertEquals(r.chmPath, copy.chmPath);
    assertEquals(r.fragment, copy.fragment);
    assertEquals(180, copy.y, 0);
    assertEquals(42, copy.codeY, 0);
    assertEquals(r.id(), copy.id());
  }

  @Test
  public void chapterBookmarksDistinguishAnchorsAndSurviveDatabaseReopen() {
    LibraryStore store = new LibraryStore(context);
    DocRef r = new DocRef("content://books/manual.chm");
    r.chmPath = "/a.htm";
    r.fragment = "one";
    r.y = 50;
    store.places.add(r, "One", "", "text", false, 0, -1);
    r.fragment = "two";
    r.y = 130;
    store.places.add(r, "Two", "", "text", false, 0, -1);
    store.close();
    store = new LibraryStore(context);
    assertEquals(2, store.places.list(r).size());
    assertTrue(store.places.contains(r));
    assertEquals(130, store.places.list(r).get(1).ref().y, 0);
    store.places.remove(store.places.list(r).stream().filter(m -> m.title().equals("Two")).findFirst().orElseThrow().id());
    assertEquals(1, store.places.list(r).size());
    store.close();
  }

  @Test
  public void versionFiveUpgradeDeletesRemovedBookmarkStoresAndKeepsLibrary() {
    LibraryStore original = new LibraryStore(context);
    DocRef ref = new DocRef("content://books/a.pdf"); original.save(ref);
    var db = original.getWritableDatabase();
    db.execSQL("DROP TABLE reading_bookmarks");
    db.execSQL("CREATE TABLE bookmarks(uri TEXT PRIMARY KEY)");
    db.execSQL("CREATE TABLE pdf_bookmarks(uri TEXT,page INTEGER)");
    db.execSQL("CREATE TABLE chm_bookmarks(uri TEXT,path TEXT)");
    db.execSQL("INSERT INTO bookmarks VALUES(?)", new Object[]{ref.id()});
    db.execSQL("INSERT INTO pdf_bookmarks VALUES(?,3)", new Object[]{ref.id()});
    db.setVersion(5); original.close();
    LibraryStore next = new LibraryStore(context);
    assertNotNull(next.get(ref.id()));
    assertTrue(next.places.list(ref).isEmpty());
    try (var cursor = next.getReadableDatabase().rawQuery(
        "SELECT name FROM sqlite_master WHERE type='table' AND name IN ('bookmarks','pdf_bookmarks','chm_bookmarks')", null)) {
      assertEquals(0, cursor.getCount());
    }
    assertEquals(6, next.getReadableDatabase().getVersion()); next.close();
  }

  @Test
  public void englishLcidRussianBookHasCorrectTitleContentsAndSearch() throws Exception {
    ChmBook b = book("manual-cp1251-english.chm");
    assertEquals("Контрольная книга 404", b.title);
    assertEquals("Начало", b.contents.get(0).title());
    assertEquals("Москва", b.index.get(0).title());
    assertTrue(b.source(b.home).contains("Москва, ёжик"));
    ChmSearchIndex i = index(b);
    i.build(b, () -> false, state -> {});
    assertEquals(2, i.search("МОСКВА", new CancellationSignal()).size());
  }

  @Test
  public void htmlDeclarationProvidesEncodingForShortMetadataAndToc() throws Exception {
    ChmBook b = book("manual-cp1251-meta.chm");
    assertEquals("Manual", b.title);
    assertEquals("Начало", b.contents.get(0).title());
    assertEquals("Москва", b.index.get(0).title());
    assertTrue(b.source(b.home).contains("Москва"));
    assertFalse(b.renderedHtml(b.home).contains("charset=windows-1251"));
    assertTrue(b.renderedHtml(b.home).contains("charset=\"UTF-8\""));
  }

  @Test
  public void manualEncodingUsesSeparateSearchIdentity() throws Exception {
    ChmBook automatic = book("manual-cp1251.chm");
    ChmBook manual =
        new ChmBook(fixture("manual-cp1251.chm"), "Manual", fingerprint -> "windows-1251");
    books.add(manual);
    assertNotEquals(automatic.searchIdentity(), manual.searchIdentity());
    assertEquals("Контрольная книга 404", manual.title);
    ChmSearchIndex one = index(automatic), two = index(manual);
    one.build(automatic, () -> false, state -> {});
    assertEquals(0, two.state().indexed());
    two.build(manual, () -> false, state -> {});
    assertEquals(2, two.search("МОСКВА", new CancellationSignal()).size());
  }
}
