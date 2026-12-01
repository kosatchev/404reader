package app.reader404.library;

import app.reader404.BookmarkController;
import app.reader404.CodeLayout;
import app.reader404.LibraryStore;
import app.reader404.formats.CodeRenderer;
import app.reader404.storage.DocRef;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class BookmarkTest {
  public LibraryStore store;

  @Before
  public void setup() {
    var context = RuntimeEnvironment.getApplication();
    context.deleteDatabase("library.db");
    store = new LibraryStore(context);
  }

  @After
  public void close() {
    store.close();
  }

  public DocRef book(String name) {
    DocRef ref = new DocRef("content://books/" + name);
    ref.name = name;
    ref.title = name;
    ref.chmPath = "/chapter-1.html";
    return ref;
  }

  public ReadingBookmark mark(DocRef ref, String name, int sequence) {
    return store.places.add(ref, name, ref.chmPath, "text", false, 0, sequence);
  }

  @Test
  public void twoPlacesInOneChapterPersistIndependentlyOfReadingProgress() {
    DocRef ref = book("reader.epub");
    ref.bookAnchor = "3";
    ref.y = 120;
    ref.bookProgress = .1f;
    store.save(ref);
    ReadingBookmark first = mark(ref, "First", 0);
    ref.bookAnchor = "17";
    ref.y = 1400;
    ref.bookProgress = .8f;
    ReadingBookmark second = mark(ref, "Second", 0);
    ref.y = 2000;
    ref.bookAnchor = "22";
    store.save(ref);
    assertEquals(2, store.places.count(ref));
    store.close();
    store = new LibraryStore(RuntimeEnvironment.getApplication());
    var places = store.places.list(ref);
    assertEquals(first.id(), places.get(0).id());
    assertEquals("3", places.get(0).ref().bookAnchor);
    assertEquals(120, places.get(0).ref().y, 0);
    assertEquals(second.id(), places.get(1).id());
    assertEquals("17", places.get(1).ref().bookAnchor);
    assertEquals("22", store.get(ref.id()).bookAnchor);
  }

  @Test
  public void pageAndTextMarksUseOneStoreAndEmptyGroupsDisappear() {
    DocRef epub = book("reader.epub"), pdf = book("reader.pdf");
    pdf.mime = "application/pdf";
    ReadingBookmark text = mark(epub, "Text", 0);
    ReadingBookmark page = store.places.addPage(pdf, 7);
    assertEquals(2, store.documents(false).size());
    assertEquals(7, store.places.list(pdf).get(0).ref().pdfPage);
    store.places.remove(text.id());
    assertEquals(List.of(pdf.id()), store.documents(false).stream().map(DocRef::id).toList());
    store.places.remove(page.id());
    assertTrue(store.documents(false).isEmpty());
    assertNotNull(store.get(epub.id()));
  }

  @Test
  public void renamingAndDeletingOneMarkDoNotTouchTheOtherPlaces() {
    DocRef ref = book("reader.fb2");
    ref.y = 100;
    var first = mark(ref, "First", 0);
    ref.y = 600;
    var second = mark(ref, "Second", 0);
    store.places.rename(first.id(), "A useful paragraph");
    assertEquals("A useful paragraph", store.places.list(ref).get(0).title());
    store.places.remove(first.id());
    assertEquals(second.id(), store.places.list(ref).get(0).id());
  }

  @Test
  public void resettingProgressRetainsTheIndependentSavedPlaces() {
    DocRef ref = book("reader.rtf");
    ref.bookAnchor = "4";
    ref.bookProgress = .7f;
    store.save(ref);
    var mark = mark(ref, "Here", 0);
    store.clearProgress(ref.id());
    assertEquals("", store.get(ref.id()).bookAnchor);
    assertEquals("4", store.places.list(ref).get(0).ref().bookAnchor);
    assertEquals(mark.id(), store.places.list(ref).get(0).id());
  }

  @Test
  public void movedDocumentKeepsBookmarkPositionWithItsNewIdentity() {
    DocRef ref = book("old.epub");
    ref.bookAnchor = "12";
    ref.y = 300;
    store.save(ref);
    mark(ref, "Paragraph", 0);
    DocRef destination = book("new.epub");
    destination.path = "books/new.epub";
    store.relocate(ref.id(), destination);
    assertTrue(store.places.list(ref).isEmpty());
    ReadingBookmark moved = store.places.list(destination).get(0);
    assertEquals(destination.id(), moved.ref().id());
    assertEquals(destination.path, moved.ref().path);
    assertEquals("12", moved.ref().bookAnchor);
    assertEquals(300, moved.ref().y, 0);
  }

  @Test
  public void sourceLinesRemainDistinctAndSortNumerically() {
    DocRef ref = book("reader.json");
    store.places.add(ref, "Line 11", "", "code", true, 11, 0);
    store.places.add(ref, "Line 2", "", "code", true, 2, 0);
    assertEquals(
        List.of(2, 11), store.places.list(ref).stream().map(ReadingBookmark::line).toList());
    assertEquals(2, store.places.count(ref));
  }

  @Test
  public void readingOrderUsesChapterSequenceAndParagraphNumbers() {
    DocRef ref = book("reader.epub");
    ref.chmPath = "/chapter-z.html";
    ref.bookAnchor = "11";
    mark(ref, "Middle", 0);
    ref.chmPath = "/chapter-a.html";
    ref.bookAnchor = "1";
    mark(ref, "Last", 1);
    ref.chmPath = "/chapter-z.html";
    ref.bookAnchor = "2";
    mark(ref, "First", 0);
    assertEquals(
        List.of("First", "Middle", "Last"),
        store.places.list(ref).stream().map(ReadingBookmark::title).toList());
  }

  @Test
  public void exportRealCodeAndCaptureScriptsForBrowserChecks() throws Exception {
    java.nio.file.Path out = java.nio.file.Path.of("../.cache/bookmark-browser");
    java.nio.file.Files.createDirectories(out);
    StringBuilder source = new StringBuilder();
    for (int line = 1; line <= 150; line++)
      source
          .append("line_")
          .append(line)
          .append(" = ")
          .append("word ".repeat(40))
          .append((char) 10);
    java.nio.file.Files.writeString(
        out.resolve("code.html"), CodeRenderer.render(source.toString(), false));
    java.nio.file.Files.writeString(
        out.resolve("capture.js"), BookmarkController.CAPTURE.replace("READER_SOURCE", "true"));
    java.nio.file.Files.writeString(out.resolve("wrap.js"), CodeLayout.TOGGLE);
    java.nio.file.Files.writeString(out.resolve("line40.js"), BookmarkController.lineScript(40));
  }
}
