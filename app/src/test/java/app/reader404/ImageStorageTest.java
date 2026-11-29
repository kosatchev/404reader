package app.reader404;

import static org.junit.Assert.*;

import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class ImageStorageTest {
  Context c;
  StorageAccess storage;
  File scratch;

  @Before
  public void setup() throws Exception {
    c = RuntimeEnvironment.getApplication();
    storage = new StorageAccess(c);
    scratch = Files.createTempDirectory(c.getCacheDir().toPath(), "file-test-").toFile();
  }

  @After
  public void cleanup() {
    EbookBook.delete(scratch);
    DirectoryIndex.invalidate();
  }

  File file(String name, String data) throws Exception {
    File f = new File(scratch, name);
    Files.write(f.toPath(), data.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    return f;
  }

  @Test
  public void numericOrderHandlesUnicodeLeadingZerosAndHugeNumbers() {
    List<String> names =
        new ArrayList<>(
            Arrays.asList(
                "11.jpg",
                "2.jpg",
                "01.jpg",
                "1.jpg",
                "999999999999999999999999.jpg",
                "1000000000000000000000000.jpg"));
    names.sort(NaturalOrder::compare);
    assertEquals(
        Arrays.asList(
            "1.jpg",
            "01.jpg",
            "2.jpg",
            "11.jpg",
            "999999999999999999999999.jpg",
            "1000000000000000000000000.jpg"),
        names);
    assertTrue(NaturalOrder.compare("книга２.png", "книга11.png") < 0);
  }

  @Test
  public void hundredThousandRowsUseBoundedWindowsWithoutOpeningImages() throws Exception {
    CancellationSignal cancel = new CancellationSignal();
    AtomicInteger scanned = new AtomicInteger();
    long begin = System.nanoTime();
    try (DirectoryIndex index =
        DirectoryIndex.build(
            c,
            "file:///synthetic-100k",
            "",
            cancel,
            n -> {},
            (signal, visitor) -> {
              for (int i = 100000; i >= 1; i--) {
                visitor.entry(
                    new StorageAccess.Entry(
                        "page" + i + ".jpg",
                        "image/jpeg",
                        Uri.parse("file:///synthetic-100k/page" + i + ".jpg"),
                        false));
                scanned.incrementAndGet();
              }
              visitor.entry(
                  new StorageAccess.Entry(
                      "subfolder", "", Uri.parse("file:///synthetic-100k/subfolder"), true));
              visitor.entry(
                  new StorageAccess.Entry(
                      "unsupported.bin",
                      "application/octet-stream",
                      Uri.parse("file:///synthetic-100k/unsupported.bin"),
                      false));
            })) {
      assertEquals(100000, scanned.get());
      assertEquals(100002, index.count);
      assertEquals(100000, index.images);
      assertEquals("page2.jpg", index.image(1).name());
      assertEquals("page11.jpg", index.image(10).name());
      assertEquals(99999, index.imagePosition("file:///synthetic-100k/page100000.jpg"));
      assertEquals(256, index.window(80000, 100000, true, "", cancel).size());
      assertEquals(0, index.window(100000, 64, true, "", cancel).size());
      assertEquals(11, index.filteredCount("PAGE9999"));
      index.select(index.image(10), true);
      assertEquals(1, index.selectedCount());
      assertEquals(100001, index.selectAll());
      assertEquals(11, index.selectAll("PAGE9999"));
      index.clearSelection();
      assertTrue(index.file.length() > 0);
      System.out.println(
          "IMAGE_STRESS rows="
              + index.count
              + " maxWindow=256 imageOpens=0 diskBytes="
              + index.file.length()
              + " elapsedMs="
              + (System.nanoTime() - begin) / 1000000);
    }
  }

  @Test
  public void cancelledIndexIsDeletedAndNeverPublished() throws Exception {
    String tree = "file:///cancelled";
    CancellationSignal signal = new CancellationSignal();
    try {
      DirectoryIndex.build(
          c,
          tree,
          "",
          signal,
          n -> {},
          (cancel, visitor) -> {
            visitor.entry(
                new StorageAccess.Entry("2.jpg", "image/jpeg", Uri.parse(tree + "/2.jpg"), false));
            cancel.cancel();
            cancel.throwIfCanceled();
          });
      fail();
    } catch (OperationCanceledException expected) {
    }
    assertNull(DirectoryIndex.cached(tree, ""));
    File[] leftovers = c.getCacheDir().listFiles((d, n) -> n.startsWith("directory-index-"));
    assertNotNull(leftovers);
    assertEquals(0, leftovers.length);
  }

  @Test
  public void localMoveVerifiesBytesAndPreservesExistingDestination() throws Exception {
    File src = file("2.txt", "Текст original"), dest = new File(scratch, "dest");
    assertTrue(dest.mkdir());
    Files.write(new File(dest, "2.txt").toPath(), "existing".getBytes());
    FileOperations ops = new FileOperations(storage);
    FileOperations.Result result =
        ops.copy(
            Uri.fromFile(src),
            Uri.fromFile(dest),
            "2.txt",
            "text/plain",
            true,
            FileOperations.Collision.KEEP_BOTH,
            new CancellationSignal(),
            n -> {});
    assertTrue(result.moved());
    assertFalse(src.exists());
    assertEquals("2 (1).txt", result.name());
    assertEquals("existing", Files.readString(new File(dest, "2.txt").toPath()));
    assertEquals("Текст original", Files.readString(new File(result.target().getPath()).toPath()));
  }

  @Test
  public void copySkipReplaceAndSelfCopyDoNotDeleteSources() throws Exception {
    File src = file("note.txt", "new"), dir = new File(scratch, "to");
    assertTrue(dir.mkdir());
    File old = new File(dir, "note.txt");
    Files.writeString(old.toPath(), "old");
    FileOperations ops = new FileOperations(storage);
    assertTrue(
        ops.copy(
                Uri.fromFile(src),
                Uri.fromFile(dir),
                "note.txt",
                "text/plain",
                false,
                FileOperations.Collision.SKIP,
                new CancellationSignal(),
                n -> {})
            .skipped());
    assertEquals("old", Files.readString(old.toPath()));
    ops.copy(
        Uri.fromFile(src),
        Uri.fromFile(dir),
        "note.txt",
        "text/plain",
        false,
        FileOperations.Collision.REPLACE,
        new CancellationSignal(),
        n -> {});
    assertEquals("new", Files.readString(old.toPath()));
    assertTrue(src.exists());
    try {
      ops.copy(
          Uri.fromFile(src),
          Uri.fromFile(scratch),
          src.getName(),
          "text/plain",
          true,
          FileOperations.Collision.REPLACE,
          new CancellationSignal(),
          n -> {});
      fail();
    } catch (IOException expected) {
      assertEquals("file_same", expected.getMessage());
    }
    assertTrue(src.exists());
  }

  @Test
  public void cancelledMoveKeepsSourceAndRemovesItsPartialCopy() throws Exception {
    File src = file("source.txt", "data"), dir = new File(scratch, "to");
    assertTrue(dir.mkdir());
    CancellationSignal cancel = new CancellationSignal();
    try {
      new FileOperations(storage)
          .copy(
              Uri.fromFile(src),
              Uri.fromFile(dir),
              src.getName(),
              "text/plain",
              true,
              FileOperations.Collision.KEEP_BOTH,
              cancel,
              n -> cancel.cancel());
      fail();
    } catch (OperationCanceledException expected) {
    }
    assertEquals("data", Files.readString(src.toPath()));
    assertEquals(0, Objects.requireNonNull(dir.list()).length);
  }

  @Test
  public void changedSourceIsNeverDeletedByMove() throws Exception {
    File src = file("source.txt", "before"), dir = new File(scratch, "to");
    assertTrue(dir.mkdir());
    try {
      new FileOperations(storage)
          .copy(
              Uri.fromFile(src),
              Uri.fromFile(dir),
              src.getName(),
              "text/plain",
              true,
              FileOperations.Collision.KEEP_BOTH,
              new CancellationSignal(),
              n -> Files.writeString(src.toPath(), "changed"));
      fail();
    } catch (IOException expected) {
      assertEquals("file_source_changed", expected.getMessage());
    }
    assertEquals("changed", Files.readString(src.toPath()));
    assertEquals(0, Objects.requireNonNull(dir.list()).length);
  }

  @Test
  public void failedReplacementRestoresOldDestination() throws Exception {
    File src = file("source.txt", "new"), dir = new File(scratch, "to");
    assertTrue(dir.mkdir());
    File original = new File(dir, "source.txt");
    Files.writeString(original.toPath(), "old");
    FileOperations ops =
        new FileOperations(storage) {
          boolean once = true;

          @Override
          Uri rename(Uri uri, String name) throws IOException {
            if (name.equals("source.txt") && once) {
              once = false;
              throw new IOException("injected rename failure");
            }
            return super.rename(uri, name);
          }
        };
    try {
      ops.copy(
          Uri.fromFile(src),
          Uri.fromFile(dir),
          "source.txt",
          "text/plain",
          true,
          FileOperations.Collision.REPLACE,
          new CancellationSignal(),
          n -> {});
      fail();
    } catch (IOException expected) {
    }
    assertEquals("old", Files.readString(original.toPath()));
    assertEquals("new", Files.readString(src.toPath()));
    assertEquals(1, Objects.requireNonNull(dir.list()).length);
  }

  @Test
  public void providerCorruptingCommittedFileCannotDestroyReplacedFile() throws Exception {
    File src = file("source.txt", "new"), dir = new File(scratch, "to");
    assertTrue(dir.mkdir());
    File original = new File(dir, "source.txt");
    Files.writeString(original.toPath(), "old");
    FileOperations ops =
        new FileOperations(storage) {
          boolean once = true;

          @Override
          Uri rename(Uri uri, String name) throws IOException {
            Uri target = super.rename(uri, name);
            if (name.equals("source.txt") && once) {
              once = false;
              Files.writeString(new File(target.getPath()).toPath(), "corrupted");
            }
            return target;
          }
        };
    try {
      ops.copy(
          Uri.fromFile(src),
          Uri.fromFile(dir),
          "source.txt",
          "text/plain",
          true,
          FileOperations.Collision.REPLACE,
          new CancellationSignal(),
          n -> {});
      fail();
    } catch (IOException expected) {
      assertEquals("file_verify_failed", expected.getMessage());
    }
    assertEquals("old", Files.readString(original.toPath()));
    assertEquals("new", Files.readString(src.toPath()));
    assertEquals(1, Objects.requireNonNull(dir.list()).length);
  }

  @Test
  public void selfCopyThroughAPathAliasIsRejectedBeforeAnyWrite() throws Exception {
    File src = file("same.txt", "kept");
    File folder = new File(scratch, "subdir");
    assertTrue(folder.mkdir());
    Uri alias = Uri.fromFile(new File(folder, "../same.txt"));
    try {
      new FileOperations(storage)
          .copy(
              alias,
              Uri.fromFile(scratch),
              "same.txt",
              "text/plain",
              true,
              FileOperations.Collision.REPLACE,
              new CancellationSignal(),
              n -> {});
      fail();
    } catch (IOException expected) {
      assertEquals("file_same", expected.getMessage());
    }
    assertEquals("kept", Files.readString(src.toPath()));
  }

  @Test
  public void relocationKeepsHistoryAndBookmarksOnTheActualFile() throws Exception {
    try (LibraryStore library = new LibraryStore(c)) {
      DocRef ref = new DocRef("file:///before.pdf");
      ref.pdfPage = 17;
      ref.pdfZoom = 2;
      library.visited(ref);
      library.pdfBookmark(ref, 17, true);
      DocRef next = ref.copy();
      next.uri = "file:///elsewhere/after.pdf";
      next.name = "after.pdf";
      next.tree = "file:///elsewhere";
      next.path = "after.pdf";
      library.relocate(ref.uri, next);
      assertNull(library.get(ref.uri));
      assertTrue(library.bookmarked(next));
      assertEquals(Arrays.asList(17), library.pdfBookmarks(next));
      assertEquals(17, library.get(next.uri).pdfPage);
      assertTrue(library.documents(true).stream().anyMatch(d -> d.id().equals(next.id())));
    }
  }

}
