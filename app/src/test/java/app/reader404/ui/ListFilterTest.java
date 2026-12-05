package app.reader404.ui;

import app.reader404.MainActivity;
import app.reader404.formats.EbookBook;
import app.reader404.library.ReadingBookmark;
import app.reader404.storage.DirectoryIndex;
import app.reader404.storage.DirectorySource;
import app.reader404.storage.DocRef;
import app.reader404.storage.FolderRow;
import app.reader404.storage.StorageAccess;

import static org.junit.Assert.*;

import android.app.*;
import android.content.DialogInterface;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, shadows = ActivityTest.Workers.class)
public class ListFilterTest {
  @org.junit.Rule public final ReaderUiRule readerUi = new ReaderUiRule();

  public org.robolectric.android.controller.ActivityController<MainActivity> lifecycle;
  public MainActivity app;
  public File scratch;

  @Before
  public void setup() throws Exception {
    lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
    app = lifecycle.get();
    scratch = Files.createTempDirectory(app.getCacheDir().toPath(), "list-filter-").toFile();
  }

  @After
  public void close() {

    lifecycle.pause().stop().destroy();
    DirectoryIndex.invalidate();
    EbookBook.delete(scratch);
  }

  public void await(java.util.function.BooleanSupplier done) throws Exception {
    long end = System.currentTimeMillis() + 8000;
    while (System.currentTimeMillis() < end) {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      readerUi.idle();
      if (done.getAsBoolean()) return;
      Thread.sleep(10);
    }
    fail("Timed out");
  }

  public DocRef doc(String name, String title, String author) throws Exception {
    File file = new File(scratch, name);
    Files.writeString(file.toPath(), "<html><title>" + title + "</title><p>Reading</p></html>");
    DocRef ref = new DocRef(Uri.fromFile(file).toString());
    ref.name = name;
    ref.title = title;
    ref.author = author;
    ref.mime = "text/html";
    return ref;
  }

  public void mark(DocRef ref, String title, String detail) {
    app.store.places.add(ref, title, detail, "text", false, 0, 0);
  }

  public void search(String query) throws Exception {
    if (!app.listFilter.active()) app.listFilter.open();
    app.listFilter.change(query);
    if (app.screen.equals("history")) historyCount();
    if (app.screen.equals("bookmarks")) bookmarkCount();
    if (app.screen.equals("folders")) folderCount();
  }

  public int folderCount() throws Exception {
    await(
        () ->
            !LibraryTreeTestAccess.folders(app).getLoading()
                && LibraryTreeTestAccess.folders(app).getQuery().equals(app.listFilter.needle()));
    return LibraryTreeTestAccess.folders(app).getCount();
  }

  public int historyCount() throws Exception {
    await(
        () ->
            !app.historyList.getData().getLoading()
                && app.historyList.getData().getQuery().equals(app.listFilter.needle()));
    return app.historyList.getData().getCount();
  }

  public int bookmarkCount() throws Exception {
    await(() -> !LibraryTreeTestAccess.bookmarks(app).getLoading()
        && LibraryTreeTestAccess.bookmarks(app).getQuery().equals(app.listFilter.needle()));
    return LibraryTreeTestAccess.bookmarks(app).getCount();
  }

  @Test
  public void historyMatchesTitlesAuthorsAndNamesAndTreatsWildcardsLiterally() throws Exception {
    DocRef first = doc("kepler.html", "Орбиты", "Кеплер");
    DocRef second = doc("plan.html", "100%_готово", "Другой автор");
    app.store.visited(first);
    app.store.visited(second);
    app.showScreen("history");
    search("КЕПЛЕР");
    assertEquals(1, historyCount());
    assertEquals(first.id(), app.historyList.getData().row(0).getId());
    search("PLAN.HTML");
    assertEquals(second.id(), app.historyList.getData().row(0).getId());
    search("%_");
    assertEquals(1, historyCount());
    search("nothing");
    assertEquals(0, historyCount());
    assertEquals("nothing", app.historyList.getData().getQuery());
    app.listFilter.action();
    assertFalse(app.listFilter.active());
    assertEquals(2, historyCount());
  }

  @Test
  public void deletingAFilteredHistoryRowDeletesTheMatchedDocumentOnly() throws Exception {
    DocRef first = doc("first.html", "Первый", "");
    DocRef second = doc("second.html", "Второй", "");
    app.store.visited(first);
    app.store.visited(second);
    app.showScreen("history");
    search("Первый");
    app.historyList.remove(app.historyList.getData().row(0));
    ReaderTestDialogs.positive(app);
    await(
        () -> app.historyList.getData().getCount() == 0 && !app.historyList.getData().getLoading());
    assertEquals(List.of(second.id()), app.store.documents(true).stream().map(DocRef::id).toList());
    assertNotNull(app.store.get(first.id()));
    assertEquals("Первый", app.listFilter.query());
    assertEquals(0, historyCount());
  }

  @Test
  public void bookmarkFilteringIsScopedToBooksOrTheirOwnSavedPlaces() throws Exception {
    DocRef orbit = doc("orbits.html", "Орбиты", "Кеплер");
    orbit.chmPath = "/chapter.html";
    orbit.bookAnchor = "1";
    mark(orbit, "Скорость планеты", "Страница 3");
    orbit.bookAnchor = "2";
    orbit.y = 300;
    mark(orbit, "Период обращения", "Страница 11");
    DocRef curves = doc("curves.html", "Кривые", "Математик");
    mark(curves, "Скрытая формула", "Страница 2");
    app.showScreen("bookmarks");
    search("Скрытая формула");
    assertEquals(0, bookmarkCount());
    search("КЕПЛЕР");
    assertEquals(1, bookmarkCount());
    assertTrue(LibraryTreeTestAccess.expandBook(app, 0));
    assertTrue(app.listFilter.active());
    assertEquals("КЕПЛЕР", app.listFilter.query());
    app.listFilter.change(""); // One filter applies to the complete expanded tree.
    assertEquals(4, bookmarkCount());
    search("ОБРАЩЕНИЯ");
    assertEquals(2, bookmarkCount()); // The matching place retains its book as an ancestor.
    ReadingBookmark visible = LibraryTreeTestAccess.place(app, 1).restore();
    assertEquals("2", visible.ref().bookAnchor);
    app.getOnBackPressedDispatcher().onBackPressed();
    assertFalse(app.listFilter.active());
    assertEquals(4, bookmarkCount());
    assertTrue(LibraryTreeTestAccess.toggleBook(app, orbit.id()));
    assertTrue(LibraryTreeTestAccess.expandedBooks(app).isEmpty());
    assertEquals(2, bookmarkCount());
  }

  @Test
  public void folderHeaderFiltersTheSameIndexWithoutOpeningFilesOrSearchingChildren()
      throws Exception {
    File child = new File(scratch, "sub");
    assertTrue(child.mkdir());
    Files.writeString(new File(child, "deep-only.txt").toPath(), "not part of the current list");
    Files.writeString(new File(scratch, "index.html").toPath(), "page");
    Files.writeString(new File(scratch, "Ёлка.txt").toPath(), "text");
    AtomicInteger scans = new AtomicInteger(), opens = new AtomicInteger();
    app.storage =
        new StorageAccess(app) {
          @Override
          public void stream(String tree, String path, CancellationSignal cancel, Visitor visitor)
              throws IOException {
            scans.incrementAndGet();
            super.stream(tree, path, cancel, visitor);
          }

          @Override
          public InputStream open(Uri uri) throws IOException {
            opens.incrementAndGet();
            return super.open(uri);
          }
        };
    app.store.folder(Uri.fromFile(scratch).toString(), "Scratch");
    app.showScreen("folders");
    folderCount();
    app.folderLibrary.open(LibraryTreeTestAccess.folders(app).row(0));
    await(() -> LibraryTreeTestAccess.folders(app).getCount() == 4 && !LibraryTreeTestAccess.folders(app).getLoading());
    int total = folderCount();
    DirectorySource source = app.folderLibrary.getDirectory();
    search("INDEX");
    await(() -> LibraryTreeTestAccess.folders(app).row(0) != null);
    assertEquals(2, folderCount());
    assertEquals("index.html", LibraryTreeTestAccess.folders(app).row(1).getValue().getTitle());
    search("deep-only");
    assertEquals(1, folderCount()); // Keep the expanded ancestor, without searching its children.
    assertEquals("Scratch", LibraryTreeTestAccess.folders(app).row(0).getValue().getTitle());
    search("INDEX");
    search("missing");
    search("ЁЛКА");
    await(() -> LibraryTreeTestAccess.folders(app).row(0) != null);
    assertEquals(2, folderCount());
    assertEquals("Ёлка.txt", LibraryTreeTestAccess.folders(app).row(1).getValue().getTitle());
    assertSame(source, app.folderLibrary.getDirectory());
    assertEquals(1, scans.get());
    assertEquals(0, opens.get());
    app.getOnBackPressedDispatcher().onBackPressed();
    assertEquals(total, folderCount());
    assertEquals(Uri.fromFile(scratch).toString(), app.folderTree);
    assertFalse(app.listFilter.active());
  }

  @Test
  public void filtersStayWithTheirOwnListAndRestoreFromSavedState() throws Exception {
    app.store.folder(Uri.fromFile(scratch).toString(), "Книги");
    app.showScreen("folders");
    search("книги");
    app.showScreen("history");
    assertFalse(app.listFilter.active());
    search("пушкин");
    app.showScreen("folders");
    assertTrue(app.listFilter.active());
    assertEquals("книги", app.listFilter.query());
    Bundle state = new Bundle();
    app.listFilter.save(state);
    ListFilter restored = new ListFilter(app);
    restored.restore(state);
    assertEquals("книги", restored.query());
    assertTrue(restored.active());
    app.showScreen("history");
    assertEquals("пушкин", app.listFilter.query());
    app.getOnBackPressedDispatcher().onBackPressed();
    assertEquals("history", app.screen);
    assertFalse(app.listFilter.active());
    app.getOnBackPressedDispatcher().onBackPressed();
    assertEquals("history", app.screen);
    assertTrue(app.isFinishing());
  }

  @Test
  public void addedFoldersAreFilteredWithoutChangingTheStorageRoots() throws Exception {
    File books = new File(scratch, "books"), work = new File(scratch, "work");
    assertTrue(books.mkdir());
    assertTrue(work.mkdir());
    app.store.folder(Uri.fromFile(books).toString(), "Книги");
    app.store.folder(Uri.fromFile(work).toString(), "Работа");
    app.showScreen("folders");
    search("РАБОТА");
    assertEquals(1, folderCount());
    await(() -> LibraryTreeTestAccess.folders(app).row(0) != null);
    FolderRow selected = LibraryTreeTestAccess.folders(app).row(0).getValue();
    assertEquals("Работа", selected.getTitle());
    assertEquals(2, app.store.folders().size());
    app.folderLibrary.open(LibraryTreeTestAccess.folders(app).row(0));
    assertEquals(Uri.fromFile(work).toString(), app.folderTree);
    assertTrue(app.listFilter.active());
    folderCount();
    app.folderLibrary.open(LibraryTreeTestAccess.folders(app).row(0));
    assertEquals("", app.folderTree);
    assertEquals("РАБОТА", app.listFilter.query());
  }

  @Test
  public void openingAFilteredHistoryResultUsesItsRealDocumentIdentity() throws Exception {
    DocRef first = doc("first.html", "Выбранная книга", "");
    DocRef second = doc("second.html", "Другая книга", "");
    app.store.visited(first);
    app.store.visited(second);
    app.showScreen("history");
    search("Выбранная");
    app.historyList.open(app.historyList.getData().row(0));
    await(() -> app.current != null && app.current.id().equals(first.id()));
    assertEquals("home", app.screen);
    assertEquals("history", app.returnScreen);
    assertEquals("Выбранная", app.listFilter.needle("history"));
  }
}
