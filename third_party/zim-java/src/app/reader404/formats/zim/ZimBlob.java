/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;

/** A stored range or a read-only window in a validated, decoded cluster. */
public final class ZimBlob extends InputStream {
    private final long length;
    private final byte[] one = new byte[1];
    private ZimInput owner;
    private InputStream stored;
    private ByteBuffer decoded;

    ZimBlob(ZimInput owner, long start, long length) throws IOException {
        this.owner = owner;
        this.length = length;
        stored = owner.stream(start, start + length, length);
    }

    ZimBlob(ZimInput owner, ByteBuffer decoded) {
        this.owner = owner;
        length = decoded.remaining();
        this.decoded = decoded.asReadOnlyBuffer();
    }

    public long length() { return length; }
    public int retainedBytes() { return decoded == null ? 0 : decoded.capacity(); }

    @Override public int read() throws IOException {
        return read(one, 0, 1) == -1 ? -1 : one[0] & 255;
    }

    @Override public int read(byte[] bytes, int off, int len) throws IOException {
        if (owner == null) throw new IOException("ZIM resource closed");
        owner.checkOpen();
        if (off < 0 || len < 0 || off > bytes.length - len) throw new IndexOutOfBoundsException();
        if (len == 0) return 0;
        // Keep individual requests bounded even for callers with very large buffers.
        len = Math.min(len, 64 * 1024);
        if (stored != null) return stored.read(bytes, off, len);
        if (!decoded.hasRemaining()) return -1;
        int n = Math.min(len, decoded.remaining());
        decoded.get(bytes, off, n);
        return n;
    }

    long writeTo(OutputStream output) throws IOException {
        byte[] buffer = new byte[(int) Math.min(length, 32 * 1024)];
        for (long left = length; left > 0; ) {
            int n = read(buffer);
            if (n <= 0) throw ZimException.invalid("Truncated blob");
            output.write(buffer, 0, n);
            left -= n;
        }
        return length;
    }

    @Override public void close() {
        owner = null;
        stored = null;
        decoded = null;
    }
}
