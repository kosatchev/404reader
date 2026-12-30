/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.BooleanSupplier;

import static app.reader404.formats.zim.GlassIndex.invalid;
import static app.reader404.formats.zim.GlassIndex.number;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A borrowed, read-only view of X/fulltext/xapian. Searches never extract the database. */
public final class ZimFullText {
    private static final int SHORTLIST = 64;
    private static final int MAX_COMPARISONS = 262144;
    private final ZimArchive archive;
    private final GlassIndex index;
    private final char namespace;

    ZimFullText(ZimArchive archive, ZimInput input, ZimCluster.Range bytes) throws IOException {
        this.archive = archive;
        index = new GlassIndex(input, bytes);
        namespace = archive.majorVersion() == 6 && archive.minorVersion() >= 1 ? 'C' : 'A';
    }

    /** Match every term. Rank a bounded set of candidates, with literal title matches first. */
    public List<ZimEntry> search(String text, int limit, BooleanSupplier canceled) throws IOException {
        return searchWithLanguage(text, limit, canceled).entries();
    }

    /** Keep the index language for optional highlighting without reopening the Glass metadata. */
    public record Results(List<ZimEntry> entries, String language) {}

    public Results searchWithLanguage(String text, int limit, BooleanSupplier canceled) throws IOException {
        if (limit < 1 || limit > 64 || text.length() > 128) throw new IllegalArgumentException();
        GlassIndex.Query query = index.new Query(canceled);
        query.check();
        if (text.isEmpty()) return new Results(new ArrayList<>(), "");
        GlassIndex.Cursor metadata = query.terms();
        if (!"fulltext".equals(metadata(metadata, "kind"))) throw invalid();
        String language = metadata(metadata, "language");
        List<Term> lists = new ArrayList<>();
        for (Map.Entry<String, String> term : ZimTerms.words(text, language).entrySet()) {
            Term list = new Term(term.getKey(), term.getValue(), query, index.documentCount());
            if (list.postings.isEmpty()) return new Results(new ArrayList<>(), language);
            lists.add(list);
        }
        if (lists.isEmpty()) return new Results(new ArrayList<>(), language);
        // Rare terms advance the intersection first. The same words in a different
        // order must have the same scoring order and consume the same work budget.
        lists.sort(Comparator.comparingLong((Term t) -> t.frequency).thenComparing(t -> t.word));
        PriorityQueue<Candidate> best = new PriorityQueue<>(SHORTLIST, WORST_FIRST);
        long candidate = 1;
        int matched = 0;
        int comparisons = 0;
        boolean truncated = false;
        search: while (true) {
            if ((comparisons & 127) == 0) query.check();
            if (matched >= SHORTLIST && (!query.canScan(SHORTLIST) || comparisons >= MAX_COMPARISONS)) {
                truncated = true;
                break;
            }
            if (++comparisons > MAX_COMPARISONS) throw ZimException.limit("Too many full-text candidates");
            double score = 0;
            for (int i = 0; i < lists.size(); i++) {
                Term list = lists.get(i);
                if (!list.advance(candidate, query)) break search;
                if (list.id > candidate) {
                    candidate = list.id;
                    continue search;
                }
                // Repetition helps, but one common word cannot dominate the query.
                score += list.weight * (list.occurrences / (list.occurrences + 2.0));
            }
            matched++;
            // IDs are increasing. A later tie cannot displace an earlier one.
            if (best.size() < SHORTLIST || score > best.element().score) {
                if (best.size() == SHORTLIST) best.remove();
                best.add(new Candidate(candidate, score));
            }
            candidate++;
        }
        List<ZimEntry> entries = articles(text, language, lists, best, truncated || matched > SHORTLIST,
                query, limit, canceled);
        return new Results(entries, language);
    }

    private record Candidate(long id, double score) {}
    private enum TitleMatch { NONE, IGNORING_CASE, EXACT }
    private record Article(ZimEntry entry, long id, TitleMatch match, double score) {}

    private static final Comparator<Candidate> WORST_FIRST = Comparator.comparingDouble(Candidate::score)
            .thenComparing(Comparator.comparingLong(Candidate::id).reversed());
    private static final Comparator<Article> BEST_FIRST = Comparator.comparing(Article::match).reversed()
            .thenComparing(Comparator.comparingDouble(Article::score).reversed()).thenComparingLong(Article::id);

    private List<ZimEntry> articles(String text, String language, List<Term> lists,
            PriorityQueue<Candidate> best, boolean broad, GlassIndex.Query query, int limit,
            BooleanSupplier canceled) throws IOException {
        // Only the shortlist needs paths. Read nearby documents together to reuse tree pages.
        List<Candidate> ordered = new ArrayList<>(best);
        ordered.sort(Comparator.comparingLong(Candidate::id));
        GlassIndex.Cursor docs = query.documents();
        List<Article> articles = new ArrayList<>();
        String literal = Normalizer.normalize(text.trim(), Normalizer.Form.NFC);
        boolean foundExact = false;
        // The binary searches for different paths often share their first probes.
        // Bound both the count and size of records retained for this query.
        Map<Long, ZimEntry> probes = new HashMap<>();
        ZimArchive.EntryReader directory = position -> {
            ZimEntry cached = probes.get(position);
            if (cached != null) return cached;
            query.check();
            ZimEntry record = archive.entry(position);
            if (probes.size() < 256 && record.path().length() + record.title().length() <= 512) {
                probes.put(position, record);
            }
            return record;
        };
        for (Candidate candidate : ordered) {
            if (!docs.seek(idKey(candidate.id))) throw invalid();
            String path = string(docs.value());
            if (path.length() <= 2 || path.charAt(0) != namespace || path.charAt(1) != '/'
                    || path.indexOf('\0') >= 0) continue;
            query.check();
            ZimEntry entry = archive.find(namespace, path.substring(2), directory).orElse(null);
            if (entry == null) continue;
            TitleMatch match = TitleMatch.NONE;
            if (entry.title().length() <= 512) {
                String title = Normalizer.normalize(entry.title(), Normalizer.Form.NFC);
                if (literal.equals(title)) match = TitleMatch.EXACT;
                else if (literal.equalsIgnoreCase(title)) match = TitleMatch.IGNORING_CASE;
            }
            foundExact |= match != TitleMatch.NONE;
            Set<String> title = ZimTerms.titleWords(entry.title(), language);
            int extra = title.size();
            double bonus = 0;
            for (Term list : lists) {
                if (title.contains(list.word)) {
                    bonus += list.weight;
                    extra--;
                }
            }
            articles.add(new Article(entry, candidate.id, match, candidate.score + bonus / (1 + extra)));
        }
        articles.sort(BEST_FIRST);
        List<ZimEntry> result = new ArrayList<>();
        if (broad && !foundExact) {
            // A title can be outside the frequency shortlist of a very common term.
            // Only a whole title qualifies for this separate lookup, never a prefix.
            query.check();
            try {
                ZimTitles titles = archive.titles().orElse(null);
                if (titles != null) titles.exact(literal, canceled).ifPresent(result::add);
            } catch (ZimException invalidTitles) {
                // A broken optional title table must not disable full-text search.
            }
        }
        // Only the extra title is synthetic. The caller resolves redirects and
        // deduplicates article paths after receiving the ranked documents.
        long extraTitle = result.isEmpty() ? -1 : result.get(0).index();
        for (Article article : articles) {
            if (result.size() == limit) break;
            if (article.entry.index() == extraTitle) continue;
            result.add(article.entry);
        }
        query.check();
        return result;
    }

    private static String metadata(GlassIndex.Cursor cursor, String name) throws IOException {
        byte[] label = name.getBytes(UTF_8);
        byte[] key = new byte[label.length + 2];
        key[1] = (byte) 0xc0;
        System.arraycopy(label, 0, key, 2, label.length);
        return cursor.seek(key) ? string(cursor.value()) : "";
    }

    private static String string(ByteBuffer data) throws ZimException {
        return ZimInput.utf8(data.array(), 0, data.limit());
    }

    // Sortable positive integers have at least two bytes. Leading one bits add bytes.
    private static byte[] idKey(long id) throws ZimException {
        if (id < 1 || id > 0xffffffffL) throw invalid();
        int size = id < 1L << 15 ? 2 : id < 1L << 22 ? 3 : id < 1L << 29 ? 4 : 5;
        byte[] bytes = new byte[size];
        for (int i = size - 1; i >= 0; i--) {
            bytes[i] = (byte) id;
            id >>>= 8;
        }
        bytes[0] |= (byte) (0xff00 >>> (size - 2));
        return bytes;
    }

    /** Merge alternative spellings of a required word in document order without materializing either list. */
    private static final class Term {
        final String word;
        final List<Posting> postings = new ArrayList<>(2);
        final long frequency;
        final double weight;
        long id;
        double occurrences;

        Term(String word, String alternate, GlassIndex.Query query, long documents) throws IOException {
            this.word = word;
            add(query, word);
            if (alternate != null) add(query, alternate);
            // Estimate document frequency without walking the lists to count overlaps.
            long total = 0;
            for (Posting posting : postings) total += posting.frequency;
            frequency = total;
            weight = 1.0 + Math.log((Math.max(documents, frequency) + 1.0) / (frequency + 1.0));
        }

        private void add(GlassIndex.Query query, String spelling) throws IOException {
            byte[] key = spelling.getBytes(UTF_8);
            GlassIndex.Cursor cursor = query.terms();
            if (key.length <= 255 && cursor.seek(key)) postings.add(new Posting(cursor, key));
        }

        boolean advance(long target, GlassIndex.Query query) throws IOException {
            id = Long.MAX_VALUE;
            occurrences = 0;
            for (int i = 0; i < postings.size(); i++) {
                Posting posting = postings.get(i);
                if (!posting.advance(target, query)) continue;
                if (posting.id < id) {
                    id = posting.id;
                    occurrences = posting.occurrences;
                } else if (posting.id == id) {
                    occurrences += posting.occurrences;
                }
            }
            return id != Long.MAX_VALUE;
        }
    }

    private static final class Posting {
        final GlassIndex.Cursor cursor;
        final byte[] term;
        final long frequency;
        ByteBuffer data;
        long id;
        long occurrences;
        long last;
        boolean terminal;
        int chunks;

        Posting(GlassIndex.Cursor cursor, byte[] term) throws IOException {
            this.cursor = cursor;
            this.term = term;
            data = cursor.value();
            frequency = number(data);
            if (frequency > 0xffffffffL) throw invalid();
            number(data); // collection frequency
            start(number(data) + 1);
        }

        private void start(long first) throws ZimException {
            if (first <= last || first > 0xffffffffL || !data.hasRemaining()) throw invalid();
            id = first;
            int marker = data.get();
            if (marker != '0' && marker != '1') throw invalid();
            terminal = marker == '1';
            long delta = number(data);
            if (delta > 0xffffffffL - id) throw invalid();
            last = id + delta;
            occurrences = number(data);
        }

        boolean advance(long target, GlassIndex.Query query) throws IOException {
            while (target > last) {
                if (terminal || target > 0xffffffffL) return false;
                query.check();
                if (++chunks > 4096) throw ZimException.limit("Full-text search too broad");
                // Seek directly over common words when another list is sparse.
                if (target - last > 4096) {
                    byte[] suffix = idKey(target);
                    byte[] probe = Arrays.copyOf(term, term.length + 1 + suffix.length);
                    System.arraycopy(suffix, 0, probe, term.length + 1, suffix.length);
                    cursor.seekLaterChunk(probe);
                } else {
                    cursor.next();
                }
                long first = firstId();
                data = cursor.value();
                start(first);
            }
            int steps = 0;
            while (id < target) {
                if ((++steps & 127) == 0) query.check();
                long gap = number(data);
                if (gap >= last - id) throw invalid();
                id += gap + 1;
                occurrences = number(data);
            }
            return true;
        }

        private long firstId() throws ZimException {
            byte[] key = cursor.key();
            int length = key.length - term.length - 1;
            if (length < 2 || length > 5 || key[term.length] != 0) throw invalid();
            for (int i = 0; i < term.length; i++) if (term[i] != key[i]) throw invalid();
            long first = key[term.length + 1] & (127 >>> (length - 2));
            for (int i = term.length + 2; i < key.length; i++) first = first * 256 + (key[i] & 255);
            if (!Arrays.equals(idKey(first), Arrays.copyOfRange(key, term.length + 1, key.length))) throw invalid();
            return first;
        }
    }
}
