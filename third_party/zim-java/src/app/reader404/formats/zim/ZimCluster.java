/*
 * SPDX-License-Identifier: Apache-2.0
 * Adapted from dignifiedquire/zim src/cluster.rs and src/zim.rs.
 * 404reader bounds positional reads, decompression and caching. See UPSTREAM.txt.
 */
package app.reader404.formats.zim;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** Per-archive cluster reader. Stored ranges do not acquire the decoder lock. */
final class ZimCluster {
    static final int MAX_ENCODED = 18 * 1024 * 1024;
    static final int MAX_DECODED = 16 * 1024 * 1024;
    static final int MAX_BLOCKS = 4096;
    private static final int CACHE_BYTES = 2 * 1024 * 1024;

    private record Region(long start, long end, int width, int codec) {}
    private record Cached(long index, byte[] bytes) {}

    private final ZimInput input;
    private final ZimHeader header;
    private final ReentrantLock decoder = new ReentrantLock(true);
    private volatile Cached cached;

    ZimCluster(ZimInput input, ZimHeader header) {
        this.input = input;
        this.header = header;
    }

    private Region region(long cluster) throws IOException {
        long pointer = header.clustersAt() + cluster * 8;
        long at = input.read(pointer, 8).getLong();
        long end = header.dataEnd(at, input.end);
        if (cluster + 1 < header.clusters()) {
            long next = input.read(pointer + 8, 8).getLong();
            if (next <= at || next > end) throw ZimException.invalid("Invalid cluster boundary");
            end = next;
        }
        int flags = Byte.toUnsignedInt(input.read(at, 1).get());
        int width = (flags & 0x10) == 0 ? 4 : 8;
        if ((flags & 0xe0) != 0 || (width == 8 && header.major() < 6)) {
            throw ZimException.invalid("Invalid cluster flags");
        }
        return new Region(at + 1, end, width, flags & 0x0f);
    }

    private interface BlobAction<T> {
        T apply(ZimBlob blob) throws IOException;
    }

    ZimBlob open(ZimEntry entry, long limit, ZimInput read) throws IOException {
        return withBlob(entry, limit, read, blob -> blob);
    }

    long extract(ZimEntry entry, OutputStream output, long limit) throws IOException {
        return withBlob(entry, limit, input, blob -> {
            try (blob) {
                return blob.writeTo(output);
            }
        });
    }

    private <T> T withBlob(ZimEntry entry, long limit, ZimInput read, BlobAction<T> action)
            throws IOException {
        read.checkOpen();
        Region region = region(entry.cluster());
        if (region.codec <= 1) return action.apply(stored(region, entry.blob(), limit, read));
        if (region.codec != 4 && region.codec != 5) {
            throw ZimException.unsupported("Unsupported ZIM compression " + region.codec);
        }

        // Limit live histories even when the caller's output stream is slow.
        if (decoder.isHeldByCurrentThread()) throw new IOException("Nested ZIM decompression");
        try {
            while (!decoder.tryLock(50, TimeUnit.MILLISECONDS)) read.checkOpen();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("ZIM read interrupted");
        }
        try {
            read.checkOpen();
            ByteBuffer data = decoded(region, entry.cluster(), read);
            int width = region.width;
            long first = offset(data, width);
            checkIndex(first, width, data.limit(), entry.blob());
            data.position((int) (entry.blob() * width));
            int start = (int) offset(data, width);
            int length = (int) offset(data, width) - start;
            if (length > limit) throw ZimException.limit("Blob exceeds caller limit");

            data.position(start);
            data.limit(start + length);
            return action.apply(new ZimBlob(read, data));
        } finally {
            decoder.unlock();
        }
    }

    private ByteBuffer decoded(Region region, long index, ZimInput read) throws IOException {
        Cached previous = cached;
        if (previous != null && previous.index == index) {
            return ByteBuffer.wrap(previous.bytes).order(ByteOrder.LITTLE_ENDIAN);
        }
        ByteBuffer data = region.codec == 4
                ? ZimXz.decode(read, region.start, region.end)
                : new ZimZstd(read, region.start, region.end).decode();
        data.order(ByteOrder.LITTLE_ENDIAN);
        int width = region.width;
        if (data.limit() < 2 * width) throw ZimException.invalid("Truncated blob table");
        long first = offset(data, width);
        checkIndex(first, width, data.limit(), 0);
        long last = first;
        while (data.position() < first) {
            if ((data.position() & 0x7fff) == 0) read.checkOpen();
            long next = offset(data, width);
            if (next < last || next > data.limit()) throw ZimException.invalid("Invalid blob range");
            last = next;
        }
        if (last != data.limit()) throw ZimException.invalid("Wrong decoded cluster length");
        data.rewind();
        if (data.limit() <= CACHE_BYTES) {
            byte[] bytes = data.capacity() == data.limit() ? data.array() : Arrays.copyOf(data.array(), data.limit());
            synchronized (this) {
                read.checkOpen();
                cached = new Cached(index, bytes);
            }
            return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        }
        return data;
    }

    synchronized void clear() {
        cached = null;
    }

    int cachedBytes() {
        Cached current = cached;
        return current == null ? 0 : current.bytes.length;
    }

    record Range(long start, long length) {}

    /** Indexes must support random reads, even when larger than the decoder budget. */
    Range storedRange(ZimEntry entry) throws IOException {
        Region region = region(entry.cluster());
        if (region.codec > 1) throw ZimException.unsupported("Non-seekable index");
        return range(region, entry.blob());
    }

    private ZimBlob stored(Region region, long blob, long limit, ZimInput read) throws IOException {
        Range bytes = range(region, blob);
        if (bytes.length > limit) throw ZimException.limit("Blob exceeds caller limit");
        return new ZimBlob(read, bytes.start, bytes.length);
    }

    private Range range(Region region, long blob) throws IOException {
        long base = region.start;
        long size = region.end - base;
        int width = region.width;
        if (size < 2L * width) throw ZimException.invalid("Truncated blob table");
        long first = offset(input.read(base, width), width);
        checkIndex(first, width, size, blob);
        ByteBuffer pair = input.read(base + blob * width, 2 * width);
        long start = offset(pair, width);
        long stop = offset(pair, width);
        if (start < first || stop < start || stop > size) throw ZimException.invalid("Invalid blob range");
        return new Range(base + start, stop - start);
    }

    private static void checkIndex(long first, int width, long size, long blob) throws ZimException {
        // The first offset is the table length, including the final sentinel.
        if (first < 2L * width || first > size || first % width != 0 || blob >= first / width - 1) {
            throw ZimException.invalid("Invalid blob table or index");
        }
    }

    private static long offset(ByteBuffer data, int width) {
        return width == 8 ? data.getLong() : Integer.toUnsignedLong(data.getInt());
    }
}
