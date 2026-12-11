/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.rar;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;

/** Bounded raw LZ history and output staging shared by the format-specific readers. */
final class LzWindow implements Closeable {
    private final RarLimits limits;
    private final Runnable check;
    private byte[] window;
    private int at;
    private long history;
    private final byte[] staging = new byte[65536];
    private int staged;
    private long produced;
    private RarEntry entry;
    private OutputStream output;
    private RarChecksums checksums;
    private final ArrayDeque<LzFilter> filters = new ArrayDeque<>();
    private byte[] filterData;
    private int filterAt;
    private int filterRecords;
    private long filterEnd;

    LzWindow(RarLimits limits, Runnable check) { this.limits = limits; this.check = check; }

    void begin(RarEntry entry, OutputStream output) throws IOException {
        begin(entry, output, entry.dictionarySize());
    }

    void begin(RarEntry entry, OutputStream output, long dictionary) throws IOException {
        check.run();
        if (dictionary <= 0 || dictionary > limits.dictionaryBytes()) throw RarException.limit("Dictionary limit");
        if (!entry.solid()) { history = 0; at = 0; }
        if (window == null || window.length != dictionary) {
            if (entry.solid() && history != 0) throw RarException.unsupported("Changing a solid dictionary size");
            window = null;
            window = new byte[(int) dictionary];
        }
        this.entry = entry;
        this.output = output;
        produced = 0;
        staged = 0;
        checksums = new RarChecksums(entry);
        filters.clear();
        filterData = null;
        filterAt = filterRecords = 0;
        filterEnd = 0;
    }

    long produced() { return produced; }

    void filter(LzFilter filter) throws RarException {
        if (++filterRecords > 8192 || filter.length() > 4 * 1024 * 1024) {
            throw RarException.limit("RAR filter resource limit");
        }
        if (filter.start() < produced || filter.start() > entry.size()
                || filter.length() < 0 || filter.length() > entry.size() - filter.start()) {
            throw RarException.invalid("Invalid RAR filter bounds");
        }
        if (filter.length() == 0) return;
        LzFilter previous = filters.peekLast();
        boolean chained = previous != null && previous.start() == filter.start() && previous.length() == filter.length();
        if (filter.start() < filterEnd && !chained) throw RarException.invalid("Partially overlapping filters");
        filterEnd = filter.start() + filter.length();
        filters.addLast(filter);
    }

    void clearFilters() throws IOException {
        if (filterData != null) {
            flush();
            for (int offset = 0; offset < filterAt; offset += 65536) {
                check.run();
                int count = Math.min(65536, filterAt - offset);
                output.write(filterData, offset, count);
                checksums.update(filterData, offset, count);
            }
        }
        filters.clear(); filterData = null; filterAt = 0; filterEnd = 0;
    }

    void literal(int value) throws IOException {
        if ((produced & 65535) == 0) check.run();
        if (produced >= entry.size()) throw RarException.limit("Output exceeds declared member size");
        remember(value);
        LzFilter filter = filters.peekFirst();
        if (filter != null && produced >= filter.start()) {
            if (filterData == null) {
                flush();
                filterData = new byte[filter.length()];
                filterAt = 0;
            }
            filterData[filterAt++] = (byte) value;
            if (filterAt == filterData.length) {
                filter.apply(filterData, check);
                filters.removeFirst();
                while (!filters.isEmpty() && filters.peekFirst().start() == filter.start()
                        && filters.peekFirst().length() == filterData.length) {
                    filters.removeFirst().apply(filterData, check);
                }
                for (int offset = 0; offset < filterData.length; offset += 65536) {
                    check.run();
                    int count = Math.min(65536, filterData.length - offset);
                    output.write(filterData, offset, count);
                    checksums.update(filterData, offset, count);
                }
                filterData = null;
            }
        } else staging[staged++] = (byte) value;
        produced++;
        if (staged == staging.length) flush();
    }

    void match(long distance, int size) throws IOException {
        if (distance <= 0 || size < 0 || size > 65536) {
            throw RarException.invalid("Invalid LZ match");
        }
        boolean zero = distance > window.length || distance > history;
        for (int i = 0; i < size; i++) {
            int value = 0;
            if (!zero) {
                int source = at - (int) distance;
                if (source < 0) source += window.length;
                value = window[source] & 255;
            }
            if (produced < entry.size()) literal(value);
            else remember(value); // A final match's overrun remains raw solid history only.
        }
    }

    private void remember(int value) {
        window[at++] = (byte) value;
        if (at == window.length) at = 0;
        history = Math.min(window.length, history + 1);
    }

    void finish() throws IOException {
        if (produced != entry.size()) throw RarException.invalid("Decoded member length mismatch");
        if (!filters.isEmpty() || filterData != null) throw RarException.invalid("Incomplete RAR filter");
        flush();
        checksums.finish();
        output = null;
        entry = null;
    }

    private void flush() throws IOException {
        check.run();
        output.write(staging, 0, staged);
        checksums.update(staging, 0, staged);
        staged = 0;
    }

    @Override public void close() { window = null; output = null; entry = null; filterData = null; filters.clear(); }
}
