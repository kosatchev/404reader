package app.reader404.formats;

import app.reader404.reader.DocumentKind;
import app.reader404.storage.StorageAccess;

import static org.junit.Assert.*;

import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class ComicTest {
  public Context context;
  public StorageAccess storage;
  public final List<ComicArchive> opened = new ArrayList<>();

  @Before
  public void setup() {
    context = RuntimeEnvironment.getApplication();
    storage = new StorageAccess(context);
  }

  @After
  public void close() {
    Thread.interrupted();
    for (var a : opened) a.close();
  }

  public static File fixture(String name) {
    return new File("../testdata/comics/" + name);
  }

  public ComicArchive open(String name) throws Exception {
    ComicArchive a = ComicArchive.open(context, storage, Uri.fromFile(fixture(name)));
    opened.add(a);
    return a;
  }

  @Test
  public void zipRar4Rar5AndBothSolidFormatsIndexWithoutExtractingImages() throws Exception {
    for (String name :
        List.of("reader.cbz", "reader4.cbr", "reader5.cbr", "solid4.cbr", "solid5.cbr")) {
      ComicArchive a = open(name);
      assertEquals(name, 3, a.pages.size());
      assertEquals(0, a.extractedPages);
      assertEquals(0, a.directory.listFiles().length);
      assertEquals("pages/1.png", a.pages.get(0).name());
      assertEquals("pages/2.png", a.pages.get(1).name());
      assertEquals("pages/11.png", a.pages.get(2).name());
    }
  }

  @Test
  public void randomAccessAndBacktrackingMatchOriginalBytesIncludingSolidStreams()
      throws Exception {
    for (String name :
        List.of("reader.cbz", "reader4.cbr", "reader5.cbr", "solid4.cbr", "solid5.cbr")) {
      ComicArchive a = open(name);
      for (int page : new int[] {2, 0, 1, 2, 0}) {
        byte[] actual = Files.readAllBytes(new File(a.extract(page).getPath()).toPath());
        assertArrayEquals(
            name + " page " + page,
            Files.readAllBytes(fixture(a.pages.get(page).name()).toPath()),
            actual);
      }
      assertEquals(name, 3, a.extractedPages);
    }
  }

  @Test
  public void archiveSignatureWinsOverTheFilename() throws Exception {
    File renamed = File.createTempFile("comic-renamed-", ".cbr", context.getCacheDir());
    Files.copy(
        fixture("reader.cbz").toPath(), renamed.toPath(), StandardCopyOption.REPLACE_EXISTING);
    ComicArchive a = ComicArchive.open(context, storage, Uri.fromFile(renamed));
    opened.add(a);
    assertEquals(3, a.pages.size());
    assertNotNull(a.extract(0));
  }

  @Test
  public void cacheEvictsOldPagesWithoutExtractingEverythingAndCanRegenerate() throws Exception {
    ComicArchive a = open("many.cbz");
    for (int page = 0; page < a.pages.size(); page++) a.extract(page);
    assertTrue(a.cached.size() <= ComicArchive.CACHE_FILES);
    assertTrue(a.cacheBytes <= ComicArchive.CACHE_LIMIT);
    assertFalse(a.file(0).exists());
    assertArrayEquals(
        Files.readAllBytes(fixture("pages/2.png").toPath()),
        Files.readAllBytes(new File(a.extract(0).getPath()).toPath()));
    assertTrue(a.cached.size() <= ComicArchive.CACHE_FILES);
  }

  public void invalid(String name, String reason) throws Exception {
    File root = context.getCacheDir();
    Set<String> before = new HashSet<>(Arrays.asList(root.list()));
    try {
      open(name);
      fail(name);
    } catch (IOException expected) {
      assertEquals(name, reason, expected.getMessage());
    }
    assertEquals(name, before, new HashSet<>(Arrays.asList(root.list())));
  }

  @Test
  public void traversalEmptyEncryptionAndOversizedMetadataGetSpecificErrors() throws Exception {
    invalid("traversal.cbz", "comic_invalid");
    invalid("empty.cbz", "comic_empty");
    invalid("password.cbr", "comic_password");
    invalid("header-limit.cbz", "comic_limit");
  }

  @Test
  public void pageCrcIsCheckedAndPartialOutputRemoved() throws Exception {
    ComicArchive a = open("crc.cbz");
    try {
      a.extract(0);
      fail();
    } catch (IOException expected) {
      assertEquals("comic_invalid", expected.getMessage());
    }
    assertEquals(0, a.directory.listFiles().length);
    assertEquals(0, a.extractedPages);
  }

  @Test
  public void closingClearsOnlyTemporaryPagesAndPreservesTheOriginalArchive() throws Exception {
    ComicArchive a = open("reader5.cbr");
    a.extract(0);
    File dir = a.directory;
    a.close();
    assertFalse(dir.exists());
    assertTrue(fixture("reader5.cbr").isFile());
  }

  @Test
  public void cancellationDoesNotPublishAnExtractedPage() throws Exception {
    ComicArchive a = open("solid5.cbr");
    a.cancel();
    try {
      a.extract(2);
      fail();
    } catch (java.util.concurrent.CancellationException expected) {
    }
    assertEquals(0, a.directory.listFiles().length);
  }

  @Test
  public void failedSolidOutputRestartsTheDecoderWithoutLosingFollowingPages() throws Exception {
    for (String name : List.of("solid4.cbr", "solid5.cbr")) {
      ComicArchive a = open(name);
      a.rar.close();
      class FailingArchive extends com.github.junrar.Archive {
        boolean closed;
        int attempts;
        FailingArchive() throws Exception { super(a.source); }
        @Override public void extractFile(com.github.junrar.rarfile.FileHeader header, OutputStream output)
            throws com.github.junrar.exception.RarException {
          attempts++;
          super.extractFile(header, new OutputStream() {
            @Override public void write(int b) throws IOException { output.write(b); throw new IOException("Transient output failure"); }
            @Override public void write(byte[] bytes, int offset, int length) throws IOException {
              output.write(bytes, offset, Math.min(1, length));
              throw new IOException("Transient output failure");
            }
          });
        }
        @Override public void close() throws IOException { closed = true; super.close(); }
      }
      var failed = new FailingArchive();
      a.rar = failed;
      for (int page : new int[] {2, 0, 1}) {
        assertArrayEquals(name + " page " + page,
            Files.readAllBytes(fixture(a.pages.get(page).name()).toPath()),
            Files.readAllBytes(new File(a.extract(page).getPath()).toPath()));
      }
      assertEquals(1, failed.attempts);
      assertTrue("The broken decoder must be closed before retry", failed.closed);
      assertEquals(3, a.extractedPages);
      assertTrue(Arrays.stream(a.directory.list()).noneMatch(path -> path.startsWith("partial-")));
      assertTrue(a.cacheBytes <= ComicArchive.CACHE_LIMIT);
    }
  }

  @Test
  public void hugeArchiveRejectedBeforeReadingIt() throws Exception {
    File file = File.createTempFile("comic-huge-", ".cbz", context.getCacheDir());
    try (RandomAccessFile f = new RandomAccessFile(file, "rw")) {
      f.setLength(ComicArchive.INPUT_LIMIT + 1);
    }
    try {
      ComicArchive.open(context, storage, Uri.fromFile(file));
      fail();
    } catch (IOException expected) {
      assertEquals("comic_limit", expected.getMessage());
    } finally {
      file.delete();
    }
  }

  @Test
  public void comicRoutingDoesNotStealEpubOrFb2Zip() {
    assertTrue(DocumentKind.supported("a.CBZ"));
    assertTrue(DocumentKind.supported("a.cbr"));
    assertTrue(ComicArchive.supported("opaque", "application/x-cbr"));
    assertFalse(ComicArchive.supported("book.fb2.zip", "application/zip"));
    assertTrue(DocumentKind.ebook("book.fb2.zip", "application/zip"));
  }
}
