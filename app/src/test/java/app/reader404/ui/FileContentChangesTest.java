package app.reader404.ui;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Looper;
import app.reader404.MainActivity;
import app.reader404.formats.ComicTest;
import app.reader404.library.DocumentSnapshot;
import app.reader404.storage.DirectoryIndex;
import app.reader404.storage.DocRef;
import app.reader404.storage.FileDestination;
import app.reader404.storage.FileOperations;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

/** Regression coverage: real file operations/Activity/repository; only the native PDF decoder is replaced. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, qualifiers = "en", shadows = ActivityTest.Workers.class)
public class FileContentChangesTest {
  @Rule public final ReaderUiRule readerUi = new ReaderUiRule();
  private org.robolectric.android.controller.ActivityController<MainActivity> controller;
  private MainActivity app;
  private File from, to;

  @Before public void start() {
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    app = controller.get();
    from = new File(app.getFilesDir(), "from"); to = new File(app.getFilesDir(), "to");
    assertTrue(from.mkdir()); assertTrue(to.mkdir());
    app.store.folder(Uri.fromFile(from).toString(), "From");
    app.store.folder(Uri.fromFile(to).toString(), "To");
  }
  @After public void stop() { controller.pause().stop().destroy(); }
  private void await(BooleanSupplier condition) throws Exception {
    long until = System.currentTimeMillis() + 12000;
    while (System.currentTimeMillis() < until) {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      if (condition.getAsBoolean()) return;
      Thread.sleep(5);
    }
    fail("File movement did not settle");
  }
  private File png(File parent, String name, int color) throws Exception {
    File file = new File(parent, name);
    Bitmap bitmap = Bitmap.createBitmap(24, 40, Bitmap.Config.ARGB_8888);
    bitmap.eraseColor(color);
    try (var stream = new FileOutputStream(file)) { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)); }
    finally { bitmap.recycle(); }
    return file;
  }
  private void transferSelection(File source, boolean move, FileOperations.Collision collision) throws Exception {
    var index = DirectoryIndex.build(app, app.storage, Uri.fromFile(source.getParentFile()).toString(), "",
        new CancellationSignal(), count -> {});
    var row = index.named(source.getName());
    assertNotNull(row); index.select(row, true);
    boolean accepted = app.getLibraryState().getFiles().transfer(app.storage, List.of(index), null,
        new FileDestination(Uri.fromFile(to).toString(), "", Uri.fromFile(to)), move, collision,
        Set.of(app.current.id()));
    assertTrue(accepted);
    await(() -> !app.getLibraryState().getFiles().getBusy()
        && app.getLibraryState().getFiles().getChanges().getValue().getCompleted() == 1);
    assertNull(app.getLibraryState().getFiles().getChanges().getValue().getFailure());
  }

  @Test public void movingTheOpenImageToAnotherFolderMustSwitchTheGalleryToThatFolder() throws Exception {
    File page = png(from, "2.png", Color.RED);
    png(to, "11.png", Color.BLUE);
    app.openUri(Uri.fromFile(page), "image/png");
    await(() -> app.ready && app.readerSession instanceof ImageReaderSession
        && ((ImageReaderSession) app.readerSession).index != null);
    var previous = (ImageReaderSession) app.readerSession;
    assertEquals(1, previous.count);
    app.showScreen("folders");
    transferSelection(page, true, FileOperations.Collision.KEEP_BOTH);
    await(() -> app.readerSession instanceof ImageReaderSession
        && ((ImageReaderSession) app.readerSession).index != null
        && !((ImageReaderSession) app.readerSession).relocating
        && (app.readerSession != previous || previous.imageRevision > 0));
    var current = (ImageReaderSession) app.readerSession;
    assertFalse(page.exists()); assertTrue(new File(to, "2.png").exists());
    assertEquals("The active gallery must follow the moved file", Uri.fromFile(to).toString(), current.tree);
    assertEquals(2, current.count);
    assertEquals(Uri.fromFile(new File(to, "2.png")).toString(), app.current.uri);
  }

  @Test public void replacingTheOpenPdfThroughCopyMustRefreshItsDisplayedContent() throws Exception {
    File original = new File(to, "guide.pdf"), replacement = new File(from, "guide.pdf");
    Files.writeString(original.toPath(), "%PDF-1.7 OLD edition");
    Files.writeString(replacement.toPath(), "%PDF-1.7 NEW edition");
    app.pdfFactory = (file, password) -> {
      var engine = new PdfReaderTest.FakePdf();
      engine.text.set(0, Files.readString(file.toPath()));
      return engine;
    };
    app.openUri(Uri.fromFile(original), "application/pdf");
    await(() -> app.ready && app.readerSession instanceof PdfReaderSession);
    assertTrue(((PdfReaderSession) app.readerSession).engine.text(0).contains("OLD"));
    app.showScreen("folders");
    var previous = (PdfReaderSession) app.readerSession;
    previous.canvas.resize(360, 640);
    previous.canvas.go(2, 0f);
    app.savePosition(); readerUi.libraryBarrier(app);
    assertEquals(2, app.current.pdfPage);
    transferSelection(replacement, false, FileOperations.Collision.REPLACE);
    await(() -> app.ready && app.readerSession instanceof PdfReaderSession && app.readerSession != previous);
    assertTrue(Files.readString(original.toPath()).contains("NEW"));
    assertEquals("folders", app.screen);
    app.showScreen("home");
    assertTrue(((PdfReaderSession) app.readerSession).engine.text(0).contains("NEW"));
    assertEquals(2, app.current.pdfPage);
    await(() -> ((PdfReaderTest.FakePdf) previous.engine).closed);
  }

  @Test public void renamingTheOpenPdfStillReloadsItsNewLocation() throws Exception {
    File file = new File(to, "before.pdf");
    Files.writeString(file.toPath(), "%PDF-1.7 Retained content");
    app.pdfFactory = (source, password) -> new PdfReaderTest.FakePdf();
    app.openUri(Uri.fromFile(file), "application/pdf");
    await(() -> app.ready && app.readerSession instanceof PdfReaderSession);
    var previous = (PdfReaderSession) app.readerSession;
    assertTrue(app.getLibraryState().getFiles().rename(app.storage,
        DocumentSnapshot.Companion.capture(app.current), "after.pdf"));
    await(() -> app.ready && app.readerSession instanceof PdfReaderSession && app.readerSession != previous);
    assertEquals(Uri.fromFile(new File(to, "after.pdf")).toString(), app.current.uri);
    assertFalse(file.exists());
    await(() -> ((PdfReaderTest.FakePdf) previous.engine).closed);
  }

  @Test public void movingTheOpenComicFromTheFolderListMustKeepItsCurrentPage() throws Exception {
    File file = new File(from, "reader.cbz");
    Files.copy(ComicTest.fixture(file.getName()).toPath(), file.toPath());
    app.openUri(Uri.fromFile(file), "application/vnd.comicbook+zip");
    await(() -> app.ready && app.readerSession instanceof ImageReaderSession
        && ((ImageReaderSession) app.readerSession).comic != null);
    var before = (ImageReaderSession) app.readerSession;
    assertEquals(3, before.count);
    before.canvas.resize(360, 640);
    before.go(2);
    before.focus(2);
    app.savePosition(); readerUi.libraryBarrier(app);
    assertEquals(2, app.current.pdfPage);
    app.showScreen("folders");
    transferSelection(file, true, FileOperations.Collision.KEEP_BOTH);
    await(() -> app.ready && app.readerSession instanceof ImageReaderSession
        && app.readerSession != before && ((ImageReaderSession) app.readerSession).comic != null);
    var current = (ImageReaderSession) app.readerSession;
    readerUi.libraryBarrier(app);
    assertFalse(file.exists()); assertTrue(new File(to, "reader.cbz").isFile());
    assertEquals("Moving the current comic must preserve its reading page", 2, app.current.pdfPage);
    assertEquals(2, current.canvas.currentPage());
    assertEquals(2, app.store.get(app.current.id()).pdfPage);
    assertEquals("folders", app.screen);
  }

  @Test public void anEmptyGalleryKeepsTheLastPositionWhenSavingAndStopping() throws Exception {
    File page = png(from, "only.png", Color.RED);
    app.openUri(Uri.fromFile(page), "image/png");
    await(() -> app.ready && app.readerSession instanceof ImageReaderSession
        && ((ImageReaderSession) app.readerSession).index != null
        && ((ImageReaderSession) app.readerSession).count == 1);
    var images = (ImageReaderSession) app.readerSession;
    images.canvas.zoom = 2f;
    app.savePosition();
    float previousZoom = app.current.pdfZoom;
    assertTrue(page.delete());
    app.storage.invalidate();
    DirectoryIndex.invalidate();
    images.refresh();
    await(() -> images.count == 0);
    images.canvas.zoom = 1f;
    app.savePosition();
    assertEquals(previousZoom, app.current.pdfZoom, 0f);
    controller.pause().stop();
    controller.start().resume();
    assertEquals(previousZoom, app.current.pdfZoom, 0f);
  }

  @Test public void movingWithinOneLibraryRootChangesTheGallerySubfolder() throws Exception {
    File page = png(from, "2.png", Color.RED);
    png(to, "11.png", Color.BLUE);
    String root = Uri.fromFile(app.getFilesDir()).toString();
    DocRef ref = new DocRef(Uri.fromFile(page).toString());
    ref.tree = root; ref.path = "from/2.png"; ref.name = page.getName(); ref.mime = "image/png";
    app.open(ref, true, true, false);
    await(() -> app.ready && app.readerSession instanceof ImageReaderSession
        && ((ImageReaderSession) app.readerSession).count == 1);
    var previous = (ImageReaderSession) app.readerSession;
    assertEquals("from", previous.path);
    app.showScreen("folders");
    app.savePosition();
    assertTrue(app.getLibraryState().getFiles().transfer(app.storage, List.of(),
        DocumentSnapshot.Companion.capture(app.current), new FileDestination(root, "to", Uri.fromFile(to)),
        true, FileOperations.Collision.KEEP_BOTH, Set.of(app.current.id())));
    await(() -> !app.getLibraryState().getFiles().getBusy() && app.ready
        && app.readerSession instanceof ImageReaderSession && app.readerSession != previous
        && ((ImageReaderSession) app.readerSession).count == 2);
    var current = (ImageReaderSession) app.readerSession;
    assertEquals(root, current.tree);
    assertEquals("to", current.path);
    assertEquals("to/2.png", app.current.path);
    assertEquals("folders", app.screen);
  }

  @Test public void replacingThePreviousPdfDoesNotCancelANewUserOpening() throws Exception {
    replacementWhileOpeningAnotherDocument(false, false);
  }

  @Test public void cancellingANewOpeningReloadsTheReplacedPreviousPdf() throws Exception {
    replacementWhileOpeningAnotherDocument(true, false);
  }

  @Test public void aFailedNewOpeningRestoresTheReplacedPreviousPdfWithoutRetryingTheFailure() throws Exception {
    replacementWhileOpeningAnotherDocument(false, true);
  }

  private void replacementWhileOpeningAnotherDocument(boolean cancelNew, boolean failNew) throws Exception {
    File original = new File(to, "guide.pdf"), replacement = new File(from, "guide.pdf");
    File another = new File(from, "another.pdf");
    Files.writeString(original.toPath(), "%PDF-1.7 OLD");
    Files.writeString(replacement.toPath(), "%PDF-1.7 NEW");
    Files.writeString(another.toPath(), "%PDF-1.7 ANOTHER");
    var entered = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    var pendingEngine = new PdfReaderTest.FakePdf();
    app.pdfFactory = (source, password) -> {
      String content = Files.readString(source.toPath());
      if (content.contains("ANOTHER")) {
        entered.countDown();
        while (true) try {
          if (release.await(10, java.util.concurrent.TimeUnit.SECONDS)) break;
        } catch (InterruptedException ignored) {}
        if (failNew) throw new java.io.IOException("pdf_invalid");
        pendingEngine.text.set(0, content);
        return pendingEngine;
      }
      var engine = new PdfReaderTest.FakePdf(); engine.text.set(0, content); return engine;
    };
    try {
      app.openUri(Uri.fromFile(original), "application/pdf");
      await(() -> app.ready && app.readerSession instanceof PdfReaderSession);
      var previous = app.readerSession;
      app.showScreen("folders");
      DocRef next = new DocRef(Uri.fromFile(another).toString()); next.mime = "application/pdf";
      app.open(next, true, true, true);
      await(() -> entered.getCount() == 0);
      transferSelection(replacement, false, FileOperations.Collision.REPLACE);
      assertSame(previous, app.readerSession);
      assertTrue(app.getLibraryState().getReading().getNeedsReload());
      if (cancelNew) {
        app.showScreen("home");
        app.getOnBackPressedDispatcher().onBackPressed();
        await(() -> app.ready && app.readerSession instanceof PdfReaderSession && app.readerSession != previous);
        assertEquals(Uri.fromFile(original).toString(), app.current.uri);
        assertTrue(((PdfReaderSession) app.readerSession).engine.text(0).contains("NEW"));
        release.countDown();
        await(() -> pendingEngine.closed);
      } else {
        release.countDown();
        await(() -> app.ready && app.readerSession instanceof PdfReaderSession && app.readerSession != previous);
        if (failNew) {
          assertEquals(Uri.fromFile(original).toString(), app.current.uri);
          assertTrue(((PdfReaderSession) app.readerSession).engine.text(0).contains("NEW"));
          assertNotNull(app.getPrompt());
        } else {
          assertEquals(Uri.fromFile(another).toString(), app.current.uri);
          assertSame(pendingEngine, ((PdfReaderSession) app.readerSession).engine);
          assertFalse(pendingEngine.closed);
        }
      }
    } finally { release.countDown(); }
  }
}
