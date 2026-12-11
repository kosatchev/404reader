/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.rar;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.Arrays;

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
    private long nextFilter = Long.MAX_VALUE;

    LzWindow(RarLimits limits, Runnable check) { this.limits = limits; this.check = check; }

    void begin(RarEntry entry, OutputStream output) throws IOException {
        begin(entry, output, entry.dictionarySize());
    }

    void begin(RarEntry entry, OutputStream output, long dictionary) throws IOException {
        check.run();
        if (dictionary <= 0 || dictionary > limits.dictionaryBytes()) throw RarException.limit("Dictionary limit");
        if (!entry.solid()) { history = 0; at = 0; }
        if (window != null && entry.solid() && history != 0) {
            // A header declares the minimum required dictionary. Retain the already
            // allocated solid history when later headers require less capacity.
            if (dictionary > window.length) throw RarException.unsupported("Growing a solid dictionary size");
        } else if (window == null || window.length != dictionary) {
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
        nextFilter = Long.MAX_VALUE;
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
        nextFilter = filters.peekFirst().start();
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
        nextFilter = Long.MAX_VALUE;
    }

    void literal(int value) throws IOException {
        if ((produced & 65535) == 0) check.run();
        if (produced >= entry.size()) throw RarException.limit("Output exceeds declared member size");
        remember(value);
        if (produced >= nextFilter) {
            beginFilter();
            filterData[filterAt++] = (byte) value;
            if (filterAt == filterData.length) finishFilter();
        } else staging[staged++] = (byte) value;
        produced++;
        if (staged == staging.length) flush();
    }

    void match(long distance, int size) throws IOException {
        if (distance <= 0 || size < 0 || size > 65536) {
            throw RarException.invalid("Invalid LZ match");
        }
        boolean zero = distance > window.length || distance > history;
        while (size > 0) {
            boolean visible = produced < entry.size();
            int count = visible ? outputSpan(size) : Math.min(size, window.length - at);
            copy(distance, zero, count);
            if (visible) append(count);
            else advance(count); // A final match's overrun remains raw solid history only.
            size -= count;
        }
    }

    void literals(byte[] data, int size) throws IOException {
        if (size < 0 || size > data.length || size > entry.size() - produced) {
            throw RarException.limit("Output exceeds declared member size");
        }
        for (int offset = 0; offset < size;) {
            int count = outputSpan(size - offset);
            System.arraycopy(data, offset, window, at, count);
            append(count);
            offset += count;
        }
    }

    private int outputSpan(int requested) throws IOException {
        if ((produced & 65535) == 0) check.run();
        int count = (int) Math.min(Math.min(requested, window.length - at), entry.size() - produced);
        count = Math.min(count, 65536 - (int) (produced & 65535));
        if (produced >= nextFilter) {
            beginFilter();
            return Math.min(count, filterData.length - filterAt);
        }
        count = (int) Math.min(count, nextFilter - produced);
        return Math.min(count, staging.length - staged);
    }

    private void append(int count) throws IOException {
        int start = at;
        advance(count);
        if (produced >= nextFilter) {
            System.arraycopy(window, start, filterData, filterAt, count);
            filterAt += count;
            if (filterAt == filterData.length) finishFilter();
        } else {
            System.arraycopy(window, start, staging, staged, count);
            staged += count;
        }
        produced += count;
        if (staged == staging.length) flush();
    }

    private void advance(int count) {
        at += count;
        if (at == window.length) at = 0;
        history = Math.min(window.length, history + count);
    }

    /** Fill one contiguous dictionary span, expanding overlapping matches in growing chunks. */
    private void copy(long distance, boolean zero, int count) {
        if (zero) {
            Arrays.fill(window, at, at + count, (byte) 0);
            return;
        }
        int source = at - (int) distance;
        if (source < 0) source += window.length;
        if (distance == 1) {
            Arrays.fill(window, at, at + count, window[source]);
            return;
        }
        int seed = (int) Math.min(distance, count);
        int first = Math.min(seed, window.length - source);
        System.arraycopy(window, source, window, at, first);
        if (first < seed) System.arraycopy(window, 0, window, at + first, seed - first);
        for (int copied = seed; copied < count;) {
            int length = Math.min(copied, count - copied);
            System.arraycopy(window, at, window, at + copied, length);
            copied += length;
        }
    }

    private void beginFilter() throws IOException {
        if (filterData != null) return;
        flush();
        filterData = new byte[filters.peekFirst().length()];
        filterAt = 0;
    }

    private void finishFilter() throws IOException {
        LzFilter filter = filters.removeFirst();
        filter.apply(filterData, check);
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
        nextFilter = filters.isEmpty() ? Long.MAX_VALUE : filters.peekFirst().start();
    }

    private void remember(int value) {
        window[at++] = (byte) value;
        if (at == window.length) at = 0;
        if (history < window.length) history++;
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
