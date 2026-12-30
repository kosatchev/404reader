/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** A borrowed, positional view of a ZIM title pointer list. No copy of the index is retained. */
public final class ZimTitles {
    public enum Source { V1, V0, HEADER }
    private final ZimArchive archive;
    private final ZimInput input;
    private final long start;
    private final long size;
    private final char namespace;
    private final Source source;

    private ZimTitles(ZimArchive archive, ZimInput input, long start, long size, Source source) {
        this.archive = archive;
        this.input = input;
        this.start = start;
        this.size = size;
        this.source = source;
        namespace = archive.majorVersion() == 6 && archive.minorVersion() >= 1 ? 'C' : 'A';
    }

    static Optional<ZimTitles> open(ZimArchive archive, ZimInput input, ZimHeader h, ZimCluster clusters)
            throws IOException {
        for (int version = 1; version >= 0; version--) {
            try {
                ZimEntry item = archive.find('X', "listing/titleOrdered/v" + version).orElse(null);
                if (item == null || item.isRedirect()) continue;
                ZimCluster.Range bytes = clusters.storedRange(item);
                long count = bytes.length() / 4;
                if (bytes.length() % 4 != 0 || count == 0 || count > h.entries()) continue;
                if (version == 0 && count != h.entries()) continue;
                return Optional.of(new ZimTitles(archive, input, bytes.start(), count,
                        version == 1 ? Source.V1 : Source.V0));
            } catch (ZimException invalidList) {
                // Older archives can also contain a separate, usable table.
            }
        }
        long at = h.titlesAt();
        if (at < h.dataStart() || h.entries() == 0 || at > input.end - h.entries() * 4) {
            return Optional.empty();
        }
        long end = at + h.entries() * 4;
        if ((at < h.pathsAt() + h.entries() * 8 && h.pathsAt() < end)
                || (at < h.clustersAt() + h.clusters() * 8 && h.clustersAt() < end)) {
            return Optional.empty();
        }
        return Optional.of(new ZimTitles(archive, input, at, h.entries(), Source.HEADER));
    }

    public Source source() { return source; }
    public long size() { return size; }

    /** Separate probes preserve the original unsigned byte order of the stored keys. */
    public static List<String> variants(String text) {
        Set<String> keys = new LinkedHashSet<>();
        if (!text.isEmpty() && text.length() <= 1024) {
            String lower = text.toLowerCase(Locale.ROOT);
            int first = lower.codePointAt(0);
            String capitalized = new String(Character.toChars(Character.toTitleCase(first)))
                    + lower.substring(Character.charCount(first));
            for (String value : new String[]{text, capitalized, lower, text.toUpperCase(Locale.ROOT)}) {
                keys.add(value);
                keys.add(Normalizer.normalize(value, Normalizer.Form.NFC));
                keys.add(Normalizer.normalize(value, Normalizer.Form.NFD));
            }
        }
        keys.removeIf(key -> key.length() > 1024);
        return new ArrayList<>(keys);
    }

    Optional<ZimEntry> exact(String text, BooleanSupplier canceled) throws IOException {
        for (String key : variants(text)) {
            List<ZimEntry> found = prefix(key, 1, canceled);
            if (!found.isEmpty() && found.get(0).title().equals(key)) return Optional.of(found.get(0));
        }
        return Optional.empty();
    }

    private ZimEntry entry(long position, BooleanSupplier canceled) throws IOException {
        if (canceled.getAsBoolean()) throw new CancellationException("Title lookup canceled");
        long index = Integer.toUnsignedLong(input.read(start + position * 4, 4).getInt());
        ZimEntry entry = archive.entry(index);
        if (source == Source.V1 && entry.namespace() != namespace) {
            throw ZimException.invalid("Invalid article namespace in title list");
        }
        return entry;
    }

    /**
     * Match the original case and accents. Return raw entries so a redirect keeps its own title.
     * Full lists are sorted by namespace, then by unsigned UTF-8 bytes within each namespace.
     */
    public List<ZimEntry> prefix(String text, int limit, BooleanSupplier canceled) throws IOException {
        input.checkOpen();
        if (limit < 1 || limit > 64 || text.length() > 1024) throw new IllegalArgumentException();
        List<ZimEntry> matches = new ArrayList<>();
        if (text.isEmpty()) return matches;
        byte[] key = text.getBytes(StandardCharsets.UTF_8);
        long low = 0, high = size;
        while (low < high) {
            long mid = low + (high - low) / 2;
            ZimEntry current = entry(mid, canceled);
            int order = Character.compare(current.namespace(), namespace);
            if (order == 0) order = ZimArchive.compareUtf8(current.title(), key);
            if (order < 0) low = mid + 1;
            else high = mid;
        }
        for (long i = low; i < size && matches.size() < limit; i++) {
            ZimEntry current = entry(i, canceled);
            if (current.namespace() != namespace || !current.title().startsWith(text)) break;
            matches.add(current);
        }
        return matches;
    }
}
