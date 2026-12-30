/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;

/** A short excerpt of plain article text. Ranges use UTF-16 offsets with an exclusive end. */
public record ZimSnippet(String text, List<Range> highlights) {
    public record Range(int start, int end) {}
    private record Match(int start, int end, int mask) {}
    private static final int MAX_TEXT = 8192;
    private static final int MAX_WORDS = 512;
    private static final int WIDTH = 88;
    private static final int LEADING = 16;

    /** Use the same language, word boundaries and alternative keys as the Glass query. */
    public static Optional<ZimSnippet> find(String body, String query, String language, BooleanSupplier canceled)
            throws ZimException {
        if (query.length() > 128) throw new IllegalArgumentException();
        Map<String, String> terms = ZimTerms.words(query, language);
        if (terms.isEmpty()) return Optional.empty();
        int length = Math.min(MAX_TEXT, body.length());
        if (length > 0 && Character.isHighSurrogate(body.charAt(length - 1))) length--;
        String text = Normalizer.normalize(body.substring(0, length), Normalizer.Form.NFC);
        Matcher words = ZimTerms.tokens(text);
        List<Match> matches = new ArrayList<>();
        int first = -1;
        for (int i = 0; i < MAX_WORDS && words.find(); i++) {
            if ((i & 15) == 0 && canceled.getAsBoolean()) throw new CancellationException();
            if (first >= 0 && words.start() >= first + WIDTH) break;
            if (words.end() - words.start() > WIDTH - LEADING) continue;
            String original = words.group().toLowerCase(Locale.ROOT);
            String key = ZimTerms.stem(original, language);
            String other = ZimTerms.alternate(original, key, language);
            int mask = 0, bit = 1;
            for (Map.Entry<String, String> term : terms.entrySet()) {
                if (key.equals(term.getKey()) || key.equals(term.getValue())
                        || other != null && (other.equals(term.getKey()) || other.equals(term.getValue()))) {
                    mask |= bit;
                }
                bit <<= 1;
            }
            if (mask == 0) continue;
            matches.add(new Match(words.start(), words.end(), mask));
            if (terms.size() == 1 && first < 0) first = words.start();
        }
        if (matches.isEmpty()) return Optional.empty();

        // Prefer the earliest short passage containing the most distinct query words.
        int anchor = matches.get(0).start;
        int best = 0;
        for (int i = 0; i < matches.size() && best < terms.size(); i++) {
            int start = matches.get(i).start;
            int mask = 0;
            for (int j = i; j < matches.size() && matches.get(j).end <= start + WIDTH - LEADING; j++) {
                mask |= matches.get(j).mask;
            }
            if (Integer.bitCount(mask) > best) {
                best = Integer.bitCount(mask);
                anchor = start;
            }
        }
        int start = Math.max(0, anchor - LEADING);
        if (start > 0) {
            while (start < anchor && !Character.isWhitespace(text.charAt(start - 1))) start++;
        }
        int end = Math.min(start + WIDTH, text.length());
        if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) end--;
        String prefix = start > 0 ? "…" : "";
        String suffix = end < text.length() || length < body.length() ? "…" : "";
        List<Range> ranges = new ArrayList<>();
        for (Match match : matches) {
            if (match.start >= start && match.end <= end) {
                int offset = prefix.length() - start;
                ranges.add(new Range(match.start + offset, match.end + offset));
            }
        }
        return Optional.of(new ZimSnippet(prefix + text.substring(start, end) + suffix,
                Collections.unmodifiableList(ranges)));
    }
}
