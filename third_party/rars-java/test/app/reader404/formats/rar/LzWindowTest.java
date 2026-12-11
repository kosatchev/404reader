/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.rar;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CancellationException;

/** Compare the shared block copier with an independent byte-at-a-time LZ model. */
final class LzWindowTest {
    private LzWindowTest() { }

    static int run() throws Exception {
        overlaps();
        System.out.println("PASS LZ seeded patterns expand short and long overlaps across source and destination wraps");
        for (int dictionary : new int[] {3, 7, 16, 257, 65536}) {
            compare(dictionary, false);
            compare(dictionary, true);
        }
        System.out.println("PASS LZ block copies match bytewise history across wraps, overlaps and absent history");
        System.out.println("PASS LZ filters preserve raw history across chained, adjacent and staging boundaries");
        solidOverrun();
        System.out.println("PASS LZ final-match overrun remains available to the next solid member");
        solidCapacity();
        System.out.println("PASS LZ solid history survives smaller dictionary headers without a second allocation");
        cancellation();
        System.out.println("PASS LZ long matches retain bounded cancellation checkpoints");
        huffman();
        System.out.println("PASS Huffman peek and decode preserve exact short and long-code bit boundaries");
        literalRuns();
        System.out.println("PASS Huffman literal runs stop at control symbols, output budgets and block ends");
        return 8;
    }

    private static RarEntry entry(int size, int dictionary, boolean solid) {
        return new RarEntry(0, "model", 0, size, -1, 1, 50, dictionary,
                false, solid, true, null, 0);
    }

    private record Transform(long start, int length, int addend) implements LzFilter {
        @Override public void apply(byte[] data, Runnable check) {
            check.run();
            for (int i = 0; i < data.length; i++) data[i] = (byte) (3 * data[i] + addend);
        }
    }

    private static void compare(int dictionary, boolean filtered) throws Exception {
        int size = 200003;
        Random random = new Random(dictionary);
        Model model = new Model(dictionary);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (LzWindow window = new LzWindow(RarLimits.DEFAULT, () -> { })) {
            window.begin(entry(size, dictionary, false), output);
            Transform[] transforms = filtered ? new Transform[] {
                new Transform(17, 47, 0x35), new Transform(17, 47, 0xa1),
                new Transform(64, 19, 0x72), new Transform(65520, 83, 0x19),
                new Transform(131061, 200, 0xe3)
            } : new Transform[0];
            for (Transform transform : transforms) window.filter(transform);
            while (model.output.size() < size) {
                int operation = random.nextInt(3);
                if (operation == 0) {
                    int value = random.nextInt(256);
                    window.literal(value);
                    model.literal(value, size);
                } else if (operation == 1) {
                    byte[] data = new byte[Math.min(size - model.output.size(), random.nextInt(257) + 1)];
                    random.nextBytes(data);
                    window.literals(data, data.length);
                    for (byte value : data) model.literal(value & 255, size);
                } else {
                    long[] distances = {1, 2, 3, dictionary, dictionary + 1L,
                            Math.max(1, model.history), model.history + 1, Long.MAX_VALUE};
                    long distance = distances[random.nextInt(distances.length)];
                    int length = random.nextBoolean() ? random.nextInt(31) + 1 : random.nextInt(65536) + 1;
                    window.match(distance, length);
                    model.match(distance, length, size);
                }
            }
            window.finish();
            byte[] expected = model.output.toByteArray();
            for (Transform transform : transforms) {
                for (int i = (int) transform.start(); i < transform.start() + transform.length(); i++) {
                    expected[i] = (byte) (3 * expected[i] + transform.addend());
                }
            }
            require(Arrays.equals(expected, output.toByteArray()), "LZ model dictionary=" + dictionary + " filtered=" + filtered);
        }
    }

    private static void solidOverrun() throws Exception {
        Model model = new Model(17);
        try (LzWindow window = new LzWindow(RarLimits.DEFAULT, () -> { })) {
            ByteArrayOutputStream first = new ByteArrayOutputStream();
            window.begin(entry(65, 17, false), first);
            window.filter(new Transform(16, 49, 0xff));
            for (int i = 0; i < 16; i++) { window.literal(i); model.literal(i, 65); }
            window.match(3, 61); model.match(3, 61, 65);
            window.finish();
            byte[] expected = model.output.toByteArray();
            for (int i = 16; i < 65; i++) expected[i] = (byte) (3 * expected[i] + 0xff);
            require(Arrays.equals(expected, first.toByteArray()), "Filtered first solid member");
            model.output.reset();
            ByteArrayOutputStream second = new ByteArrayOutputStream();
            window.begin(entry(129, 17, true), second);
            window.match(17, 129); model.match(17, 129, 129);
            window.finish();
            require(Arrays.equals(model.output.toByteArray(), second.toByteArray()), "Raw overrun solid history");
        }
    }

    private static void overlaps() throws Exception {
        int[] lengths = {1, 2, 3, 7, 31, 257, 65536};
        for (int dictionary : new int[] {17, 257, 65536, 65537}) {
            int[] distances = {1, 2, 3, dictionary / 2, dictionary - 1, dictionary};
            int size = dictionary;
            for (int ignored : distances) for (int count : lengths) size += count + 17;
            Model model = new Model(dictionary);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            try (LzWindow window = new LzWindow(RarLimits.DEFAULT, () -> { })) {
                window.begin(entry(size, dictionary, false), output);
                for (int i = 0; i < dictionary;) {
                    byte[] data = new byte[Math.min(251, dictionary - i)];
                    for (int j = 0; j < data.length; j++, i++) {
                        data[j] = (byte) (i * 53 + i / 11);
                        model.literal(data[j] & 255, size);
                    }
                    window.literals(data, data.length);
                }
                for (int distance : distances) for (int count : lengths) {
                    for (int i = 0; i < 17; i++) {
                        int value = distance + count + i;
                        window.literal(value); model.literal(value, size);
                    }
                    window.match(distance, count); model.match(distance, count, size);
                }
                window.finish();
                require(Arrays.equals(model.output.toByteArray(), output.toByteArray()), "Seeded LZ overlaps dictionary=" + dictionary);
            }
        }
    }

    private static void cancellation() throws Exception {
        LzWindow[] current = new LzWindow[1];
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (LzWindow window = new LzWindow(RarLimits.DEFAULT, () -> {
            if (current[0] != null && current[0].produced() >= 65536) throw new CancellationException();
        })) {
            current[0] = window;
            window.begin(entry(131072, 65536, false), output);
            window.literal(0x53);
            try { window.match(1, 65536); }
            catch (CancellationException expected) {
                require(window.produced() == 65536 && output.size() <= 65536, "Cancellation output bound");
                return;
            }
            throw new AssertionError("Missing LZ cancellation");
        }
    }

    private static void solidCapacity() throws Exception {
        int capacity = 135168;
        byte[] first = new byte[capacity];
        for (int i = 0; i < first.length; i++) first[i] = (byte) (i * 53 + i / 11);
        try (LzWindow window = new LzWindow(RarLimits.DEFAULT, () -> { })) {
            window.begin(entry(first.length, capacity, false), java.io.OutputStream.nullOutputStream());
            window.literals(first, first.length); window.finish();
            window.begin(entry(2048, 131072, true), java.io.OutputStream.nullOutputStream());
            window.literals(new byte[2048], 2048); window.finish();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            window.begin(entry(4000, capacity, true), output);
            window.match(133000, 4000); window.finish();
            require(Arrays.equals(Arrays.copyOfRange(first, 4216, 8216), output.toByteArray()), "Retained fractional solid dictionary");
            try { window.begin(entry(1, capacity + 4096, true), output); }
            catch (RarException expected) {
                require(expected.reason() == RarException.Reason.UNSUPPORTED, "Solid growth boundary");
                return;
            }
            throw new AssertionError("Solid dictionary grew unexpectedly");
        }
    }

    private static void huffman() throws Exception {
        for (int[] lengths : new int[][] {{8, 8, 8, 8}, {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 15}}) {
            int[] codes = new int[lengths.length];
            int code = 0, previous = 0;
            for (int i = 0; i < lengths.length; i++) {
                code <<= lengths[i] - previous;
                codes[i] = code++;
                previous = lengths[i];
            }
            ByteArrayOutputStream encoded = new ByteArrayOutputStream();
            int pending = 0, count = 0, total = 0;
            for (int repeat = 0; repeat < 7; repeat++) for (int symbol = 0; symbol < lengths.length; symbol++) {
                for (int bit = lengths[symbol] - 1; bit >= 0; bit--) {
                    pending = (pending << 1) | ((codes[symbol] >>> bit) & 1);
                    count++; total++;
                    if (count == 8) { encoded.write(pending); pending = count = 0; }
                }
            }
            if (count != 0) encoded.write(pending << (8 - count));
            BitInput input = new BitInput(new ByteArrayInputStream(encoded.toByteArray()), total);
            Huffman decoder = new Huffman(lengths);
            for (int repeat = 0; repeat < 7; repeat++) for (int symbol = 0; symbol < lengths.length; symbol++) {
                long before = input.remaining();
                require(decoder.peek(input) == symbol && input.remaining() == before, "Huffman non-consuming peek");
                require(decoder.decode(input) == symbol && input.remaining() == before - lengths[symbol], "Huffman consume");
            }
            require(input.remaining() == 0, "Exact Huffman block end");
            try { decoder.decode(input); } catch (RarException expected) { continue; }
            throw new AssertionError("Huffman crossed block end");
        }
    }

    private static void literalRuns() throws Exception {
        int[] lengths = new int[300];
        Arrays.fill(lengths, 9);
        Huffman table = new Huffman(lengths);
        Huffman.Literals run = new Huffman.Literals();
        int[] symbols = {0, 1, 42, 256, 11, 257, 12};
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        int pending = 0, bits = 0;
        for (int symbol : symbols) for (int bit = 8; bit >= 0; bit--) {
            pending = (pending << 1) | ((symbol >>> bit) & 1);
            if (++bits == 8) { data.write(pending); pending = bits = 0; }
        }
        if (bits != 0) data.write(pending << (8 - bits));
        BitInput input = new BitInput(new ByteArrayInputStream(data.toByteArray()), symbols.length * 9L);
        require(run.read(table, input, 2) == -1 && run.size == 2 && run.data[0] == 0 && run.data[1] == 1,
                "Literal run output budget");
        require(input.remaining() == 45, "No read beyond literal budget");
        require(run.read(table, input, 256) == 256 && run.size == 1 && run.data[0] == 42,
                "Literal run stops at filter command");
        require(run.read(table, input, 256) == 257 && run.size == 1 && run.data[0] == 11,
                "Literal run stops at repeat command");
        require(run.read(table, input, 256) == -1 && run.size == 1 && run.data[0] == 12 && input.remaining() == 0,
                "Literal run stops at exact block end");
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static final class Model {
        final byte[] dictionary;
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        int at, history;
        Model(int size) { dictionary = new byte[size]; }
        void literal(int value, int size) {
            dictionary[at] = (byte) value;
            at = (at + 1) % dictionary.length;
            history = Math.min(history + 1, dictionary.length);
            if (output.size() < size) output.write(value);
        }
        void match(long distance, int count, int size) {
            boolean zero = distance > dictionary.length || distance > history;
            for (int i = 0; i < count; i++) {
                int source = zero ? 0 : dictionary[(at + dictionary.length - (int) distance) % dictionary.length] & 255;
                literal(source, size);
            }
        }
    }
}
