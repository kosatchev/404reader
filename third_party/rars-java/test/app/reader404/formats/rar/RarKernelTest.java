/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.rar;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Standalone JVM contract tests: real independently encoded CBRs and hostile framing. */
public final class RarKernelTest {
    private static Path root, fixtures;
    private static int passed;
    @FunctionalInterface private interface Checked { void run() throws Exception; }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void test(String name, Checked action) throws Exception {
        action.run();
        passed++;
        System.out.println("PASS " + name);
    }

    private static void error(RarException.Reason reason, Checked action) throws Exception {
        try { action.run(); } catch (RarException expected) {
            require(expected.reason() == reason, "Expected " + reason + ", got " + expected);
            return;
        }
        throw new AssertionError("Expected " + reason);
    }

    private static void canceled(Checked action) throws Exception {
        try { action.run(); } catch (CancellationException expected) { return; }
        throw new AssertionError("Expected cancellation");
    }

    private static RarArchive open(String name) throws IOException {
        return new RarArchive(fixtures.resolve(name).toFile());
    }

    private static byte[] extract(RarArchive archive, int index) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        archive.extract(index, output);
        return output.toByteArray();
    }

    private static byte[] original(String name) throws IOException {
        return Files.readAllBytes(root.resolve("testdata/comics/" + name.replace('\\', '/')));
    }

    private static RarLimits limits(long entry, long expanded, int entries, int dictionary) {
        return new RarLimits(1L << 30, entry, expanded, entries, 1 << 20, 16L << 20, 8192, dictionary);
    }

    public static void main(String[] args) throws Exception {
        root = Path.of(args[0]);
        fixtures = Path.of(args[1]);
        test("BLAKE2sp independent vectors across update boundaries", () -> {
            for (String line : Files.readAllLines(root.resolve("third_party/rars-java/testdata/blake2sp-vectors.txt"))) {
                if (line.startsWith("#") || line.isBlank()) continue;
                String[] fields = line.split(" ");
                byte[] input = new byte[Integer.parseInt(fields[0])];
                for (int i = 0; i < input.length; i++) input[i] = (byte) (i % 251);
                for (int chunk : new int[] {1, 7, 64, 65, 511, 512, 777}) {
                    Blake2sp digest = new Blake2sp();
                    for (int offset = 0; offset < input.length; offset += chunk) {
                        digest.update(input, offset, Math.min(chunk, input.length - offset));
                    }
                    byte[] value = digest.finish();
                    StringBuilder hex = new StringBuilder();
                    for (byte b : value) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
                    require(hex.toString().equals(fields[1]), "BLAKE2sp length=" + input.length + " chunk=" + chunk);
                }
            }
        });
        test("RAR4 real compressed index", () -> {
            try (RarArchive archive = new RarArchive(root.resolve("testdata/comics/reader4.cbr").toFile())) {
                require(archive.family() == RarArchive.Family.RAR4, "Family");
                require(archive.entries().size() == 3, "Entry count");
                require(archive.entries().get(0).method() == 3, "Compressed method");
                require(archive.entries().get(0).version() == 29, "Unpack version");
                require(archive.entries().get(0).size() == 8994, "Unpacked size");
                for (RarEntry entry : archive.entries()) {
                    require(Arrays.equals(original(entry.name()), extract(archive, entry.index())), entry.name());
                }
            }
        });
        test("RAR5 real compressed images match original PNG bytes", () -> {
            try (RarArchive archive = new RarArchive(root.resolve("testdata/comics/reader5.cbr").toFile())) {
                require(archive.family() == RarArchive.Family.RAR5, "Family");
                require(archive.entries().size() == 3, "Entry count");
                for (RarEntry entry : archive.entries()) {
                    require(Arrays.equals(original(entry.name()), extract(archive, entry.index())), entry.name());
                }
            }
        });
        test("RAR5 solid late page and backwards seeks match original PNG bytes", () -> {
            try (RarArchive archive = new RarArchive(root.resolve("testdata/comics/solid5.cbr").toFile())) {
                require(archive.entries().get(2).solid(), "Fixture must require solid history");
                for (int index : new int[] {2, 0, 1, 2}) {
                    require(Arrays.equals(original(archive.entries().get(index).name()), extract(archive, index)), "Solid page " + index);
                }
            }
        });
        test("RAR4 solid late page and backwards seeks match original PNG bytes", () -> {
            try (RarArchive archive = new RarArchive(root.resolve("testdata/comics/solid4.cbr").toFile())) {
                require(archive.entries().get(2).solid(), "Fixture must require solid history");
                for (int index : new int[] {2, 0, 1, 2}) {
                    require(Arrays.equals(original(archive.entries().get(index).name()), extract(archive, index)), "Solid page " + index);
                }
            }
        });
        for (String kind : new String[] {"delta", "e8", "e8e9", "arm"}) {
            test("RAR5 " + kind + " filter matches independent UNRAR output", () -> {
                Path data = root.resolve("third_party/rars-java/testdata");
                try (RarArchive archive = new RarArchive(data.resolve("filter_" + kind + ".rar").toFile())) {
                    require(archive.entries().size() == 1, "Filter fixture member count");
                    require(Arrays.equals(extract(archive, 0), Files.readAllBytes(data.resolve("filter_" + kind + ".bin"))), "Filter " + kind);
                }
            });
        }
        for (String line : Files.readAllLines(root.resolve("third_party/rars-java/testdata/corpus.tsv"))) {
            String[] item = line.split("\t");
            String member = new String(java.util.Base64.getDecoder().decode(item[1]), java.nio.charset.StandardCharsets.UTF_8);
            test("Reference corpus " + item[0] + " / " + member, () -> {
                Path data = root.resolve("third_party/rars-java/testdata");
                try (RarArchive archive = new RarArchive(data.resolve(item[0]).toFile())) {
                    RarEntry entry = archive.entries().stream().filter(e -> e.name().replace('\\', '/').equals(member.replace('\\', '/')))
                            .findFirst().orElseThrow(() -> new AssertionError("Missing reference member " + member));
                    require(Arrays.equals(extract(archive, entry.index()), Files.readAllBytes(data.resolve(item[2]))), "Reference bytes differ");
                }
            });
        }
        for (String file : new String[] {"stored4.rar", "stored5.rar"}) {
            test(file + " streams exact bytes and does not own caller output", () -> {
                try (RarArchive archive = open(file)) {
                    AtomicBoolean closed = new AtomicBoolean();
                    ByteArrayOutputStream sink = new ByteArrayOutputStream() {
                        @Override public void close() { closed.set(true); }
                    };
                    archive.extract(0, sink);
                    require(Arrays.equals(sink.toByteArray(), Files.readAllBytes(fixtures.resolve("payload.bin"))), "Stored bytes");
                    require(!closed.get(), "Caller stream closed");
                }
            });
        }
        test("RAR4 compressed Unicode filename", () -> {
            try (RarArchive archive = open("unicode4.rar")) {
                require(archive.entries().get(0).name().equals("страница.txt"), "Unicode name");
                require(Arrays.equals(extract(archive, 0), Files.readAllBytes(fixtures.resolve("payload.bin"))), "Unicode payload");
            }
        });
        test("RAR5 UTF-8 filename", () -> {
            try (RarArchive archive = open("unicode5.rar")) {
                require(archive.entries().get(0).name().equals("страница.txt"), "UTF-8 name");
            }
        });
        test("Archive paths remain metadata", () -> {
            try (RarArchive archive = open("path5.rar")) {
                require(archive.entries().get(0).name().equals("../outside.txt"), "Wire name");
                extract(archive, 0);
                require(!Files.exists(fixtures.resolve("../outside.txt")), "Archive created a path");
            }
        });
        test("Padded ten-byte RAR5 vints and legacy nested comments keep their payload", () -> {
            for (String file : new String[] {"padded-vint5.rar", "nested-comment4.rar"}) {
                try (RarArchive archive = open(file)) {
                    require(Arrays.equals(extract(archive, 0), Files.readAllBytes(fixtures.resolve("payload.bin"))), file);
                }
            }
            error(RarException.Reason.CHECKSUM, () -> {
                try (RarArchive unused = open("nested-comment-crc4.rar")) { throw new AssertionError("Accepted damaged nested header: " + unused.entries()); }
            });
        });
        for (String file : new String[] {"header-crc4.rar", "header-crc5.rar"}) {
            test(file + " rejects header damage", () -> error(RarException.Reason.CHECKSUM, () -> {
                try (RarArchive unused = open(file)) { require(unused.entries().isEmpty(), "Expected rejection"); }
            }));
        }
        for (String file : new String[] {"data-crc4.rar", "data-crc5.rar"}) {
            test(file + " rejects corrupt extracted data", () -> {
                try (RarArchive archive = open(file)) { error(RarException.Reason.CHECKSUM, () -> extract(archive, 0)); }
            });
        }
        test("BLAKE2sp record is verified even when header CRC is valid", () -> {
            try (RarArchive archive = open("bad-hash5.rar")) {
                error(RarException.Reason.CHECKSUM, () -> archive.extract(0, OutputStream.nullOutputStream()));
            }
        });
        for (String file : new String[] {"volume4.rar", "volume5.rar"}) {
            test(file + " explicitly rejects multipart archives", () -> error(RarException.Reason.VOLUMES, () -> {
                try (RarArchive unused = open(file)) { require(unused.entries().isEmpty(), "Expected rejection"); }
            }));
        }
        test("Real encrypted CBR has explicit password error", () -> error(RarException.Reason.PASSWORD, () -> {
            try (RarArchive unused = new RarArchive(root.resolve("testdata/comics/password.cbr").toFile())) {
                require(unused.entries().isEmpty(), "Expected rejection");
            }
        }));
        test("Header count is capped before growing the index", () -> error(RarException.Reason.LIMIT, () -> {
            try (RarArchive unused = new RarArchive(fixtures.resolve("stored5.rar").toFile(),
                    limits(64L << 20, 2L << 30, 2, 64 << 20), () -> false)) {
                require(unused.entries().isEmpty(), "Expected rejection");
            }
        }));
        test("Dictionary is capped before allocating decoder memory", () -> error(RarException.Reason.LIMIT, () -> {
            try (RarArchive unused = new RarArchive(root.resolve("testdata/comics/reader5.cbr").toFile(),
                    limits(64L << 20, 2L << 30, 25000, 1024), () -> false)) {
                require(unused.entries().isEmpty(), "Expected rejection");
            }
        }));
        test("Aggregate expanded size is bounded", () -> error(RarException.Reason.LIMIT, () -> {
            try (RarArchive unused = new RarArchive(root.resolve("testdata/comics/reader5.cbr").toFile(),
                    limits(10_000, 15_000, 25000, 64 << 20), () -> false)) {
                require(unused.entries().isEmpty(), "Expected rejection");
            }
        }));
        test("Malformed unbounded RAR5 header length is rejected", () -> error(RarException.Reason.LIMIT, () -> {
            try (RarArchive unused = open("header-limit5.rar")) { require(unused.entries().isEmpty(), "Expected rejection"); }
        }));
        test("Truncations reject incomplete framing", () -> {
            byte[] data = Files.readAllBytes(fixtures.resolve("stored5.rar"));
            for (int length : new int[] {3, 8, 12, 25, data.length - 1}) {
                Path path = fixtures.resolve("truncated.rar");
                Files.write(path, Arrays.copyOf(data, length));
                try (RarArchive unused = new RarArchive(path.toFile())) {
                    throw new AssertionError("Accepted truncation " + length + ": " + unused.entries().size());
                } catch (RarException expected) { /* The error is deliberate, never a VM exception. */ }
            }
        });
        test("Cancellation before indexing", () -> canceled(() -> {
            try (RarArchive unused = new RarArchive(fixtures.resolve("stored5.rar").toFile(), RarLimits.DEFAULT, () -> true)) {
                require(unused.entries().isEmpty(), "Expected rejection");
            }
        }));
        test("Cancellation during stored output permits a clean retry", () -> {
            AtomicBoolean stop = new AtomicBoolean();
            try (RarArchive archive = new RarArchive(fixtures.resolve("stored5.rar").toFile(), RarLimits.DEFAULT, stop::get)) {
                canceled(() -> archive.extract(0, new OutputStream() {
                    @Override public void write(int value) { stop.set(true); }
                    @Override public void write(byte[] bytes, int offset, int count) { stop.set(true); }
                }));
                stop.set(false);
                require(Arrays.equals(extract(archive, 0), Files.readAllBytes(fixtures.resolve("payload.bin"))), "Retry differs");
            }
        });
        test("Thread interruption is observed and preserved", () -> {
            try (RarArchive archive = open("stored5.rar")) {
                Thread.currentThread().interrupt();
                try {
                    canceled(() -> extract(archive, 0));
                    require(Thread.currentThread().isInterrupted(), "Interrupt status cleared");
                } finally { Thread.interrupted(); }
            }
        });
        test("Output I/O failure is propagated and decoder can be retried", () -> {
            try (RarArchive archive = new RarArchive(root.resolve("testdata/comics/reader5.cbr").toFile())) {
                IOException expected = new IOException("deliberate sink failure");
                try {
                    archive.extract(0, new OutputStream() {
                        @Override public void write(int value) throws IOException { throw expected; }
                        @Override public void write(byte[] bytes, int offset, int count) throws IOException { throw expected; }
                    });
                    throw new AssertionError("Sink failure ignored");
                } catch (IOException actual) { require(actual == expected, "Sink failure replaced"); }
                require(Arrays.equals(extract(archive, 0), Files.readAllBytes(root.resolve("testdata/comics/pages/1.png"))), "Retry differs");
            }
        });
        test("Closed archive cannot extract", () -> {
            RarArchive archive = open("stored5.rar");
            archive.close();
            archive.close();
            try { extract(archive, 0); throw new AssertionError("Closed archive accepted"); }
            catch (IOException expected) { /* descriptor lifetime is explicit */ }
        });
        for (String file : new String[] {"solid4.cbr", "solid5.cbr"}) {
            test(file + " canceled predecessor and failed sink allow a clean solid retry", () -> {
                java.util.concurrent.atomic.AtomicInteger polls = new java.util.concurrent.atomic.AtomicInteger();
                AtomicBoolean enabled = new AtomicBoolean();
                try (RarArchive archive = new RarArchive(root.resolve("testdata/comics/" + file).toFile(),
                        RarLimits.DEFAULT, () -> enabled.get() && polls.incrementAndGet() > 12)) {
                    enabled.set(true);
                    canceled(() -> extract(archive, 2));
                    enabled.set(false);
                    require(Arrays.equals(extract(archive, 2), original(archive.entries().get(2).name())), "Canceled predecessor leaked history");
                    IOException failure = new IOException("solid sink failure");
                    try {
                        archive.extract(0, new OutputStream() {
                            @Override public void write(int b) throws IOException { throw failure; }
                            @Override public void write(byte[] b, int off, int len) throws IOException { throw failure; }
                        });
                        throw new AssertionError("Ignored sink failure");
                    } catch (IOException actual) { require(actual == failure, "Replaced sink failure"); }
                    require(Arrays.equals(extract(archive, 2), original(archive.entries().get(2).name())), "Failed sink leaked history");
                    for (int index : new int[] {0,1,2}) require(Arrays.equals(extract(archive, index), original(archive.entries().get(index).name())), "Sequential solid bytes");
                }
            });
        }
        test("PPMd refuses an oversized model before allocation", () -> {
            try (Ppmd7 model = new Ppmd7(RarLimits.DEFAULT, () -> {})) {
                int[] bytes = {255,0,0,0,0};
                java.util.concurrent.atomic.AtomicInteger at = new java.util.concurrent.atomic.AtomicInteger();
                error(RarException.Reason.LIMIT, () -> model.init(0xa1, () -> bytes[at.getAndIncrement()], 2));
            }
        });
        for (String file : new String[] {"custom4-static.rar", "custom4-mutation.rar"}) {
            test(file + " explicitly refuses non-standard VM bytecode", () -> {
                try (RarArchive archive = new RarArchive(root.resolve("third_party/rars-java/testdata/" + file).toFile())) {
                    error(RarException.Reason.UNSUPPORTED, () -> extract(archive, 0));
                }
            });
        }
        test("Bounded malformed-input smoke corpus never leaks VM faults", () -> {
            java.util.Random random = new java.util.Random(404);
            RarLimits small = new RarLimits(1 << 20, 1 << 20, 2 << 20, 100, 65536, 1 << 20, 8192, 16 << 20);
            String[] samples = {"legacy15-normal.rar", "legacy20-multiblock.rar", "ppmd-lorem.rar", "filter4-e8.rar", "modern5-normal.rar"};
            Path target = fixtures.resolve("mutated.rar");
            for (String sample : samples) {
                byte[] valid = Files.readAllBytes(root.resolve("third_party/rars-java/testdata/" + sample));
                for (int i = 0; i < 24; i++) {
                    byte[] changed = valid.clone();
                    changed[random.nextInt(changed.length)] ^= (byte) (1 << random.nextInt(8));
                    Files.write(target, changed);
                    java.util.concurrent.atomic.AtomicInteger budget = new java.util.concurrent.atomic.AtomicInteger();
                    try (RarArchive archive = new RarArchive(target.toFile(), small, () -> budget.incrementAndGet() > 100000)) {
                        for (RarEntry entry : archive.entries()) if (entry.regular()) archive.extract(entry.index(), OutputStream.nullOutputStream());
                    } catch (RarException | CancellationException expected) { /* Structured rejection or bounded cancellation. */ }
                }
            }
        });
        test("Oversubscribed Huffman trees are rejected", () -> error(RarException.Reason.INVALID,
                () -> new Huffman(new int[] {1, 1, 1})));
        test("Compressed bit reader cannot cross its block", () -> {
            BitInput input = new BitInput(new ByteArrayInputStream(new byte[] {(byte) 0xff, 0}), 8);
            require(input.bits(8) == 255, "Bit value");
            error(RarException.Reason.INVALID, () -> input.bits(1));
        });
        passed += LzWindowTest.run();
        passed += Rar7Test.run(root, fixtures);
        passed += RarAdversarialTest.run(root,fixtures);
        System.out.println("RESULT " + passed + " passed");
    }
}
