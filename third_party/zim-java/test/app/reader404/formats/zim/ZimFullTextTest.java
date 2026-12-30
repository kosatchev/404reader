/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import app.reader404.fixtures.GlassFixture;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import static app.reader404.fixtures.GlassFixture.BLOCK;
import static app.reader404.formats.zim.ZimException.Reason.*;
import static app.reader404.formats.zim.ZimKernelTest.*;

public final class ZimFullTextTest {
    public static void main(String[] args) throws IOException {
        System.out.write(args.length == 0 ? GlassFixture.create("C/alias", "C/home.html") : GlassFixture.ranking());
    }

    private static Path changed(Path dir, Consumer<ByteBuffer> mutation) throws IOException {
        ByteBuffer b = data(dir.resolve("search.zim"));
        int cluster = (int) b.getLong((int) b.getLong(48)) + 1;
        int offset = cluster + (int) b.getLong(cluster + 6 * 8);
        mutation.accept(ByteBuffer.wrap(b.array(), offset, 5 * BLOCK).slice());
        return Files.write(dir.resolve("bad-search.zim"), b.array());
    }

    private static void reject(Path dir, Consumer<ByteBuffer> mutation) throws IOException {
        try (ZimArchive a = ZimArchive.open(changed(dir, mutation).toFile())) {
            fails(INVALID, () -> a.fullText().orElseThrow().search("temperature", 3, () -> false));
            require(a.mainPage().orElseThrow().title().equals("Главная"));
            require(a.titles().orElseThrow().prefix("Глав", 2, () -> false).size() == 1);
        }
    }

    private static Set<String> stems(String text, String language) throws ZimException {
        return ZimTerms.words(text, language).keySet();
    }

    private static List<String> highlighted(ZimSnippet snippet) {
        return snippet.highlights().stream().map(range ->
                snippet.text().substring(range.start(), range.end())).toList();
    }

    static void run(Path dir) throws IOException {
        Path file = dir.resolve("search.zim");
        Path ranked = dir.resolve("ranking.zim");
        test("Highlighted snippets use Glass language and keep original spelling and UTF-16 offsets", () -> {
            try (ZimArchive a = ZimArchive.open(file.toFile())) {
                var results = a.fullText().orElseThrow().searchWithLanguage("temperatures", 2, () -> false);
                require(results.language().equals("eng") && results.entries().size() == 2);
                var snippet = ZimSnippet.find("🌡 Temperatures in degrees at Cafe\u0301", "temperature degree cafe",
                        results.language(), () -> false).orElseThrow();
                require(highlighted(snippet).equals(List.of("Temperatures", "degrees", "Café")));
            }
            var ru = ZimSnippet.find("Большой вводный курс", "большой вводный", "rus", () -> false).orElseThrow();
            require(highlighted(ru).equals(List.of("Большой", "вводный")));
            var symbols = ZimSnippet.find("Кав’ярня для C++ 2.0", "кавʼярня C++ 2.0", "ukr", () -> false)
                    .orElseThrow();
            require(highlighted(symbols).equals(List.of("Кав’ярня", "C++", "2.0")));
        });
        test("Prefer a nearby group of different words and bound the excerpt without splitting emoji", () -> {
            String body = "blue " + "sky ".repeat(45) + "blue and GREEN " + "🌍".repeat(90);
            var snippet = ZimSnippet.find(body, "green blue", "eng", () -> false).orElseThrow();
            require(snippet.text().startsWith("…") && snippet.text().endsWith("…"));
            require(snippet.text().length() <= 90);
            require(snippet.text().codePoints().noneMatch(n -> n >= 0xd800 && n <= 0xdfff));
            require(highlighted(snippet).equals(List.of("blue", "GREEN")));
            require(ZimSnippet.find("blueberry", "blue", "", () -> false).isEmpty());
            require(ZimSnippet.find("a ".repeat(512) + "blue", "blue", "", () -> false).isEmpty());
            require(ZimSnippet.find("a'".repeat(4096) + "blue", "blue", "", () -> false).isEmpty());
        });
        test("Snippet matching periodically checks for cancellation", () -> {
            AtomicInteger checks = new AtomicInteger();
            try {
                ZimSnippet.find("word ".repeat(200), "missing", "", () -> checks.incrementAndGet() == 2);
                throw new AssertionError();
            } catch (CancellationException expected) {
                require(checks.get() == 2);
            }
        });
        test("Full-text ranking promotes later documents and breaks frequency ties by ID", () -> {
            try (ZimArchive a = ZimArchive.open(ranked.toFile())) {
                var index = a.fullText().orElseThrow();
                var hits = index.search("signal", 32, () -> false);
                require(hits.size() == 32 && hits.get(0).path().equals("sample74"));
                for (int i = 1; i < hits.size(); i++) require(hits.get(i).path().equals("sample" + (i - 1)));
                require(index.search("signal", 1, () -> false).equals(hits.subList(0, 1)));
                require(index.search("signal", 64, () -> false).subList(0, 32).equals(hits));
            }
        });
        test("Distinct full-text documents may point to the same article", () -> {
            Path repeated = changed(dir, bytes -> bytes.put(GlassFixture.create("C/alias", "C/alias")));
            try (ZimArchive a = ZimArchive.open(repeated.toFile())) {
                var hits = a.fullText().orElseThrow().search("temperature", 2, () -> false);
                require(hits.equals(List.of(a.entry(0), a.entry(0))));
            }
        });
        test("An exact title beyond the shortlist wins and an in-title word boosts relevance", () -> {
            try (ZimArchive a = ZimArchive.open(ranked.toFile())) {
                var index = a.fullText().orElseThrow();
                for (String text : List.of("Orbit", "orbit", "ORBIT")) {
                    var hits = index.search(text, 64, () -> false);
                    require(hits.size() == 64 && hits.get(0).path().equals("sample79"));
                    require(hits.stream().distinct().count() == 64);
                    require(hits.get(1).path().equals("sample0"));
                }
                require(index.search("star", 1, () -> false).get(0).title().equals("Star map"));
                require(index.search("orbi", 32, () -> false).isEmpty());
            }
        });
        test("A case-sensitive title match outranks a more frequent case variant", () -> {
            try (ZimArchive a = ZimArchive.open(ranked.toFile())) {
                var index = a.fullText().orElseThrow();
                require(index.search("Sie", 1, () -> false).get(0).title().equals("Sie"));
                require(index.search("sie", 1, () -> false).get(0).title().equals("sie"));
                require(index.search("SIE", 1, () -> false).get(0).title().equals("sie"));
            }
        });
        test("Rare words weigh more and AND results do not depend on term order", () -> {
            try (ZimArchive a = ZimArchive.open(ranked.toFile())) {
                var index = a.fullText().orElseThrow();
                var hits = index.search("orbit rare", 32, () -> false);
                require(hits.size() == 2 && hits.get(0).path().equals("sample74"));
                require(hits.get(1).path().equals("sample0"));
                require(index.search("rare ORBIT rare", 32, () -> false).equals(hits));
            }
        });
        test("An invalid optional title table does not hide ranked posting matches", () -> {
            ByteBuffer b = data(ranked);
            int cluster = (int) b.getLong((int) b.getLong(48)) + 1;
            int titles = cluster + (int) b.getLong(cluster + 5 * 8);
            for (int i = 0; i < 80; i++) b.putInt(titles + i * 4, -1);
            Path bad = Files.write(dir.resolve("broken-title-rank.zim"), b.array());
            try (ZimArchive a = ZimArchive.open(bad.toFile())) {
                var index = a.fullText().orElseThrow();
                require(index.search("orbit", 1, () -> false).get(0).path().equals("sample0"));
                require(index.search("signal", 1, () -> false).get(0).path().equals("sample74"));
            }
        });
        test("Cancellation while mapping ranked paths releases the query cache", () -> {
            try (ZimArchive a = ZimArchive.open(ranked.toFile())) {
                var index = a.fullText().orElseThrow();
                AtomicInteger calls = new AtomicInteger();
                try {
                    index.search("orbit", 32, () -> calls.incrementAndGet() == 50);
                    throw new AssertionError();
                } catch (CancellationException expected) {
                    require(index.search("orbit", 1, () -> false).get(0).title().equals("Orbit"));
                    require(a.cachedBytes() == 0);
                }
            }
        });
        test("Full-text AND, component splits, compressed paths and document IDs above 32767", () -> {
            try (ZimArchive a = ZimArchive.open(file.toFile())) {
                ZimFullText index = a.fullText().orElseThrow();
                require(index.search("Temperature, DEGREES", 32, () -> false).equals(List.of(a.entry(1))));
                require(index.search("target degrees", 32, () -> false).isEmpty());
                require(index.search("temperature", 1, () -> false).equals(List.of(a.entry(1))));
                require(index.search("temperature", 2, () -> false).equals(List.of(a.entry(1), a.entry(0))));
                require(index.search("target target", 2, () -> false).equals(List.of(a.entry(0))));
                for (String text : List.of("", "?!", "absent", "temper", "unknown", "degrees missing")) {
                    require(index.search(text, 3, () -> false).isEmpty());
                }
                require(a.cachedBytes() == 0);
            }
        });
        test("Successive compressed paths stop at the current decompressed length", () -> {
            Path shorter = changed(dir, bytes -> bytes.put(GlassFixture.create("C/home.html", "C/alias")));
            try (ZimArchive a = ZimArchive.open(shorter.toFile())) {
                var hits = a.fullText().orElseThrow().search("temperature", 2, () -> false);
                require(hits.equals(List.of(a.entry(0), a.entry(1))));
            }
        });
        test("Permuting required words preserves posting lookup order and early exit cost", () -> {
            var forward = ZimTerms.words("первый второй старый большой новый главный полный важный", "rus");
            var reverse = ZimTerms.words("важный полный главный новый большой старый второй первый", "rus");
            require(forward.size() == 8 && !forward.containsValue(null));
            require(List.copyOf(forward.entrySet()).equals(List.copyOf(reverse.entrySet())));
            try (ZimArchive a = ZimArchive.open(file.toFile())) {
                var index = a.fullText().orElseThrow();
                long before = a.bytesRead();
                require(index.search("absent temperature", 2, () -> false).isEmpty());
                long middle = a.bytesRead();
                require(index.search("temperature absent", 2, () -> false).isEmpty());
                require(a.bytesRead() - middle == middle - before);
            }
        });
        test("Postings continue across leaves and skip to a sparse intersection", () -> {
            try (ZimArchive a = ZimArchive.open(file.toFile())) {
                ZimFullText index = a.fullText().orElseThrow();
                require(index.search("shared", 3, () -> false).equals(List.of(a.entry(0), a.entry(1))));
                // A seek for 32768 must back up to page 1. ID 5000 is absent.
                require(index.search("gap shared", 2, () -> false).isEmpty());
                require(index.search("degrees shared", 2, () -> false).equals(List.of(a.entry(1))));
                require(index.search("shared degrees", 2, () -> false).equals(List.of(a.entry(1))));
            }
        });
        test("Russian and English term forms, accent folding and bounded queries", () -> {
            require(stems("Физика физических полей и ВОДЫ", "rus")
                    .equals(Set.of("физик", "физическ", "пол", "и", "вод")));
            require(stems("Теория относительности", "rus").equals(Set.of("теор", "относительн")));
            require(stems("Climate changes, WARMING, skies", "eng")
                    .equals(Set.of("climat", "chang", "warm", "sky")));
            require(stems("Cafe\u0301s", "eng").equals(Set.of("cafe")));
            require(stems("Café", "bel").equals(Set.of("cafe")));
            fails(LIMIT, () -> stems("1 2 3 4 5 6 7 8 9", ""));
        });
        test("Kiwix folds Cyrillic marks before stemming in queries and title scores", () -> {
            for (String lang : List.of("ru", "rus", "=ru")) {
                var forms = Set.of("вводны", "большо", "легк", "японск");
                require(stems("Вводный большой лёгкий японский", lang).equals(forms));
                require("вводн".equals(ZimTerms.words("вводный", lang).get("вводны")));
                require("больш".equals(ZimTerms.words("большой", lang).get("большо")));
                require(ZimTerms.words("японский", lang).get("японск") == null);
                require(ZimTerms.titleWords("вводныи\u0306 большои\u0306 ле\u0308гкии\u0306 японский", lang).equals(forms));
            }
        });
        test("Both Russian stems can match but other query words are still required", () -> {
            Path ru = changed(dir, bytes -> bytes.put(GlassFixture.create("C/alias", "C/home.html", "rus")));
            try (ZimArchive a = ZimArchive.open(ru.toFile())) {
                var index = a.fullText().orElseThrow();
                require(index.search("вводный", 3, () -> false).equals(List.of(a.entry(0), a.entry(1))));
                require(index.search("вводный урок", 3, () -> false).equals(List.of(a.entry(1))));
                require(index.search("вводная", 3, () -> false).equals(List.of(a.entry(0))));
                require(index.search("вводная урок", 3, () -> false).isEmpty());
            }
        });
        test("Apostrophes join word parts, not quotes, adjacent numbers or separate terms", () -> {
            require(stems("«Кам'янець-Подільський» Кам’янець Камʼянець", "ukr")
                    .equals(Set.of("кам'янець", "подільськии")));
            require(stems("‘it's’ reader’s DON'T rock'n'roll", "eng")
                    .equals(Set.of("it", "reader", "don't", "rock'n'rol")));
            require(stems("'a' 12'45 a''b ' ’ ʼ", "").equals(Set.of("a", "12", "45", "b")));
            require(stems("п'ять п’ять пʼять 1 2 3 4 5 6 7", "ukr").size() == 8);
            fails(LIMIT, () -> stems("п'ять 1 2 3 4 5 6 7 8", "ukr"));
        });
        test("Numeric separators and programming language suffixes stay in their index keys", () -> {
            require(stems("C++/C# 2.0 0,25 3.14.15", "").equals(Set.of("c++", "c#", "2.0", "0,25", "3.14.15")));
            require(stems("x.y a+b 2+3 c++++", "").equals(Set.of("x", "y", "a", "b", "2", "3", "c")));
        });
        test("Apostrophe alternatives merge once per document before intersecting other words", () -> {
            try (ZimArchive a = ZimArchive.open(file.toFile())) {
                var index = a.fullText().orElseThrow();
                for (String quote : List.of("'", "’", "ʼ")) {
                    String cafe = "кав" + quote + "ярня";
                    require(index.search(cafe, 4, () -> false).equals(List.of(a.entry(0), a.entry(1))));
                    require(index.search(cafe + " degrees", 4, () -> false).equals(List.of(a.entry(1))));
                    require(index.search("target " + cafe, 4, () -> false).equals(List.of(a.entry(0))));
                    require(index.search("кам" + quote + "янець", 4, () -> false).equals(List.of(a.entry(1))));
                    require(index.search("п" + quote + "ятниця", 4, () -> false).equals(List.of(a.entry(0))));
                    require(index.search(cafe + " missing", 4, () -> false).isEmpty());
                }
                require(index.search("кав ярня", 4, () -> false).isEmpty());
            }
        });
        test("Full-text cancellation releases query state and the view borrows the archive", () -> {
            ZimFullText index;
            try (ZimArchive a = ZimArchive.open(file.toFile())) {
                index = a.fullText().orElseThrow();
                AtomicInteger calls = new AtomicInteger();
                try {
                    index.search("shared", 3, () -> calls.incrementAndGet() == 10);
                    throw new AssertionError();
                } catch (CancellationException expected) {
                    require(index.search("target", 2, () -> false).size() == 1);
                }
            }
            try {
                index.search("target", 2, () -> false);
                throw new AssertionError();
            } catch (ClosedChannelException expected) {
                // Closing the archive invalidates borrowed views.
            }
        });
        test("Missing index or unsupported Glass version leaves title search available", () -> {
            Path unknown = changed(dir, bytes -> bytes.putShort(14, (short) 42));
            for (Path test : List.of(dir.resolve("v6.zim"), unknown)) {
                try (ZimArchive a = ZimArchive.open(test.toFile())) {
                    require(a.fullText().isEmpty());
                    require(a.titles().isPresent());
                }
            }
        });
        test("Bad roots, tree levels, directories and slot offsets stay inside the index", () -> {
            reject(dir, b -> b.put(33, (byte) 5));
            reject(dir, b -> b.put(3 * BLOCK + 4, (byte) 0));
            reject(dir, b -> b.putShort(BLOCK + 9, (short) 12));
            reject(dir, b -> b.putShort(2 * BLOCK + 15, (short) 65535));
            reject(dir, b -> b.putInt(3 * BLOCK + b.getShort(3 * BLOCK + 13), 3));
        });
        test("Bad component numbers, posting gaps and raw DEFLATE data are rejected", () -> {
            reject(dir, b -> b.putShort(2 * BLOCK + b.getShort(2 * BLOCK + 17) + 13, (short) 7));
            reject(dir, b -> b.put(2 * BLOCK + b.getShort(2 * BLOCK + 17) + 17, (byte) 255));
            reject(dir, b -> b.put(4 * BLOCK + b.getShort(4 * BLOCK + 17) + 6, (byte) 255));
        });
    }
}
