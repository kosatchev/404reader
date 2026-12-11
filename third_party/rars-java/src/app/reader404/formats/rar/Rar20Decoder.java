/*
 * SPDX-License-Identifier: Apache-2.0
 * Java adaptation of codec/rar20.rs in bitplane/rars: LZ and audio, unpack 20/26.
 * Exact provenance and changes: UPSTREAM.txt.
 */
package app.reader404.formats.rar;

import static app.reader404.formats.rar.LzSlots.*;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

final class Rar20Decoder implements Closeable {
    private final Runnable check;
    private final LzWindow window;
    private final int[] oldOffsets = new int[4];
    private final int[] levels = new int[1028];
    private final Huffman[] audioTables = new Huffman[4];
    private final Audio[] audio = {new Audio(), new Audio(), new Audio(), new Audio()};
    private Huffman main, offsets, lengths;
    private int lastOffset, lastLength, channel, channels, channelDelta;
    private boolean inBlock, audioBlock;

    Rar20Decoder(RarLimits limits, Runnable check) {
        this.check = check;
        window = new LzWindow(limits, check);
    }

    void extract(RarEntry entry, InputStream source, OutputStream output) throws IOException {
        if (entry.version() != 20 && entry.version() != 26) throw RarException.unsupported("Unknown RAR2 unpack version");
        if (entry.method() < 1 || entry.method() > 5) throw RarException.unsupported("Unknown RAR2 method");
        if (!entry.solid()) {
            Arrays.fill(oldOffsets, Integer.MAX_VALUE);
            Arrays.fill(levels, 0);
            for (int i = 0; i < audio.length; i++) { audio[i] = new Audio(); audioTables[i] = null; }
            main = offsets = lengths = null;
            lastOffset = lastLength = channel = channelDelta = 0;
            channels = 1;
            inBlock = audioBlock = false;
        }
        window.begin(entry, output, 1024 * 1024);
        BitInput bits = new BitInput(source, entry.packedSize() * 8);
        if (!inBlock && bits.remaining() > 0) { tables(bits); inBlock = true; }
        int symbols = 0;
        while (window.produced() < entry.size()) {
            if ((symbols++ & 4095) == 0) check.run();
            if (!inBlock) { tables(bits); inBlock = true; }
            if (audioBlock) {
                int symbol = audioTables[channel].decode(bits);
                if (symbol == 256) { inBlock = false; continue; }
                window.literal(audio(symbol));
                channel = (channel + 1) % channels;
                continue;
            }
            int symbol = main.decode(bits);
            if (symbol < 256) window.literal(symbol);
            else if (symbol == 256) {
                if (lastLength != 0) { push(lastOffset); window.match(lastOffset, lastLength); }
            } else if (symbol <= 260) {
                int offset = oldOffsets[symbol - 257];
                int size = length(bits, lengths.decode(bits), 2);
                if (offset >= 0x101) size++;
                if (offset >= 0x2000) size++;
                if (offset >= 0x40000) size++;
                push(offset);
                lastOffset = offset; lastLength = size;
                window.match(offset, size);
            } else if (symbol <= 268) {
                int slot = symbol - 261;
                int offset = SHORT_BASE[slot] + 1 + bits.bits(SHORT_BITS[slot]);
                push(offset);
                lastOffset = offset; lastLength = 2;
                window.match(offset, 2);
            } else if (symbol == 269) inBlock = false;
            else {
                int size = length(bits, symbol - 270, 3);
                int slot = offsets.decode(bits);
                int offset = OFFSET_BASE[slot] + 1 + bits.bits(OFFSET_BITS[slot]);
                if (offset >= 0x2000) size++;
                if (offset >= 0x40000) size++;
                push(offset);
                lastOffset = offset; lastLength = size;
                window.match(offset, size);
            }
        }
        // RAR2 has no file-end symbol. A sufficiently long tail can carry the
        // next solid member's tables; shorter padding is not a new code stream.
        if (bits.remaining() >= 40) {
            Huffman table = audioBlock ? audioTables[channel] : main;
            int marker = audioBlock ? 256 : 269;
            if (table != null && table.peek(bits) == marker) {
                table.decode(bits);
                try { tables(bits); inBlock = true; }
                catch (RarException failure) {
                    if (!failure.truncated()) throw failure;
                }
            }
        }
        bits.discardRemainder();
        window.finish();
    }

    private void tables(BitInput bits) throws IOException {
        audioBlock = bits.bits(1) != 0;
        if (bits.bits(1) == 0) Arrays.fill(levels, 0);
        int size;
        if (audioBlock) {
            channels = bits.bits(2) + 1;
            if (channel >= channels) channel = 0;
            size = 257 * channels;
        } else size = 298 + 48 + 28;
        int[] codes = new int[19];
        for (int i = 0; i < codes.length; i++) codes[i] = bits.bits(4);
        Huffman pre = new Huffman(codes);
        int[] updated = new int[size];
        for (int index = 0; index < size;) {
            int symbol = pre.decode(bits);
            if (symbol < 16) { updated[index] = (levels[index] + symbol) & 15; index++; }
            else {
                int value = 0, count;
                if (symbol == 16) {
                    if (index == 0) throw RarException.invalid("RAR2 table repeat at start");
                    value = updated[index - 1]; count = 3 + bits.bits(2);
                } else count = symbol == 17 ? 3 + bits.bits(3) : 11 + bits.bits(7);
                int end = Math.min(size, index + count);
                Arrays.fill(updated, index, end, value); index = end;
            }
        }
        System.arraycopy(updated, 0, levels, 0, size);
        if (audioBlock) {
            for (int i = 0; i < channels; i++) audioTables[i] = new Huffman(Arrays.copyOfRange(levels, i * 257, (i + 1) * 257));
        } else {
            main = new Huffman(Arrays.copyOfRange(levels, 0, 298));
            offsets = new Huffman(Arrays.copyOfRange(levels, 298, 346));
            lengths = new Huffman(Arrays.copyOfRange(levels, 346, 374));
        }
    }

    private int audio(int delta) {
        Audio s = audio[channel];
        s.count++;
        s.d4 = s.d3; s.d3 = s.d2; s.d2 = s.lastDelta - s.d1; s.d1 = s.lastDelta;
        int predicted = (8 * s.lastChar + s.k[0] * s.d1 + s.k[1] * s.d2
                + s.k[2] * s.d3 + s.k[3] * s.d4 + s.k[4] * channelDelta) >> 3;
        int value = (predicted - delta) & 255;
        int d = ((byte) delta) << 3;
        s.dif[0] += Math.abs(d);
        difference(s, 1, d, s.d1); difference(s, 3, d, s.d2);
        difference(s, 5, d, s.d3); difference(s, 7, d, s.d4);
        difference(s, 9, d, channelDelta);
        channelDelta = (byte) (value - s.lastChar);
        s.lastDelta = channelDelta; s.lastChar = value;
        if ((s.count & 31) == 0) {
            int best = 0;
            for (int i = 1; i < s.dif.length; i++) if (s.dif[i] < s.dif[best]) best = i;
            Arrays.fill(s.dif, 0);
            if (best != 0) {
                int index = (best - 1) / 2;
                if ((best & 1) != 0 && s.k[index] >= -16) s.k[index]--;
                else if ((best & 1) == 0 && s.k[index] < 16) s.k[index]++;
            }
        }
        return value;
    }

    private static int length(BitInput bits, int slot, int minimum) throws IOException {
        return LENGTH_BASE[slot] + minimum + bits.bits(LENGTH_BITS[slot]);
    }

    private static void difference(Audio state, int at, int delta, int value) {
        state.dif[at] += Math.abs(delta - value);
        state.dif[at + 1] += Math.abs(delta + value);
    }

    private void push(int offset) { System.arraycopy(oldOffsets, 0, oldOffsets, 1, 3); oldOffsets[0] = offset; }

    @Override public void close() { window.close(); }

    private static final class Audio {
        private final int[] k = new int[5], dif = new int[11];
        private int d1, d2, d3, d4, lastDelta, lastChar, count;
    }
}
