/*
 * SPDX-License-Identifier: Apache-2.0
 * Java adaptation of dignifiedquire/zim src/directory_entry.rs.
 * 404reader bounds the record, validates targets and returns immutable values.
 * See UPSTREAM.txt.
 */
package app.reader404.formats.zim;

import java.io.IOException;
import java.nio.ByteBuffer;

/** A path is an archive key. Redirects have no MIME type and use -1 for cluster and blob. */
public record ZimEntry(long index, char namespace, String path, String title, String mimeType,
        long redirectIndex, long cluster, long blob) {
    private static final int MIN_RECORD = 14; // Redirect header and two terminators.
    private static final int RECORD_LIMIT = 64 * 1024;

    public boolean isRedirect() { return redirectIndex >= 0; }

    static ZimEntry read(ZimInput input, ZimHeader header, long index) throws IOException {
        if (index < 0 || index >= header.entries()) throw ZimException.invalid("Invalid entry index");
        ByteBuffer pointers = input.read(header.pathsAt() + index * 8, index + 1 < header.entries() ? 16 : 8);
        long at = pointers.getLong();
        long available = header.dataEnd(at, input.end) - at;
        int maximum = (int) Math.min(available, RECORD_LIMIT);
        if (maximum < MIN_RECORD) throw ZimException.invalid("Truncated directory entry");

        // Most writers pack records in path order. The next pointer is only a
        // read-size hint: records can be out of order or separated by padding.
        int window = Math.min(512, maximum);
        int size = window;
        if (pointers.hasRemaining()) {
            long next = pointers.getLong();
            if (next > at && next - at >= MIN_RECORD && next - at < window) size = (int) (next - at);
        }
        while (true) {
            ByteBuffer data = input.read(at, size);
            int type = Short.toUnsignedInt(data.getShort(0));
            int parameters = Byte.toUnsignedInt(data.get(2));
            char namespace = (char) Byte.toUnsignedInt(data.get(3));
            boolean redirect = type == 0xffff;
            if (type == 0xfffe || type == 0xfffd) {
                throw ZimException.unsupported("Retired ZIM entry type");
            }
            if (!redirect && type >= header.mimeTypes().size()) {
                throw ZimException.invalid("Unknown MIME type");
            }

            byte[] raw = data.array();
            int start = redirect ? 12 : 16;
            int pathEnd = terminator(raw, start);
            int titleEnd = terminator(raw, pathEnd + 1);
            if (titleEnd + 1 + parameters > size) {
                if (size < maximum) {
                    size = size < window ? window : Math.min(size * 2, maximum);
                    continue;
                }
                if (available > maximum) throw ZimException.limit("Directory record exceeds 64 KiB");
                throw ZimException.invalid("Truncated path, title or parameters");
            }
            String path = ZimInput.utf8(raw, start, pathEnd);
            String title = titleEnd == pathEnd + 1 ? path : ZimInput.utf8(raw, pathEnd + 1, titleEnd);
            long target = Integer.toUnsignedLong(data.getInt(8));
            if (redirect) {
                if (target >= header.entries()) throw ZimException.invalid("Invalid redirect target");
                return new ZimEntry(index, namespace, path, title, "", target, -1, -1);
            }
            if (target >= header.clusters()) throw ZimException.invalid("Invalid cluster index");
            return new ZimEntry(index, namespace, path, title, header.mimeTypes().get(type),
                    -1, target, Integer.toUnsignedLong(data.getInt(12)));
        }
    }

    private static int terminator(byte[] bytes, int from) {
        for (int i = from; i < bytes.length; i++) if (bytes[i] == 0) return i;
        return bytes.length;
    }
}
