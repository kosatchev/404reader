/*
 * SPDX-License-Identifier: Apache-2.0
 * Java adaptation of the sequential RAR5/RAR7 LZ/Huffman reader in bitplane/rars.
 * It omits writer, parallel, salvage and native-memory paths. See UPSTREAM.txt.
 */
package app.reader404.formats.rar;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

final class Rar5Decoder implements Closeable {
    private final Runnable check;
    private final LzWindow window;
    private final Huffman.Literals literals = new Huffman.Literals();
    private final long[] distances = new long[4];
    private int lastLength;
    private Huffman main, distance, align, length;
    private boolean alignMode;
    Rar5Decoder(RarLimits limits, Runnable check) { window = new LzWindow(limits, check); this.check = check; }

    void extract(RarEntry entry, InputStream source, OutputStream output) throws IOException {
        check.run();
        if (entry.method() < 1 || entry.method() > 5 || entry.version() != 50 && entry.version() != 70) {
            throw RarException.unsupported("Unknown RAR5/RAR7 compression method");
        }
        if (!entry.solid()) {
            Arrays.fill(distances, 0);
            lastLength = 0;
            main = distance = align = length = null;
        }
        window.begin(entry, output);
        boolean last;
        do {
            check.run();
            int flags = byteValue(source);
            int checksum = byteValue(source) ^ flags;
            int sizeBytes = ((flags >>> 3) & 3) + 1;
            if (sizeBytes == 4) throw RarException.invalid("Invalid RAR5 block size encoding");
            int blockSize = 0;
            for (int i = 0; i < sizeBytes; i++) {
                int value = byteValue(source);
                checksum ^= value;
                blockSize |= value << (i * 8);
            }
            if (checksum != 0x5a) throw new RarException(RarException.Reason.CHECKSUM, "Compressed block checksum");
            long payloadBits = blockSize == 0 ? 0 : (blockSize - 1L) * 8 + (flags & 7) + 1;
            BitInput bits = new BitInput(source, payloadBits);
            if ((flags & 128) != 0) tables(bits, entry.version() == 70 ? 80 : 64);
            if (main == null) throw RarException.invalid("Missing RAR5 Huffman tables");
            int symbols = 4096;
            while (bits.remaining() > 0 && window.produced() < entry.size()) {
                if (symbols == 4096) { check.run(); symbols = 0; }
                int symbol = literals.read(main, bits, Math.min(4096 - symbols, entry.size() - window.produced()));
                window.literals(literals.data, literals.size);
                symbols += literals.size;
                if (symbol < 0) continue;
                symbols++;
                if (symbol == 256) filter(bits);
                else if (symbol == 257) {
                    if (lastLength != 0) window.match(distances[0], lastLength);
                } else if (symbol <= 261) {
                    int index = symbol - 258;
                    long selected = distances[index];
                    if (selected == 0) throw RarException.invalid("Uninitialized repeat distance");
                    int size = length(bits, length.decode(bits));
                    System.arraycopy(distances, 0, distances, 1, index);
                    distances[0] = selected;
                    lastLength = size;
                    window.match(selected, size);
                } else {
                    int size = length(bits, symbol - 262);
                    int slot = distance.decode(bits);
                    int count = slot < 4 ? 0 : (slot - 2) >>> 1;
                    long extra;
                    if (count >= 4 && alignMode) extra = (bits.wideBits(count - 4) << 4) | align.decode(bits);
                    else extra = bits.wideBits(count);
                    long selected = slot < 4 ? slot + 1L : (((2L | (slot & 1)) << count) | extra) + 1;
                    size += (selected > 0x100 ? 1 : 0) + (selected > 0x2000 ? 1 : 0) + (selected > 0x40000 ? 1 : 0);
                    System.arraycopy(distances, 0, distances, 1, 3);
                    distances[0] = selected;
                    lastLength = size;
                    window.match(selected, size);
                }
            }
            bits.zeroPadding();
            last = (flags & 64) != 0;
        } while (!last);
        if (source.read() != -1) throw RarException.invalid("Trailing compressed member data");
        window.finish();
    }

    private void tables(BitInput bits, int distanceSymbols) throws IOException {
        int[] levels = new int[20];
        for (int index = 0; index < levels.length;) {
            int value = bits.bits(4);
            if (value == 15) {
                int count = bits.bits(4);
                if (count == 0) levels[index++] = 15;
                else index = Math.min(levels.length, index + count + 2);
            } else levels[index++] = value;
        }
        Huffman level = new Huffman(levels);
        int distanceEnd = 306 + distanceSymbols;
        int alignEnd = distanceEnd + 16;
        int[] lengths = new int[alignEnd + 44];
        for (int index = 0; index < lengths.length;) {
            int number = level.decode(bits);
            if (number < 16) lengths[index++] = number;
            else {
                int value = 0;
                if (number <= 17) {
                    if (index == 0) throw RarException.invalid("Missing previous Huffman length");
                    value = lengths[index - 1];
                }
                int count = (number == 16 || number == 18) ? 3 + bits.bits(3) : 11 + bits.bits(7);
                int end = Math.min(lengths.length, index + count);
                Arrays.fill(lengths, index, end, value);
                index = end;
            }
        }
        main = new Huffman(Arrays.copyOfRange(lengths, 0, 306));
        distance = new Huffman(Arrays.copyOfRange(lengths, 306, distanceEnd));
        align = new Huffman(Arrays.copyOfRange(lengths, distanceEnd, alignEnd));
        length = new Huffman(Arrays.copyOfRange(lengths, alignEnd, lengths.length));
        alignMode = false;
        for (int index = distanceEnd; index < alignEnd; index++) {
            if (lengths[index] != 0 && lengths[index] != 4) alignMode = true;
        }
    }

    private void filter(BitInput bits) throws IOException {
        long offset = filterNumber(bits);
        long size = filterNumber(bits);
        int kind = bits.bits(3);
        if (kind > 3) throw RarException.unsupported("Unknown RAR5 filter");
        int channels = kind == 0 ? bits.bits(5) + 1 : 0;
        if (size > Integer.MAX_VALUE) throw RarException.limit("RAR5 filter is too large");
        window.filter(new Rar5Filter(window.produced() + offset, (int) size, kind, channels));
    }

    private static long filterNumber(BitInput bits) throws IOException {
        int bytes = bits.bits(2) + 1;
        long value = 0;
        for (int i = 0; i < bytes; i++) value |= (long) bits.bits(8) << (i * 8);
        return value;
    }

    private static int length(BitInput bits, int slot) throws IOException {
        if (slot < 0 || slot >= 44) throw RarException.invalid("Invalid RAR5 length slot");
        if (slot < 8) return slot + 2;
        int count = (slot >>> 2) - 1;
        return (((4 | (slot & 3)) << count) | bits.bits(count)) + 2;
    }

    private static int byteValue(InputStream source) throws IOException {
        int value = source.read();
        if (value < 0) throw RarException.invalid("Truncated RAR5 compressed block");
        return value;
    }

    @Override public void close() { window.close(); }
}
