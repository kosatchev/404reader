/*
 * SPDX-License-Identifier: Apache-2.0
 * Java adaptation of dignifiedquire/zim src/zim.rs. 404reader owns a
 * positional input channel and exposes bounded extraction. See UPSTREAM.txt.
 */
package app.reader404.formats.zim;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Read-only ZIM directory. Archive keys are never resolved on the host filesystem. */
public final class ZimArchive implements Closeable {
    private static final int MAX_REDIRECTS = 50;
    private final ZimSource channel;
    private final ZimInput input;
    private final ZimHeader header;
    private final ZimCluster clusters;

    public static ZimArchive open(File file) throws IOException {
        if (ZimVolumes.index(file.getName()) >= 0) {
            ZimVolumes.Builder parts = new ZimVolumes.Builder(file.getName());
            Path folder = file.toPath().toAbsolutePath().getParent();
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(folder)) {
                for (Path path : entries) {
                    if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                    String name = path.getFileName().toString();
                    if (!parts.accepts(name)) continue;
                    parts.add(name, () -> {
                        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                            throw ZimException.invalid("Expected a regular ZIM part");
                        }
                        return ZimSource.file(FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
                    });
                }
            }
            return open(parts.open(() -> false), () -> false);
        }
        return open(FileChannel.open(file.toPath(), StandardOpenOption.READ), () -> false);
    }

    /** Takes ownership of the entire seekable channel, including on failure. */
    public static ZimArchive open(FileChannel channel, BooleanSupplier canceled) throws IOException {
        return open(ZimSource.file(Objects.requireNonNull(channel)), canceled);
    }

    /** Takes ownership of a logical source, including all its open volumes. */
    public static ZimArchive open(ZimSource channel, BooleanSupplier canceled) throws IOException {
        return open(channel, 0, null, canceled);
    }

    /** Owns the channel but addresses only the declared asset range, relative to its start. */
    public static ZimArchive openRange(FileChannel channel, long start, long length,
            BooleanSupplier canceled) throws IOException {
        return open(ZimSource.file(Objects.requireNonNull(channel)), start, length, canceled);
    }

    private static ZimArchive open(ZimSource channel, long start, Long length,
            BooleanSupplier canceled) throws IOException {
        Objects.requireNonNull(channel);
        try {
            Objects.requireNonNull(canceled);
            ZimInput input = length == null ? new ZimInput(channel, canceled)
                    : new ZimInput(channel, start, length, canceled);
            return new ZimArchive(channel, input);
        } catch (IOException | RuntimeException | Error failure) {
            try {
                channel.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private ZimArchive(ZimSource channel, ZimInput input) throws IOException {
        this.channel = channel;
        this.input = input;
        header = ZimHeader.read(input);
        clusters = new ZimCluster(input, header);
    }

    public int majorVersion() { return header.major(); }
    public int minorVersion() { return header.minor(); }
    public UUID uuid() { return header.uuid(); }
    public long entryCount() { return header.entries(); }
    public long clusterCount() { return header.clusters(); }
    public long bytesRead() { return input.bytesRead(); }
    public int cachedBytes() { return clusters.cachedBytes(); }
    public byte[] storedChecksum() throws IOException { return input.trailer(); }

    /** Explicit full scan. A canceled verification leaves the archive available. */
    public boolean verifyChecksum(BooleanSupplier stopped) throws IOException {
        return input.verifyChecksum(Objects.requireNonNull(stopped));
    }

    /** The caller must close the returned stream before releasing this archive. */
    public ZimBlob openBlob(long index, long maxBytes) throws IOException {
        if (maxBytes < 0) throw new IllegalArgumentException("Negative output limit");
        return clusters.open(resolve(index), maxBytes, input);
    }

    /** Cancel a single read, including cluster decompression, without interrupting the shared channel. */
    public ZimBlob openBlob(long index, long maxBytes, BooleanSupplier stopped) throws IOException {
        if (maxBytes < 0) throw new IllegalArgumentException("Negative output limit");
        ZimInput read = new ZimInput(input, Objects.requireNonNull(stopped));
        return clusters.open(resolve(index), maxBytes, read);
    }

    public ZimEntry entry(long index) throws IOException {
        return ZimEntry.read(input, header, index);
    }

    /** Exact, case-sensitive lookup using a raw namespace and a decoded path. */
    public Optional<ZimEntry> find(char namespace, String path) throws IOException {
        return find(namespace, path, this::entry);
    }

    @FunctionalInterface
    interface EntryReader {
        ZimEntry read(long index) throws IOException;
    }

    Optional<ZimEntry> find(char namespace, String path, EntryReader reader) throws IOException {
        input.checkOpen();
        if (namespace > 255 || path.indexOf('\0') >= 0) throw new IllegalArgumentException("Invalid ZIM key");
        if (path.length() > 65536) return Optional.empty();
        byte[] key = path.getBytes(StandardCharsets.UTF_8);
        long low = 0, high = header.entries();
        while (low < high) {
            long mid = low + (high - low) / 2;
            ZimEntry current = reader.read(mid);
            int order = Character.compare(current.namespace(), namespace);
            if (order == 0) order = compareUtf8(current.path(), key);
            if (order < 0) low = mid + 1;
            else if (order > 0) high = mid;
            else return current.path().equals(path) ? Optional.of(current) : Optional.empty();
        }
        return Optional.empty();
    }

    // ZIM sorts unsigned UTF-8 bytes. String.compareTo uses UTF-16 code units.
    static int compareUtf8(String path, byte[] key) {
        byte[] bytes = path.getBytes(StandardCharsets.UTF_8);
        int n = Math.min(bytes.length, key.length);
        for (int i = 0; i < n; i++) {
            int difference = (bytes[i] & 255) - (key[i] & 255);
            if (difference != 0) return difference;
        }
        return bytes.length - key.length;
    }

    /** Lazy title index backed by this archive. Empty if no seekable list is available. */
    public Optional<ZimTitles> titles() throws IOException {
        input.checkOpen();
        return ZimTitles.open(this, input, header, clusters);
    }

    /** Borrow the embedded full-text database for as long as this archive remains open. */
    public Optional<ZimFullText> fullText() throws IOException {
        input.checkOpen();
        ZimEntry item = find('X', "fulltext/xapian").orElse(null);
        if (item == null || item.isRedirect()) return Optional.empty();
        try {
            return Optional.of(new ZimFullText(this, input, clusters.storedRange(item)));
        } catch (ZimException failure) {
            if (failure.reason() == ZimException.Reason.UNSUPPORTED) return Optional.empty();
            throw failure;
        }
    }

    public ZimEntry resolve(long index) throws IOException {
        return resolve(entry(index));
    }

    private ZimEntry resolve(ZimEntry current) throws IOException {
        for (int hops = 0; current.isRedirect(); hops++) {
            if (hops >= MAX_REDIRECTS) throw ZimException.invalid("Excessive redirect chain or cycle");
            current = entry(current.redirectIndex());
        }
        return current;
    }

    public Optional<ZimEntry> mainPage() throws IOException {
        Optional<ZimEntry> page = find('W', "mainPage");
        if (page.isPresent()) return Optional.of(resolve(page.get()));
        return header.mainPage() < 0 ? Optional.empty() : Optional.of(resolve(header.mainPage()));
    }

    /** Follows redirects. The caller owns the stream and must discard partial output on failure. */
    public long extract(long index, OutputStream output, long maxBytes) throws IOException {
        Objects.requireNonNull(output);
        if (maxBytes < 0) throw new IllegalArgumentException("Negative output limit");
        return clusters.extract(resolve(index), output, maxBytes);
    }

    @Override public void close() throws IOException {
        try {
            channel.close();
        } finally {
            clusters.clear();
        }
    }
}
