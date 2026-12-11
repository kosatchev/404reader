/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.rar;

import java.security.MessageDigest;
import java.util.zip.CRC32;

/** RAR5 BLAKE2sp takes precedence over the optional legacy CRC32 field. */
final class RarChecksums {
    private final RarEntry entry;
    private final CRC32 crc = new CRC32();
    private final Blake2sp blake;

    RarChecksums(RarEntry entry) { this.entry = entry; blake = entry.extraHash() ? new Blake2sp() : null; }

    void update(byte[] data, int offset, int size) {
        crc.update(data, offset, size);
        if (blake != null) blake.update(data, offset, size);
    }

    void finish() throws RarException {
        if (blake == null) RarArchive.verifyCrc(entry, crc.getValue());
        if (blake != null && !MessageDigest.isEqual(blake.finish(), entry.hash())) {
            throw new RarException(RarException.Reason.CHECKSUM, "Member BLAKE2sp mismatch: " + entry.name());
        }
    }
}
