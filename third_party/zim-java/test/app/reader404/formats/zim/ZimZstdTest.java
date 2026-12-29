/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static app.reader404.formats.zim.ZimException.Reason.*;
import static app.reader404.formats.zim.ZimKernelTest.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.READ;

final class ZimZstdTest {
    private static Path modern, legacy, stored, changed;
    private static int frame;

    private static byte[] extract(ZimArchive archive, int index, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        require(archive.extract(index, output, limit) == output.size());
        return output.toByteArray();
    }

    private static void reject(ZimException.Reason reason, ByteBuffer file) throws IOException {
        Files.write(changed, file.array());
        try (ZimArchive archive = ZimArchive.open(changed.toFile())) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            fails(reason, () -> archive.extract(1, output, Long.MAX_VALUE));
            require(output.size() == 0);
        }
    }

    // Replace the stored cluster with a frame without a declared content size.
    private static ByteBuffer streaming(Consumer<ByteBuffer> blocks) throws IOException {
        ByteBuffer b = data(stored);
        b.position(frame - 1);
        b.put((byte) 0x15).putInt(0xfd2fb528).put((byte) 0).put((byte) 0x88);
        blocks.accept(b);
        return b;
    }

    private static void block(ByteBuffer b, int type, int size, boolean last) {
        int value = (size << 3) | (type << 1) | (last ? 1 : 0);
        b.putShort((short) value).put((byte) (value >>> 16));
    }

    private static ByteBuffer twoClusters(ByteBuffer file, long next) {
        int table = Math.toIntExact(file.getLong(48));
        file.putInt(28, 2).putLong(72, file.getLong(72) + 8);
        ByteBuffer result = ByteBuffer.wrap(Arrays.copyOf(file.array(), file.capacity() + 8)).order(file.order());
        return result.putLong(table + 8, next);
    }

    static void run(Path dir) throws IOException {
        legacy = dir.resolve("zstd32.zim");
        modern = dir.resolve("zstd64.zim");
        stored = dir.resolve("v6.zim");
        changed = dir.resolve("damaged.zim");
        ByteBuffer bytes = data(modern);
        frame = Math.toIntExact(bytes.getLong(Math.toIntExact(bytes.getLong(48)))) + 1;
        int firstRecord = Math.toIntExact(bytes.getLong(Math.toIntExact(bytes.getLong(32))));
        byte[] html = "<p>Привет</p>".getBytes(UTF_8);
        test("Zstandard streaming frame, checksum and 32-bit offsets", () -> {
            try (ZimArchive a = ZimArchive.open(legacy.toFile())) {
                require(Arrays.equals(extract(a, 0, html.length), html));
                byte[] blob = extract(a, 2, 131073);
                require(Arrays.equals(blob, "x".repeat(131073).getBytes(UTF_8)));
                require(Arrays.equals(extract(a, 5, 4), "Test".getBytes(UTF_8)));
            }
        });
        test("Zstandard Huffman multiblock frame, redirect and 64-bit offsets", () -> {
            String article = "<article id=\"example\"><h1>Local page</h1><p>Chapter 1: a library with books, songs and tales.</p></article>\n";
            byte[] expected = article.repeat(2000).substring(0, 131073).getBytes(UTF_8);
            try (ZimArchive a = ZimArchive.open(modern.toFile())) {
                require(Arrays.equals(extract(a, 6, html.length), html));
                require(Arrays.equals(extract(a, 2, expected.length), expected));
                require(extract(a, 3, 0).length == 0);
                require(Arrays.equals(extract(a, 7, 4), new byte[]{1, 0, 0, 0}));
            }
        });
        test("Zstandard raw and RLE blocks with large advertised window", () -> {
            ByteBuffer file = streaming(b -> {
                block(b, 0, 16, false);
                b.putLong(16).putLong(20);
                block(b, 1, 4, true);
                b.put((byte) 'r');
            });
            Files.write(changed, file.array());
            try (ZimArchive a = ZimArchive.open(changed.toFile())) {
                require(Arrays.equals(extract(a, 0, 4), "rrrr".getBytes(UTF_8)));
                fails(INVALID, () -> extract(a, 2, 10));
            }
        });
        test("Zstandard signature, frame flags, block, content size and checksum", () -> {
            reject(INVALID, data(modern).putInt(frame, 0));
            reject(INVALID, data(modern).put(frame + 4, (byte) 0xac));
            reject(INVALID, data(modern).putInt(frame + 5, 131159));
            reject(INVALID, data(modern).put(frame + 9, (byte) 7));
            reject(INVALID, data(modern).put(frame + 14, (byte) 0xff));
            reject(INVALID, data(modern).put(firstRecord - 1, (byte) 0));
            reject(UNSUPPORTED, data(modern).put(frame + 4, (byte) 0xa5));
        });
        test("Zstandard frame cannot cross the next cluster or pointer table", () -> {
            reject(INVALID, twoClusters(data(modern), firstRecord - 1L));
            reject(INVALID, data(modern).putInt(frame + 9, (131072 << 3) | 1));
        });
        test("concurrent Zstandard requests keep the two cluster histories separate", () -> {
            ByteBuffer file = data(stored);
            file.position(frame - 1);
            file.put(bytes.array(), frame - 1, firstRecord - (frame - 1));
            int next = file.position();
            file.put((byte) 5).putInt(0xfd2fb528).put((byte) 0x20).put((byte) 12);
            block(file, 0, 12, true);
            file.putInt(8).putInt(12).put("abcd".getBytes(UTF_8));
            int second = Math.toIntExact(file.getLong(Math.toIntExact(file.getLong(32)) + 16));
            file.putInt(second + 8, 1).putInt(second + 12, 0);
            Files.write(changed, twoClusters(file, next).array());
            try (ZimArchive a = ZimArchive.open(changed.toFile())) {
                FutureTask<Void> reader = new FutureTask<>(() -> {
                    for (int i = 0; i < 32; i++) require(Arrays.equals(extract(a, 0, html.length), html));
                    return null;
                });
                new Thread(reader, "zim-reader-test").start();
                for (int i = 0; i < 32; i++) require(Arrays.equals(extract(a, 2, 4), "abcd".getBytes(UTF_8)));
                try {
                    reader.get(10, TimeUnit.SECONDS);
                } catch (ExecutionException | InterruptedException | TimeoutException failure) {
                    throw new AssertionError(failure);
                }
            }
        });
        test("Zstandard decoded offsets and end sentinel checked before output", () -> {
            for (long end : new long[]{0, 23, 25, Long.MAX_VALUE, -1}) {
                reject(INVALID, streaming(b -> {
                    block(b, 0, 24, true);
                    b.putLong(24).putLong(24).putLong(end);
                }));
            }
            reject(INVALID, streaming(b -> {
                block(b, 0, 24, true);
                b.putLong(24).putLong(23).putLong(24);
            }));
            reject(INVALID, streaming(b -> block(b, 0, 0, true)));
        });
        test("Zstandard window, declared size, block count and expansion limits", () -> {
            reject(LIMIT, data(legacy).put(frame + 5, (byte) 0xff));
            reject(LIMIT, data(modern).putInt(frame + 5, 16 * 1024 * 1024 + 1));
            reject(LIMIT, data(modern).put(frame + 4, (byte) 0xe0).putLong(frame + 5, -1));
            reject(INVALID, streaming(b -> block(b, 0, 131073, true)));
            reject(LIMIT, streaming(b -> {
                for (int i = 0; i <= 4096; i++) block(b, 0, 0, i == 4096);
            }));
            reject(LIMIT, streaming(b -> {
                for (int i = 0; i <= 128; i++) {
                    block(b, 1, 131072, i == 128);
                    b.put((byte) 0);
                }
            }));
        });
        test("Zstandard output limit, cache ownership and recovery from sink failure", () -> {
            try (ZimArchive a = ZimArchive.open(modern.toFile())) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                fails(LIMIT, () -> a.extract(2, out, 131072));
                require(out.size() == 0);
                IOException failure = new IOException("sink");
                try {
                    a.extract(1, new OutputStream() {
                        @Override public void write(int value) { throw new AssertionError(); }
                        @Override public void write(byte[] b, int off, int len) throws IOException {
                            Arrays.fill(b, (byte) 0);
                            throw failure;
                        }
                    }, 1000);
                    throw new AssertionError();
                } catch (IOException expected) {
                    require(expected == failure);
                }
                require(Arrays.equals(extract(a, 1, html.length), html));
            }
        });
        test("Zstandard cancellation during decoding, retry, cache hit and close", () -> {
            ByteBuffer many = streaming(b -> {
                block(b, 0, 16, false);
                b.putLong(16).putLong(216);
                for (int i = 0; i < 200; i++) {
                    block(b, 1, 1, i == 199);
                    b.put((byte) i);
                }
            });
            Files.write(changed, many.array());
            AtomicInteger remaining = new AtomicInteger(100);
            FileChannel channel = FileChannel.open(changed, READ);
            channel.position(9);
            try (ZimArchive a = ZimArchive.open(channel, () -> remaining.decrementAndGet() <= 0)) {
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                try {
                    a.extract(1, output, 200);
                    throw new AssertionError();
                } catch (CancellationException expected) {
                    require(output.size() == 0);
                }
                remaining.set(1000);
                byte[] expected = new byte[200];
                for (int i = 0; i < expected.length; i++) expected[i] = (byte) i;
                require(Arrays.equals(extract(a, 1, 200), expected));
                remaining.set(100);
                require(Arrays.equals(extract(a, 1, 200), expected));
                require(channel.position() == 9);
            }
            require(!channel.isOpen());
        });
    }
}
