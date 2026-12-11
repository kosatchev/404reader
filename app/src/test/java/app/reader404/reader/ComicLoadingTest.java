package app.reader404.reader;

import static org.junit.Assert.*;

import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;
import app.reader404.library.LibraryStore;
import app.reader404.storage.DocRef;
import app.reader404.storage.StorageAccess;
import app.reader404.storage.TestFolderProvider;
import java.io.File;
import java.nio.file.Files;
import java.util.List;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Real DocumentsProvider -> DocumentLoader -> ComicArchive, preserving the document identity. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {26, 29})
public class ComicLoadingTest {
  private LibraryStore library;
  private DocumentLoader loader;
  private File folder;
  private Uri tree;

  @Before public void setup() throws Exception {
    Context context = RuntimeEnvironment.getApplication();
    library = new LibraryStore(context);
    folder = Files.createTempDirectory(context.getFilesDir().toPath(), "comic-loading-").toFile();
    tree = TestFolderProvider.install(context, folder);
    loader = new DocumentLoader(context, new StorageAccess(context), library,
        (source, password) -> { throw new AssertionError("A comic must not use the PDF factory"); });
  }

  @After public void close() {
    library.close();
    for (File file : folder.listFiles()) file.delete();
    folder.delete();
  }

  @Test public void safFolderAndExternalMimeRoutesKeepTheArchiveUriAndReleaseTheirOwnedCopy() throws Exception {
    for (String name : List.of("reader.cbz", "reader4.cbr", "reader5.cbr", "solid4.cbr", "solid5.cbr")) {
      File source = new File(folder, name);
      Files.copy(new File("../testdata/comics/" + name).toPath(), source.toPath());
      Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, "root/" + name);
      DocRef ref = new DocRef(uri.toString());
      ref.name = name; ref.mime = DocumentKind.mime(name); ref.tree = tree.toString(); ref.path = name;
      for (boolean external : new boolean[] {false, true}) {
        DocumentLoader.Prepared prepared = loader.prepare(ref, 1, null, external);
        File local = prepared.comic().source, pages = prepared.comic().directory;
        try {
          assertTrue(prepared.image()); assertFalse(prepared.archive());
          assertNull(prepared.pdf()); assertNotNull(prepared.comic());
          assertEquals(uri.toString(), prepared.ref().uri);
          assertEquals(ref.id(), prepared.ref().id());
          assertTrue(prepared.comic().owned);
          assertEquals(3, prepared.comic().pages.size());
          for (int page : new int[] {2, 0, 1})
            assertArrayEquals(Files.readAllBytes(new File("../testdata/comics/" + prepared.comic().pages.get(page).name()).toPath()),
                Files.readAllBytes(new File(prepared.comic().extract(page).getPath()).toPath()));
        } finally { prepared.discard(); prepared.discard(); }
        assertFalse(local.exists()); assertFalse(pages.exists()); assertTrue(source.exists());
      }
    }
  }
}
