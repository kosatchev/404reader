/*
 * SPDX-License-Identifier: Apache-2.0
 * Java port of codec/ppmd.rs in bitplane/rars. That source acknowledges a port
 * of public-domain 7-Zip Ppmd7.c/Ppmd7aDec.c by Igor Pavlov, after Dmitry
 * Shkarin's PPMd var.H and Dmitry Subbotin's carryless range coder.
 * This read-only port replaces native mapped allocation with a bounded byte pool.
 * Exact source and modifications: UPSTREAM.txt.
 */
package app.reader404.formats.rar;

import java.io.Closeable;
import java.io.IOException;
import java.util.Arrays;

final class Ppmd7 implements Closeable {
    @FunctionalInterface interface Bytes { int read() throws IOException; }
    private static final int MAX_FREQ = 124, UNIT = 12, INDEXES = 38;
    private static final long MASK = 0xffffffffL;
    private static final int[] EXP_ESCAPE = {25,14,9,7,5,5,4,4,4,3,3,3,2,2,2,2};
    private static final int[] INIT_BIN_ESC = {0x3cdd,0x1f3f,0x59bf,0x48f3,0x64a1,0x5abc,0x6632,0x6051};
    private final int maximum;
    private final Runnable check;
    private byte[] mem;
    private int size, text, unitsStart, loUnit, hiUnit, glueCount;
    private final int[] freeList = new int[INDEXES], indx2units = new int[INDEXES], units2indx = new int[128];
    private final int[] ns2bs = new int[256], ns2indx = new int[256];
    private final See[][] see = new See[25][16];
    private See dummySee;
    private final int[][] binSumm = new int[128][64];
    private final int[] mask = new int[256], successors = new int[64];
    private int minContext, maxContext, foundState, orderFall, initEsc, prevSuccess;
    private int maxOrder, hiBitsFlag, runLength, initRl;
    private final Range range = new Range();
    private boolean allocated;

    Ppmd7(RarLimits limits, Runnable check) {
        maximum = Math.min(64 << 20, limits.dictionaryBytes());
        this.check = check;
        int k = 0;
        for (int i = 0; i < INDEXES; i++) {
            int step = i >= 12 ? 4 : (i >>> 2) + 1;
            for (int n = 0; n < step; n++) units2indx[k++] = i;
            indx2units[i] = k;
        }
        ns2bs[0] = 0; ns2bs[1] = 2;
        Arrays.fill(ns2bs, 2, 11, 4); Arrays.fill(ns2bs, 11, 256, 6);
        ns2indx[0] = 0; ns2indx[1] = 1; ns2indx[2] = 2;
        int m = 3, remaining = 1;
        for (int i = 3; i < 256; i++) {
            ns2indx[i] = m;
            if (--remaining == 0) { m++; remaining = m - 2; }
        }
    }

    int init(int first, Bytes input, int escape) throws IOException {
        check.run();
        boolean reset = (first & 0x20) != 0;
        int mb = reset ? input.read() : -1;
        if ((first & 0x40) != 0) escape = input.read();
        range.init(input);
        if (reset) {
            allocated = false;
            int order = (first & 31) + 1;
            if (order > 16) order = 16 + (order - 16) * 3;
            if (order == 1) throw RarException.invalid("Invalid PPMd order");
            long bytes = (mb + 1L) << 20;
            if (bytes <= 0 || bytes > maximum) throw RarException.limit("PPMd model exceeds memory limit");
            if (size != bytes || mem == null) {
                mem = null;
                mem = new byte[(int) bytes];
                size = (int) bytes;
            }
            maxOrder = order;
            restart();
            allocated = true;
        } else if (!allocated) throw RarException.invalid("Missing PPMd model");
        return escape;
    }

    void reset() { allocated = false; }

    private int u8(int at) { return mem[at] & 255; }
    private void put8(int at, int value) { mem[at] = (byte) value; }
    private int u16(int at) { return u8(at) | (u8(at + 1) << 8); }
    private void put16(int at, int value) { put8(at, value); put8(at + 1, value >>> 8); }
    private int u32(int at) { return u16(at) | (u16(at + 2) << 16); }
    private void put32(int at, int value) { put16(at, value); put16(at + 2, value >>> 16); }
    private int statsCount(int context) { return u16(context); }
    private int sum(int context) { return u16(context + 2); }
    private void sum(int context, int value) { put16(context + 2, value); }
    private int stats(int context) { return u32(context + 4); }
    private int suffix(int context) { return u32(context + 8); }
    private static int one(int context) { return context + 2; }
    private int symbol(int state) { return u8(state); }
    private int freq(int state) { return u8(state + 1); }
    private void freq(int state, int value) { put8(state + 1, value); }
    private int successor(int state) { return u32(state + 2); }
    private void successor(int state, int value) { put32(state + 2, value); }
    private void copy(int from, int to) { System.arraycopy(mem, from, mem, to, 6); }
    private void swap(int a, int b) {
        int low = u32(a), high = u16(a + 4);
        copy(b, a); put32(b, low); put16(b + 4, high);
    }
    private int i2u(int index) { return indx2units[index]; }
    private int u2i(int units) { return units2indx[units - 1]; }
    private void insert(int node, int index) { put32(node, freeList[index]); freeList[index] = node; }
    private int remove(int index) { int node = freeList[index]; freeList[index] = u32(node); return node; }
    private int contextUnit() { hiUnit -= UNIT; return hiUnit; }

    private void split(int ptr, int oldIndex, int newIndex) {
        int units = i2u(oldIndex) - i2u(newIndex);
        ptr += UNIT * i2u(newIndex);
        int i = u2i(units);
        if (i2u(i) != units) {
            int k = i2u(--i);
            insert(ptr + UNIT * k, units - k - 1);
        }
        insert(ptr, i);
    }

    private void glue() {
        glueCount = 255;
        int visited = 0;
        if (loUnit != hiUnit) put16(loUnit, 1);
        int n = 0;
        for (int i = 0; i < INDEXES; i++) {
            int units = i2u(i), next = freeList[i];
            freeList[i] = 0;
            while (next != 0) {
                if ((visited++ & 4095) == 0) check.run();
                int node = next;
                next = u32(node);
                put16(node, 0); put16(node + 2, units); put32(node + 4, n); n = node;
            }
        }
        int head = n, previous = -1;
        while (n != 0) {
            if ((visited++ & 4095) == 0) check.run();
            int node = n, units = u16(node + 2);
            n = u32(node + 4);
            if (units == 0) {
                if (previous < 0) head = n; else put32(previous, n);
                continue;
            }
            previous = node + 4;
            while (true) {
                int next = node + units * UNIT;
                units += u16(next + 2);
                if (u16(next) != 0 || units >= 0x10000) break;
                put16(node + 2, units); put16(next + 2, 0);
            }
        }
        n = head;
        while (n != 0) {
            if ((visited++ & 4095) == 0) check.run();
            int node = n, units = u16(node + 2);
            n = u32(node + 4);
            if (units == 0) continue;
            while (units > 128) { insert(node, INDEXES - 1); units -= 128; node += 128 * UNIT; }
            int i = u2i(units);
            if (i2u(i) != units) { int k = i2u(--i); insert(node + k * UNIT, units - k - 1); }
            insert(node, i);
        }
    }

    private int allocRare(int index) {
        if (glueCount == 0) { glue(); if (freeList[index] != 0) return remove(index); }
        int i = index;
        while (true) {
            if (++i == INDEXES) {
                int bytes = UNIT * i2u(index);
                glueCount--;
                if (unitsStart - text <= bytes) return 0;
                unitsStart -= bytes;
                return unitsStart;
            }
            if (freeList[i] != 0) break;
        }
        int block = remove(i);
        split(block, i, index);
        return block;
    }

    private int alloc(int index) {
        if (freeList[index] != 0) return remove(index);
        int bytes = UNIT * i2u(index);
        if (hiUnit - loUnit >= bytes) { int at = loUnit; loUnit += bytes; return at; }
        return allocRare(index);
    }

    private void restart() {
        check.run();
        Arrays.fill(freeList, 0);
        text = 0; hiUnit = size;
        unitsStart = hiUnit - size / 8 / UNIT * 7 * UNIT;
        loUnit = unitsStart; glueCount = 0;
        orderFall = maxOrder;
        initRl = -Math.min(maxOrder, 12) - 1;
        runLength = initRl; prevSuccess = 0;
        hiUnit -= UNIT;
        int context = hiUnit, s = loUnit;
        loUnit += UNIT * 128;
        maxContext = minContext = context; foundState = s;
        put16(context, 256); sum(context, 257); put32(context + 4, s); put32(context + 8, 0);
        for (int i = 0; i < 256; i++) { int at = s + 6 * i; put8(at, i); freq(at, 1); successor(at, 0); }
        for (int i = 0; i < 128; i++) {
            for (int k = 0; k < 8; k++) {
                int value = 16384 - INIT_BIN_ESC[k] / (i + 2);
                for (int m = 0; m < 64; m += 8) binSumm[i][k + m] = value;
            }
        }
        for (int i = 0; i < see.length; i++) {
            for (int j = 0; j < see[i].length; j++) see[i][j] = new See((5 * i + 10) << 3, 3, 4);
        }
        dummySee = new See(0, 7, 64);
    }

    private int createSuccessors() {
        int context = minContext, up = successor(foundState), found = symbol(foundState), count = 0;
        if (orderFall != 0) successors[count++] = foundState;
        while (suffix(context) != 0) {
            context = suffix(context);
            int s;
            if (statsCount(context) != 1) {
                s = stats(context);
                while (symbol(s) != found) s += 6;
            } else s = one(context);
            int next = successor(s);
            if (next != up) { context = next; if (count == 0) return context; break; }
            successors[count++] = s;
        }
        if (count == 0) return context;
        int newSymbol = u8(up++), newFreq;
        if (statsCount(context) == 1) newFreq = freq(one(context));
        else {
            int s = stats(context);
            while (symbol(s) != newSymbol) s += 6;
            int cf = freq(s) - 1, s0 = sum(context) - statsCount(context) - cf;
            newFreq = 1 + (2 * cf <= s0 ? (5 * cf > s0 ? 1 : 0) : (2 * cf + s0 - 1) / (2 * s0) + 1);
        }
        while (true) {
            int c1 = hiUnit != loUnit ? contextUnit() : freeList[0] != 0 ? remove(0) : allocRare(0);
            if (c1 == 0) return 0;
            put16(c1, 1); int s = one(c1); put8(s, newSymbol); freq(s, newFreq);
            successor(s, up); put32(c1 + 8, context); successor(successors[--count], c1); context = c1;
            if (count == 0) return context;
        }
    }

    private void updateModel() {
        int fs = foundState, fsSymbol = symbol(fs), fsFreq = freq(fs);
        if (fsFreq < MAX_FREQ / 4 && suffix(minContext) != 0) {
            int context = suffix(minContext);
            if (statsCount(context) == 1) {
                int s = one(context);
                if (freq(s) < 32) freq(s, freq(s) + 1);
            } else {
                int s = stats(context);
                if (symbol(s) != fsSymbol) {
                    do { s += 6; } while (symbol(s) != fsSymbol);
                    if (freq(s) >= freq(s - 6)) { swap(s, s - 6); s -= 6; }
                }
                if (freq(s) < MAX_FREQ - 9) { freq(s, freq(s) + 2); sum(context, sum(context) + 2); }
            }
        }
        if (orderFall == 0) {
            int context = createSuccessors();
            if (context == 0) restart();
            else { minContext = maxContext = context; successor(foundState, context); }
            return;
        }
        put8(text++, fsSymbol);
        if (text >= unitsStart) { restart(); return; }
        int maxSuccessor = text, minSuccessor = successor(fs);
        if (minSuccessor != 0) {
            if (minSuccessor <= maxSuccessor) {
                minSuccessor = createSuccessors();
                if (minSuccessor == 0) { restart(); return; }
            }
            if (--orderFall == 0) {
                maxSuccessor = minSuccessor;
                if (maxContext != minContext) text--;
            }
        } else { successor(fs, maxSuccessor); minSuccessor = minContext; }
        int mc = minContext, context = maxContext;
        minContext = maxContext = minSuccessor;
        if (context == mc) return;
        int ns = statsCount(mc);
        fsFreq = freq(foundState);
        long s0 = (sum(mc) - ns - (fsFreq - 1L)) & MASK;
        do {
            int ns1 = statsCount(context), sum;
            if (ns1 != 1) {
                if ((ns1 & 1) == 0) {
                    int oldUnits = ns1 >>> 1, index = u2i(oldUnits);
                    if (index != u2i(oldUnits + 1)) {
                        int ptr = alloc(index + 1);
                        if (ptr == 0) { restart(); return; }
                        int old = stats(context);
                        System.arraycopy(mem, old, mem, ptr, oldUnits * UNIT);
                        insert(old, index); put32(context + 4, ptr);
                    }
                }
                sum = sum(context);
                sum += (2 * ns1 < ns ? 1 : 0) + (4 * ns1 <= ns && sum <= 8 * ns1 ? 2 : 0);
            } else {
                int s = alloc(0);
                if (s == 0) { restart(); return; }
                int single = one(context), f = freq(single);
                copy(single, s); put32(context + 4, s);
                f = f < MAX_FREQ / 4 - 1 ? f * 2 : MAX_FREQ - 4;
                freq(s, f); sum = f + initEsc + (ns > 3 ? 1 : 0);
            }
            int s = stats(context) + ns1 * 6;
            long cf = (2L * (sum + 6) * fsFreq) & MASK;
            long sf = (s0 + sum) & MASK;
            put8(s, fsSymbol); put16(context, ns1 + 1); successor(s, maxSuccessor);
            if (cf < ((6 * sf) & MASK)) {
                cf = 1 + (cf > sf ? 1 : 0) + (cf >= ((4 * sf) & MASK) ? 1 : 0);
                sum += 3;
            } else {
                cf = 4 + (cf >= ((9 * sf) & MASK) ? 1 : 0)
                        + (cf >= ((12 * sf) & MASK) ? 1 : 0) + (cf >= ((15 * sf) & MASK) ? 1 : 0);
                sum += (int) cf;
            }
            sum(context, sum); freq(s, (int) cf);
            context = suffix(context);
        } while (context != mc);
    }

    private void rescale() {
        int mc = minContext, first = stats(mc), s = foundState;
        if (s != first) {
            int low = u32(s), high = u16(s + 4);
            System.arraycopy(mem, first, mem, first + 6, s - first);
            put32(first, low); put16(first + 4, high); s = first;
        }
        int sumFreq = freq(s), escFreq = sum(mc) - sumFreq, adder = orderFall != 0 ? 1 : 0;
        sumFreq = (sumFreq + 4 + adder) >>> 1;
        int remaining = statsCount(mc) - 1;
        freq(s, sumFreq);
        do {
            s += 6;
            int f = freq(s); escFreq -= f; f = (f + adder) >>> 1;
            sumFreq += f; freq(s, f);
            if (f > freq(s - 6)) {
                int low = u32(s), high = u16(s + 4), s1 = s;
                do { copy(s1 - 6, s1); s1 -= 6; } while (s1 != first && f > freq(s1 - 6));
                put32(s1, low); put16(s1 + 4, high);
            }
        } while (--remaining != 0);
        if (freq(s) == 0) {
            int removed = 0;
            do { removed++; s -= 6; } while (freq(s) == 0);
            escFreq += removed;
            int count = statsCount(mc), updated = count - removed;
            put16(mc, updated);
            int n0 = (count + 1) >>> 1;
            if (updated == 1) {
                int f = freq(first);
                do { escFreq >>>= 1; f = (f + 1) >>> 1; } while (escFreq > 1);
                int single = one(mc); copy(first, single); freq(single, f); foundState = single;
                insert(first, u2i(n0));
                return;
            }
            int n1 = (updated + 1) >>> 1;
            if (n0 != n1) {
                int i0 = u2i(n0), i1 = u2i(n1);
                if (i0 != i1) {
                    if (freeList[i1] != 0) {
                        int ptr = remove(i1); put32(mc + 4, ptr);
                        System.arraycopy(mem, first, mem, ptr, n1 * UNIT); insert(first, i0);
                    } else split(first, i0, i1);
                }
            }
        }
        sum(mc, sumFreq + escFreq - (escFreq >>> 1));
        foundState = stats(mc);
    }

    private See escapeEstimate(int masked) {
        int mc = minContext, count = statsCount(mc);
        if (count == 256) return dummySee;
        int unmasked = count - masked;
        int row = ns2indx[unmasked - 1];
        int col = (unmasked < statsCount(suffix(mc)) - count ? 1 : 0)
                + (sum(mc) < 11 * count ? 2 : 0) + (masked > unmasked ? 4 : 0) + hiBitsFlag;
        return see[row][col];
    }

    private void nextContext() {
        int context = successor(foundState);
        if (orderFall == 0 && context > text) minContext = maxContext = context;
        else updateModel();
    }

    private void updateFirst() {
        int s = foundState, mc = minContext, f = freq(s), total = sum(mc);
        prevSuccess = 2 * f > total ? 1 : 0; runLength += prevSuccess;
        sum(mc, total + 4); freq(s, f + 4);
        if (f + 4 > MAX_FREQ) rescale();
        nextContext();
    }

    private void updateOther() {
        int s = foundState, f = freq(s) + 4, mc = minContext;
        sum(mc, sum(mc) + 4); freq(s, f);
        if (f > freq(s - 6)) {
            swap(s, s - 6); foundState = s - 6;
            if (f > MAX_FREQ) rescale();
        }
        nextContext();
    }

    private void updateBinary(int s) {
        int f = freq(s), context = successor(s);
        foundState = s; prevSuccess = 1; runLength++;
        freq(s, f + (f < 128 ? 1 : 0));
        if (orderFall == 0 && context > text) minContext = maxContext = context;
        else updateModel();
    }

    private void updateEscaped() {
        int f = freq(foundState) + 4;
        runLength = initRl; sum(minContext, sum(minContext) + 4); freq(foundState, f);
        if (f > MAX_FREQ) rescale();
        updateModel();
    }

    int decodeSymbol(Bytes input) throws IOException {
        if (!allocated) throw RarException.invalid("Missing PPMd model");
        try {
            int symbol = decode(input);
            if (symbol < 0) allocated = false;
            return symbol;
        } catch (IndexOutOfBoundsException | ArithmeticException failure) {
            allocated = false;
            RarException invalid = RarException.invalid("Invalid PPMd model state");
            invalid.initCause(failure);
            throw invalid;
        } catch (IOException | RuntimeException failure) {
            allocated = false;
            throw failure;
        }
    }

    private int decode(Bytes input) throws IOException {
        Arrays.fill(mask, 255);
        int mc = minContext, count = statsCount(mc);
        if (count != 1) {
            int s = stats(mc), total = sum(mc);
            int threshold = range.threshold(total), hi = threshold;
            int f = freq(s);
            threshold -= f;
            if (threshold < 0) {
                range.decode(0, f); range.normalize(input);
                foundState = s; int result = symbol(s); updateFirst(); return result;
            }
            prevSuccess = 0;
            for (int i = count - 1; i > 0; i--) {
                s += 6; f = freq(s); threshold -= f;
                if (threshold < 0) {
                    range.decode(hi - threshold - f, f); range.normalize(input);
                    foundState = s; int result = symbol(s); updateOther(); return result;
                }
            }
            if (hi >= total) throw RarException.invalid("Invalid PPMd frequency sum");
            hi -= threshold;
            range.decode(hi, total - hi);
            hiBitsFlag = high3(symbol(foundState));
            int first = stats(mc);
            for (int k = 0; k < count; k++) mask[symbol(first + 6 * k)] = 0;
        } else {
            int s = one(mc);
            hiBitsFlag = high3(symbol(foundState));
            int row = freq(s) - 1;
            int col = prevSuccess + ((runLength >> 26) & 0x20)
                    + ns2bs[statsCount(suffix(mc)) - 1] + high4(symbol(s)) + hiBitsFlag;
            int probability = binSumm[row][col];
            long size0 = ((range.value >>> 14) * probability) & MASK;
            probability -= (probability + 32) >>> 7;
            if (range.code < size0) {
                binSumm[row][col] = probability + 128;
                range.value = size0; range.normalize(input);
                int result = symbol(s); updateBinary(s); return result;
            }
            binSumm[row][col] = probability;
            initEsc = EXP_ESCAPE[probability >>> 10];
            range.low = (range.low + size0) & MASK;
            range.code = (range.code - size0) & MASK;
            range.value = ((range.value & ~16383L) - size0) & MASK;
            mask[symbol(s)] = 0; prevSuccess = 0;
        }
        while (true) {
            range.normalize(input);
            mc = minContext;
            int masked = statsCount(mc);
            do {
                orderFall++;
                mc = suffix(mc);
                if (mc == 0) return -1;
            } while (statsCount(mc) == masked);
            int first = stats(mc); count = statsCount(mc); minContext = mc;
            int hi = 0;
            for (int k = 0; k < count; k++) { int s = first + 6 * k; hi += freq(s) & mask[symbol(s)]; }
            See estimate = escapeEstimate(masked);
            int escape = count == 256 ? 1 : estimate.take();
            int total = escape + hi;
            int threshold = range.threshold(total);
            if (threshold < hi) {
                int s = first, left = threshold;
                do { left -= freq(s) & mask[symbol(s)]; s += 6; } while (left >= 0);
                s -= 6;
                int f = freq(s);
                range.decode(threshold - left - f, f); range.normalize(input);
                estimate.update(); foundState = s;
                int result = symbol(s); updateEscaped(); return result;
            }
            if (threshold >= total) throw RarException.invalid("Invalid PPMd escape symbol");
            range.decode(hi, total - hi);
            estimate.summ = (estimate.summ + total) & 65535;
            for (int k = 0; k < count; k++) mask[symbol(first + 6 * k)] = 0;
        }
    }

    private static int high3(int symbol) { return ((symbol + 0xc0) >>> 5) & 8; }
    private static int high4(int symbol) { return ((symbol + 0xc0) >>> 4) & 16; }

    @Override public void close() { mem = null; allocated = false; size = 0; }

    private static final class See {
        private int summ, shift, count;
        See(int summ, int shift, int count) { this.summ = summ; this.shift = shift; this.count = count; }
        int take() { int r = summ >>> shift; summ = (summ - r) & 65535; return r == 0 ? 1 : r; }
        void update() {
            if (shift < 7) {
                count = (count - 1) & 255;
                if (count == 0) { summ = (summ << 1) & 65535; count = (3 << shift) & 255; shift++; }
            }
        }
    }

    private static final class Range {
        private long value, code, low;
        void init(Bytes input) throws IOException {
            code = low = 0; value = MASK;
            for (int i = 0; i < 4; i++) code = ((code << 8) | input.read()) & MASK;
            if (code == MASK) throw RarException.invalid("Invalid PPMd range code");
        }
        int threshold(int total) throws RarException {
            if (total <= 0 || total > value) throw RarException.invalid("Invalid PPMd range");
            value /= total;
            long result = code / value;
            if (result >= total) throw RarException.invalid("Invalid PPMd symbol range");
            return (int) result;
        }
        void decode(int start, int size) {
            long offset = (start * value) & MASK;
            low = (low + offset) & MASK; code = (code - offset) & MASK; value = (value * size) & MASK;
        }
        void normalize(Bytes input) throws IOException {
            int rounds = 0;
            while (true) {
                if (value == 0) throw RarException.invalid("Empty PPMd range");
                if ((low ^ ((low + value) & MASK)) >= 1L << 24) {
                    if (value >= 1L << 15) return;
                    value = -low & ((1L << 15) - 1);
                }
                if (++rounds > 8) throw RarException.invalid("Invalid PPMd normalization");
                code = ((code << 8) | input.read()) & MASK;
                value = (value << 8) & MASK; low = (low << 8) & MASK;
            }
        }
    }
}
