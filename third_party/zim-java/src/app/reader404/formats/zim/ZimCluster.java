/*
 * SPDX-License-Identifier: Apache-2.0
 * Adapted from dignifiedquire/zim src/cluster.rs and src/zim.rs.
 * 404reader bounds positional reads and blob extraction. See UPSTREAM.txt.
 */
package app.reader404.formats.zim;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;

/** Reads a bounded slice of an uncompressed cluster. */
final class ZimCluster {
    private record Region(long start, long end, int width, int codec) {}
    private final ZimInput input;
    private final ZimHeader header;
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

    ZimBlob open(ZimEntry entry, long limit) throws IOException {
        Region region = region(entry.cluster());
        if (region.codec > 1) {
            throw ZimException.unsupported("Unsupported ZIM compression " + region.codec);
        }
        return stored(region, entry.blob(), limit);
    }

    long extract(ZimEntry entry, OutputStream output, long limit) throws IOException {
        try (ZimBlob blob = open(entry, limit)) {
            return blob.writeTo(output);
        }
    }

    private ZimBlob stored(Region region, long blob, long limit) throws IOException {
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
        long length = stop - start;
        if (length > limit) throw ZimException.limit("Blob exceeds caller limit");
        return new ZimBlob(input, base + start, length);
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
