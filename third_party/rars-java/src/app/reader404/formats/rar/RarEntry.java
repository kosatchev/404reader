/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.rar;

import java.util.Arrays;
import java.util.Objects;

/** Archive names are metadata. The decoder never resolves them as filesystem paths. */
public record RarEntry(int index, String name, long packedSize, long size, long crc32,
        int method, int version, long dictionarySize, boolean directory, boolean solid,
        boolean regular, byte[] hash, long dataOffset) {
    public RarEntry { hash = hash == null ? null : hash.clone(); }
    @Override public byte[] hash() { return hash == null ? null : hash.clone(); }
    public boolean extraHash() { return hash != null; }
    @Override public boolean equals(Object value) {
        if (this == value) return true;
        if (!(value instanceof RarEntry other)) return false;
        return index == other.index && name.equals(other.name) && packedSize == other.packedSize
                && size == other.size && crc32 == other.crc32 && method == other.method
                && version == other.version && dictionarySize == other.dictionarySize
                && directory == other.directory && solid == other.solid && regular == other.regular
                && dataOffset == other.dataOffset && Arrays.equals(hash, other.hash);
    }
    @Override public int hashCode() {
        return 31 * Objects.hash(index, name, packedSize, size, crc32, method, version,
                dictionarySize, directory, solid, regular, dataOffset) + Arrays.hashCode(hash);
    }
}
