/*
 * SPDX-License-Identifier: Apache-2.0
 * Java adaptation of Reader15State in bitplane/rars codec/rar13.rs.
 * RAR 1.5 compression inside RAR4 framing only; no salvage or RAR13 container.
 * Uses bounded streaming input and the common raw history/output owner.
 */
package app.reader404.formats.rar;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

final class Rar15Decoder implements Closeable {
    private static final int[] DL1 = {0x8000,0xa000,0xc000,0xd000,0xe000,0xea00,0xee00,0xf000,0xf200,0xf200,0xffff};
    private static final int[] PL1 = {0,0,0,2,3,5,7,11,16,20,24,32,32};
    private static final int[] DL2 = {0xa000,0xc000,0xd000,0xe000,0xea00,0xee00,0xf000,0xf200,0xf240,0xffff};
    private static final int[] PL2 = {0,0,0,0,5,7,9,13,18,22,26,34,36};
    private static final int[][] DH = {
        {0x8000,0xc000,0xe000,0xf200,0xf200,0xf200,0xf200,0xf200,0xffff},
        {0x2000,0xc000,0xe000,0xf000,0xf200,0xf200,0xf7e0,0xffff},
        {0x1000,0x2400,0x8000,0xc000,0xfa00,0xffff,0xffff,0xffff},
        {0x0800,0x2400,0xee00,0xfe80,0xffff,0xffff,0xffff},
        {0xff00,0xffff,0xffff,0xffff,0xffff,0xffff}};
    private static final int[][] PH = {
        {0,0,0,0,0,8,16,24,33,33,33,33,33},
        {0,0,0,0,0,0,4,44,60,76,80,80,127},
        {0,0,0,0,0,0,2,7,53,117,233,0,0},
        {0,0,0,0,0,0,0,2,16,218,251,0,0},
        {0,0,0,0,0,0,0,0,0,255,0,0,0}};
    private static final int[] SH1 = {1,3,4,4,5,6,7,8,8,4,4,5,6,6,4};
    private static final int[] SX1 = {0,0xa0,0xd0,0xe0,0xf0,0xf8,0xfc,0xfe,0xff,0xc0,0x80,0x90,0x98,0x9c,0xb0};
    private static final int[] SH2 = {2,3,3,3,4,4,5,6,6,4,4,5,6,6,4};
    private static final int[] SX2 = {0,0x40,0x60,0xa0,0xd0,0xe0,0xf0,0xf8,0xfc,0xc0,0x80,0x90,0x98,0x9c,0xb0};
    private static final int[] HSTART = {4,5,5,6,8};
    private final LzWindow window;
    private final Runnable check;
    private final int[] chars = new int[256], near = new int[256], far = new int[256], flags = new int[256];
    private final int[] places = new int[256], farPlaces = new int[256], flagPlaces = new int[256];
    private final long[] old = new long[4];
    private int avgPlace, avgFar, avg1, avg2, avg3, max3, hufWeight, lzWeight;
    private int numHuf, buf60, repeat, flagBuf, flagCount, oldAt, lastLength;
    private long lastDistance;
    private boolean straight;
    private BitInput bits;

    Rar15Decoder(RarLimits limits, Runnable check) {
        this.check = check; window = new LzWindow(limits, check); reset();
    }

    void extract(RarEntry entry, InputStream source, OutputStream output) throws IOException {
        if (entry.version() != 15 || entry.method() < 1 || entry.method() > 5) {
            throw RarException.unsupported("Invalid RAR 1.5 compression");
        }
        if (!entry.solid()) reset();
        flagCount = -2; flagBuf = 0; straight = false; repeat = 0;
        bits = new BitInput(source, entry.packedSize() * 8);
        window.begin(entry, output, 65536);
        int steps = 0;
        while (window.produced() < entry.size()) {
            if ((steps++ & 4095) == 0) check.run();
            if (bits.remaining() == 0) throw RarException.truncated("RAR 1.5 member ended early");
            step();
        }
        bits.discardRemainder();
        window.finish();
        bits = null;
    }

    private void reset() {
        avgFar = avg1 = avg2 = avg3 = numHuf = buf60 = oldAt = lastLength = 0;
        avgPlace = 0x3500; max3 = 0x2001; hufWeight = lzWeight = 0x80;
        Arrays.fill(old, 0xffffffffL); lastDistance = 0xffffffffL;
        for (int i = 0; i < 256; i++) {
            chars[i] = far[i] = i << 8; near[i] = i; flags[i] = ((-i) & 255) << 8;
        }
        Arrays.fill(places, 0); Arrays.fill(farPlaces, 0); Arrays.fill(flagPlaces, 0);
        correct(far, farPlaces);
    }

    private void step() throws IOException {
        if (flagCount == -2) { getFlags(); flagCount = 8; }
        if (straight) { literal(); return; }
        if (--flagCount < 0) { getFlags(); flagCount = 7; }
        boolean first = (flagBuf & 128) != 0;
        flagBuf = (flagBuf << 1) & 255;
        if (first) { if (lzWeight > hufWeight) longMatch(); else literal(); }
        else {
            if (--flagCount < 0) { getFlags(); flagCount = 7; }
            boolean second = (flagBuf & 128) != 0;
            flagBuf = (flagBuf << 1) & 255;
            if (!second) shortMatch();
            else if (lzWeight > hufWeight) literal();
            else longMatch();
        }
    }

    private void shortMatch() throws IOException {
        numHuf = 0;
        int field = peek();
        if (repeat == 2) {
            take(1);
            if (field >= 0x8000) { match(lastDistance, lastLength); return; }
            field = (field << 1) & 65535; repeat = 0;
        }
        int value = field >>> 8, length = 0;
        int[] table = avg1 < 37 ? SH1 : SH2, xor = avg1 < 37 ? SX1 : SX2;
        for (;;) {
            if (length >= table.length) throw RarException.invalid("Invalid RAR 1.5 short prefix");
            int width = shortWidth(table, length);
            if (((value ^ xor[length]) & (~(255 >>> width) & 255)) == 0) break;
            length++;
        }
        take(shortWidth(table, length));
        if (length >= 9) {
            if (length == 9) { repeat++; match(lastDistance, lastLength); return; }
            repeat = 0;
            if (length == 14) {
                length = number(peek(), 3, DL2, PL2) + 5;
                long distance = (peek() >>> 1) | 0x8000; take(15);
                lastLength = length; lastDistance = distance; match(distance, length); return;
            }
            int saved = length;
            long distance = old[(oldAt - (length - 9)) & 3];
            length = number(peek(), 2, DL1, PL1) + 2;
            if (length == 0x101 && saved == 10) { buf60 ^= 1; return; }
            if (distance > 256) length++;
            if (distance >= max3) length++;
            remember(distance, length); match(distance, length); return;
        }
        repeat = 0;
        avg1 += length; avg1 -= avg1 >>> 4;
        int place = huffman(peek(), 2) & 255, distance = near[place];
        if (place > 0) { near[place] = near[place - 1]; near[place - 1] = distance; }
        length += 2; distance++;
        remember(distance, length); match(distance, length);
    }

    private int shortWidth(int[] table, int index) {
        return (table == SH1 ? index == 1 : index == 3) ? buf60 + 3 : table[index];
    }

    private void longMatch() throws IOException {
        numHuf = 0; lzWeight += 16;
        if (lzWeight > 255) { lzWeight = 0x90; hufWeight >>>= 1; }
        int oldAvg2 = avg2, field = peek(), length;
        if (avg2 >= 122) length = number(field, 3, DL2, PL2);
        else if (avg2 >= 64) length = number(field, 2, DL1, PL1);
        else if (field < 0x100) { take(16); length = field; }
        else {
            length = 0;
            while (((field << length) & 0x8000) == 0) length++;
            take(length + 1);
        }
        avg2 += length; avg2 -= avg2 >>> 5;
        int place = huffman(peek(), avgFar > 0x28ff ? 2 : avgFar > 0x06ff ? 1 : 0);
        avgFar += place; avgFar -= avgFar >>> 8;
        int distance = promote(far, farPlaces, place & 255, 0xff);
        distance = ((distance & 0xff00) | (peek() >>> 8)) >>> 1; take(7);
        int oldAvg3 = avg3;
        if (length != 1 && length != 4) {
            if (length == 0 && distance <= max3) { avg3++; avg3 -= avg3 >>> 8; }
            else if (avg3 > 0) avg3--;
        }
        length += 3;
        if (distance >= max3) length++;
        if (distance <= 256) length += 8;
        max3 = oldAvg3 > 0xb0 || (avgPlace >= 0x2a00 && oldAvg2 < 0x40) ? 0x7f00 : 0x2001;
        remember(distance, length); match(distance, length);
    }

    private void literal() throws IOException {
        int field = peek();
        int place = huffman(field, avgPlace > 0x75ff ? 4 : avgPlace > 0x5dff ? 3
                : avgPlace > 0x35ff ? 2 : avgPlace > 0x0dff ? 1 : 0) & 255;
        if (straight) {
            if (place == 0 && field > 0x0fff) place = 256;
            if (place == 0) {
                field = peek(); take(1);
                if ((field & 0x8000) != 0) { numHuf = 0; straight = false; return; }
                int length = (field & 0x4000) != 0 ? 4 : 3; take(1);
                int distance = huffman(peek(), 2);
                distance = (distance << 5) | (peek() >>> 11); take(5);
                match(distance, length); return;
            }
            place--;
        } else {
            if (numHuf >= 16 && flagCount == 0) straight = true;
            numHuf++;
        }
        avgPlace += place; avgPlace -= avgPlace >>> 8;
        hufWeight += 16;
        if (hufWeight > 255) { hufWeight = 0x90; lzWeight >>>= 1; }
        window.literal(chars[place] >>> 8);
        promote(chars, places, place, 0xa1);
    }

    private void getFlags() throws IOException {
        int place = huffman(peek(), 2);
        if (place >= 256) return;
        flagBuf = flags[place] >>> 8;
        promote(flags, flagPlaces, place, 255);
    }

    private static int promote(int[] table, int[] positions, int index, int ceiling) throws RarException {
        int value, next, attempts = 0;
        do {
            if (++attempts > 256) throw RarException.invalid("Invalid RAR 1.5 adaptive table");
            value = table[index]; next = positions[value & 255];
            positions[value & 255] = (next + 1) & 255;
            value++;
            if ((value & 255) > ceiling || (ceiling == 255 && (value & 255) == 0)) correct(table, positions);
            else break;
        } while (true);
        table[index] = table[next]; table[next] = value & 65535;
        return value;
    }

    private int huffman(int value, int table) throws IOException {
        return number(value, HSTART[table], DH[table], PH[table]);
    }

    private int number(int value, int width, int[] thresholds, int[] positions) throws IOException {
        value &= 0xfff0;
        int index = 0;
        while (index < thresholds.length && thresholds[index] <= value) { width++; index++; }
        if (index == thresholds.length || width > 16 || width >= positions.length) {
            throw RarException.invalid("Invalid RAR 1.5 numeric prefix");
        }
        take(width);
        return ((value - (index > 0 ? thresholds[index - 1] : 0)) >>> (16 - width)) + positions[width];
    }

    private int peek() throws IOException {
        int count = (int) Math.min(16, bits.remaining());
        return bits.peek(count) << (16 - count);
    }
    private void take(int count) throws IOException { bits.bits(count); }
    private void remember(long distance, int length) {
        old[oldAt] = distance; oldAt = (oldAt + 1) & 3; lastLength = length; lastDistance = distance;
    }
    private void match(long distance, int length) throws IOException { window.match(distance == 0 ? 0xffffffffL : distance, length); }

    private static void correct(int[] table, int[] positions) {
        int index = 0;
        for (int rank = 7; rank >= 0; rank--) for (int i = 0; i < 32; i++) {
            table[index] = (table[index] & 0xff00) | rank; index++;
        }
        Arrays.fill(positions, 0);
        for (int rank = 6; rank >= 0; rank--) positions[rank] = (7 - rank) * 32;
    }

    @Override public void close() { window.close(); bits = null; }
}
