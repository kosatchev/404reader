/*
 * SPDX-License-Identifier: Apache-2.0
 * Java adaptation of codec/rar29.rs and codec/lz_slots.rs in bitplane/rars.
 * Sequential LZ/PPMd branches with native standard filters, no VM interpreter.
 * Exact provenance and changes are recorded in UPSTREAM.txt.
 */
package app.reader404.formats.rar;

import static app.reader404.formats.rar.LzSlots.*;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

final class Rar29Decoder implements Closeable {
    private final Runnable check;
    private final LzWindow window;
    private final Ppmd7 ppmd;
    private final Rar4Filters filters;
    private final Huffman.Literals literals = new Huffman.Literals();
    private final int[] oldOffsets = new int[4];
    private int[] levels = new int[404];
    private int lastOffset, lastLength, lastLow, lowRepeats;
    private Huffman main, offsets, lows, lengths;
    private boolean inBlock;
    private boolean ppmdBlock;
    private int ppmdEscape = 2;

    Rar29Decoder(RarLimits limits, Runnable check) {
        this.check = check;
        window = new LzWindow(limits, check);
        ppmd = new Ppmd7(limits, check);
        filters = new Rar4Filters(check);
    }

    void extract(RarEntry entry, InputStream source, OutputStream output) throws IOException {
        if (entry.version() != 29 || entry.method() < 1 || entry.method() > 5) {
            throw RarException.unsupported("RAR4 unpack version is not ported yet");
        }
        check.run();
        if (!entry.solid()) {
            inBlock = false;
            Arrays.fill(levels, 0);
            Arrays.fill(oldOffsets, Integer.MAX_VALUE);
            lastLength = lastOffset = lastLow = lowRepeats = 0;
            main = offsets = lows = lengths = null;
            ppmd.reset(); ppmdBlock = false; ppmdEscape = 2;
            filters.reset();
        }
        filters.beginMember();
        window.begin(entry, output, 4 * 1024 * 1024);
        BitInput bits = new BitInput(source, entry.packedSize() * 8);
        boolean ended = false;
        int symbols = 4096;
        while (!ended) {
            if (symbols == 4096) { check.run(); symbols = 0; }
            if (!ppmdBlock && window.produced() == entry.size() && bits.zeroTail()) break;
            if (!inBlock) { tables(bits); inBlock = true; }
            if (ppmdBlock) {
                symbols++;
                int symbol = ppmdByte(bits);
                if (symbol != ppmdEscape) window.literal(symbol);
                else {
                    int command = ppmdByte(bits);
                    if (command == 0) inBlock = false;
                    else if (command == 1) window.literal(ppmdEscape);
                    else if (command == 2) {
                        inBlock = false; ended = true;
                        if (window.produced() != entry.size()) throw RarException.invalid("PPMd member ended early");
                    } else if (command == 3) filters.read(() -> ppmdByte(bits), window, entry.size());
                    else if (command == 4) {
                        int offset = 0;
                        for (int i = 0; i < 3; i++) offset = (offset << 8) | ppmdByte(bits);
                        window.match(offset + 2L, ppmdByte(bits) + 32);
                    } else if (command == 5) window.match(1, ppmdByte(bits) + 4);
                    else throw RarException.invalid("Invalid PPMd command");
                }
                continue;
            }
            if (main == null) throw RarException.invalid("Missing solid RAR4 tables");
            int symbol;
            if (window.produced() < entry.size()) {
                symbol = literals.read(main, bits, Math.min(4096 - symbols, entry.size() - window.produced()));
                window.literals(literals.data, literals.size);
                symbols += literals.size;
                if (symbol < 0) continue;
            } else symbol = main.decode(bits);
            symbols++;
            if (symbol == 256) {
                if (bits.bits(1) != 0) inBlock = false;
                else {
                    inBlock = bits.bits(1) == 0;
                    ended = true;
                    if (window.produced() != entry.size()) throw RarException.invalid("RAR4 member ended early");
                }
                continue;
            }
            if (symbol == 257) {
                filters.read(() -> bits.bits(8), window, entry.size());
                continue;
            }
            if (window.produced() >= entry.size()) throw RarException.invalid("RAR4 stream exceeds declared size");
            if (symbol == 258) {
                if (lastLength != 0) window.match(lastOffset, lastLength);
            } else if (symbol <= 262) {
                int index = symbol - 259;
                int offset = oldOffsets[index];
                int size = length(bits, lengths.decode(bits), 2);
                System.arraycopy(oldOffsets, 0, oldOffsets, 1, index);
                oldOffsets[0] = offset;
                lastOffset = offset;
                lastLength = size;
                window.match(offset, size);
            } else if (symbol <= 270) {
                int slot = symbol - 263;
                int offset = SHORT_BASE[slot] + 1 + bits.bits(SHORT_BITS[slot]);
                push(offset);
                lastOffset = offset;
                lastLength = 2;
                window.match(offset, 2);
            } else {
                int size = length(bits, symbol - 271, 3);
                int offset = offset(bits);
                if (offset >= 0x2000) size++;
                if (offset >= 0x40000) size++;
                push(offset);
                lastOffset = offset;
                lastLength = size;
                window.match(offset, size);
            }
        }
        if (ppmdBlock) bits.discardRemainder(); else bits.zeroPadding();
        if (source.read() != -1) throw RarException.invalid("Trailing RAR4 member bytes");
        window.finish();
    }

    private void tables(BitInput bits) throws IOException {
        bits.alignByte();
        if (bits.peek(1) != 0) {
            int first = bits.bits(8);
            ppmdEscape = ppmd.init(first, () -> bits.bits(8), ppmdEscape);
            ppmdBlock = true;
            return;
        }
        bits.bits(1);
        ppmdBlock = false;
        if (bits.bits(1) == 0) Arrays.fill(levels, 0);
        lastLow = lowRepeats = 0;
        int[] codes = new int[20];
        for (int index = 0; index < codes.length;) {
            int value = bits.bits(4);
            if (value == 15) {
                int count = bits.bits(4);
                if (count == 0) codes[index++] = 15;
                else index = Math.min(codes.length, index + count + 2);
            } else codes[index++] = value;
        }
        Huffman decoder = new Huffman(codes);
        int[] updated = new int[404];
        for (int index = 0; index < updated.length;) {
            int value = decoder.decode(bits);
            if (value < 16) { updated[index] = (levels[index] + value) & 15; index++; }
            else {
                int repeated = 0;
                if (value <= 17) {
                    if (index == 0) throw RarException.invalid("RAR4 table repeats absent previous code");
                    repeated = updated[index - 1];
                }
                int count = (value == 16 || value == 18) ? 3 + bits.bits(3) : 11 + bits.bits(7);
                int end = Math.min(updated.length, index + count);
                Arrays.fill(updated, index, end, repeated);
                index = end;
            }
        }
        main = new Huffman(Arrays.copyOfRange(updated, 0, 299));
        offsets = new Huffman(Arrays.copyOfRange(updated, 299, 359));
        lows = new Huffman(Arrays.copyOfRange(updated, 359, 376));
        lengths = new Huffman(Arrays.copyOfRange(updated, 376, 404));
        levels = updated;
    }

    private int offset(BitInput bits) throws IOException {
        int slot = offsets.decode(bits);
        int offset = OFFSET_BASE[slot] + 1;
        int extra = OFFSET_BITS[slot];
        if (slot > 9) {
            if (extra > 4) offset += bits.bits(extra - 4) << 4;
            if (lowRepeats > 0) { lowRepeats--; offset += lastLow; }
            else {
                int low = lows.decode(bits);
                if (low == 16) { lowRepeats = 15; offset += lastLow; }
                else { lastLow = low; offset += low; }
            }
        } else offset += bits.bits(extra);
        return offset;
    }

    private static int length(BitInput bits, int slot, int minimum) throws IOException {
        if (slot < 0 || slot >= LENGTH_BASE.length) throw RarException.invalid("Invalid RAR4 length slot");
        return LENGTH_BASE[slot] + minimum + bits.bits(LENGTH_BITS[slot]);
    }

    private void push(int offset) {
        System.arraycopy(oldOffsets, 0, oldOffsets, 1, 3);
        oldOffsets[0] = offset;
    }

    private int ppmdByte(BitInput bits) throws IOException {
        int value = ppmd.decodeSymbol(() -> bits.bits(8));
        if (value < 0) throw RarException.invalid("PPMd escaped past the root context");
        return value;
    }

    @Override public void close() { window.close(); ppmd.close(); filters.reset(); }
}
