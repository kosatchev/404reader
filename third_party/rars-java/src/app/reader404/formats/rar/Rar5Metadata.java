/*
 * SPDX-License-Identifier: Apache-2.0
 * Java adaptation of bitplane/rars RAR5 extra-record handling; see UPSTREAM.txt.
 */
package app.reader404.formats.rar;

/** RAR5 metadata policy, separate from archive framing and compressed payload decoding. */
final class Rar5Metadata {
    private Rar5Metadata() { }

    record FileInfo(byte[] hash, long version, boolean regular) { }

    static void main(RarHeaderReader extras) throws RarException {
        while (extras.remaining() > 0) {
            RarHeaderReader record = extras.record();
            long kind = record.vint();
            if (kind == 1) {
                long flags = record.vint();
                if ((flags & 1) != 0) record.vint();
                if ((flags & 2) != 0) record.vint();
            } else if (kind == 2) {
                long flags = record.vint();
                if ((flags & 1) != 0) record.skip(record.vint());
                if ((flags & 2) != 0) record.skip((flags & 12) == 4 ? 4 : 8);
                if (record.remaining() != 0) throw RarException.invalid("Trailing archive metadata bytes");
            }
        }
    }

    static FileInfo file(RarHeaderReader extras, boolean service) throws RarException {
        byte[] hash = null;
        long version = 0;
        boolean regular = true;
        while (extras.remaining() > 0) {
            RarHeaderReader record = extras.record();
            long kind = record.vint();
            if (kind == 1) throw new RarException(RarException.Reason.PASSWORD, "Encrypted member");
            if (kind == 2) {
                // Unknown hash types are optional. A declared BLAKE2sp must be complete.
                if (record.vint() == 0) {
                    if (hash != null) throw RarException.invalid("Duplicate member hash");
                    if (record.remaining() != 32) throw RarException.invalid("Invalid BLAKE2sp record length");
                    hash = record.bytes(32);
                }
            } else if (kind == 4 && !service) {
                version = version(record);
            } else if (kind == 5) {
                record.vint(); // Redirection type.
                record.vint(); // Redirection flags.
                record.skip(record.vint());
                if (record.remaining() != 0) throw RarException.invalid("Trailing redirection bytes");
                regular = false;
            }
            // WinRAR <=5.21 undercounted the final service SUBDATA record by one byte.
            if (kind == 7 && service && extras.remaining() == 1) extras.skip(1);
        }
        return new FileInfo(hash, version, regular);
    }

    private static long version(RarHeaderReader record) {
        // Display-only version metadata is best-effort, as in the source reader.
        try {
            record.vint();
            return record.vint();
        } catch (RarException incomplete) {
            return 0;
        }
    }

    static long endFlags(RarHeaderReader fields) throws RarException {
        // A complete but empty end block occurs in existing archives. Other required
        // fields stay strict; a nonempty, incomplete end flag is still an error.
        return fields.remaining() == 0 ? 0 : fields.vint();
    }
}
