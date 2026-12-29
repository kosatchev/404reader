/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import static app.reader404.formats.zim.ZimKernelTest.*;

final class ZimTitlesTest {
    static void run(Path dir) throws IOException {
        test("Title v1 uses only listed articles and the actual stored title", () -> {
            try (ZimArchive a = ZimArchive.open(dir.resolve("v6.zim").toFile())) {
                ZimTitles titles = a.titles().orElseThrow();
                require(titles.source() == ZimTitles.Source.V1 && titles.size() == 1);
                require(titles.prefix("Глав", 1, () -> false).get(0).index() == 1);
                for (String text : new String[]{"", "глав", "alias", "home", "Главная!"}) {
                    require(titles.prefix(text, 1, () -> false).isEmpty());
                }
            }
        });
        test("Empty v1 falls back to v0, redirect title and UTF-8 order", () -> {
            try (ZimArchive a = ZimArchive.open(dir.resolve("titles-v0.zim").toFile())) {
                ZimTitles titles = a.titles().orElseThrow();
                require(titles.source() == ZimTitles.Source.V0 && titles.size() == a.entryCount());
                ZimEntry alias = titles.prefix("ali", 1, () -> false).get(0);
                require(alias.title().equals("alias") && a.resolve(alias.index()).index() == 1);
                require(titles.prefix("Title", 1, () -> false).isEmpty());
                for (String text : new String[]{"\ue000", "\ud800\udc00"}) {
                    require(titles.prefix(text, 1, () -> false).get(0).path().equals(text));
                }
            }
        });
        test("Legacy title pointers, cancellation and closed views", () -> {
            ZimTitles titles;
            try (ZimArchive a = ZimArchive.open(dir.resolve("v5.zim").toFile())) {
                titles = a.titles().orElseThrow();
                require(titles.source() == ZimTitles.Source.HEADER);
                AtomicInteger calls = new AtomicInteger();
                try {
                    titles.prefix("Г", 2, () -> calls.incrementAndGet() == 2);
                    throw new AssertionError();
                } catch (CancellationException expected) {
                    require(titles.prefix("Г", 2, () -> false).get(0).namespace() == 'A');
                }
            }
            try {
                titles.prefix("Г", 2, () -> false);
                throw new AssertionError();
            } catch (ClosedChannelException expected) {
                require(titles.size() == 6);
            }
        });
        test("Unusable optional title lists leave normal article reads intact", () -> {
            ByteBuffer b = data(dir.resolve("v5.zim"));
            Path bad = dir.resolve("bad-titles.zim");
            int titles = (int) b.getLong(40);
            for (int i = 0; i < b.getInt(24); i++) b.putInt(titles + 4 * i, -1);
            Files.write(bad, b.array());
            try (ZimArchive a = ZimArchive.open(bad.toFile())) {
                fails(ZimException.Reason.INVALID, () -> a.titles().orElseThrow().prefix("a", 1, () -> false));
                require(a.mainPage().isPresent());
            }
            for (long offset : new long[]{0, -1, Long.MAX_VALUE, b.getLong(32), b.getLong(48), b.getLong(72)-1}) {
                Files.write(bad, b.putLong(40, offset).array());
                try (ZimArchive a = ZimArchive.open(bad.toFile())) {
                    require(a.titles().isEmpty() && a.mainPage().isPresent());
                }
            }
        });
    }
}
