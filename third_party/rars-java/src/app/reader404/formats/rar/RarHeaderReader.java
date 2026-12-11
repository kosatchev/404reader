/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.rar;

import java.util.Arrays;

/** A bounded view of one header or extra record. Child records cannot consume the next field. */
final class RarHeaderReader {
    private final byte[] data;
    int pos;
    int end;

    RarHeaderReader(byte[] data, int start, int end) throws RarException {
        if (start < 0 || end < start || end > data.length) throw RarException.invalid("Truncated header field");
        this.data = data;
        this.pos = start;
        this.end = end;
    }

    int remaining() { return end - pos; }

    int byteValue() throws RarException {
        if (pos >= end) throw RarException.invalid("Truncated header field");
        return data[pos++] & 255;
    }

    long vint() throws RarException {
        long value = 0;
        for (int shift = 0; shift <= 56; shift += 7) {
            int part = byteValue();
            value |= (part & 127L) << shift;
            if ((part & 128) == 0) return value;
        }
        if (byteValue() == 0) return value; // A padded 10-byte vint can still fit a signed long.
        throw RarException.invalid("Integer overflows supported header bounds");
    }

    long u32() throws RarException {
        if (remaining() < 4) throw RarException.invalid("Truncated timestamp or CRC");
        long value = (data[pos] & 255L) | ((data[pos + 1] & 255L) << 8)
                | ((data[pos + 2] & 255L) << 16) | ((data[pos + 3] & 255L) << 24);
        pos += 4;
        return value;
    }

    void skip(long size) throws RarException {
        if (size < 0 || size > remaining()) throw RarException.invalid("Truncated header bytes");
        pos += (int) size;
    }

    RarHeaderReader record() throws RarException {
        long size = vint();
        if (size < 1 || size > remaining()) throw RarException.invalid("Malformed RAR5 extra record");
        RarHeaderReader record = new RarHeaderReader(data, pos, pos + (int) size);
        pos += (int) size;
        return record;
    }

    byte[] bytes(int size) throws RarException {
        if (size < 0 || size > remaining()) throw RarException.invalid("Truncated header bytes");
        byte[] value = Arrays.copyOfRange(data, pos, pos + size);
        pos += size;
        return value;
    }
}
