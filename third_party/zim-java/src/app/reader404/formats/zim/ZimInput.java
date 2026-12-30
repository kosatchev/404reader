/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.ClosedChannelException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/** Positional reads. Only small parser-controlled windows are ever allocated. */
final class ZimInput {
    private final ZimSource channel;
    private final BooleanSupplier canceled;
    private final long base;
    private final AtomicLong bytesRead;
    final long end;

    ZimInput(ZimSource channel, BooleanSupplier canceled) throws IOException {
        this(channel, 0, channel.size(), canceled);
    }

    ZimInput(ZimSource channel, long base, long length, BooleanSupplier canceled) throws IOException {
        this.channel = channel;
        this.bytesRead = new AtomicLong();
        this.canceled = canceled;
        this.base = base;
        checkOpen();
        if (base < 0 || length < 96 || base > channel.size() - length) {
            throw ZimException.invalid("Invalid ZIM file range or truncated header");
        }
        end = length - 16; // The trailer is outside all addressable data.
    }

    /** Borrow the same range and byte counter with a cancellation signal local to one stream. */
    ZimInput(ZimInput owner, BooleanSupplier stopped) throws IOException {
        channel = owner.channel;
        base = owner.base;
        end = owner.end;
        bytesRead = owner.bytesRead;
        canceled = () -> owner.canceled.getAsBoolean() || stopped.getAsBoolean();
        checkOpen();
    }

    long bytesRead() { return bytesRead.get(); }

    void checkOpen() throws IOException {
        if (!channel.isOpen()) throw new ClosedChannelException();
        if (Thread.currentThread().isInterrupted() || canceled.getAsBoolean()) {
            throw new CancellationException("ZIM read canceled");
        }
    }

    ByteBuffer read(long at, int length) throws IOException {
        ByteBuffer data = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        fill(at, data);
        data.flip();
        return data;
    }

    private void fill(long at, ByteBuffer buffer) throws IOException {
        if (at < 0 || at > end - buffer.remaining()) throw ZimException.invalid("Invalid read range");
        readFully(at, buffer);
    }

    private void readFully(long at, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) {
            checkOpen();
            int n = channel.read(buffer, base + at);
            if (n < 0) throw ZimException.invalid("Truncated archive");
            if (n == 0) throw new IOException("ZIM input made no progress");
            bytesRead.addAndGet(n);
            at += n;
        }
    }

    byte[] trailer() throws IOException {
        ByteBuffer bytes = ByteBuffer.allocate(16);
        readFully(end, bytes);
        return bytes.array();
    }

    /** A decoder may close this bounded positional view without closing the archive. */
    InputStream stream(long start, long stop, long byteLimit) throws ZimException {
        if (start < 0 || start > stop || stop > end) throw ZimException.invalid("Invalid stream range");
        return new InputStream() {
            private final byte[] one = new byte[1];
            private long consumed;

            @Override public int read() throws IOException {
                return read(one, 0, 1) == -1 ? -1 : one[0] & 255;
            }

            @Override public int read(byte[] bytes, int off, int len) throws IOException {
                ByteBuffer target = ByteBuffer.wrap(bytes, off, len);
                if (len == 0) return 0;
                long at = start + consumed;
                if (at == stop) return -1;
                if (consumed == byteLimit) throw ZimException.limit("Compressed cluster exceeds input limit");
                int n = (int) Math.min(stop - at, Math.min(len, byteLimit - consumed));
                target.limit(off + n);
                fill(at, target);
                consumed += n;
                return n;
            }
        };
    }

    // The ZIM format specifies MD5 over all bytes preceding the trailer.
    boolean verifyChecksum(BooleanSupplier stopped) throws IOException {
        MessageDigest checksum;
        try {
            checksum = MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException missing) {
            throw new IOException("ZIM checksum unavailable", missing);
        }
        ByteBuffer block = ByteBuffer.allocate(64 * 1024);
        for (long position = 0; position < end; ) {
            if (stopped.getAsBoolean()) throw new CancellationException("ZIM verification canceled");
            block.clear();
            block.limit((int) Math.min(end - position, block.capacity()));
            fill(position, block);
            checksum.update(block.array(), 0, block.limit());
            position += block.limit();
        }
        if (stopped.getAsBoolean()) throw new CancellationException("ZIM verification canceled");
        return MessageDigest.isEqual(checksum.digest(), trailer());
    }

    static String utf8(byte[] bytes, int start, int end) throws ZimException {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(bytes, start, end - start)).toString();
        } catch (CharacterCodingException e) {
            throw ZimException.invalid("Invalid UTF-8 in ZIM metadata");
        }
    }
}
