/*
 * SPDX-License-Identifier: Apache-2.0
 * Java port of the six native standard filters in codec/rar29/standard_filters.rs
 * and codec/filters.rs in bitplane/rars. This does not interpret RARVM bytecode.
 */
package app.reader404.formats.rar;

record Rar4Filter(long start, int length, int kind, int r0, int r1) implements LzFilter {
    @Override public void apply(byte[] data, Runnable check) throws RarException {
        check.run();
        switch (kind) {
            case 0, 1 -> x86(data, check);
            case 2 -> itanium(data, check);
            case 3 -> delta(data, check);
            case 4 -> rgb(data, check);
            case 5 -> audio(data, check);
            default -> throw RarException.unsupported("Unknown standard RAR4 filter");
        }
    }

    private void x86(byte[] data, Runnable check) {
        int mask = kind == 1 ? 0xfe : 0xff;
        int nextCheck = 0;
        for (int pos = 0; pos < data.length - 4;) {
            if (pos >= nextCheck) { check.run(); nextCheck = pos + 65536; }
            if (((data[pos] & 255) & mask) != 0xe8) { pos++; continue; }
            int at = pos + 1, offset = (int) (start + at), address = word(data, at), value = address;
            if (address >= 0 && address < 0x1000000) value = address - offset;
            else if (address < 0 && address + offset >= 0) value = address + 0x1000000;
            put(data, at, value); pos += 5;
        }
    }

    private void itanium(byte[] data, Runnable check) {
        int base = (int) start >>> 4;
        for (int pos = 0; pos < data.length - 21; pos += 16) {
            if ((pos & 65535) == 0) check.run();
            int mask = (0x334b0000 >>> (data[pos] & 0x1e)) & 3;
            if (mask == 0) continue;
            for (mask++; mask <= 4; mask++) {
                int at = pos + mask * 5 - 8;
                if ((((data[at + 3] & 255) >>> mask) & 15) == 5) {
                    int raw = word(data, at);
                    int value = ((raw >>> mask) - (base + pos / 16)) & 0xfffff;
                    put(data, at, (raw & ~(0xfffff << mask)) | (value << mask));
                }
            }
        }
    }

    private void delta(byte[] data, Runnable check) throws RarException {
        if (r0 <= 0 || r0 > 1024) throw RarException.invalid("Invalid RAR4 DELTA channels");
        byte[] decoded = new byte[data.length];
        int source = 0;
        for (int channel = 0; channel < r0; channel++) {
            int previous = 0;
            for (int pos = channel; pos < data.length; pos += r0) {
                if ((source & 65535) == 0) check.run();
                previous = (previous - (data[source++] & 255)) & 255;
                decoded[pos] = (byte) previous;
            }
        }
        System.arraycopy(decoded, 0, data, 0, data.length);
    }

    private void rgb(byte[] data, Runnable check) throws RarException {
        long rawWidth = Integer.toUnsignedLong(r0);
        if (rawWidth < 3 || rawWidth - 3 > data.length || r1 < 0 || r1 > 2) {
            throw RarException.invalid("Invalid RGB parameters");
        }
        int width = (int) rawWidth - 3;
        if (data.length < 3 || width == 0 || width % 3 != 0) throw RarException.invalid("Invalid RGB width");
        byte[] decoded = new byte[data.length];
        int source = 0;
        for (int channel = 0; channel < 3; channel++) {
            int previous = 0;
            for (int pos = channel; pos < data.length; pos += 3) {
                if ((source & 65535) == 0) check.run();
                int predicted = previous;
                if (pos >= width + 3) {
                    int upper = decoded[pos - width] & 255, left = decoded[pos - width - 3] & 255;
                    int p = previous + upper - left;
                    int a = Math.abs(p - previous), b = Math.abs(p - upper), c = Math.abs(p - left);
                    predicted = a <= b && a <= c ? previous : b <= c ? upper : left;
                }
                previous = (predicted - (data[source++] & 255)) & 255;
                decoded[pos] = (byte) previous;
            }
        }
        for (int pos = r1; pos < data.length - 2; pos += 3) {
            int green = decoded[pos + 1] & 255;
            decoded[pos] = (byte) (decoded[pos] + green);
            decoded[pos + 2] = (byte) (decoded[pos + 2] + green);
        }
        System.arraycopy(decoded, 0, data, 0, data.length);
    }

    private void audio(byte[] data, Runnable check) throws RarException {
        if (r0 <= 0 || r0 > 128) throw RarException.invalid("Invalid RAR4 AUDIO channels");
        byte[] decoded = new byte[data.length];
        int source = 0;
        for (int channel = 0; channel < r0; channel++) {
            int previous = 0, previousDelta = 0, d1 = 0, d2 = 0, count = 0;
            int[] k = new int[3], differences = new int[7];
            for (int pos = channel; pos < data.length; pos += r0) {
                if ((source & 65535) == 0) check.run();
                int d3 = d2; d2 = previousDelta - d1; d1 = previousDelta;
                int predicted = ((8 * previous + k[0] * d1 + k[1] * d2 + k[2] * d3) >> 3) & 255;
                int encoded = data[source++] & 255;
                int value = (predicted - encoded) & 255;
                decoded[pos] = (byte) value;
                previousDelta = (byte) (value - previous); previous = value;
                int d = ((byte) encoded) << 3;
                differences[0] += Math.abs(d);
                differences[1] += Math.abs(d - d1); differences[2] += Math.abs(d + d1);
                differences[3] += Math.abs(d - d2); differences[4] += Math.abs(d + d2);
                differences[5] += Math.abs(d - d3); differences[6] += Math.abs(d + d3);
                if ((count++ & 31) == 0) {
                    int best = 0;
                    for (int i = 1; i < differences.length; i++) if (differences[i] < differences[best]) best = i;
                    java.util.Arrays.fill(differences, 0);
                    if (best != 0) {
                        int index = (best - 1) / 2;
                        if ((best & 1) != 0 && k[index] >= -16) k[index]--;
                        else if ((best & 1) == 0 && k[index] < 16) k[index]++;
                    }
                }
            }
        }
        System.arraycopy(decoded, 0, data, 0, data.length);
    }

    private static int word(byte[] data, int at) {
        return (data[at] & 255) | ((data[at + 1] & 255) << 8) | ((data[at + 2] & 255) << 16) | (data[at + 3] << 24);
    }
    private static void put(byte[] data, int at, int value) {
        for (int i = 0; i < 4; i++) data[at + i] = (byte) (value >>> (i * 8));
    }
}
