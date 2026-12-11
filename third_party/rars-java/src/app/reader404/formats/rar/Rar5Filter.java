/*
 * SPDX-License-Identifier: Apache-2.0
 * Java adaptation of the RAR5 filters in codec/rar50.rs and codec/filters.rs
 * from bitplane/rars. See UPSTREAM.txt for the pinned source and attribution.
 */
package app.reader404.formats.rar;

record Rar5Filter(long start, int length, int kind, int channels) implements LzFilter {
    @Override public void apply(byte[] data, Runnable check) throws RarException {
        check.run();
        if (kind == 0) {
            if (channels < 1 || channels > 32) throw RarException.invalid("Invalid DELTA channel count");
            byte[] decoded = new byte[data.length];
            int source = 0;
            for (int channel = 0; channel < channels; channel++) {
                int previous = 0;
                for (int index = channel; index < data.length; index += channels) {
                    if ((source & 65535) == 0) check.run();
                    previous = (previous - (data[source++] & 255)) & 255;
                    decoded[index] = (byte) previous;
                }
            }
            System.arraycopy(decoded, 0, data, 0, data.length);
        } else if (kind == 1 || kind == 2) {
            int mask = kind == 2 ? 0xfe : 0xff;
            for (int pos = 0; pos < data.length - 4;) {
                if ((pos & 65535) == 0) check.run();
                if (((data[pos] & 255) & mask) != 0xe8) { pos++; continue; }
                int at = pos + 1;
                int offset = (int) ((start + at) % 0x1000000);
                int address = (data[at] & 255) | ((data[at + 1] & 255) << 8)
                        | ((data[at + 2] & 255) << 16) | (data[at + 3] << 24);
                Integer value = null;
                if (address < 0) {
                    if (address + offset >= 0) value = address + 0x1000000;
                } else if (address - 0x1000000 < 0) value = address - offset;
                if (value != null) {
                    for (int i = 0; i < 4; i++) data[at + i] = (byte) (value >>> (i * 8));
                }
                pos += 5;
            }
        } else if (kind == 3) {
            for (int pos = 0; pos + 3 < data.length; pos += 4) {
                if ((pos & 65535) == 0) check.run();
                if ((data[pos + 3] & 255) == 0xeb) {
                    int offset = (data[pos] & 255) | ((data[pos + 1] & 255) << 8) | ((data[pos + 2] & 255) << 16);
                    offset -= (int) ((start + pos) / 4);
                    for (int i = 0; i < 3; i++) data[pos + i] = (byte) (offset >>> (i * 8));
                }
            }
        } else throw RarException.unsupported("Unknown RAR5 filter");
    }
}
