/*
 * SPDX-License-Identifier: Apache-2.0
 * Java adaptation of the read-only RAR4/RAR5 framing and filename handling in
 * bitplane/rars. Original source, attribution and scope: UPSTREAM.txt.
 */
package app.reader404.formats.rar;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;

/**
 * Read-only JVM kernel. Operations are sequential; close releases its owned file descriptor.
 * A caller owns the output stream and must discard partial output after any exception.
 * No Android classes are required. The viewer separately owns page paths and its disk cache.
 */
public class RarArchive implements Closeable {
    public enum Family { RAR4, RAR5 }
    private static final byte[] RAR4 = {'R', 'a', 'r', '!', 0x1a, 7, 0};
    private static final byte[] RAR5 = {'R', 'a', 'r', '!', 0x1a, 7, 1, 0};
    private static final OutputStream DISCARD = new OutputStream() {
        @Override public void write(int value) { }
        @Override public void write(byte[] data, int offset, int size) { }
    };
    private final RandomAccessFile file;
    private final long length;
    private final RarLimits limits;
    private final BooleanSupplier canceled;
    private final List<RarEntry> entries = new ArrayList<>();
    private final Family family;
    private long metadata;
    private long expanded;
    private int headers;
    private boolean closed;
    private boolean extracting;
    private int decoded = -1;
    private Rar5Decoder decoder5;
    private Rar29Decoder decoder29;
    private Rar20Decoder decoder20;
    private Rar15Decoder decoder15;

    public RarArchive(File source) throws IOException { this(source, RarLimits.DEFAULT, () -> false); }

    public RarArchive(File source, RarLimits limits, BooleanSupplier canceled) throws IOException {
        this.limits = Objects.requireNonNull(limits);
        this.canceled = Objects.requireNonNull(canceled);
        file = new RandomAccessFile(source, "r");
        try {
            length = file.length();
            if (length > limits.archiveBytes()) throw RarException.limit("Archive is too large");
            check();
            byte[] signature = read(0, (int) Math.min(8, length));
            if (signature.length >= 8 && Arrays.equals(signature, RAR5)) {
                family = Family.RAR5;
                index5();
            } else if (signature.length >= 7 && Arrays.equals(Arrays.copyOf(signature, 7), RAR4)) {
                family = Family.RAR4;
                index4();
            } else {
                throw RarException.unsupported("Expected a RAR4/RAR5 signature at offset zero");
            }
        } catch (IOException | RuntimeException | Error failure) {
            try { file.close(); } catch (IOException closing) { failure.addSuppressed(closing); }
            throw failure;
        }
    }

    public Family family() { return family; }
    public List<RarEntry> entries() { return Collections.unmodifiableList(entries); }

    private void check() {
        if (Thread.currentThread().isInterrupted() || canceled.getAsBoolean()) throw new CancellationException();
    }

    private byte[] read(long offset, int size) throws IOException {
        check();
        if (size < 0 || offset < 0 || offset > length || size > length - offset) {
            throw RarException.invalid("Truncated archive");
        }
        byte[] data = new byte[size];
        file.seek(offset);
        file.readFully(data);
        return data;
    }

    private void admitHeader(int size) throws RarException {
        if (++headers > limits.entries() || size > limits.headerBytes()
                || size > limits.metadataBytes() - metadata) {
            throw RarException.limit("Archive metadata limit exceeded");
        }
        metadata += size;
    }

    private void add(String name, long packed, long size, long crc, int method, int version,
            long dictionary, boolean directory, boolean solid, boolean regular, byte[] hash,
            long offset) throws RarException {
        if (packed < 0 || size < 0 || offset > length || packed > length - offset) {
            throw RarException.invalid("Invalid member bounds");
        }
        if (size > limits.entryBytes() || size > limits.expandedBytes() - expanded
                || dictionary > limits.dictionaryBytes()) throw RarException.limit("Member resource limit exceeded");
        if (name.isEmpty() || name.indexOf('\0') >= 0) throw RarException.invalid("Invalid member name");
        expanded += size;
        entries.add(new RarEntry(entries.size(), name, packed, size, crc, method, version,
                dictionary, directory, solid, regular, hash, offset));
    }

    private void index4() throws IOException {
        long offset = 7;
        boolean main = false;
        boolean archiveSolid = false;
        boolean seenCompressed = false;
        boolean end = false;
        while (offset < length) {
            check();
            byte[] prefix = read(offset, 7);
            int type = prefix[2] & 255;
            int flags = u16(prefix, 3);
            int size = u16(prefix, 5);
            if (size < 7) throw RarException.invalid("Short RAR4 header");
            admitHeader(size);
            byte[] header = read(offset, size);
            int crcEnd = size;
            if (type == 0x73 && (flags & 2) != 0 || type == 0x75) crcEnd = Math.min(13, size);
            if (type == 0x74 && (flags & 8) != 0) {
                crcEnd = 32 + ((flags & 0x100) != 0 ? 8 : 0) + u16(header, 26) + ((flags & 0x400) != 0 ? 8 : 0);
                if (crcEnd > size) throw RarException.invalid("Invalid RAR4 comment boundary");
            }
            if (type == 0x77 && (flags & 0x8000) != 0 && size >= 18 && u16(header, 11) == 0x101) {
                int names = u16(header, 14) + u16(header, 16);
                if (names <= u32(header, 7)) {
                    if (names > limits.headerBytes() - size || names > limits.metadataBytes() - metadata) {
                        throw RarException.limit("Archive metadata limit exceeded");
                    }
                    metadata += names; header = read(offset, size + names); crcEnd = size + names;
                }
            }
            if (type != 0x76 && type != 0x79 && (crc(header, 2, crcEnd - 2) & 0xffff) != u16(header, 0)) {
                throw new RarException(RarException.Reason.CHECKSUM, "RAR4 header CRC mismatch");
            }
            if (crcEnd < size && (type == 0x73 || type == 0x74)) validateComment(header, crcEnd, size);
            if (!main && type != 0x73) throw RarException.invalid("Missing RAR4 main header");
            long packed = (flags & 0x8000) != 0 ? u32(header, 7) : 0;
            if (type == 0x73) {
                if (main || size < 13) throw RarException.invalid("Invalid RAR4 main header");
                main = true;
                archiveSolid = (flags & 8) != 0;
                if ((flags & 0x80) != 0) throw new RarException(RarException.Reason.PASSWORD, "Encrypted headers");
                if ((flags & 1) != 0) throw new RarException(RarException.Reason.VOLUMES, "Multipart archive");
            } else if (type == 0x74) {
                if (size < 32 || (flags & 0x8000) == 0) throw RarException.invalid("Short RAR4 file header");
                if ((flags & 3) != 0) throw new RarException(RarException.Reason.VOLUMES, "Split member");
                if ((flags & 4) != 0) throw new RarException(RarException.Reason.PASSWORD, "Encrypted member");
                long unpacked = u32(header, 11);
                int pos = 32;
                if ((flags & 0x100) != 0) {
                    long highPacked = u32(header, pos);
                    long highSize = u32(header, pos + 4);
                    if (highPacked > 0x7fffffffL || highSize > 0x7fffffffL) {
                        throw RarException.limit("Member size exceeds signed 64-bit bounds");
                    }
                    packed |= highPacked << 32;
                    unpacked |= highSize << 32;
                    pos += 8;
                }
                int nameLength = u16(header, 26);
                if (nameLength > limits.nameBytes()) throw RarException.limit("Name is too long");
                range(header, pos, nameLength);
                String name = name4(Arrays.copyOfRange(header, pos, pos + nameLength), (flags & 0x200) != 0);
                pos += nameLength;
                if ((flags & 0x400) != 0) range(header, pos, 8);
                int version = header[24] & 255;
                long attr = u32(header, 28);
                boolean directory = (flags & 0xe0) == 0xe0 || version < 20 && (attr & 0x10) != 0;
                boolean regular = !directory && ((header[15] & 255) != 3 || (attr & 0170000) == 0
                        || (attr & 0170000) == 0100000);
                long dictionary = directory ? 0 : 64L * 1024 << ((flags >>> 5) & 7);
                int method = (header[25] & 255) - 0x30;
                boolean solid = version < 20 ? archiveSolid && seenCompressed : (flags & 0x10) != 0;
                add(name, packed, unpacked, u32(header, 16), method,
                        version, dictionary, directory, solid,
                        regular, null, offset + size);
                if (!directory && method != 0) seenCompressed = true;
            } else if (type == 0x75) {
                if (size < 13) throw RarException.invalid("Short RAR4 comment header");
            } else if (type == 0x7b) {
                if ((flags & 1) != 0) throw new RarException(RarException.Reason.VOLUMES, "Next volume required");
                end = true;
            } else if (type < 0x75 || type > 0x7a) {
                throw RarException.unsupported("Unknown RAR4 block type");
            }
            long next = offset + size;
            if (packed > length - next) throw RarException.invalid("Truncated RAR4 member");
            offset = next + packed;
            if (end) break;
        }
        // An end block is optional in legacy RAR framing. EOF is valid only
        // after a complete admitted header and its complete declared payload.
        if (!main || (!end && offset != length)) throw RarException.invalid("Incomplete RAR4 framing");
    }

    private static void validateComment(byte[] header, int start, int end) throws RarException {
        range(header, start, 13);
        int size = u16(header, start + 5);
        if ((header[start + 2] & 255) != 0x75 || size < 13 || size != end - start) {
            throw RarException.invalid("Invalid nested RAR4 comment");
        }
        if ((crc(header, start + 2, 11) & 0xffff) != u16(header, start)) {
            throw new RarException(RarException.Reason.CHECKSUM, "RAR4 nested comment header CRC mismatch");
        }
    }

    private void index5() throws IOException {
        long offset = 8;
        boolean main = false;
        boolean end = false;
        while (offset < length) {
            check();
            byte[] prefix = read(offset, (int) Math.min(14, length - offset));
            RarHeaderReader pre = new RarHeaderReader(prefix, 4, prefix.length);
            long bodySize = pre.vint();
            if (bodySize > limits.headerBytes() - pre.pos) throw RarException.limit("RAR5 header is too large");
            int size = pre.pos + (int) bodySize;
            admitHeader(size);
            byte[] header = read(offset, size);
            if (crc(header, 4, size - 4) != u32(header, 0)) {
                throw new RarException(RarException.Reason.CHECKSUM, "RAR5 header CRC mismatch");
            }
            RarHeaderReader cursor = new RarHeaderReader(header, pre.pos, size);
            long type = cursor.vint();
            long flags = cursor.vint();
            long extra = (flags & 1) != 0 ? cursor.vint() : 0;
            long packed = (flags & 2) != 0 ? cursor.vint() : 0;
            if (extra > size - cursor.pos) throw RarException.invalid("Invalid RAR5 extra area");
            int extraStart = size - (int) extra;
            cursor.end = extraStart;
            if ((flags & 0x18) != 0) throw new RarException(RarException.Reason.VOLUMES, "Split member");
            if (type == 4) throw new RarException(RarException.Reason.PASSWORD, "Encrypted headers");
            if (!main && type != 1) throw RarException.invalid("Missing RAR5 main header");
            if (type == 1) {
                if (main) throw RarException.invalid("Duplicate RAR5 main header");
                main = true;
                long archiveFlags = cursor.vint();
                if ((archiveFlags & 1) != 0) throw new RarException(RarException.Reason.VOLUMES, "Multipart archive");
                if ((archiveFlags & 2) != 0) cursor.vint();
                Rar5Metadata.main(new RarHeaderReader(header, extraStart, size));
            } else if (type == 2 || type == 3) {
                long fileFlags = cursor.vint();
                long unpacked = cursor.vint();
                cursor.vint(); // Attributes do not become filesystem permissions.
                if ((fileFlags & 2) != 0) cursor.u32();
                long crc = (fileFlags & 4) != 0 ? cursor.u32() : -1;
                long compression = cursor.vint();
                cursor.vint(); // Host OS does not change UTF-8 wire names.
                long nameSize = cursor.vint();
                if (nameSize > limits.nameBytes()) throw RarException.limit("Name is too long");
                String name = text(cursor.bytes((int) nameSize), StandardCharsets.UTF_8);
                Rar5Metadata.FileInfo info = Rar5Metadata.file(new RarHeaderReader(header, extraStart, size), type == 3);
                if (info.version() != 0) name += ";" + info.version();
                int version = (int) (compression & 63);
                int dictionaryPower = (int) ((compression >>> 10) & 31);
                if (version != 0) throw RarException.unsupported("RAR7/unknown compression version");
                if (dictionaryPower > 15 || (compression >>> 15) != 0) {
                    throw RarException.invalid("Invalid RAR5 dictionary encoding");
                }
                if ((fileFlags & 8) != 0) throw RarException.unsupported("Unknown unpacked size");
                if (type == 2) add(name, packed, unpacked, crc, (int) ((compression >>> 7) & 7),
                        50, 128L * 1024 << dictionaryPower, (fileFlags & 1) != 0,
                        (compression & 64) != 0, info.regular() && (fileFlags & 1) == 0, info.hash(), offset + size);
            } else if (type == 5) {
                if ((Rar5Metadata.endFlags(cursor) & 1) != 0) throw new RarException(RarException.Reason.VOLUMES, "Next volume required");
                end = true;
            } else if ((flags & 4) == 0) {
                throw RarException.unsupported("Unknown mandatory RAR5 block");
            }
            long next = offset + size;
            if (packed > length - next) throw RarException.invalid("Truncated RAR5 member");
            offset = next + packed;
            if (end) break;
        }
        if (!main || !end) throw RarException.invalid("Missing RAR5 end header");
    }

    public synchronized void extract(int index, OutputStream output) throws IOException {
        Objects.requireNonNull(output);
        if (closed) throw new IOException("Archive is closed");
        if (extracting) throw new IOException("Archive extraction is already active");
        extracting = true;
        try {
            extractMember(index, output);
        } catch (IOException | RuntimeException | Error failure) {
            // Stored and compressed requests share one failure boundary. No retained
            // dictionary or filter state survives an unsuccessful public operation.
            resetDecoder();
            throw failure;
        } finally {
            extracting = false;
        }
    }

    private void extractMember(int index, OutputStream output) throws IOException {
        check();
        RarEntry target = entries.get(index);
        if (!target.regular()) throw RarException.unsupported("Not a regular file");
        if (target.method() == 0) {
            extractStored(target, output);
            return;
        }
        int first = index;
        while (first > 0 && entries.get(first).solid()) {
            int previous = first - 1;
            while (previous >= 0 && (entries.get(previous).directory() || entries.get(previous).method() == 0)) previous--;
            if (previous < 0) break;
            first = previous;
        }
        if (decoded < first || decoded >= index) resetDecoder();
        else first = decoded + 1;
        for (int current = first; current <= index; current++) {
            RarEntry entry = entries.get(current);
            if (entry.directory()) continue;
            if (!entry.regular()) throw RarException.unsupported("Unsupported solid predecessor");
            OutputStream sink = current == index ? output : DISCARD;
            if (entry.method() == 0) extractStored(entry, sink);
            else {
                try (InputStream packed = packed(entry)) {
                    if (family == Family.RAR5) {
                        if (decoder5 == null) decoder5 = new Rar5Decoder(limits, this::check);
                        decoder5.extract(entry, packed, sink);
                    } else if (entry.version() == 15) {
                        if (decoder15 == null) decoder15 = new Rar15Decoder(limits, this::check);
                        decoder15.extract(entry, packed, sink);
                    } else if (entry.version() == 20 || entry.version() == 26) {
                        if (decoder20 == null) decoder20 = new Rar20Decoder(limits, this::check);
                        decoder20.extract(entry, packed, sink);
                    } else {
                        if (decoder29 == null) decoder29 = new Rar29Decoder(limits, this::check);
                        decoder29.extract(entry, packed, sink);
                    }
                }
                decoded = current;
            }
        }
    }

    private void resetDecoder() {
        if (decoder5 != null) decoder5.close();
        if (decoder29 != null) decoder29.close();
        if (decoder20 != null) decoder20.close();
        if (decoder15 != null) decoder15.close();
        decoder5 = null; decoder29 = null; decoder20 = null; decoder15 = null;
        decoded = -1;
    }

    private void extractStored(RarEntry entry, OutputStream output) throws IOException {
        if (entry.packedSize() != entry.size()) throw RarException.invalid("Stored member sizes differ");
        RarChecksums checksums = new RarChecksums(entry);
        try (InputStream input = packed(entry)) {
            byte[] buffer = new byte[65536];
            for (int count; (count = input.read(buffer)) != -1;) {
                check();
                output.write(buffer, 0, count);
                checksums.update(buffer, 0, count);
            }
        }
        checksums.finish();
    }

    private InputStream packed(RarEntry entry) throws IOException {
        file.seek(entry.dataOffset());
        return new BufferedInputStream(new InputStream() {
            private long remaining = entry.packedSize();
            @Override public int read() throws IOException {
                check();
                if (remaining == 0) return -1;
                int value = file.read();
                if (value < 0) throw RarException.invalid("Truncated member data");
                remaining--;
                return value;
            }
            @Override public int read(byte[] data, int offset, int size) throws IOException {
                if (offset < 0 || size < 0 || offset > data.length - size) throw new IndexOutOfBoundsException();
                check();
                if (size == 0) return 0;
                if (remaining == 0) return -1;
                int count = file.read(data, offset, (int) Math.min(size, remaining));
                if (count < 0) throw RarException.invalid("Truncated member data");
                remaining -= count;
                return count;
            }
        }, 65536) {
            // Archive operations are serialized. Keep per-byte bit decoding free
            // of a monitor; refill, bulk reads and bounded mark/reset stay with
            // BufferedInputStream. The underlying file never reads past this member.
            @Override public int read() throws IOException {
                byte[] data = buf;
                if (data != null && pos < count) return data[pos++] & 255;
                return super.read();
            }
        };
    }

    static void verifyCrc(RarEntry entry, long actual) throws RarException {
        if (entry.crc32() >= 0 && actual != entry.crc32()) {
            throw new RarException(RarException.Reason.CHECKSUM, "Member CRC mismatch: " + entry.name());
        }
    }

    @Override public synchronized void close() throws IOException {
        if (extracting) throw new IOException("Cannot close archive from an extraction callback");
        if (!closed) {
            closed = true;
            resetDecoder();
            file.close();
        }
    }

    private static String name4(byte[] data, boolean unicode) throws RarException {
        int zero = 0;
        while (zero < data.length && data[zero] != 0) zero++;
        if (!unicode) return text(Arrays.copyOf(data, zero), Charset.forName("IBM437"));
        if (zero == data.length) return text(data, StandardCharsets.UTF_8);
        try {
            return unicode4(data, zero);
        } catch (RarException invalidUnicode) {
            return text(Arrays.copyOf(data, zero), Charset.forName("IBM437"));
        }
    }

    private static String unicode4(byte[] data, int zero) throws RarException {
        RarHeaderReader cursor = new RarHeaderReader(data, zero + 1, data.length);
        int high = cursor.byteValue();
        char[] units = new char[data.length];
        int count = 0, flags = 0, bits = 0;
        while (cursor.pos < cursor.end) {
            if (bits == 0) { flags = cursor.byteValue(); bits = 8; }
            int mode = (flags >>> 6) & 3;
            flags <<= 2;
            bits -= 2;
            if (count >= units.length) throw RarException.invalid("Invalid Unicode name");
            if (mode == 0) units[count++] = (char) cursor.byteValue();
            else if (mode == 1) units[count++] = (char) ((high << 8) | cursor.byteValue());
            else if (mode == 2) units[count++] = (char) (cursor.byteValue() | (cursor.byteValue() << 8));
            else {
                int length = cursor.byteValue();
                boolean corrected = (length & 128) != 0;
                int correction = corrected ? cursor.byteValue() : 0;
                int run = (length & 127) + 2;
                if (!corrected) run = length + 2;
                if (run > zero - count) throw RarException.invalid("Invalid Unicode name run");
                for (int i = 0; i < run; i++) {
                    int low = ((data[count] & 255) + correction) & 255;
                    units[count++] = (char) (low | (corrected ? high << 8 : 0));
                }
            }
        }
        if (count == 0 || zero > count * 3) throw RarException.invalid("Invalid Unicode name length");
        for (int i = 0; i < count; i++) if (units[i] < 32) throw RarException.invalid("Unicode name contains controls");
        ByteBuffer utf16 = ByteBuffer.allocate(count * 2);
        for (int i = 0; i < count; i++) { utf16.put((byte) units[i]); utf16.put((byte) (units[i] >>> 8)); }
        return text(utf16.array(), StandardCharsets.UTF_16LE);
    }

    private static String text(byte[] data, Charset charset) throws RarException {
        try {
            return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString();
        } catch (CharacterCodingException failure) { throw RarException.invalid("Invalid member name encoding"); }
    }

    private static void range(byte[] data, int offset, int size) throws RarException {
        if (offset < 0 || size < 0 || offset > data.length || size > data.length - offset) {
            throw RarException.invalid("Truncated header field");
        }
    }

    private static int u16(byte[] data, int offset) throws RarException {
        range(data, offset, 2);
        return (data[offset] & 255) | ((data[offset + 1] & 255) << 8);
    }

    private static long u32(byte[] data, int offset) throws RarException {
        range(data, offset, 4);
        return (data[offset] & 255L) | ((data[offset + 1] & 255L) << 8)
                | ((data[offset + 2] & 255L) << 16) | ((data[offset + 3] & 255L) << 24);
    }

    private static long crc(byte[] data, int offset, int size) {
        CRC32 crc = new CRC32(); crc.update(data, offset, size); return crc.getValue();
    }

}
