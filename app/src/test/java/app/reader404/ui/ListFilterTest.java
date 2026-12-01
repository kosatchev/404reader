package app.reader404.ui;

import app.reader404.Glyph;
import app.reader404.ListFilter;
import app.reader404.MainActivity;
import app.reader404.R;
import app.reader404.formats.EbookBook;
import app.reader404.library.ReadingBookmark;
import app.reader404.storage.DirectoryIndex;
import app.reader404.storage.DocRef;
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
    AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
    if (dialog != null) dialog.dismiss();
    lifecycle.pause().stop().destroy();
    DirectoryIndex.invalidate();
    EbookBook.delete(scratch);
  }

  public void await(java.util.function.BooleanSupplier done) throws Exception {
    long end = System.currentTimeMillis() + 8000;
    while (System.currentTimeMillis() < end) {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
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

  public void search(String query) {
    if (!app.listFilter.active()) app.header.findViewWithTag("list-filter-action").performClick();
    app.listFilter.input.setText(query);
  }

  @Test
  public void searchIconIsBesideMenuAndReplacesOnlyTheTitle() {
    for (String screen : List.of("folders", "bookmarks", "history")) {
      app.showScreen(screen);
      View search = app.header.getChildAt(app.header.getChildCount() - 2);
      assertEquals("list-filter-action", search.getTag());
      assertEquals("search", ((Glyph) search).kind);
      search.performClick();
      assertTrue(app.listFilter.active());
      assertSame(app.header, app.listFilter.input.getParent());
      assertFalse(app.header == app.title.getParent());
      assertEquals("close", ((Glyph) app.header.getChildAt(app.header.getChildCount() - 2)).kind);
      app.listFilter.close();
    }
    app.showScreen("home");
    assertNull(app.header.findViewWithTag("list-filter-action"));
  }

  @Test
  public void typingDoesNotRebuildTheHeaderAndExternalRefreshKeepsTheCaret() throws Exception {
    app.store.visited(doc("first.html", "Первая книга", "Автор"));
    app.showScreen("history");
    search("книга");
    EditText field = app.listFilter.input;
    field.setSelection(2);
    field.requestFocus();
    app.updateHeader();
    assertSame(field, app.listFilter.input);
    assertEquals("книга", field.getText().toString());
    assertEquals(2, field.getSelectionStart());
    assertTrue(field.hasFocus());
    int epoch = app.loadEpoch;
    field.setText("АВТОР");
    assertSame(field, app.listFilter.input);
    assertEquals(epoch, app.loadEpoch);
    assertEquals(1, app.historyList.list.getAdapter().getCount());
  }

  @Test
  public void historyMatchesTitlesAuthorsAndNamesAndTreatsWildcardsLiterally() throws Exception {
    DocRef first = doc("kepler.html", "Орбиты", "Кеплер");
    DocRef second = doc("plan.html", "100%_готово", "Другой автор");
    app.store.visited(first);
    app.store.visited(second);
    app.showScreen("history");
    search("КЕПЛЕР");
    assertEquals(1, app.historyList.list.getAdapter().getCount());
    assertEquals(first.id(), ((DocRef) app.historyList.list.getAdapter().getItem(0)).id());
    search("PLAN.HTML");
    assertEquals(second.id(), ((DocRef) app.historyList.list.getAdapter().getItem(0)).id());
    search("%_");
    assertEquals(1, app.historyList.list.getAdapter().getCount());
    search("nothing");
    assertEquals(0, app.historyList.list.getAdapter().getCount());
    assertEquals(app.s(R.string.no_list_results), app.historyList.empty.getText().toString());
    app.header.findViewWithTag("list-filter-action").performClick();
    assertTrue(app.listFilter.active());
    assertEquals(2, app.historyList.list.getAdapter().getCount());
    app.header.findViewWithTag("list-filter-action").performClick();
    assertFalse(app.listFilter.active());
  }

  @Test
  public void deletingAFilteredHistoryRowDeletesTheMatchedDocumentOnly() throws Exception {
    DocRef first = doc("first.html", "Первый", "");
    DocRef second = doc("second.html", "Второй", "");
    app.store.visited(first);
    app.store.visited(second);
    app.showScreen("history");
    search("Первый");
    LinearLayout row =
        (LinearLayout) app.historyList.list.getAdapter().getView(0, null, app.historyList.list);
    row.getChildAt(row.getChildCount() - 1).performClick();
    ShadowAlertDialog.getLatestAlertDialog()
        .getButton(DialogInterface.BUTTON_POSITIVE)
        .performClick();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertEquals(List.of(second.id()), app.store.documents(true).stream().map(DocRef::id).toList());
    assertNotNull(app.store.get(first.id()));
    assertEquals("Первый", app.listFilter.query());
    assertEquals(0, app.historyList.list.getAdapter().getCount());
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
    assertEquals(0, app.bookmarkLibrary.list.getAdapter().getCount());
    search("КЕПЛЕР");
    assertEquals(1, app.bookmarkLibrary.list.getAdapter().getCount());
    app.bookmarkLibrary.list.performItemClick(null, 0, 0);
    assertFalse(app.listFilter.active());
    assertEquals("", app.listFilter.query());
    assertEquals(2, app.bookmarkLibrary.list.getAdapter().getCount());
    search("ОБРАЩЕНИЯ");
    assertEquals(1, app.bookmarkLibrary.list.getAdapter().getCount());
    ReadingBookmark visible = (ReadingBookmark) app.bookmarkLibrary.list.getAdapter().getItem(0);
    assertEquals("2", visible.ref().bookAnchor);
    app.onBackPressed();
    assertEquals(orbit.id(), app.bookmarkLibrary.document);
    assertFalse(app.listFilter.active());
    assertEquals(2, app.bookmarkLibrary.list.getAdapter().getCount());
    app.onBackPressed();
    assertEquals("", app.bookmarkLibrary.document);
    assertEquals("КЕПЛЕР", app.listFilter.query());
    assertEquals(1, app.bookmarkLibrary.list.getAdapter().getCount());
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
    app.folderTree = Uri.fromFile(scratch).toString();
    app.folderPath = "";
    app.showScreen("folders");
    await(() -> app.directoryAdapter != null);
    DirectoryIndex index = app.directoryAdapter.index;
    int total = index.count;
    search("INDEX");
    await(
        () ->
            app.directoryAdapter.getCount() == 1
                && app.directoryAdapter.cached(0) != null
                && app.directoryAdapter.cached(0).name().equals("index.html"));
    search("deep-only");
    await(() -> app.directoryAdapter.getCount() == 0);
    search("INDEX");
    search("missing");
    search("ЁЛКА");
    await(
        () ->
            app.directoryAdapter.getCount() == 1
                && app.directoryAdapter.cached(0) != null
                && app.directoryAdapter.cached(0).name().equals("Ёлка.txt"));
    assertSame(index, app.directoryAdapter.index);
    assertEquals(1, scans.get());
    assertEquals(0, opens.get());
    app.onBackPressed();
    await(() -> app.directoryAdapter.getCount() == total);
    assertEquals(Uri.fromFile(scratch).toString(), app.folderTree);
    assertFalse(app.listFilter.active());
    assertNull(app.folderView.findViewWithTag("list-filter-input"));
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
    assertEquals("книги", app.listFilter.input.getText().toString());
    Bundle state = new Bundle();
    app.listFilter.save(state);
    ListFilter restored = new ListFilter(app);
    restored.restore(state);
    assertEquals("книги", restored.query());
    assertTrue(restored.active());
    app.showScreen("history");
    assertEquals("пушкин", app.listFilter.query());
    app.onBackPressed();
    assertEquals("history", app.screen);
    assertFalse(app.listFilter.active());
    app.onBackPressed();
    assertEquals("home", app.screen);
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
    LinearLayout rows = (LinearLayout) app.folderRootScroll.getChildAt(0);
    int visible = 0;
    View selected = null;
    for (int i = 0; i < rows.getChildCount(); i++) {
      View row = rows.getChildAt(i);
      if (row instanceof LinearLayout && row.getVisibility() == View.VISIBLE) {
        visible++;
        selected = row;
      }
    }
    assertEquals(1, visible);
    assertNotNull(selected);
    assertEquals(2, app.store.folders().size());
    selected.performClick();
    assertEquals(Uri.fromFile(work).toString(), app.folderTree);
    assertFalse(app.listFilter.active());
    await(() -> app.directoryAdapter != null);
    app.onBackPressed();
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
    app.historyList.list.performItemClick(null, 0, 0);
    await(() -> app.current != null && app.current.id().equals(first.id()));
    assertEquals("home", app.screen);
    assertEquals("history", app.returnScreen);
    assertEquals("Выбранная", app.listFilter.needle("history"));
  }
}
