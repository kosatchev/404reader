/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.rar;

/** Limits checked before reading metadata, allocating a dictionary, or emitting bytes. */
public record RarLimits(long archiveBytes, long entryBytes, long expandedBytes,
        int entries, int headerBytes, long metadataBytes, int nameBytes, int dictionaryBytes) {
    public static final RarLimits DEFAULT = new RarLimits(1L << 30, 64L << 20, 2L << 30,
            25_000, 1 << 20, 16L << 20, 8192, 64 << 20);

    public RarLimits {
        if (archiveBytes <= 0 || entryBytes <= 0 || expandedBytes < entryBytes || entries <= 0
                || headerBytes < 32 || metadataBytes < headerBytes || nameBytes <= 0
                || nameBytes > headerBytes || dictionaryBytes <= 0) {
            throw new IllegalArgumentException("Invalid RAR limits");
        }
    }
}
