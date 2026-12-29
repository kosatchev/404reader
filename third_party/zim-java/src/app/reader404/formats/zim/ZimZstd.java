/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import com.qyntrax.unzstd.MalformedInputException;
import com.qyntrax.unzstd.ZstdFrameDecompressor;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

import static app.reader404.formats.zim.ZimCluster.MAX_BLOCKS;
import static app.reader404.formats.zim.ZimCluster.MAX_DECODED;
import static app.reader404.formats.zim.ZimCluster.MAX_ENCODED;

/** Reads one RFC 8878 frame. Directory records can follow the last cluster. */
final class ZimZstd {
    private static final int MAX_BLOCK = 128 * 1024;
    // Some streaming writers advertise 128 MiB even for a few hundred bytes.
    // Only the bytes already decoded can be used as history, never a dictionary.
    private static final int MAX_WINDOW = 128 * 1024 * 1024;

    private final ZimInput input;
    private final long end;
    private long position;
    private int consumed;

    ZimZstd(ZimInput input, long start, long end) {
        this.input = input;
        this.position = start;
        this.end = end;
    }

    private ByteBuffer read(int size) throws IOException {
        if (size > end - position) throw ZimException.invalid("Truncated Zstandard cluster");
        if (size > MAX_ENCODED - consumed) throw ZimException.limit("Zstandard frame too large");
        ByteBuffer bytes = input.read(position, size);
        position += size;
        consumed += size;
        return bytes;
    }

    private long unsigned(int width) throws IOException {
        ByteBuffer bytes = read(width);
        long value = 0;
        for (int i = 0; i < width; i++) value |= (bytes.get() & 255L) << (8 * i);
        return value;
    }

    ByteBuffer decode() throws IOException {
        if (read(4).getInt() != 0xfd2fb528) throw ZimException.invalid("Invalid Zstandard signature");
        int descriptor = (int) unsigned(1);
        if ((descriptor & 8) != 0) throw ZimException.invalid("Reserved Zstandard frame bit");
        boolean single = (descriptor & 32) != 0;
        long window = 0;
        if (!single) {
            int value = (int) unsigned(1);
            long base = 1L << (10 + (value >>> 3));
            window = base + (base >>> 3) * (value & 7);
            if (window > MAX_WINDOW) throw ZimException.limit("Zstandard window exceeds 128 MiB");
        }
        int dictionary = descriptor & 3;
        if (dictionary != 0 && unsigned(1 << (dictionary - 1)) != 0) {
            throw ZimException.unsupported("Zstandard dictionary required");
        }
        int sizeFlag = descriptor >>> 6;
        long expected = -1;
        if (single || sizeFlag != 0) {
            expected = unsigned(1 << sizeFlag);
            if (sizeFlag == 1) expected += 256;
            if (expected < 0 || expected > MAX_DECODED) throw tooLarge();
            if (single) window = expected;
        }

        ZstdFrameDecompressor decoder = new ZstdFrameDecompressor();
        int maxBlock = (int) Math.min(window, MAX_BLOCK);
        byte[] history = new byte[0];
        int used = 0;
        for (int block = 0; ; block++) {
            if (block == MAX_BLOCKS) throw ZimException.limit("Too many Zstandard blocks");
            int header = (int) unsigned(3);
            int type = (header >>> 1) & 3;
            int size = header >>> 3;
            if (type == 3 || size > maxBlock) throw ZimException.invalid("Invalid Zstandard block");
            int bound = type == 2 ? maxBlock : size;
            if (type != 2 && used + size > MAX_DECODED) throw tooLarge();
            if (used + bound > history.length) {
                // A compressed block gives its input size only. Allow one last
                // scratch block so an excessive result is reported as LIMIT.
                int growth = Math.min(history.length * 2, MAX_DECODED + MAX_BLOCK);
                history = Arrays.copyOf(history, Math.max(growth, used + bound));
            }
            switch (type) {
                case 0 -> {
                    read(size).get(history, used, size);
                    used += size;
                }
                case 1 -> {
                    Arrays.fill(history, used, used + size, read(1).get());
                    used += size;
                }
                case 2 -> {
                    byte[] data = read(size).array();
                    try {
                        used += decoder.decodeCompressedBlock(data, history, used, used + bound, (int) window);
                    } catch (MalformedInputException | IndexOutOfBoundsException | IllegalArgumentException bad) {
                        ZimException error = ZimException.invalid("Corrupt Zstandard block");
                        error.initCause(bad);
                        throw error;
                    }
                }
            }
            if (used > MAX_DECODED) throw tooLarge();
            if ((header & 1) != 0) break;
        }
        if (expected != -1 && expected != used) throw ZimException.invalid("Wrong Zstandard frame size");
        if ((descriptor & 4) != 0 && read(4).getInt() != ZstdFrameDecompressor.checksum(history, used)) {
            throw ZimException.invalid("Wrong Zstandard checksum");
        }
        input.checkOpen();
        return ByteBuffer.wrap(history, 0, used);
    }

    private static ZimException tooLarge() {
        return ZimException.limit("Decoded Zstandard cluster exceeds 16 MiB");
    }
}
