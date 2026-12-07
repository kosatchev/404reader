package app.reader404.storage;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.ProviderInfo;
import android.database.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class FileNameTest {
  private static final String AUTHORITY = "reader404.test.file-names";
  private Context context;
  private File scratch, destination;
  private Uri parent;
  private FileOperations operations;
  private Provider provider;

  public static class Provider extends DocumentsProvider {
    File root;
    List<String> names;
    int queries, rows, closedCursors;
    int cancelAt = -1, failAt = -1;
    CancellationSignal cancel;
    private static final String[] COLUMNS = {
      DocumentsContract.Document.COLUMN_DOCUMENT_ID,
      DocumentsContract.Document.COLUMN_DISPLAY_NAME,
      DocumentsContract.Document.COLUMN_MIME_TYPE
    };
    @Override public boolean onCreate() { return true; }
    private File file(String id) { return id.equals("root") ? root : new File(root, id.substring(5)); }
    private void add(MatrixCursor cursor, String name) {
      MatrixCursor.RowBuilder row = cursor.newRow();
      for (String column : cursor.getColumnNames()) {
        switch (column) {
          case DocumentsContract.Document.COLUMN_DOCUMENT_ID: row.add("root/" + name); break;
          case DocumentsContract.Document.COLUMN_DISPLAY_NAME: row.add(name); break;
          case DocumentsContract.Document.COLUMN_MIME_TYPE: row.add("application/pdf"); break;
          default: row.add(null);
        }
      }
    }
    @Override public Cursor queryRoots(String[] projection) { return new MatrixCursor(projection == null ? COLUMNS : projection); }
    @Override public Cursor queryDocument(String id, String[] projection) {
      MatrixCursor data = new MatrixCursor(projection == null ? COLUMNS : projection);
      add(data, file(id).getName());
      return data;
    }
    @Override public Cursor queryChildDocuments(String id, String[] projection, String order) {
      queries++;
      MatrixCursor data = new MatrixCursor(projection == null ? COLUMNS : projection);
      for (String name : names != null ? names : Arrays.asList(Objects.requireNonNull(file(id).list()))) add(data, name);
      return new CursorWrapper(data) {
        @Override public boolean moveToNext() {
          boolean valid = super.moveToNext();
          if (valid) {
            rows++;
            if (rows == cancelAt) cancel.cancel();
            if (rows == failAt) throw new IllegalStateException("injected folder read failure");
          }
          return valid;
        }
        @Override public void close() { closedCursors++; super.close(); }
      };
    }
    @Override public String createDocument(String parent, String mime, String name) throws FileNotFoundException {
      try {
        if (!new File(file(parent), name).createNewFile()) throw new IOException("exists");
        return parent + "/" + name;
      } catch (IOException failure) { throw new FileNotFoundException(failure.toString()); }
    }
    @Override public boolean isChildDocument(String parent, String document) {
      return document.startsWith(parent + "/");
    }
    @Override public String renameDocument(String id, String name) throws FileNotFoundException {
      try {
        File target = new File(file(id).getParentFile(), name);
        Files.move(file(id).toPath(), target.toPath());
        return "root/" + name;
      } catch (IOException failure) { throw new FileNotFoundException(failure.toString()); }
    }
    @Override public void deleteDocument(String id) throws FileNotFoundException {
      if (!file(id).delete()) throw new FileNotFoundException(id);
    }
    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal) throws FileNotFoundException {
      if (signal != null) signal.throwIfCanceled();
      return ParcelFileDescriptor.open(file(id), ParcelFileDescriptor.parseMode(mode));
    }
  }

  @Before public void setup() throws Exception {
    context = RuntimeEnvironment.getApplication();
    scratch = Files.createTempDirectory(context.getCacheDir().toPath(), "name-test-").toFile();
    destination = new File(scratch, "destination");
    assertTrue(destination.mkdir());
    provider = new Provider(); provider.root = destination;
    ProviderInfo info = new ProviderInfo(); info.authority = AUTHORITY;
    info.exported = true; info.grantUriPermissions = true;
    info.readPermission = info.writePermission = "android.permission.MANAGE_DOCUMENTS";
    provider.attachInfo(context, info);
    // Robolectric's resolver calls the pre-O query overload directly; Android converts it
    // to the Bundle overload before entering a DocumentsProvider. Keep that real routing.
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
    bridge.attachInfo(context, info);
    ShadowContentResolver.registerProviderInternal(AUTHORITY, bridge);
    Uri tree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root");
    parent = DocumentsContract.buildDocumentUriUsingTree(tree, "root");
    operations = new FileOperations(new StorageAccess(context));
  }
  @After public void cleanup() {
    app.reader404.formats.EbookBook.delete(scratch);
    assertNoNameIndex();
  }
  private void assertNoNameIndex() {
    String[] files = context.getCacheDir().list((dir, name) -> name.startsWith("file-names-"));
    assertNotNull(files); assertEquals(Arrays.toString(files), 0, files.length);
  }
  private String choose(String base, List<String> names) throws Exception {
    provider.names = names;
    return operations.unique(parent, base, new CancellationSignal());
  }
  private List<String> occupied(int count) {
    List<String> result = new ArrayList<>(); result.add("report.pdf");
    for (int i = 1; i < count; i++) result.add("report (" + i + ").pdf");
    return result;
  }

  @Test public void denseConflictsUseOneProviderScanEvenInALargeFolder() throws Exception {
    for (int count : new int[]{500, 20000}) {
      provider.queries = provider.rows = provider.closedCursors = 0;
      List<String> names = occupied(count); Collections.reverse(names);
      assertEquals("report (" + count + ").pdf", choose("report.pdf", names));
      assertEquals(1, provider.queries); assertEquals(count, provider.rows); assertEquals(1, provider.closedCursors);
      assertNoNameIndex();
      System.out.println("FILE_NAME_SCAN={\"files\":"+count+",\"queries\":"+provider.queries+",\"rowsRead\":"+provider.rows+"}");
    }
  }
  @Test public void firstGapIsChosenRegardlessOfProviderOrderAndDuplicates() throws Exception {
    assertEquals("report (2).pdf", choose("report.pdf", Arrays.asList("report (3).pdf", "report.pdf", "report (1).pdf", "report (3).pdf")));
  }
  @Test public void unusedOriginalNameIsRetained() throws Exception {
    assertEquals("report.pdf", choose("report.pdf", Arrays.asList("report (1).pdf", "report (2).pdf")));
  }
  @Test public void sparseHugeAndNonCanonicalSuffixesDoNotHideTheFirstFreeNumber() throws Exception {
    assertEquals("report (2).pdf", choose("report.pdf", Arrays.asList("report.pdf", "report (1).pdf",
        "report (01).pdf", "report (+2).pdf", "report (٢).pdf", "report (0).pdf", "report (-2).pdf",
        "report ().pdf", "report (2).PDF", "report (999999999999999999999).pdf", "report (9223372036854775807).pdf")));
  }
  @Test public void unicodeDotfilesAndLastExtensionKeepTheirPreviousNaming() throws Exception {
    for (String[] pair : new String[][]{
        {"Заметки (7).txt", "Заметки (7) (1).txt"}, {".config", ".config (1)"},
        {"archive.tar.gz", "archive.tar (1).gz"}, {"report", "report (1)"}}) {
      assertEquals(pair[1], choose(pair[0], List.of(pair[0])));
    }
  }
  @Test public void cancellationDuringTheProviderScanClosesItsCursorAndRemovesTheIndex() {
    provider.names = occupied(500); provider.cancelAt = 25; provider.cancel = new CancellationSignal();
    assertThrows(OperationCanceledException.class, () -> operations.unique(parent, "report.pdf", provider.cancel));
    assertEquals(25, provider.rows); assertEquals(1, provider.closedCursors); assertNoNameIndex();
  }
  @Test public void providerFailureClosesTheCursorAndRemovesTheIndex() {
    provider.names = occupied(500); provider.failAt = 25;
    assertThrows(IllegalStateException.class, () -> operations.unique(parent, "report.pdf", new CancellationSignal()));
    assertEquals(1, provider.closedCursors); assertNoNameIndex();
  }
  @Test public void cancellationBeforeTheScanDoesNotQueryOrCreateAnIndex() {
    CancellationSignal cancel = new CancellationSignal(); cancel.cancel();
    assertThrows(OperationCanceledException.class, () -> operations.unique(parent, "report.pdf", cancel));
    assertEquals(0, provider.queries); assertNoNameIndex();
  }
  @Test public void localNamesUseDirectChecksAndKeepTheFirstGap() throws Exception {
    Files.writeString(new File(destination, "report.pdf").toPath(), "old");
    Files.writeString(new File(destination, "report (2).pdf").toPath(), "another");
    assertEquals("report (1).pdf", operations.unique(Uri.fromFile(destination), "report.pdf", new CancellationSignal()));
    assertEquals(0, provider.queries); assertNoNameIndex();
  }
  @Test public void safCopyAndMoveKeepBothFilesAndVerifyTheirBytes() throws Exception {
    for (boolean move : new boolean[]{false, true}) {
      File source = new File(scratch, "report.pdf"); Files.writeString(source.toPath(), "new bytes");
      Files.writeString(new File(destination, "report.pdf").toPath(), "original");
      FileOperations.Result result = operations.copy(Uri.fromFile(source), parent, source.getName(), "application/pdf", move,
          FileOperations.Collision.KEEP_BOTH, new CancellationSignal(), bytes -> {});
      assertEquals(move, result.moved()); assertEquals(!move, source.exists());
      assertEquals("new bytes", Files.readString(new File(destination, result.name()).toPath()));
      assertEquals("original", Files.readString(new File(destination, "report.pdf").toPath()));
      assertNoNameIndex();
    }
    assertEquals("new bytes", Files.readString(new File(destination, "report (1).pdf").toPath()));
    assertEquals("new bytes", Files.readString(new File(destination, "report (2).pdf").toPath()));
  }
  @Test public void aNewConflictBeforeCommitNeverOverwritesTheOtherFileOrDeletesTheSource() throws Exception {
    File source = new File(scratch, "report.pdf"); Files.writeString(source.toPath(), "new bytes");
    Files.writeString(new File(destination, "report.pdf").toPath(), "original");
    File conflict = new File(destination, "report (1).pdf");
    FileNameConflict failure = assertThrows(FileNameConflict.class, () -> operations.copy(Uri.fromFile(source), parent,
        source.getName(), "application/pdf", true, FileOperations.Collision.KEEP_BOTH, new CancellationSignal(),
        bytes -> { if (!conflict.exists()) Files.writeString(conflict.toPath(), "arrived during copy"); }));
    assertEquals("report (1).pdf", failure.getFileName());
    assertEquals("new bytes", Files.readString(source.toPath()));
    assertEquals("original", Files.readString(new File(destination, "report.pdf").toPath()));
    assertEquals("arrived during copy", Files.readString(conflict.toPath()));
    assertEquals(2, Objects.requireNonNull(destination.list()).length); assertNoNameIndex();
  }
  @Test public void cancelledSafMoveKeepsTheSourceAndExistingDestination() throws Exception {
    File source = new File(scratch, "report.pdf"); Files.writeString(source.toPath(), "new bytes");
    Files.writeString(new File(destination, "report.pdf").toPath(), "original");
    CancellationSignal cancel = new CancellationSignal();
    assertThrows(OperationCanceledException.class, () -> operations.copy(Uri.fromFile(source), parent,
        source.getName(), "application/pdf", true, FileOperations.Collision.KEEP_BOTH, cancel, bytes -> cancel.cancel()));
    assertEquals("new bytes", Files.readString(source.toPath()));
    assertEquals("original", Files.readString(new File(destination, "report.pdf").toPath()));
    assertEquals(1, Objects.requireNonNull(destination.list()).length); assertNoNameIndex();
  }
  @Test public void startupCleanupRemovesAnIndexLeftByAStoppedProcess() throws Exception {
    File cache = new File(scratch, "old-cache"); assertTrue(cache.mkdir());
    for (String name : List.of("file-names-old.db", "file-names-old.db-journal", "keep.txt"))
      Files.writeString(new File(cache, name).toPath(), "old cache");
    ReflectionHelpers.callInstanceMethod(CacheMaintenance.INSTANCE, "clean", ReflectionHelpers.ClassParameter.from(File.class, cache));
    assertArrayEquals(new String[]{"keep.txt"}, cache.list());
  }
}
