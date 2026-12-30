/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;

import static app.reader404.formats.zim.ZimException.Reason.INVALID;
import static app.reader404.formats.zim.ZimKernelTest.*;
import static java.nio.file.StandardOpenOption.*;

final class ZimVolumesTest {
    private static String suffix(int index) {
        return ".zim" + (char) ('a' + index / 26) + (char) ('a' + index % 26);
    }

    private static void compare(Path dir, String name) throws IOException {
        Path original = dir.resolve(name);
        byte[] bytes = Files.readAllBytes(original);
        ByteBuffer header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int clusters = (int) header.getLong(48);
        int cluster = (int) header.getLong(clusters);
        int paths = (int) header.getLong(32);
        int[] cuts = {0, 1, 75, 82, cluster + 3, cluster + 13, (int) header.getLong(paths) + 1,
                paths + 7, clusters + 1, bytes.length - 7, bytes.length};
        for (int i = cuts.length - 2; i >= 0; i--) {
            Files.write(dir.resolve(name + suffix(i)), Arrays.copyOfRange(bytes, cuts[i], cuts[i + 1]));
        }
        try (ZimArchive whole = ZimArchive.open(original.toFile());
             ZimArchive split = ZimArchive.open(dir.resolve(name + suffix(0)).toFile())) {
            require(whole.uuid().equals(split.uuid()) && whole.entryCount() == split.entryCount());
            require(whole.mainPage().equals(split.mainPage()));
            require(whole.bytesRead() == split.bytesRead());
            require(split.verifyChecksum(() -> false));
            for (long i = 0; i < whole.entryCount(); i++) {
                require(whole.entry(i).equals(split.entry(i)));
                try (ZimBlob a = whole.openBlob(i, 1 << 20); ZimBlob b = split.openBlob(i, 1 << 20)) {
                    require(Arrays.equals(a.readAllBytes(), b.readAllBytes()));
                }
            }
        }
    }

    static void run(Path dir) throws IOException {
        test("split headers, pointer tables, raw blobs and checksum trailers", () -> {
            compare(dir, "v5.zim");
            compare(dir, "v6.zim");
        });
        test("split XZ and Zstandard streams match the original payloads", () -> {
            compare(dir, "xz32.zim");
            compare(dir, "zstd64.zim");
        });
        test("volume order includes az to ba and zz, with no gaps or duplicate suffixes", () -> {
            require(ZimVolumes.index("data.ZIMAA") == 0 && ZimVolumes.index("data.zimzz") == 675);
            require(ZimVolumes.index("data.zim01") == -1 && ZimVolumes.index("data.zima") == -1);
            fails(INVALID, () -> new ZimVolumes.Builder("a.zimab"));
            ZimVolumes.Builder parts = new ZimVolumes.Builder("a.zimaa");
            ZimVolumes.Opener unused = () -> { throw new AssertionError("Unexpected open"); };
            parts.add("a.zimac", unused);
            parts.add("b.zimab", unused);
            parts.add("a.zimaa", unused);
            fails(INVALID, () -> parts.open(() -> false));
            fails(INVALID, () -> parts.add("a.ZIMAC", unused));

            byte[] data = Files.readAllBytes(dir.resolve("v6.zim"));
            for (int i = 0; i < 28; i++) {
                Files.write(dir.resolve("long" + suffix(i)), Arrays.copyOfRange(data, i, i == 27 ? data.length : i + 1));
            }
            try (ZimArchive archive = ZimArchive.open(dir.resolve("long.zimaa").toFile())) {
                require(archive.verifyChecksum(() -> false));
            }
        });
        test("missing tail, empty part and extra bytes fail before reading articles", () -> {
            byte[] bytes = Files.readAllBytes(dir.resolve("v6.zim"));
            Path first = dir.resolve("broken.zimaa"), second = dir.resolve("broken.zimab");
            Files.write(first, Arrays.copyOf(bytes, bytes.length - 1));
            fails(INVALID, () -> ZimArchive.open(first.toFile()));
            Files.write(second, new byte[0]);
            fails(INVALID, () -> ZimArchive.open(first.toFile()));
            Files.write(second, new byte[2]);
            fails(INVALID, () -> ZimArchive.open(first.toFile()));
        });
        test("split input has at most four live channels, including cancellation and malformed headers", () -> {
            List<FileChannel> all = new ArrayList<>();
            ZimVolumes.Builder parts = new ZimVolumes.Builder("test.zimaa");
            for (int i = 0; i < 10; i++) {
                parts.add("test" + suffix(i), () -> {
                    FileChannel channel = FileChannel.open(dir.resolve("v6.zim"), READ);
                    all.add(channel);
                    require(all.stream().filter(FileChannel::isOpen).count() <= 4);
                    return ZimSource.file(channel);
                });
            }
            try {
                parts.open(() -> all.size() == 7);
                throw new AssertionError("Expected cancellation");
            } catch (CancellationException expected) {
                require(all.size() == 7 && all.stream().noneMatch(FileChannel::isOpen));
            }
            fails(INVALID, () -> ZimArchive.open(parts.open(() -> false), () -> false));
            require(all.stream().noneMatch(FileChannel::isOpen));
        });
        test("a split directory beyond 4 GiB supports 64-bit logical offsets", () -> {
            Path sparse = dir.resolve("sparse.zim");
            long cut = (1L << 32) + 41;
            try (FileChannel original = FileChannel.open(sparse, READ);
                 FileChannel first = FileChannel.open(dir.resolve("large.zimaa"), CREATE_NEW, WRITE, SPARSE);
                 FileChannel second = FileChannel.open(dir.resolve("large.zimab"), CREATE_NEW, WRITE)) {
                require(original.transferTo(0, 512, first) == 512);
                first.position(cut - 1).write(ByteBuffer.wrap(new byte[1]));
                require(original.transferTo(cut, original.size() - cut, second) == original.size() - cut);
            }
            try (ZimArchive split = ZimArchive.open(dir.resolve("large.zimaa").toFile());
                 ZimBlob blob = split.openBlob(split.mainPage().orElseThrow().index(), 128)) {
                require(new String(blob.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).equals("<p>Привет</p>"));
                require(split.bytesRead() < 65536);
            }
        });
    }
}
