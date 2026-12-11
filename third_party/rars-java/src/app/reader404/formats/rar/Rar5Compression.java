/*
 * SPDX-License-Identifier: Apache-2.0
 * Java adaptation of rar50.rs::decode_compression_info in bitplane/rars.
 * See UPSTREAM.txt for the pinned source and attribution.
 */
package app.reader404.formats.rar;

/** Compression metadata shared by RAR5 and RAR7 members in the RAR5 container. */
record Rar5Compression(int version, int method, long dictionarySize, boolean solid) {
    static Rar5Compression read(long value, boolean directory) throws RarException {
        if (value < 0) throw RarException.invalid("Invalid RAR5 compression information");
        int format = (int) (value & 63);
        if (format > 1) throw RarException.unsupported("Unknown RAR compression version");
        int power = (int) ((value >>> 10) & 31);
        if (power > (format == 0 ? 15 : 23) || (value >>> (format == 0 ? 15 : 21)) != 0) {
            throw RarException.invalid("Invalid RAR dictionary encoding");
        }
        long dictionary = 128L * 1024 << power;
        if (format == 1) dictionary += dictionary / 32 * ((value >>> 15) & 31);
        // RAR7 can describe RAR5-coded data using the newer dictionary flags.
        int version = format == 0 || (value & 0x100000) != 0 ? 50 : 70;
        return new Rar5Compression(version, (int) ((value >>> 7) & 7),
                directory ? 0 : dictionary, (value & 64) != 0);
    }
}
