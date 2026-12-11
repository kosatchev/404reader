package app.reader404.formats;

import static org.junit.Assert.*;

import android.content.Context;
import android.net.Uri;
import app.reader404.formats.rar.RarArchive;
import app.reader404.storage.StorageAccess;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.CancellationException;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Source ownership, transactional page publication and decoder recovery through the app adapter. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class ComicLifecycleTest {
  private Context context;
  private StorageAccess storage;
  private final List<ComicArchive> archives = new ArrayList<>();
  private final List<File> sources = new ArrayList<>();

  @Before public void setup() {
    context = RuntimeEnvironment.getApplication();
    storage = new StorageAccess(context);
  }

  @After public void cleanup() {
    Thread.interrupted();
    for (ComicArchive archive : archives) archive.close();
    for (File source : sources) source.delete();
  }

  private ComicArchive open(File source) throws Exception {
    ComicArchive archive = ComicArchive.open(context, storage, Uri.fromFile(source));
    archives.add(archive);
    return archive;
  }

  private File copy(String name) throws Exception {
    File source = File.createTempFile("comic-lifecycle-", ".cbr", context.getFilesDir());
    sources.add(source);
    Files.copy(ComicTest.fixture(name).toPath(), source.toPath(), StandardCopyOption.REPLACE_EXISTING);
    return source;
  }

  private Set<String> cacheFiles() { return new HashSet<>(Arrays.asList(context.getCacheDir().list())); }

  private void assertPage(ComicArchive archive, int page) throws Exception {
    assertArrayEquals(Files.readAllBytes(ComicTest.fixture(archive.pages.get(page).name()).toPath()),
        Files.readAllBytes(new File(archive.extract(page).getPath()).toPath()));
    assertTrue(Arrays.stream(archive.directory.list()).noneMatch(name -> name.startsWith("partial-")));
    assertEquals(archive.cacheBytes, archive.cached.values().stream().mapToLong(ComicArchive.Cached::bytes).sum());
  }

  @Test public void contentUrisOwnOnlyTheirLocalCopyAndCloseTheProviderStream() throws Exception {
    for (String name : ComicFixtures.ALL_ARCHIVES) {
      File original = ComicTest.fixture(name);
      byte[] expected = Files.readAllBytes(original.toPath());
      boolean[] closed = {false};
      StorageAccess provider = new StorageAccess(context) {
        @Override public InputStream open(Uri uri) throws IOException {
          return new FilterInputStream(new FileInputStream(original)) {
            @Override public void close() throws IOException { closed[0] = true; super.close(); }
          };
        }
      };
      ComicArchive archive = ComicArchive.open(context, provider, Uri.parse("content://comic-tests/" + name));
      archives.add(archive);
      assertTrue(closed[0]);
      assertTrue(archive.owned);
      assertNotEquals(original.getCanonicalFile(), archive.source.getCanonicalFile());
      assertPage(archive, 2);
      assertPage(archive, 0);
      File local = archive.source, directory = archive.directory;
      archive.close(); archive.close();
      assertFalse(local.exists()); assertFalse(directory.exists());
      assertArrayEquals(expected, Files.readAllBytes(original.toPath()));
    }
  }

  @Test public void interruptedOrFailedProviderCopiesLeaveNoTemporarySources() throws Exception {
    for (boolean cancel : new boolean[] {false, true}) {
      Set<String> before = cacheFiles();
      boolean[] closed = {false};
      StorageAccess provider = new StorageAccess(context) {
        @Override public InputStream open(Uri uri) {
          return new InputStream() {
            int reads;
            @Override public int read() throws IOException {
              if (++reads < 10) return 1;
              if (cancel) throw new CancellationException("Copy canceled");
              throw new IOException("Provider disconnected");
            }
            @Override public void close() { closed[0] = true; }
          };
        }
      };
      try {
        ComicArchive.open(context, provider, Uri.parse("content://comic-tests/copy.cbr"));
        fail("Provider failure was lost");
      } catch (CancellationException expected) { assertTrue(cancel); }
      catch (IOException expected) { assertFalse(cancel); }
      assertTrue(closed[0]);
      assertEquals(before, cacheFiles());
    }
  }

  @Test public void memoryFailureDuringProviderOpenUsesTheSameCleanupAndLimitPolicy() throws Exception {
    Set<String> before = cacheFiles();
    StorageAccess provider = new StorageAccess(context) {
      @Override public InputStream open(Uri uri) { throw new OutOfMemoryError("Provider allocation failed"); }
    };
    try {
      ComicArchive.open(context, provider, Uri.parse("content://comic-tests/memory.cbr"));
      fail("Memory limit was lost");
    } catch (IOException expected) { assertEquals("comic_limit", expected.getMessage()); }
    assertEquals(before, cacheFiles());
  }

  @Test public void canceledSolidOutputIsDiscardedAndALaterRequestCanRecover() throws Exception {
    for (String name : ComicFixtures.SOLID_ARCHIVES) {
      ComicArchive archive = open(copy(name));
      archive.rar.close();
      archive.rar = new RarArchive(archive.source) {
        @Override public void extract(int index, OutputStream output) throws IOException {
          output.write(1);
          Thread.currentThread().interrupt();
          throw new CancellationException("Page changed");
        }
      };
      try { archive.extract(2); fail("Cancellation was lost"); }
      catch (CancellationException expected) { assertTrue(Thread.interrupted()); }
      assertEquals(0, archive.extractedPages);
      assertEquals(0, archive.directory.list().length);
      for (int page : new int[] {2, 0, 1}) assertPage(archive, page);
    }
  }

  @Test public void sourceReplacementCannotMixAnOldIndexWithANewDecoder() throws Exception {
    for (String replacement : List.of("reader5.cbr", "reader7.cbr", "compat7.cbr")) {
      File source = copy("reader4.cbr");
      ComicArchive archive = open(source);
      assertPage(archive, 0);
      archive.rar.close();
      Files.copy(ComicTest.fixture(replacement).toPath(), source.toPath(), StandardCopyOption.REPLACE_EXISTING);
      try { archive.extract(2); fail("Replacement was read with a stale index"); }
      catch (IOException expected) { assertEquals("comic_invalid", expected.getMessage()); }
      assertEquals(1, archive.extractedPages);
      assertFalse(archive.file(2).exists());
      assertTrue(Arrays.stream(archive.directory.list()).noneMatch(name -> name.startsWith("partial-")));
      Files.copy(ComicTest.fixture("reader4.cbr").toPath(), source.toPath(), StandardCopyOption.REPLACE_EXISTING);
      assertPage(archive, 2);
      assertPage(archive, 1);
    }
  }

  @Test public void deletedCachePagesRegenerateAndInvalidRequestsDoNotEvictUsablePages() throws Exception {
    for (String name : ComicFixtures.ALL_ARCHIVES) {
      ComicArchive archive = open(copy(name));
      assertPage(archive, 0);
      assertPage(archive, 1);
      assertTrue(archive.file(0).delete());
      assertPage(archive, 0);
      Set<Integer> cached = new HashSet<>(archive.cached.keySet());
      long bytes = archive.cacheBytes;
      for (int invalid : new int[] {-1, archive.pages.size()}) {
        assertThrows(IndexOutOfBoundsException.class, () -> archive.extract(invalid));
        assertEquals(cached, archive.cached.keySet());
        assertEquals(bytes, archive.cacheBytes);
      }
      archive.close();
      assertThrows(CancellationException.class, () -> archive.extract(0));
      assertTrue(archive.source.exists());
    }
  }

  @Test public void bothRarFamiliesFilterNonPagesWithoutLosingThePhysicalEntryIndex() throws Exception {
    byte[] first = Files.readAllBytes(ComicTest.fixture("pages/1.png").toPath());
    byte[] second = Files.readAllBytes(ComicTest.fixture("pages/2.png").toPath());
    List<ComicFixtures.Page> entries = List.of(
        new ComicFixtures.Page("README.txt", new byte[] {65}),
        new ComicFixtures.Page("pages/", new byte[0]),
        new ComicFixtures.Page("pages/11.png", first),
        new ComicFixtures.Page(".cover.png", first),
        new ComicFixtures.Page("__MACOSX/cover.png", first),
        new ComicFixtures.Page("pages/2.png", second),
        new ComicFixtures.Page("other/1.png", second),
        new ComicFixtures.Page("pages/1.png", first));
    for (int family : new int[] {4, 5}) {
      File source = copy("reader4.cbr");
      Files.write(source.toPath(), ComicFixtures.archive(family, entries, family == 5));
      ComicArchive archive = open(source);
      assertEquals(List.of("other/1.png", "pages/1.png", "pages/2.png", "pages/11.png"),
          archive.pages.stream().map(ComicArchive.Entry::name).toList());
      for (int page : new int[] {3, 0, 2, 1}) {
        String name = archive.pages.get(page).name();
        byte[] expected = entries.stream().filter(entry -> entry.name().equals(name)).findFirst().orElseThrow().bytes();
        assertArrayEquals(expected, Files.readAllBytes(new File(archive.extract(page).getPath()).toPath()));
      }
      assertEquals(4, archive.extractedPages);
    }
  }

  @Test public void rarPageCachesEvictAndRegenerateUsingTheSameBoundsAsZip() throws Exception {
    byte[] png = Files.readAllBytes(ComicTest.fixture("pages/2.png").toPath());
    List<ComicFixtures.Page> pages = new ArrayList<>();
    for (int page = 1; page <= ComicArchive.CACHE_FILES + 6; page++)
      pages.add(new ComicFixtures.Page("pages/" + page + ".png", png));
    for (int family : new int[] {4, 5}) {
      File source = copy("reader4.cbr");
      Files.write(source.toPath(), ComicFixtures.archive(family, pages, false));
      ComicArchive archive = open(source);
      for (int page = 0; page < pages.size(); page++) {
        assertArrayEquals(png, Files.readAllBytes(new File(archive.extract(page).getPath()).toPath()));
        assertTrue(archive.cached.size() <= ComicArchive.CACHE_FILES);
        assertTrue(archive.cacheBytes <= ComicArchive.CACHE_LIMIT);
        assertEquals(archive.cached.size(), archive.directory.list().length);
      }
      assertFalse(archive.file(0).exists());
      assertArrayEquals(png, Files.readAllBytes(new File(archive.extract(0).getPath()).toPath()));
      assertEquals(pages.size() + 1, archive.extractedPages);
    }
  }

  @Test public void mixedRar7ImagesKeepTheirBytesAndExtensionsAfterCacheLoss() throws Exception {
    ComicArchive archive = open(copy("mixed-images7.cbr"));
    assertEquals(11, archive.pages.size());
    for (int round = 0; round < 2; round++) {
      for (int i = 0; i < archive.pages.size(); i++) {
        int page = round == 0 ? archive.pages.size() - i - 1 : i;
        var entry = archive.pages.get(page);
        File expected = new File("../testdata/" + entry.name());
        assertArrayEquals(entry.name(), Files.readAllBytes(expected.toPath()),
            Files.readAllBytes(new File(archive.extract(page).getPath()).toPath()));
        assertTrue(archive.file(page).getName().endsWith("." + expected.getName().substring(expected.getName().lastIndexOf('.') + 1)));
        assertEquals(archive.cacheBytes, archive.cached.values().stream().mapToLong(ComicArchive.Cached::bytes).sum());
        assertTrue(archive.cacheBytes <= ComicArchive.CACHE_LIMIT);
        if (round == 0) assertTrue(archive.file(page).delete());
      }
    }
    assertEquals(22, archive.extractedPages);
  }

  @Test public void missingArchiveNamesCannotImpersonatePasswordsOrDictionaryLimits() throws Exception {
    Set<String> before = cacheFiles();
    File parent = Files.createTempDirectory("comic-missing-").toFile();
    sources.add(parent);
    for (String name : List.of("plain", "dictionary", "password", "encrypted")) {
      File missing = new File(parent, "missing-" + name + ".cbr");
      assertFalse(missing.exists());
      try {
        ComicArchive.open(context, storage, Uri.fromFile(missing));
        fail("Missing archive opened");
      } catch (IOException expected) {
        assertEquals("An I/O failure must not be classified from words in its file path", "comic_invalid", expected.getMessage());
      }
      assertEquals(before, cacheFiles());
    }
  }
}
