/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.rar;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;

/** Original RAR7 streams verified by UNRAR, plus explicit header/bit/resource boundaries. */
final class Rar7Test {
    @FunctionalInterface private interface Checked { void run() throws Exception; }
    private Rar7Test() { }

    static int run(Path root, Path fixtures) throws Exception {
        int passed = 0;
        for (String name : new String[] {"reader7.cbr", "solid7.cbr", "mixed57.cbr", "compat7.cbr", "fractional7.cbr"}) {
            try (RarArchive archive = open(root, name)) {
                require(archive.family() == RarArchive.Family.RAR5 && archive.entries().size() == 3, "RAR5 container");
                for (int i = 0; i < 3; i++) {
                    RarEntry entry = archive.entries().get(i);
                    int version = name.equals("compat7.cbr") || name.equals("mixed57.cbr") && i != 1 ? 50 : 70;
                    require(entry.version() == version, "Compression version: " + name);
                    boolean fractional = name.equals("compat7.cbr") || name.equals("fractional7.cbr") && i != 1;
                    require(entry.dictionarySize() == (fractional ? 135168 : 131072), "Dictionary size");
                    require(entry.solid() == (!name.equals("reader7.cbr") && i != 0), "Solid flag");
                }
                for (int index : new int[] {2, 0, 1, 2}) {
                    require(Arrays.equals(original(root, archive, index), extract(archive, index)), "RAR7 late/backwards bytes: " + name);
                }
            }
            System.out.println("PASS RAR7 independent comic bytes and metadata " + name);
            passed++;
        }
        compression();
        System.out.println("PASS RAR7 fractional dictionaries, compatibility flag and reserved compression fields"); passed++;
        mixedImages(root);
        System.out.println("PASS RAR7 solid mixed image containers match independent originals in reverse and sequential order"); passed++;
        budget(fixtures);
        System.out.println("PASS RAR7 stored entries and dictionary budget fail before decoder allocation"); passed++;
        wideBits();
        System.out.println("PASS RAR7 wide bit fields preserve unsigned values and compressed block bounds"); passed++;
        sinkFailure(root);
        System.out.println("PASS RAR7 and mixed solid sessions replay after output failures"); passed++;
        cancellation(root);
        System.out.println("PASS RAR7 solid cancellation resets state for subsequent extraction"); passed++;
        return passed;
    }

    private static void mixedImages(Path root) throws Exception {
        String[] names = {"1.png", "2.jpg", "11.bmp", "12.webp", "14-rotated.jpg", "15.gif",
                "16-animated.webp", "17.apng", "20-deflate.tiff", "30.svg", "31.svgz"};
        try (RarArchive archive = open(root, "mixed-images7.cbr")) {
            require(archive.entries().size() == names.length, "Mixed image index");
            for (int reverse = 1; reverse >= 0; reverse--) for (int i = 0; i < names.length; i++) {
                int index = reverse == 1 ? names.length - i - 1 : i;
                RarEntry entry = archive.entries().get(index);
                require(entry.name().equals("images/" + names[index]) && entry.version() == 70, "Mixed image metadata");
                require(Arrays.equals(Files.readAllBytes(root.resolve("testdata/images/" + names[index])),
                        extract(archive, index)), "Mixed image bytes: " + names[index]);
            }
        }
    }

    private static void compression() throws Exception {
        long fields = 1 | 64 | (3L << 7) | (2L << 10) | (17L << 15);
        Rar5Compression modern = Rar5Compression.read(fields, false);
        require(modern.version() == 70 && modern.method() == 3 && modern.solid(), "RAR7 compression fields");
        require(modern.dictionarySize() == 802816, "Fractional dictionary arithmetic");
        Rar5Compression compat = Rar5Compression.read(fields | 0x100000, false);
        require(compat.version() == 50 && compat.dictionarySize() == modern.dictionarySize(), "RAR5 compatibility data");
        require(Rar5Compression.read(fields, true).dictionarySize() == 0, "Directories allocate no dictionary");
        for (long value : new long[] {1L << 15, 1L << 20, 16L << 10, 1 | (24L << 10), 1 | (1L << 21), -1}) {
            error(RarException.Reason.INVALID, () -> Rar5Compression.read(value, false));
        }
        error(RarException.Reason.UNSUPPORTED, () -> Rar5Compression.read(2, false));
    }

    private static void budget(Path fixtures) throws Exception {
        Path file = fixtures.resolve("rar7-header-boundaries.rar");
        byte[] payload = "Original RAR7 stored member".getBytes(StandardCharsets.UTF_8);
        for (long flags : new long[] {1, 1 | (9L << 10), 1 | (1L << 15) | 0x100000}) {
            Files.write(file, stored(flags, payload, false));
            try (RarArchive archive = new RarArchive(file.toFile())) {
                require(Arrays.equals(payload, extract(archive, 0)), "Stored RAR7 data");
            }
        }
        for (long flags : new long[] {1 | (9L << 10) | (1L << 15), 1 | (19L << 10), 1 | (23L << 10)}) {
            Files.write(file, stored(flags, payload, false));
            error(RarException.Reason.LIMIT, () -> {
                try (RarArchive archive = new RarArchive(file.toFile())) { archive.entries(); }
            });
        }
        Files.write(file, stored(1 | (19L << 10), new byte[0], true));
        try (RarArchive archive = new RarArchive(file.toFile())) {
            require(archive.entries().get(0).directory() && archive.entries().get(0).dictionarySize() == 0, "Directory metadata");
            error(RarException.Reason.UNSUPPORTED, () -> archive.extract(0, OutputStream.nullOutputStream()));
        }
        Files.write(file, stored(2, payload, false));
        error(RarException.Reason.UNSUPPORTED, () -> {
            try (RarArchive archive = new RarArchive(file.toFile())) { archive.entries(); }
        });
    }

    private static void wideBits() throws Exception {
        byte[] data = new byte[16];
        for (int i = 0; i < data.length; i++) data[i] = (byte) (47 * i + 11);
        for (int offset = 0; offset < 8; offset++) for (int width = 0; width <= 63; width++) {
            BitInput input = new BitInput(new ByteArrayInputStream(data), data.length * 8L);
            input.bits(offset);
            long expected = 0;
            for (int i = offset; i < offset + width; i++) expected = (expected << 1) | ((data[i / 8] >>> (7 - i % 8)) & 1);
            require(input.wideBits(width) == expected && input.remaining() == data.length * 8L - offset - width,
                    "Wide field width=" + width + " offset=" + offset);
        }
        BitInput bounded = new BitInput(new ByteArrayInputStream(data), 31);
        error(RarException.Reason.INVALID, () -> bounded.wideBits(32));
        require(bounded.remaining() == 31, "Logical block limit before consuming a wide field");
        error(RarException.Reason.INVALID, () -> bounded.wideBits(64));
        error(RarException.Reason.INVALID, () -> bounded.wideBits(-1));
        BitInput shortSource = new BitInput(new ByteArrayInputStream(new byte[4]), 38);
        error(RarException.Reason.INVALID, () -> shortSource.wideBits(38));
    }

    private static void sinkFailure(Path root) throws Exception {
        for (String name : new String[] {"solid7.cbr", "mixed57.cbr", "compat7.cbr"}) {
            try (RarArchive archive = open(root, name)) {
                try {
                    archive.extract(2, new OutputStream() {
                        @Override public void write(int value) throws IOException { throw new IOException("fixture sink"); }
                        @Override public void write(byte[] data, int offset, int count) throws IOException { throw new IOException("fixture sink"); }
                    });
                    throw new AssertionError("Missing output failure");
                } catch (IOException expected) { require("fixture sink".equals(expected.getMessage()), "Output failure propagation"); }
                for (int index : new int[] {2, 0, 2}) require(Arrays.equals(original(root, archive, index), extract(archive, index)), "Output retry " + name);
            }
        }
    }

    private static void cancellation(Path root) throws Exception {
        for (String name : new String[] {"solid7.cbr", "mixed57.cbr", "compat7.cbr"}) {
            AtomicBoolean armed = new AtomicBoolean();
            AtomicInteger polls = new AtomicInteger();
            try (RarArchive archive = new RarArchive(root.resolve("testdata/comics/" + name).toFile(),
                    RarLimits.DEFAULT, () -> armed.get() && polls.incrementAndGet() >= 8)) {
                armed.set(true);
                try { archive.extract(2, OutputStream.nullOutputStream()); throw new AssertionError("Missing RAR7 cancellation"); }
                catch (CancellationException expected) { /* The same archive remains usable. */ }
                finally { armed.set(false); }
                require(Arrays.equals(original(root, archive, 2), extract(archive, 2)), "Cancellation retry " + name);
            }
        }
    }

    private static RarArchive open(Path root, String name) throws IOException {
        return new RarArchive(root.resolve("testdata/comics/" + name).toFile());
    }

    private static byte[] original(Path root, RarArchive archive, int index) throws IOException {
        return Files.readAllBytes(root.resolve("testdata/comics/" + archive.entries().get(index).name()));
    }

    private static byte[] extract(RarArchive archive, int index) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(); archive.extract(index, out); return out.toByteArray();
    }

    private static byte[] stored(long compression, byte[] data, boolean directory) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes(vint(directory ? 5 : 4)); body.writeBytes(vint(data.length)); body.writeBytes(vint(0));
        body.writeBytes(word(crc(data))); body.writeBytes(vint(compression)); body.writeBytes(vint(1));
        byte[] name = (directory ? "directory/" : "payload.bin").getBytes(StandardCharsets.UTF_8);
        body.writeBytes(vint(name.length)); body.writeBytes(name);
        ByteArrayOutputStream archive = new ByteArrayOutputStream();
        archive.writeBytes(new byte[] {'R','a','r','!',26,7,1,0});
        archive.writeBytes(block(1, vint(0), new byte[0]));
        archive.writeBytes(block(2, body.toByteArray(), data));
        archive.writeBytes(block(5, vint(0), new byte[0]));
        return archive.toByteArray();
    }

    private static byte[] block(int type, byte[] body, byte[] data) {
        ByteArrayOutputStream fields = new ByteArrayOutputStream(); fields.writeBytes(vint(type)); fields.writeBytes(vint(data.length == 0 ? 0 : 2));
        if (data.length != 0) fields.writeBytes(vint(data.length)); fields.writeBytes(body);
        ByteArrayOutputStream header = new ByteArrayOutputStream(); header.writeBytes(vint(fields.size())); header.writeBytes(fields.toByteArray());
        ByteArrayOutputStream result = new ByteArrayOutputStream(); result.writeBytes(word(crc(header.toByteArray()))); result.writeBytes(header.toByteArray()); result.writeBytes(data);
        return result.toByteArray();
    }

    private static byte[] vint(long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        do { int next = (int) (value & 127); value >>>= 7; out.write(next | (value == 0 ? 0 : 128)); } while (value != 0);
        return out.toByteArray();
    }

    private static byte[] word(long value) { return new byte[] {(byte) value, (byte) (value >>> 8), (byte) (value >>> 16), (byte) (value >>> 24)}; }
    private static long crc(byte[] data) { CRC32 crc = new CRC32(); crc.update(data); return crc.getValue(); }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
    private static void error(RarException.Reason reason, Checked action) throws Exception {
        try { action.run(); } catch (RarException expected) { require(expected.reason() == reason, "Expected " + reason + ", got " + expected); return; }
        throw new AssertionError("Expected " + reason);
    }
}
