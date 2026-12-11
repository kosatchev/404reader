/*
 * SPDX-License-Identifier: Apache-2.0
 * Java adaptation of bit_reader.rs and the RAR5 block reader in bitplane/rars.
 * See UPSTREAM.txt in this port's root for the exact source and modifications.
 */
package app.reader404.formats.rar;

import java.io.IOException;
import java.io.InputStream;

/** Most-significant-bit-first input bounded to one compressed block. */
final class BitInput {
    private final InputStream source;
    private final long limit;
    private long position;
    private long buffer;
    private int buffered;

    BitInput(InputStream source, long limit) {
        this.source = source;
        this.limit = limit;
    }

    long remaining() { return limit - position; }

    void alignByte() throws IOException {
        int padding = (int) ((8 - (position & 7)) & 7);
        bits(padding);
    }

    int bits(int count) throws IOException {
        int value = peek(count);
        consume(count);
        return value;
    }

    /** Unsigned fields wider than the canonical decoder's 31-bit lookahead. */
    long wideBits(int count) throws IOException {
        if (count <= 31) return bits(count);
        if (count > 63) throw RarException.invalid("Invalid wide bit width");
        if (count > remaining()) throw RarException.truncated("Truncated compressed bit stream");
        long value = 0;
        while (count > 0) {
            int part = Math.min(count, 31);
            value = (value << part) | bits(part);
            count -= part;
        }
        return value;
    }

    /** Consume a prefix already validated and buffered by peek (also used by Huffman). */
    void consume(int count) {
        buffered -= count;
        position += count;
    }

    int peek(int count) throws IOException {
        if (count < 0 || count > 31) throw RarException.invalid("Invalid bit width");
        if (count > limit - position) throw RarException.truncated("Truncated compressed bit stream");
        while (buffered < count) {
            int value = source.read();
            if (value < 0) throw RarException.truncated("Truncated compressed block");
            buffer = (buffer << 8) | value;
            buffered += 8;
        }
        return (int) ((buffer >>> (buffered - count)) & ((1L << count) - 1));
    }

    void discardRemainder() throws IOException {
        while (remaining() > 0) bits((int) Math.min(31, remaining()));
    }

    /** RAR29 permits an all-zero tail without an explicit end marker. Bounded lookahead. */
    boolean zeroTail() throws IOException {
        if (remaining() == 0) return true;
        int prefix = (int) Math.min(31, remaining());
        if (peek(prefix) != 0) return false;
        if (remaining() <= buffered) return (buffer & ((1L << buffered) - 1)) == 0;
        if ((buffer & ((1L << buffered) - 1)) != 0 || !source.markSupported()) return false;
        long left = (remaining() - buffered) / 8;
        // Beyond 128 KiB zeros no bounded end-marker/filter record can be hidden.
        int count = (int) Math.min(131072, left);
        source.mark(131072);
        try {
            for (int i = 0; i < count; i++) if (source.read() != 0) return false;
        } finally { source.reset(); }
        if (left <= count) return true;
        zeroPadding();
        return true;
    }

    void zeroPadding() throws IOException {
        while (remaining() > 0) {
            if (bits((int) Math.min(31, remaining())) != 0) {
                throw RarException.invalid("Compressed stream continues past declared output");
            }
        }
    }
}
