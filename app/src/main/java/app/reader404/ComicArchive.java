package app.reader404;

import android.content.Context;
import android.net.Uri;
import com.github.junrar.*;
import com.github.junrar.rarfile.FileHeader;
import java.io.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.zip.*;

/**
 * Metadata-only comic index and demand-driven extraction. Archive paths are never filesystem paths.
 */
final class ComicArchive implements AutoCloseable {
  static final long INPUT_LIMIT = 1024L * 1024 * 1024,
      PAGE_LIMIT = 64L * 1024 * 1024,
      CACHE_LIMIT = 128L * 1024 * 1024,
      EXPANDED_LIMIT = 2L * 1024 * 1024 * 1024;
  static final int ENTRY_LIMIT = 25000, PAGE_COUNT_LIMIT = 20000, CACHE_FILES = 64;

  record Entry(String name, long size, ZipEntry zip, FileHeader rar) {}

  final File source, directory;
  final boolean owned;
  final List<Entry> pages = new ArrayList<>();

  record Cached(File file, long bytes) {}

  final LinkedHashMap<Integer, Cached> cached = new LinkedHashMap<>(16, .75f, true);
  ZipFile zip;
  Archive rar;
  volatile boolean canceled;
  volatile Thread extracting;
  long cacheBytes;
  int extractedPages;

  private ComicArchive(File source, File directory, boolean owned) {
    this.source = source;
    this.directory = directory;
    this.owned = owned;
  }

  static boolean supported(String name, String mime) {
    return Arrays.asList("cbz", "cbr").contains(DocumentKind.extension(name))
        || Arrays.asList(
                "application/vnd.comicbook+zip",
                "application/vnd.comicbook-rar",
                "application/x-cbz",
                "application/x-cbr")
            .contains(mime);
  }

  static ComicArchive open(Context context, StorageAccess storage, Uri uri) throws IOException {
    File source;
    boolean owned = !"file".equals(uri.getScheme());
    if (owned) {
      source = File.createTempFile("comic-source-", ".data", context.getCacheDir());
      try (InputStream in = storage.open(uri);
          OutputStream out = new FileOutputStream(source)) {
        byte[] buffer = new byte[65536];
        long n = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
          checkThread();
          if ((n += read) > INPUT_LIMIT
              || source.getParentFile().getUsableSpace() < 16L * 1024 * 1024)
            throw new IOException("comic_limit");
          out.write(buffer, 0, read);
        }
      } catch (IOException | RuntimeException failure) {
        source.delete();
        throw failure;
      }
    } else source = new File(uri.getPath());
    if (source.length() > INPUT_LIMIT) {
      if (owned) source.delete();
      throw new IOException("comic_limit");
    }
    File directory;
    try {
      directory =
          java.nio.file.Files.createTempDirectory(context.getCacheDir().toPath(), "comic-pages-")
              .toFile();
    } catch (IOException failure) {
      if (owned) source.delete();
      throw failure;
    }
    ComicArchive comic = new ComicArchive(source, directory, owned);
    try {
      comic.index();
      return comic;
    } catch (IOException failure) {
      comic.close();
      if (failure.getMessage() != null && failure.getMessage().startsWith("comic_")) throw failure;
      throw new IOException(comicError(failure), failure);
    } catch (RuntimeException failure) {
      comic.close();
      throw failure;
    } catch (Exception failure) {
      comic.close();
      throw new IOException(comicError(failure), failure);
    } catch (OutOfMemoryError failure) {
      comic.close();
      throw new IOException("comic_limit", failure);
    }
  }

  static String comicError(Throwable e) {
    String message = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
    if (message.contains("password") || message.contains("encrypt")) return "comic_password";
    if (message.contains("dictionary") || message.contains("comic_limit")) return "comic_limit";
    return "comic_invalid";
  }

  static void checkThread() {
    if (Thread.currentThread().isInterrupted()) throw new CancellationException();
  }

  void check() {
    checkThread();
    if (canceled) throw new CancellationException();
  }

  void index() throws Exception {
    byte[] head;
    try (InputStream in = new FileInputStream(source)) {
      head = DocumentLoader.readHead(in, 8);
    }
    long expanded = 0;
    int count = 0;
    if (head.length >= 4 && head[0] == 'P' && head[1] == 'K') {
      checkZipDirectory(source);
      try {
        zip = new ZipFile(source);
      } catch (ZipException names) {
        zip = new ZipFile(source, java.nio.charset.Charset.forName("IBM437"));
      }
      for (var list = zip.entries(); list.hasMoreElements(); ) {
        check();
        ZipEntry e = list.nextElement();
        if (++count > ENTRY_LIMIT) throw new IOException("comic_limit");
        String name = safeName(e.getName());
        if (e.isDirectory() || !image(name)) continue;
        long size = e.getSize();
        if (size < 0 || size > PAGE_LIMIT || (expanded += size) > EXPANDED_LIMIT)
          throw new IOException("comic_limit");
        if (image(name)) {
          if (e.getMethod() != ZipEntry.STORED && e.getMethod() != ZipEntry.DEFLATED)
            throw new IOException("comic_unsupported");
          pages.add(new Entry(name, size, e, null));
        }
      }
    } else if (head.length >= 7
        && head[0] == 'R'
        && head[1] == 'a'
        && head[2] == 'r'
        && head[3] == '!') {
      rar =
          new Archive(
              source, ArchiveOptions.builder().maxDictionarySize(64L * 1024 * 1024).build());
      if (rar.isPasswordProtected()) throw new IOException("comic_password");
      if (rar.getMainHeader() != null && rar.getMainHeader().isMultiVolume())
        throw new IOException("comic_volumes");
      if (rar.hasBrokenHeaders()) throw new IOException("comic_invalid");
      for (FileHeader e : rar.getFileHeaders()) {
        check();
        if (++count > ENTRY_LIMIT) throw new IOException("comic_limit");
        String name = safeName(e.getFileName());
        if (e.isSplitBefore() || e.isSplitAfter()) throw new IOException("comic_volumes");
        if (e.isDirectory()) continue;
        long size = e.getFullUnpackSize();
        if (size < 0 || size > PAGE_LIMIT || (expanded += size) > EXPANDED_LIMIT)
          throw new IOException("comic_limit");
        if (image(name) && e.getRedirection() == null) pages.add(new Entry(name, size, null, e));
      }
    } else throw new IOException("comic_invalid");
    if (pages.isEmpty()) throw new IOException("comic_empty");
    if (pages.size() > PAGE_COUNT_LIMIT) throw new IOException("comic_limit");
    pages.sort(
        (a, b) -> {
          int compared = NaturalOrder.compare(a.name(), b.name());
          return compared != 0 ? compared : a.name().compareTo(b.name());
        });
  }

  static String safeName(String raw) throws IOException {
    String name = raw.replace('\\', '/');
    if (name.startsWith("/") || name.indexOf('\0') >= 0 || name.matches("^[A-Za-z]:.*"))
      throw new IOException("comic_invalid");
    for (String part : name.split("/"))
      if (part.equals("..")) throw new IOException("comic_invalid");
    return name;
  }

  static boolean image(String name) {
    for (String part : name.split("/"))
      if (part.startsWith(".") || part.equals("__MACOSX")) return false;
    return ImageKinds.supported(name, "");
  }

  File file(int page) {
    return new File(
        directory,
        String.format(
            Locale.ROOT, "page-%05d.%s", page, DocumentKind.extension(pages.get(page).name())));
  }

  DirectoryIndex.Row row(int page) {
    if (page < 0 || page >= pages.size()) return null;
    Entry e = pages.get(page);
    return new DirectoryIndex.Row(
        page,
        page,
        e.name(),
        DocumentKind.mime(e.name()),
        Uri.fromFile(file(page)).toString(),
        false,
        0);
  }

  synchronized Uri extract(int page) throws IOException {
    check();
    Cached hit = cached.get(page);
    if (hit != null && hit.file().isFile()) return Uri.fromFile(hit.file());
    if (hit != null) {
      cached.remove(page);
      cacheBytes -= hit.bytes();
    }
    Entry e = pages.get(page);
    trim(e.size());
    File target = file(page), part = new File(directory, "partial-" + page);
    extracting = Thread.currentThread();
    CRC32 crc = new CRC32();
    long[] bytes = {0};
    try (OutputStream file = new FileOutputStream(part);
        OutputStream out =
            new OutputStream() {
              public void write(int b) throws IOException {
                byte[] one = {(byte) b};
                write(one, 0, 1);
              }

              public void write(byte[] b, int offset, int size) throws IOException {
                check();
                if ((bytes[0] += size) > e.size() || bytes[0] > PAGE_LIMIT)
                  throw new IOException("comic_limit");
                file.write(b, offset, size);
                crc.update(b, offset, size);
              }
            }) {
      if (zip != null) {
        try (InputStream in = zip.getInputStream(e.zip())) {
          byte[] buffer = new byte[65536];
          int n;
          while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        }
      } else rar.extractFile(e.rar(), out);
      check();
      if (bytes[0] != e.size() || e.zip() != null && e.zip().getCrc() != crc.getValue())
        throw new IOException("comic_invalid");
    } catch (OutOfMemoryError failure) {
      part.delete();
      throw failure;
    } catch (IOException failure) {
      part.delete();
      throw failure;
    } catch (RuntimeException failure) {
      part.delete();
      throw failure;
    } catch (Exception failure) {
      part.delete();
      throw new IOException(comicError(failure), failure);
    } finally {
      extracting = null;
    }
    if (!part.renameTo(target)) {
      part.delete();
      throw new IOException("comic_invalid");
    }
    cached.put(page, new Cached(target, target.length()));
    cacheBytes += target.length();
    extractedPages++;
    return Uri.fromFile(target);
  }

  void trim(long requested) {
    Iterator<Map.Entry<Integer, Cached>> it = cached.entrySet().iterator();
    while (it.hasNext() && (cacheBytes + requested > CACHE_LIMIT || cached.size() >= CACHE_FILES)) {
      Cached entry = it.next().getValue();
      cacheBytes -= entry.bytes();
      entry.file().delete();
      it.remove();
    }
  }

  void cancel() {
    canceled = true;
    Thread worker = extracting;
    if (worker != null) worker.interrupt();
  }

  @Override
  public synchronized void close() {
    canceled = true;
    try {
      if (zip != null) zip.close();
    } catch (IOException ignored) {
    }
    try {
      if (rar != null) rar.close();
    } catch (IOException ignored) {
    }
    EbookBook.delete(directory);
    cached.clear();
    cacheBytes = 0;
    if (owned) source.delete();
  }

  static long u16(byte[] b, int i) {
    return (b[i] & 255) | ((long) (b[i + 1] & 255) << 8);
  }

  static long u32(byte[] b, int i) {
    return u16(b, i) | (u16(b, i + 2) << 16);
  }

  static long u64(byte[] b, int i) throws IOException {
    long low = u32(b, i), high = u32(b, i + 4);
    if (high > 0x7fffffffL) throw new IOException("comic_limit");
    return low | (high << 32);
  }

  static void checkZipDirectory(File file) throws IOException {
    try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
      int n = (int) Math.min(in.length(), 65557);
      byte[] tail = new byte[n];
      in.seek(in.length() - n);
      in.readFully(tail);
      int at = -1;
      for (int i = n - 22; i >= 0; i--)
        if (u32(tail, i) == 0x06054b50L && i + 22 + u16(tail, i + 20) == n) {
          at = i;
          break;
        }
      if (at < 0) throw new IOException("comic_invalid");
      long entries = u16(tail, at + 10), size = u32(tail, at + 12);
      if (entries == 65535 || size == 0xffffffffL) {
        if (at < 20 || u32(tail, at - 20) != 0x07064b50L) throw new IOException("comic_invalid");
        long offset = u64(tail, at - 12);
        if (offset < 0 || offset > in.length() - 56) throw new IOException("comic_invalid");
        byte[] record = new byte[56];
        in.seek(offset);
        in.readFully(record);
        if (u32(record, 0) != 0x06064b50L) throw new IOException("comic_invalid");
        entries = u64(record, 32);
        size = u64(record, 40);
      }
      if (entries > ENTRY_LIMIT || size > 32L * 1024 * 1024) throw new IOException("comic_limit");
    }
  }
}
