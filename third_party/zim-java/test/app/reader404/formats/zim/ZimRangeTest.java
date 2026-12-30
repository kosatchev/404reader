/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static app.reader404.formats.zim.ZimException.Reason.*;
import static app.reader404.formats.zim.ZimKernelTest.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.*;

/** Positional Android assets, incremental reads and explicit integrity checks. */
final class ZimRangeTest {
    static void run(Path dir) throws IOException {
        Path file = dir.resolve("v6.zim");
        byte[] html = "<p>Привет</p>".getBytes(UTF_8);
        test("asset above 4 GiB excludes prefix and suffix from reads and verification", () -> {
            long start = (1L << 32) + 77;
            byte[] data = Files.readAllBytes(file);
            Path container = dir.resolve("container");
            try (FileChannel output = FileChannel.open(container, CREATE, WRITE, TRUNCATE_EXISTING)) {
                output.position(start);
                ByteBuffer input = ByteBuffer.wrap(data);
                while (input.hasRemaining()) output.write(input);
                output.write(ByteBuffer.wrap(new byte[125]));
            }
            FileChannel channel = FileChannel.open(container, READ).position(23);
            try (ZimArchive archive = ZimArchive.openRange(channel, start, data.length, () -> false)) {
                require(archive.bytesRead() <= 512 && archive.cachedBytes() == 0);
                require(Arrays.equals(archive.storedChecksum(), Arrays.copyOfRange(data, data.length - 16, data.length)));
                long before = archive.bytesRead();
                require(archive.verifyChecksum(() -> false));
                require(archive.bytesRead() == before + data.length);
                try (ZimBlob blob = archive.openBlob(0, html.length)) {
                    require(Arrays.equals(blob.readAllBytes(), html));
                }
                require(channel.position() == 23);
            }
            require(!channel.isOpen());
        });
        test("invalid or overflowing asset range closes the supplied channel", () -> {
            long size = Files.size(file);
            for (long[] range : new long[][] {{-1, size}, {1, size}, {0, 95}, {0, -1},
                    {Long.MAX_VALUE, size}, {1, Long.MAX_VALUE}, {0, size - 1}}) {
                FileChannel channel = FileChannel.open(file, READ);
                fails(INVALID, () -> ZimArchive.openRange(channel, range[0], range[1], () -> false));
                require(!channel.isOpen());
            }
        });
        test("canceled checksum reads one block, allows retry and detects modified data", () -> {
            Path changed = dir.resolve("digest.zim");
            byte[] bytes = Files.readAllBytes(file);
            bytes[bytes.length / 2] ^= 1;
            Files.write(changed, bytes);
            try (ZimArchive archive = ZimArchive.open(changed.toFile())) {
                AtomicInteger polls = new AtomicInteger();
                long before = archive.bytesRead();
                try {
                    archive.verifyChecksum(() -> polls.incrementAndGet() == 2);
                    throw new AssertionError("Expected cancellation");
                } catch (CancellationException expected) {
                    require(archive.bytesRead() == before + 65536);
                }
                require(!archive.verifyChecksum(() -> false));
                require(archive.mainPage().isPresent());
            }
        });
        test("stored streams read only requested bytes with independent cursors", () -> {
            try (ZimArchive archive = ZimArchive.open(file.toFile());
                 ZimBlob a = archive.openBlob(2, 131073);
                 ZimBlob b = archive.openBlob(1, html.length);
                 ZimBlob empty = archive.openBlob(3, 0)) {
                require(a.length() == 131073 && a.retainedBytes() == 0);
                require(b.length() == html.length && empty.read() == -1);
                long before = archive.bytesRead();
                byte[] target = new byte[8];
                require(a.read(target, 2, 3) == 3 && target[2] == 'x' && target[5] == 0);
                require(Arrays.equals(b.readAllBytes(), html) && b.read() == -1);
                require(a.read() == 'x' && archive.bytesRead() == before + 4 + html.length);
                fails(LIMIT, () -> archive.openBlob(2, 131072));
            }
        });
        test("Cancel one stored or decoded preview without interrupting sibling streams", () -> {
            for (String name : new String[] {"v6.zim", "xz32.zim", "zstd64.zim"}) {
                AtomicInteger stopped = new AtomicInteger();
                try (ZimArchive archive = ZimArchive.open(dir.resolve(name).toFile());
                     ZimBlob other = archive.openBlob(1, html.length);
                     ZimBlob preview = archive.openBlob(1, html.length, () -> stopped.get() != 0)) {
                    long before = archive.bytesRead();
                    require(preview.read() == '<');
                    require(archive.bytesRead() - before == (name.equals("v6.zim") ? 1 : 0));
                    stopped.set(1);
                    try {
                        preview.read();
                        throw new AssertionError("Canceled preview continued");
                    } catch (CancellationException expected) {
                        require(Arrays.equals(other.readAllBytes(), html));
                    }
                }
            }
        });
        test("Canceled decompression leaves no partial XZ or Zstandard cluster in the cache", () -> {
            for (String name : new String[] {"xz32.zim", "zstd64.zim"}) {
                try (ZimArchive archive = ZimArchive.open(dir.resolve(name).toFile())) {
                    AtomicInteger checks = new AtomicInteger();
                    try (ZimBlob unexpected = archive.openBlob(1, html.length, () -> checks.incrementAndGet() >= 5)) {
                        throw new AssertionError(unexpected.length());
                    } catch (CancellationException expected) {
                        require(archive.cachedBytes() == 0);
                    }
                    try (ZimBlob retry = archive.openBlob(1, html.length)) {
                        require(Arrays.equals(retry.readAllBytes(), html));
                        require(archive.cachedBytes() > 0);
                    }
                }
            }
        });
        test("decoded streams share a read-only cluster and respect archive closure", () -> {
            for (String name : new String[] {"xz32.zim", "zstd32.zim"}) {
                ZimBlob held;
                try (ZimArchive archive = ZimArchive.open(dir.resolve(name).toFile());
                     ZimBlob first = archive.openBlob(0, html.length)) {
                    held = archive.openBlob(1, html.length);
                    require(held.retainedBytes() > 0 && held.retainedBytes() == archive.cachedBytes());
                    long before = archive.bytesRead();
                    require(held.read() == '<' && Arrays.equals(first.readAllBytes(), html));
                    require(before == archive.bytesRead());
                }
                try (held) {
                    held.read();
                    throw new AssertionError("Read from a closed archive");
                } catch (ClosedChannelException expected) {
                    require(held.retainedBytes() == 0);
                }
            }
        });
    }
}
