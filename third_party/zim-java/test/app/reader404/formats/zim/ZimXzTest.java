/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;

import static app.reader404.formats.zim.ZimException.Reason.*;
import static app.reader404.formats.zim.ZimKernelTest.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.READ;

final class ZimXzTest {
    private static Path legacy, modern, changed;
    private static int stream, block, index, end;

    private static byte[] extract(ZimArchive a, int entry, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        require(a.extract(entry, output, limit) == output.size());
        return output.toByteArray();
    }

    private static void reject(ZimException.Reason reason, ByteBuffer file) throws IOException {
        Files.write(changed, file.array());
        try (ZimArchive a = ZimArchive.open(changed.toFile())) {
            ByteArrayOutputStream sink = new ByteArrayOutputStream();
            fails(reason, () -> a.extract(0, sink, Long.MAX_VALUE));
            require(sink.size() == 0);
        }
    }

    // Keep the 12-byte block header valid when testing options and resource limits.
    private static ByteBuffer options(int filter, int property) throws IOException {
        ByteBuffer b = data(legacy);
        b.put(block + 2, (byte) filter).put(block + 4, (byte) property);
        CRC32 crc = new CRC32();
        crc.update(b.array(), block, 8);
        return b.putInt(block + 8, (int) crc.getValue());
    }

    static void run(Path dir) throws IOException {
        legacy = dir.resolve("xz32.zim");
        modern = dir.resolve("xz64.zim");
        changed = dir.resolve("changed-xz.zim");
        ByteBuffer bytes = data(legacy);
        stream = Math.toIntExact(bytes.getLong(Math.toIntExact(bytes.getLong(48)))) + 1;
        block = stream + 12;
        end = Math.toIntExact(bytes.getLong(Math.toIntExact(bytes.getLong(32))));
        index = end - 12 - (bytes.getInt(end - 8) + 1) * 4;
        byte[] html = "<p>Привет</p>".getBytes(UTF_8);
        byte[] longBlob = "x".repeat(131073).getBytes(UTF_8);

        test("XZ CRC32, 64 MiB dictionary declaration and 32-bit offsets", () -> {
            require(bytes.get(block + 4) == 28);
            FileChannel channel = FileChannel.open(legacy, READ);
            channel.position(51);
            try (ZimArchive a = ZimArchive.open(channel, () -> false)) {
                require(Arrays.equals(extract(a, 0, html.length), html));
                require(Arrays.equals(extract(a, 2, longBlob.length), longBlob));
                require(extract(a, 3, 0).length == 0);
                require(Arrays.equals(extract(a, 5, 4), "Test".getBytes(UTF_8)));
                require(channel.position() == 51);
            }
            require(!channel.isOpen());
        });
        test("XZ two blocks, Delta filter, SHA-256, 64-bit offsets and output limit", () -> {
            try (ZimArchive a = ZimArchive.open(modern.toFile())) {
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                fails(LIMIT, () -> a.extract(2, output, longBlob.length - 1));
                require(output.size() == 0);
                require(Arrays.equals(extract(a, 2, longBlob.length), longBlob));
                require(Arrays.equals(extract(a, 6, html.length), html));
                require(Arrays.equals(extract(a, 7, 4), new byte[]{1, 0, 0, 0}));
            }
        });
        test("XZ header, data check, index and footer are verified before output", () -> {
            for (int p : new int[]{stream, stream + 9, block + 8, index - 1, index + 2, end - 1}) {
                reject(INVALID, data(legacy).put(p, (byte) (bytes.get(p) ^ 1)));
            }
            // A valid CRC64 stream with a decreasing offset table [12, 11, 12].
            byte[] corrupt = HexFormat.of().parseHex(
                    "fd377a585a000004e6d6b446020021010c0000008f98419c01000b0c0000000b0000"
                    + "000c0000000026b5522306b55e790001240ca618d8d81fb6f37d010000000004595a");
            reject(INVALID, data(legacy).position(stream).put(corrupt));
        });
        test("XZ footer cannot spill into the next cluster", () -> {
            int table = Math.toIntExact(bytes.getLong(48));
            ByteBuffer file = ByteBuffer.wrap(Arrays.copyOf(bytes.array(), bytes.capacity() + 8)).order(bytes.order());
            file.putInt(28, 2).putLong(72, bytes.getLong(72) + 8).putLong(table + 8, end - 1L);
            reject(INVALID, file);
        });
        test("XZ unsupported filter and excessive dictionary return distinct reasons", () -> {
            reject(UNSUPPORTED, options(0x7f, 0));
            reject(LIMIT, options(0x21, 29)); // 96 MiB
        });
        test("XZ block count and expansion are bounded even without declared sizes", () -> {
            ByteBuffer file = data(dir.resolve("v5.zim"));
            file.put(stream - 1, (byte) 4).position(stream).put(bytes.array(), stream, 12);
            // Repeated valid blocks exceed 16 MiB before the decoder reaches the index.
            for (int i = 0; i < 128; i++) file.put(bytes.array(), block, index - block);
            reject(LIMIT, file);
            byte[] small = options(0x21, 0).array();
            file.position(block);
            for (int i = 0; i <= 4096; i++) {
                // Empty LZMA2 block with padding and CRC32 of zero.
                file.put(small, block, 12).putLong(0);
            }
            reject(LIMIT, file);
        });
        test("XZ input limit leaves the archive open for a retry", () -> {
            try (FileChannel channel = FileChannel.open(legacy, READ)) {
                ZimInput input = new ZimInput(ZimSource.file(channel), () -> false);
                try (var view = input.stream(stream, end, 16)) {
                    require(view.readNBytes(16).length == 16);
                    fails(LIMIT, view::read);
                }
                require(ZimXz.decode(input, stream, end).remaining() == 131124);
            }
        });
        test("XZ cancellation discards incomplete data and allows retry", () -> {
            AtomicInteger budget = new AtomicInteger(100);
            try (ZimArchive a = ZimArchive.open(FileChannel.open(legacy, READ),
                    () -> budget.decrementAndGet() <= 0)) {
                // Interrupt between chunks before a tiny first blob can be written.
                budget.set(10);
                ByteArrayOutputStream sink = new ByteArrayOutputStream();
                try {
                    a.extract(1, sink, html.length);
                    throw new AssertionError();
                } catch (CancellationException expected) {
                    require(sink.size() == 0);
                }
                budget.set(100);
                require(Arrays.equals(extract(a, 1, html.length), html));
                // The retry populated the cache. This budget cannot decode a new stream.
                budget.set(10);
                require(Arrays.equals(extract(a, 1, html.length), html));
            }
        });
    }
}
