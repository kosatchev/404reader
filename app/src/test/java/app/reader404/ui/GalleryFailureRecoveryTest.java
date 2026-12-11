package app.reader404.ui;

import static org.junit.Assert.*;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Looper;
import app.reader404.MainActivity;
import app.reader404.R;
import app.reader404.formats.ComicArchive;
import app.reader404.formats.rar.RarArchive;
import app.reader404.formats.rar.RarException;
import app.reader404.storage.DocRef;
import app.reader404.storage.StorageAccess;
import java.io.*;
import java.util.List;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=29, shadows=ActivityTest.Workers.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class GalleryFailureRecoveryTest {
  private final ActivityTest fixture = new ActivityTest();
  @Rule public final ReaderUiRule readerUi = fixture.readerUi;
  private MainActivity app;
  private ImageReaderSession session;
  private ComicArchive archive;
  private FailingStorage storage;
  private final ImageReaderSession.Want request = new ImageReaderSession.Want(0, new RectF(0,0,1,1), 120000, true);

  static class FailingStorage extends StorageAccess {
    int reads;
    boolean cancel, fail = true;
    CountDownLatch entered, release;
    FailingStorage(android.content.Context context) { super(context); }
    @Override public InputStream open(Uri uri) throws IOException {
      if (uri.getLastPathSegment().startsWith("page-")) {
        reads++;
        if (entered != null) {
          entered.countDown();
          try { if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Test timed out"); }
          catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IOException(error); }
        }
        if (fail) { fail = false; if (cancel) throw new CancellationException(); throw new IOException("Temporary image read failure"); }
      }
      return super.open(uri);
    }
  }
  @Before public void start() throws Exception {
    fixture.start(); app = fixture.a;
    storage = new FailingStorage(app); ReflectionHelpers.setField(app, "storage", storage);
    File source = new File(app.getFilesDir(), "recovery-solid5.cbr");
    java.nio.file.Files.copy(new File("../testdata/comics/solid5.cbr").toPath(), source.toPath(),
        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    DocRef ref = new DocRef(Uri.fromFile(source).toString()); ref.name = source.getName();
    ref.mime = "application/vnd.comicbook-rar"; app.current = ref;
    archive = ComicArchive.open(app, storage, Uri.fromFile(source));
    session = new ImageReaderSession(app, ref, archive); app.ready = true; session.foreground = true;
    session.wants = List.of(request);
  }
  @After public void stop() throws Exception {
    if (storage != null && storage.release != null) storage.release.countDown();
    if (session != null) { session.close(); session.decoder.awaitTermination(8,TimeUnit.SECONDS); }
    if (archive != null) archive.close();
    fixture.stop();
  }
  private void idle() throws Exception {
    session.decoder.submit(() -> {}).get(8,TimeUnit.SECONDS);
    Shadows.shadowOf(Looper.getMainLooper()).idle();
  }
  @Test public void returningToAFailedPageRetriesWithoutDecodingRepeatedlyWhileIdle() throws Exception {
    session.drain(); idle();
    assertNotNull(session.photo(0)); assertFalse(session.photo(0).error().isEmpty());
    int reads = storage.reads;
    session.drain(); idle();
    assertEquals("A visible error must not cause an idle retry loop", reads, storage.reads);
    session.wanted(List.of(), 0);
    assertNull(session.photo(0));
    session.wanted(List.of(request), 0); idle();
    assertEquals("", session.photo(0).error()); assertNotNull(session.poster(0));
  }
  @Test public void cancelledLoadDoesNotBecomeAnUnreadableImage() throws Exception {
    storage.cancel = true;
    session.drain(); idle();
    assertNull(session.photo(0));
    session.drain(); idle();
    assertEquals("", session.photo(0).error()); assertNotNull(session.poster(0));
  }
  @Test public void retiredBatchCannotPublishItsFailureOverANewerWindow() throws Exception {
    storage.entered = new CountDownLatch(1); storage.release = new CountDownLatch(1);
    session.drain(); assertTrue(storage.entered.await(5,TimeUnit.SECONDS));
    session.dataEpoch++;
    storage.release.countDown(); idle();
    assertNull(session.photo(0));
    session.drain(); idle();
    assertEquals("", session.photo(0).error()); assertNotNull(session.poster(0));
  }

  @Test public void unsupportedArchivePageRemainsAnArchiveFailureInTheViewer() throws Exception {
    storage.fail = false;
    archive.rar.close();
    archive.rar = new RarArchive(archive.source) {
      @Override public void extract(int index, OutputStream output) throws IOException {
        throw new RarException(RarException.Reason.UNSUPPORTED, "Unsupported page filter");
      }
    };
    session.drain(); idle();
    assertNotNull(session.photo(0));
    assertEquals("comic_unsupported", session.photo(0).error());
    assertEquals(Integer.valueOf(R.string.comic_invalid),
        ComicErrors.INSTANCE.message(session.photo(0).error()));
    assertNull(session.poster(0));
    assertEquals(0, archive.extractedPages);
  }
}
