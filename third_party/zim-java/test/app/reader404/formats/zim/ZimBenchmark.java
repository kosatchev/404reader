/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import java.io.File;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;

/** Host-only benchmark for a local single-file encyclopedia with a main page and a title index. */
public final class ZimBenchmark {
    private static final long ARTICLE_LIMIT = 4L << 20;
    private static final int ROUNDS = 8;

    private static void timings(String name, long[] samples) {
        Arrays.sort(samples);
        System.out.printf("%s samples=%d median_us=%d p95_us=%d%n", name, samples.length,
                samples[(samples.length - 1) / 2] / 1000, samples[(95 * samples.length - 1) / 100] / 1000);
    }

    private static void checkArticle(ZimArchive archive, ZimEntry page) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        long count = archive.extract(page.index(), new DigestOutputStream(OutputStream.nullOutputStream(), digest),
                ARTICLE_LIMIT);
        System.out.printf("article index=%d bytes=%d sha256=%s%n", page.index(), count,
                HexFormat.of().formatHex(digest.digest()));
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || args.length > 65) {
            throw new IllegalArgumentException("Expected a ZIM path and 1 to 64 case-sensitive title prefixes");
        }
        var file = new File(args[0]);
        long start = System.nanoTime();
        try (ZimArchive archive = ZimArchive.open(file)) {
            long opened = System.nanoTime();
            long headerBytes = archive.bytesRead();
            var home = archive.mainPage().orElseThrow();
            var sink = OutputStream.nullOutputStream();
            long homeSize = archive.extract(home.index(), sink, ARTICLE_LIMIT);
            long first = System.nanoTime();
            long firstBytes = archive.bytesRead();
            ZimTitles titles = archive.titles().orElseThrow();
            long indexed = System.nanoTime();
            System.out.printf("file bytes=%d version=%d.%d entries=%d clusters=%d titles=%d index=%s%n",
                    file.length(), archive.majorVersion(), archive.minorVersion(), archive.entryCount(),
                    archive.clusterCount(), titles.size(), titles.source());
            System.out.printf("startup open_us=%d header_bytes=%d first_us=%d input_bytes=%d html_bytes=%d "
                    + "index_us=%d index_bytes=%d%n", (opened - start) / 1000, headerBytes, (first - start) / 1000,
                    firstBytes, homeSize, (indexed - first) / 1000, archive.bytesRead() - firstBytes);
            checkArticle(archive, home);
            List<ZimEntry> pages = new ArrayList<>();
            for (int i = 1; i < args.length; i++) {
                var results = titles.prefix(args[i], 32, () -> false);
                System.out.printf("query number=%d ids=%s%n", i, results.stream()
                        .map(e -> Long.toString(e.index())).collect(Collectors.joining(",")));
                for (var hit : results) {
                    var page = archive.resolve(hit.index());
                    if (page.mimeType().startsWith("text/html")) {
                        pages.add(page);
                        checkArticle(archive, page);
                        break;
                    }
                }
            }
            if (pages.isEmpty()) throw new IllegalArgumentException("No HTML article matched any prefix");
            long[] searches = new long[(args.length - 1) * ROUNDS];
            long[] jumps = new long[pages.size() * ROUNDS];
            long maxQueryRead = 0;
            int maxCache = archive.cachedBytes();
            for (int i = 0; i < searches.length; i++) {
                String prefix = args[1 + i % (args.length - 1)];
                long bytes = archive.bytesRead();
                long before = System.nanoTime();
                titles.prefix(prefix, 32, () -> false);
                searches[i] = System.nanoTime() - before;
                maxQueryRead = Math.max(maxQueryRead, archive.bytesRead() - bytes);
            }
            for (int i = 0; i < jumps.length; i++) {
                var page = pages.get(i % pages.size());
                long before = System.nanoTime();
                var entry = archive.find(page.namespace(), page.path()).orElseThrow();
                archive.extract(entry.index(), sink, ARTICLE_LIMIT);
                jumps[i] = System.nanoTime() - before;
                maxCache = Math.max(maxCache, archive.cachedBytes());
            }
            timings("search", searches);
            timings("navigate", jumps);
            System.out.printf("limits max_search_input_bytes=%d max_cached_bytes=%d%n", maxQueryRead, maxCache);
        }
    }
}
