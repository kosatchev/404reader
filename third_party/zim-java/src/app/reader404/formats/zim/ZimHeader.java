/*
 * SPDX-License-Identifier: Apache-2.0
 * Adapted from dignifiedquire/zim src/zim.rs. 404reader validates ranges
 * before positional reads and bounds the MIME list. See UPSTREAM.txt.
 */
package app.reader404.formats.zim;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

record ZimHeader(int major, int minor, UUID uuid, long entries, long clusters,
        long pathsAt, long titlesAt, long clustersAt, long mainPage, List<String> mimeTypes, long dataStart) {
    private static final int SIZE = 80;
    private static final int MIME_LIMIT = 64 * 1024;

    static ZimHeader read(ZimInput input) throws IOException {
        ByteBuffer h = input.read(0, SIZE);
        if (h.getInt(0) != 0x044d495a) throw ZimException.invalid("Invalid ZIM signature");
        int major = Short.toUnsignedInt(h.getShort(4));
        int minor = Short.toUnsignedInt(h.getShort(6));
        if (major != 5 && major != 6) throw ZimException.unsupported("ZIM version " + major);
        long entries = Integer.toUnsignedLong(h.getInt(24));
        long clusters = Integer.toUnsignedLong(h.getInt(28));
        if ((entries == 0) != (clusters == 0) || clusters > entries) {
            throw ZimException.invalid("Inconsistent ZIM entry and cluster counts");
        }
        long pathsAt = h.getLong(32);
        // Optional legacy list. A bad title index must not prevent ordinary page reads.
        long titlesAt = h.getLong(40);
        long clustersAt = h.getLong(48);
        if (h.getLong(56) != SIZE || h.getLong(72) != input.end) {
            throw ZimException.invalid("Invalid MIME list or checksum position");
        }
        // Both counts are unsigned 32-bit values. Check by subtraction before adding offsets.
        if (pathsAt <= SIZE || pathsAt > input.end - entries * 8
                || clustersAt <= SIZE || clustersAt > input.end - clusters * 8
                || (entries != 0 && pathsAt < clustersAt + clusters * 8 && clustersAt < pathsAt + entries * 8)) {
            throw ZimException.invalid("Invalid ZIM pointer tables");
        }
        long main = Integer.toUnsignedLong(h.getInt(64));
        if (main == 0xffff_ffffL) main = -1;
        if (main >= entries) throw ZimException.invalid("Main page is outside the directory");

        h.order(ByteOrder.BIG_ENDIAN); // The UUID is a sequence of 16 bytes.
        UUID uuid = new UUID(h.getLong(8), h.getLong(16));
        long available = Math.min(pathsAt, clustersAt) - SIZE;
        int maximum = (int) Math.min(MIME_LIMIT, available);
        byte[] bytes = new byte[0];
        List<String> types = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < maximum; i++) {
            if (i == bytes.length) {
                int next = Math.min(maximum, Math.max(256, i * 2));
                bytes = Arrays.copyOf(bytes, next);
                input.read(SIZE + i, next - i).get(bytes, i, next - i);
            }
            if (bytes[i] != 0) continue;
            if (i == start) {
                return new ZimHeader(major, minor, uuid, entries, clusters, pathsAt, titlesAt, clustersAt,
                        main, types, SIZE + i + 1L);
            }
            types.add(ZimInput.utf8(bytes, start, i));
            start = i + 1;
        }
        if (available > MIME_LIMIT) throw ZimException.limit("MIME list exceeds 64 KiB");
        throw ZimException.invalid("Unterminated MIME list");
    }

    /** Stop before the next known table even when the last cluster precedes it. */
    long dataEnd(long at, long end) throws ZimException {
        if (at < dataStart || at >= end
                || (at >= pathsAt && at < pathsAt + entries * 8)
                || (at >= clustersAt && at < clustersAt + clusters * 8)) {
            throw ZimException.invalid("Invalid directory or cluster pointer");
        }
        if (pathsAt > at) end = Math.min(end, pathsAt);
        if (clustersAt > at) end = Math.min(end, clustersAt);
        return end;
    }
}
