package app.reader404.ui;

import static org.junit.Assert.*;

import android.net.Uri;
import android.os.Looper;
import app.reader404.MainActivity;
import app.reader404.R;
import app.reader404.library.DocumentSnapshot;
import app.reader404.library.WindowedTree;
import app.reader404.storage.DocRef;
import app.reader404.storage.FileDialog;
import app.reader404.storage.FileOperations;
import app.reader404.storage.FileWorkflow;
import app.reader404.storage.FolderRow;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

/** Successive dialogs and delayed provider callbacks use real workflow and repository owners. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, qualifiers = "en", shadows = ActivityTest.Workers.class)
public class FileDestinationLifecycleTest {
  @Rule public final ReaderUiRule readerUi = new ReaderUiRule();
  private org.robolectric.android.controller.ActivityController<MainActivity> controller;
  private MainActivity app;
  private FileWorkflow workflow;
  private DocumentSnapshot source;
  private File target;
  private final ArrayList<CountDownLatch> releases = new ArrayList<>();

  @Before public void start() throws Exception {
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    app = controller.get();
    workflow = app.getLibraryState().getFileWorkflow();
    File file = new File(app.getFilesDir(), "moon.txt");
    Files.writeString(file.toPath(), "The Moon orbits Earth relative to the stars in about 27.3 days.\n");
    DocRef ref = new DocRef(Uri.fromFile(file).toString());
    ref.name = file.getName(); ref.mime = "text/plain";
    source = DocumentSnapshot.Companion.capture(ref);
    target = new File(app.getFilesDir(), "Astronomy");
    assertTrue(target.mkdir());
    app.store.folder(Uri.fromFile(target).toString(), "Astronomy");
  }

  @After public void stop() { releases.forEach(CountDownLatch::countDown); controller.pause().stop().destroy(); }

  private void await(BooleanSupplier condition) throws Exception {
    long until = System.currentTimeMillis() + 10000;
    while (System.currentTimeMillis() < until) {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      if (condition.getAsBoolean()) return;
      Thread.sleep(5);
    }
    fail("Destination workflow did not settle");
  }

  private WindowedTree<FolderRow> showChooser() {
    workflow.menu(source);
    workflow.action("copy", Collections.emptySet());
    workflow.collision(FileOperations.Collision.KEEP_BOTH);
    assertTrue(workflow.getChanges().getValue() instanceof FileDialog.Destination);
    return workflow.destinationTree(app.storage);
  }

  private void firstOpen(WindowedTree<FolderRow> tree) throws Exception {
    await(() -> !tree.getRows().getChanges().getValue().getLoading()
        && tree.getRows().getChanges().getValue().row(0) != null);
    assertEquals(1, tree.getRows().getChanges().getValue().getCount());
    assertEquals("Astronomy", tree.getRows().getChanges().getValue().row(0).getValue().getTitle());
  }

  @Test public void choosingAFolderAgainAfterCancellingMustStillShowTheAddedFolders() throws Exception {
    var first = showChooser();
    firstOpen(first);
    workflow.dismiss();
    readerUi.idle();
    var second = showChooser();
    await(() -> !second.getRows().getChanges().getValue().getLoading());
    System.out.println("DESTINATION_AFTER_CANCEL count=" + second.getRows().getChanges().getValue().getCount()
        + " sameTree=" + (first == second));
    assertEquals("The second folder chooser must remain usable", 1,
        second.getRows().getChanges().getValue().getCount());
  }

  @Test public void choosingAFolderAfterASuccessfulCopyMustWorkAndRetryMustRecoverItsRows() throws Exception {
    var first = showChooser();
    firstOpen(first);
    workflow.selectDestination(first.getRows().getChanges().getValue().row(0));
    workflow.choose(app.storage);
    await(() -> !app.getLibraryState().getFiles().getBusy()
        && app.getLibraryState().getFiles().getChanges().getValue().getCompleted() == 1);
    assertTrue(new File(target, "moon.txt").isFile());
    assertNull(app.getLibraryState().getFiles().getChanges().getValue().getFailure());
    var second = showChooser();
    workflow.retry();
    var retried = workflow.destinationTree(app.storage);
    await(() -> !retried.getRows().getChanges().getValue().getLoading());
    System.out.println("DESTINATION_AFTER_COPY count=" + second.getRows().getChanges().getValue().getCount()
        + " afterRetry=" + retried.getRows().getChanges().getValue().getCount());
    assertEquals("Retry must show available folders after another copy", 1,
        retried.getRows().getChanges().getValue().getCount());
  }

  private final class PendingResolution implements AutoCloseable {
    final CountDownLatch release = new CountDownLatch(1);
    final app.reader404.library.TreeRow<FolderRow> local;
    final kotlinx.coroutines.Job operation;

    PendingResolution(boolean fail) throws Exception {
      releases.add(release);
      String remote = "content://audit.provider/tree/root-" + System.nanoTime();
      var started = new CountDownLatch(1);
      var scans = new AtomicInteger();
      app.storage = new app.reader404.storage.StorageAccess(app) {
        @Override public void stream(String tree, String path, android.os.CancellationSignal cancel,
            Visitor visitor) throws java.io.IOException {
          if (scans.incrementAndGet() > 1) {
            started.countDown();
            try {
              if (!release.await(10, TimeUnit.SECONDS)) throw new java.io.IOException("Probe provider timed out");
            } catch (InterruptedException error) { throw new java.io.IOException(error); }
            if (fail) throw new java.io.IOException("SAF provider became unavailable");
          }
          visitor.entry(new Entry("Subdir", android.provider.DocumentsContract.Document.MIME_TYPE_DIR,
              android.provider.DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree), "child"), true));
        }
      };
      app.store.folder(remote, "Remote");
      var tree = showChooser();
      await(() -> !tree.getRows().getChanges().getValue().getLoading()
          && tree.getRows().getChanges().getValue().row(1) != null);
      local = tree.getRows().getChanges().getValue().row(0);
      assertEquals("Astronomy", local.getValue().getTitle());
      var row = tree.getRows().getChanges().getValue().row(1);
      assertEquals("Remote", row.getValue().getTitle());
      workflow.expandDestination(row);
      await(() -> !tree.getRows().getChanges().getValue().getLoading()
          && tree.getRows().getChanges().getValue().row(2) != null);
      var child = tree.getRows().getChanges().getValue().row(2);
      assertEquals("Subdir", child.getValue().getTitle());
      workflow.selectDestination(child);
      kotlinx.coroutines.CoroutineScope scope = org.robolectric.util.ReflectionHelpers.getField(workflow, "lifetime");
      var previous = Collections.newSetFromMap(new java.util.IdentityHashMap<kotlinx.coroutines.Job, Boolean>());
      var before = scope.getCoroutineContext().get(kotlinx.coroutines.Job.Key).getChildren().iterator();
      while (before.hasNext()) previous.add(before.next());
      workflow.choose(app.storage);
      await(() -> started.getCount() == 0);
      var jobs = scope.getCoroutineContext().get(kotlinx.coroutines.Job.Key).getChildren().iterator();
      var active = new ArrayList<kotlinx.coroutines.Job>();
      while (jobs.hasNext()) { var job = jobs.next(); if (!previous.contains(job) && job.isActive()) active.add(job); }
      assertEquals(1, active.size());
      operation = active.get(0);
    }

    void finish() throws Exception {
      release.countDown();
      await(operation::isCompleted);
    }
    @Override public void close() { release.countDown(); }
  }

  @Test public void aLateSafResolutionFailureMustNotReplaceANewerFileDialog() throws Exception {
    try (var pending = new PendingResolution(true)) {
      workflow.dismiss();
      workflow.menu(source);
      FileDialog newer = workflow.getChanges().getValue();
      assertTrue(newer instanceof FileDialog.DocumentMenu);
      pending.finish();
      assertSame(newer, workflow.getChanges().getValue());
    }
  }

  @Test public void aLateSafFailureCannotReopenACancelledDialog() throws Exception {
    try (var pending = new PendingResolution(true)) {
      workflow.dismiss();
      pending.finish();
      assertNull(workflow.getChanges().getValue());
    }
  }

  @Test public void changingDestinationAlsoRetiresThePreviousResolutionError() throws Exception {
    try (var pending = new PendingResolution(true)) {
      workflow.selectDestination(pending.local);
      FileDialog current = workflow.getChanges().getValue();
      assertTrue(current instanceof FileDialog.Destination);
      assertEquals(Uri.fromFile(target).toString(), ((FileDialog.Destination) current).getLocation().getTree());
      pending.finish();
      assertSame(current, workflow.getChanges().getValue());
    }
  }

  @Test public void anErrorFromTheCurrentResolutionIsStillReported() throws Exception {
    try (var pending = new PendingResolution(true)) {
      pending.finish();
      assertTrue(workflow.getChanges().getValue() instanceof FileDialog.Error);
      assertEquals(R.string.file_operation_failed,
          ((FileDialog.Error) workflow.getChanges().getValue()).getMessage());
      assertFalse(app.getLibraryState().getFiles().getBusy());
    }
  }

  @Test public void aLateSuccessfulResolutionCannotStartACancelledFileTransfer() throws Exception {
    try (var pending = new PendingResolution(false)) {
      workflow.dismiss();
      workflow.menu(source);
      FileDialog current = workflow.getChanges().getValue();
      pending.finish();
      assertSame(current, workflow.getChanges().getValue());
      assertEquals(0L, app.getLibraryState().getFiles().getChanges().getValue().getId());
      assertTrue(new File(app.getFilesDir(), "moon.txt").isFile());
    }
  }

  @Test public void closingTheWorkflowCannotPublishAnErrorFromItsOldResolver() throws Exception {
    try (var pending = new PendingResolution(true)) {
      workflow.close();
      pending.finish();
      assertNull(workflow.getChanges().getValue());
    }
  }
}
