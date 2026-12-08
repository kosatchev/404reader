package app.reader404.ui;

import static org.junit.Assert.*;

import android.content.pm.ProviderInfo;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.os.Bundle;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;
import app.reader404.MainActivity;
import app.reader404.library.DocumentSnapshot;
import app.reader404.storage.DirectoryIndex;
import app.reader404.storage.DocRef;
import app.reader404.storage.FileTasks;
import java.io.*;
import java.nio.file.Files;
import java.util.function.BooleanSupplier;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

/** Real file commands must preserve reading data for both stable and changed document IDs. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, qualifiers = "en", shadows = ActivityTest.Workers.class)
public class FileRenameStateTest {
  @Rule public final ReaderUiRule readerUi = new ReaderUiRule();
  private org.robolectric.android.controller.ActivityController<MainActivity> controller;
  private MainActivity app;

  @Before public void start() {
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    app = controller.get();
  }
  @After public void stop() throws Exception {
    app.closeReader();
    app.getLibraryState().clearReading();
    controller.pause().stop().destroy();
  }
  private void await(BooleanSupplier done) throws Exception {
    long until = System.currentTimeMillis() + 12000;
    while (System.currentTimeMillis() < until) {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      if (done.getAsBoolean()) return;
      Thread.sleep(5);
    }
    fail("Rename did not settle");
  }
  private DocRef seed(Uri uri, String name) {
    DocRef ref = new DocRef(uri.toString()); ref.name = name; ref.mime = "application/pdf";
    ref.title = "An annotated reading copy"; ref.pdfPage = 2; ref.pdfOffset = .4f;
    ref.pdfZoom = 2f; ref.pageZoomMode = "width2"; ref.pdfX = .25f;
    ref.pageHalf = 1; ref.progressUpdatedAt = 123456;
    ref.author = "Author"; ref.cover = "cover.png";
    app.store.visited(ref);
    app.store.places.addPage(ref, ref.pdfPage);
    return ref;
  }
  private DocRef selected(File file) throws Exception {
    try (var index = DirectoryIndex.build(app, app.storage, Uri.fromFile(file.getParentFile()).toString(), "",
        new CancellationSignal(), count -> {})) {
      return FileTasks.Companion.rowRef(index, index.named(file.getName()));
    }
  }
  private void rename(DocRef ref, String name) throws Exception {
    assertTrue(app.getLibraryState().getFiles().rename(app.storage, DocumentSnapshot.Companion.capture(ref), name));
    await(() -> !app.getLibraryState().getFiles().getBusy());
    assertNull(app.getLibraryState().getFiles().getChanges().getValue().getFailure());
    readerUi.libraryBarrier(app);
  }

  @Test public void savingTheUnchangedFileNameFromFoldersMustKeepItsReadingProgress() throws Exception {
    File file = new File(app.getFilesDir(), "reading.pdf"); Files.writeString(file.toPath(), "%PDF-1.7 fixture");
    DocRef saved = seed(Uri.fromFile(file), file.getName());
    DocRef minimal = selected(file);
    assertEquals(2, app.store.get(saved.id()).pdfPage);
    assertEquals(0, minimal.pdfPage);
    assertNull(app.current);
    rename(minimal, file.getName());
    DocRef after = app.store.get(saved.id());
    assertEquals("An unchanged name must not reset a closed book", 2, after.pdfPage);
    assertReadingData(saved, after);
  }

  @Test public void changingALocalFileNameNormallyKeepsItsReadingProgress() throws Exception {
    File file = new File(app.getFilesDir(), "before.pdf"); Files.writeString(file.toPath(), "%PDF-1.7 fixture");
    DocRef saved = seed(Uri.fromFile(file), file.getName());
    rename(selected(file), "after.pdf");
    DocRef after = app.store.get(Uri.fromFile(new File(app.getFilesDir(), "after.pdf")).toString());
    assertNotNull(after); assertReadingData(saved, after);
    assertFalse(file.exists());
  }

  private void assertReadingData(DocRef before, DocRef after) {
    assertEquals(before.pdfPage, after.pdfPage);
    assertEquals(before.pdfZoom, after.pdfZoom, 0f);
    assertEquals(before.pdfOffset, after.pdfOffset, 0f);
    assertEquals(before.pdfX, after.pdfX, 0f);
    assertEquals(before.pageHalf, after.pageHalf);
    assertEquals(before.pageZoomMode, after.pageZoomMode);
    assertEquals(before.progressUpdatedAt, after.progressUpdatedAt);
    assertEquals(before.title, after.title);
    assertEquals(before.author, after.author);
    assertEquals(before.cover, after.cover);
    assertEquals(before.mime, after.mime);
    assertEquals(1, app.store.documents(true).size());
    assertEquals(after.id(), app.store.documents(true).get(0).id());
    assertEquals(java.util.List.of(2), app.store.places.pages(after));
  }

  private static final String AUTHORITY = "reader404.test.stable-document-id";
  public static class StableProvider extends DocumentsProvider {
    public File root, document;
    private static final String[] COLUMNS = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_FLAGS};
    @Override public boolean onCreate() { return true; }
    private Cursor row(String id, String[] projection) {
      MatrixCursor data = new MatrixCursor(projection == null ? COLUMNS : projection);
      var row = data.newRow();
      for (String column : data.getColumnNames()) {
        switch (column) {
          case DocumentsContract.Document.COLUMN_DOCUMENT_ID: row.add(id); break;
          case DocumentsContract.Document.COLUMN_DISPLAY_NAME: row.add(id.equals("root") ? root.getName() : document.getName()); break;
          case DocumentsContract.Document.COLUMN_MIME_TYPE: row.add(id.equals("root") ? DocumentsContract.Document.MIME_TYPE_DIR : "application/pdf"); break;
          case DocumentsContract.Document.COLUMN_FLAGS: row.add(DocumentsContract.Document.FLAG_SUPPORTS_WRITE | DocumentsContract.Document.FLAG_SUPPORTS_RENAME); break;
          default: row.add(null);
        }
      }
      return data;
    }
    @Override public Cursor queryRoots(String[] projection) { return new MatrixCursor(projection == null ? COLUMNS : projection); }
    @Override public Cursor queryDocument(String id, String[] projection) { return row(id, projection); }
    @Override public Cursor queryChildDocuments(String id, String[] projection, String order) { return row("book", projection); }
    @Override public String renameDocument(String id, String name) throws FileNotFoundException {
      try {
        File next = new File(root, name); Files.move(document.toPath(), next.toPath()); document = next;
        return id;
      } catch (IOException error) { throw new FileNotFoundException(error.toString()); }
    }
    @Override public boolean isChildDocument(String parent, String document) { return parent.equals("root") && document.equals("book"); }
    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal cancel) throws FileNotFoundException {
      return ParcelFileDescriptor.open(document, ParcelFileDescriptor.parseMode(mode));
    }
  }

  @Test public void renamingAStableSafDocumentFromFoldersMustKeepItsReadingProgress() throws Exception {
    var provider = new StableProvider(); provider.root = new File(app.getFilesDir(), "saf"); assertTrue(provider.root.mkdir());
    provider.document = new File(provider.root, "before.pdf"); Files.writeString(provider.document.toPath(), "%PDF-1.7 fixture");
    ProviderInfo info = new ProviderInfo(); info.authority = AUTHORITY; info.exported = true; info.grantUriPermissions = true;
    info.readPermission = info.writePermission = "android.permission.MANAGE_DOCUMENTS";
    provider.attachInfo(app, info);
    // Match the Bundle query routing used by Android DocumentsProvider, as existing SAF tests do.
    ContentProvider bridge = new ContentProvider() {
      @Override public boolean onCreate() { return true; }
      @Override public Cursor query(Uri uri, String[] columns, String selection, String[] args, String order) {
        return provider.query(uri, columns, (Bundle) null, null);
      }
      @Override public String getType(Uri uri) { return provider.getType(uri); }
      @Override public Bundle call(String method, String arg, Bundle extras) { return provider.call(method, arg, extras); }
      @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException { return provider.openFile(uri, mode); }
      @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
      @Override public int update(Uri uri, ContentValues values, String where, String[] args) { throw new UnsupportedOperationException(); }
      @Override public int delete(Uri uri, String where, String[] args) { throw new UnsupportedOperationException(); }
    };
    bridge.attachInfo(app, info);
    org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(AUTHORITY, bridge);
    Uri tree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root");
    Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, "book");
    DocRef saved = seed(uri, "before.pdf"); saved.tree = tree.toString(); saved.path = saved.name; app.store.save(saved);
    DocRef minimal;
    try (var index = DirectoryIndex.build(app, app.storage, tree.toString(), "", new CancellationSignal(), count -> {})) {
      minimal = FileTasks.Companion.rowRef(index, index.named("before.pdf"));
    }
    rename(minimal, "after.pdf");
    DocRef after = app.store.get(saved.id());
    assertTrue(new File(provider.root, "after.pdf").isFile()); assertEquals(saved.id(), after.id());
    assertEquals("after.pdf", after.name);
    assertEquals("A stable provider document ID must not reset the book on rename", 2, after.pdfPage);
    assertEquals("after.pdf", after.path);
    assertReadingData(saved, after);
  }

}
