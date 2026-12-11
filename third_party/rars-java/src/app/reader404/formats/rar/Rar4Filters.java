/*
 * SPDX-License-Identifier: Apache-2.0
 * Java adaptation of the bounded filter-record parser and standard-program
 * identification in codec/rar29.rs and codec/rar29/standard_filters.rs, bitplane/rars.
 * Only fingerprinted native standard filters are executed; no VM interpreter.
 */
package app.reader404.formats.rar;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.zip.CRC32;

final class Rar4Filters {
    private static final int[] CODE_LENGTHS = {53, 57, 120, 29, 149, 216};
    private static final long[] CODE_CRCS = {0xad576887L, 0x3cd7e57eL, 0x3769893fL,
        0x0e06077dL, 0x1c2c5dc8L, 0xbc85e701L};
    private final ArrayList<Program> programs = new ArrayList<>();
    private final Runnable check;
    private int last;
    private int records;

    private static final class Program {
        final int kind;
        int blockSize, executions;
        Program(int kind, int blockSize) { this.kind = kind; this.blockSize = blockSize; }
    }

    Rar4Filters(Runnable check) { this.check = check; }

    void reset() { programs.clear(); last = records = 0; }
    void beginMember() { records = 0; }

    void read(Ppmd7.Bytes source, LzWindow window, long memberSize) throws IOException {
        check.run();
        if (++records > 8192) throw RarException.limit("RAR4 filter record limit");
        int first = source.read(), length = (first & 7) + 1;
        if (length == 7) length = source.read() + 7;
        else if (length == 8) length = (source.read() << 8) | source.read();
        byte[] data = new byte[length];
        for (int i = 0; i < length; i++) {
            if ((i & 1023) == 0) check.run();
            data[i] = (byte) source.read();
        }
        BitInput bits = new BitInput(new ByteArrayInputStream(data), (long) length * 8);
        long index = last;
        if ((first & 0x80) != 0) {
            long value = number(bits);
            if (value == 0) { window.clearFilters(); programs.clear(); index = 0; }
            else index = value - 1;
        }
        if (index > programs.size()) throw RarException.invalid("Invalid RAR4 filter index");
        last = (int) index;
        boolean fresh = last == programs.size();
        long start = window.produced() + number(bits) + ((first & 0x40) != 0 ? 258 : 0);
        long size = fresh ? 0 : programs.get(last).blockSize;
        if ((first & 0x20) != 0) size = number(bits);
        if (size > 0x40000) throw RarException.limit("RAR4 filter block limit");
        int[] registers = new int[7];
        registers[3] = 0x3c000; registers[4] = (int) size;
        if (!fresh) registers[5] = programs.get(last).executions;
        if ((first & 0x10) != 0) {
            int mask = bits.bits(7);
            for (int i = 0; i < registers.length; i++) {
                if ((mask & (1 << i)) != 0) registers[i] = (int) number(bits);
            }
        }
        Program program;
        if (fresh) {
            if (programs.size() >= 8192) throw RarException.limit("RAR4 filter program limit");
            long codeSize = number(bits);
            if (codeSize == 0 || codeSize >= 65536) throw RarException.invalid("Invalid RAR4 filter code size");
            CRC32 crc = new CRC32();
            int xor = 0;
            for (int i = 0; i < codeSize; i++) {
                if ((i & 1023) == 0) check.run();
                int value = bits.bits(8); xor ^= value; crc.update(value);
            }
            int kind = -1;
            for (int i = 0; i < CODE_LENGTHS.length; i++) {
                if (codeSize == CODE_LENGTHS[i] && crc.getValue() == CODE_CRCS[i] && xor == 0) kind = i;
            }
            if (kind < 0) throw RarException.unsupported("Non-standard RAR4 VM program");
            program = new Program(kind, (int) size);
            programs.add(program);
        } else {
            program = programs.get(last);
            program.executions++; program.blockSize = (int) size;
        }
        if ((first & 8) != 0) {
            long globals = number(bits);
            if (globals > 8128) throw RarException.limit("RAR4 filter global data limit");
            for (int i = 0; i < globals; i++) {
                if ((i & 1023) == 0) check.run();
                bits.bits(8);
            }
        }
        // Definitions after a member's last output byte can be reused in solid members.
        if (size != 0 && start < memberSize) {
            window.filter(new Rar4Filter(start, (int) size, program.kind, registers[0], registers[1]));
        }
    }

    private static long number(BitInput bits) throws IOException {
        return switch (bits.bits(2)) {
            case 0 -> bits.bits(4);
            case 1 -> {
                int high = bits.bits(8);
                yield high >= 16 ? high : 0xffffff00L | ((long) high << 4) | bits.bits(4);
            }
            case 2 -> bits.bits(16);
            default -> ((long) bits.bits(16) << 16) | bits.bits(16);
        };
    }
}
