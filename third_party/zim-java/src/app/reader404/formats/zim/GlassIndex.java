/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** The postlist and docdata B-trees of a single-file Glass database in a stored ZIM blob. */
final class GlassIndex {
    private static final byte[] MAGIC = {15, 13, 'X', 'a', 'p', 'i', 'a', 'n', ' ', 'G', 'l', 'a', 's', 's'};
    private static final int MAX_TAG = 65536;
    private final ZimInput input;
    private final ZimCluster.Range range;
    private final int blockSize;
    private final Tree posts;
    private final Tree docs;

    GlassIndex(ZimInput input, ZimCluster.Range range) throws IOException {
        this.input = input;
        this.range = range;
        if (range.length() < 2048) throw invalid();
        ByteBuffer header = input.read(range.start(), 2048).order(ByteOrder.BIG_ENDIAN);
        for (byte b : MAGIC) if (header.get() != b) throw unsupported();
        if (header.getShort() != 0x046e) throw unsupported();
        header.position(32); // UUID
        number(header); // revision
        posts = tree(header);
        docs = tree(header);
        blockSize = posts.size;
        if (blockSize != docs.size || range.length() % blockSize != 0) throw invalid();
        checkBlock(posts.root);
        checkBlock(docs.root);
    }

    private record Tree(long root, int depth, int size, long entries) {}

    long documentCount() { return docs.entries; }

    private static Tree tree(ByteBuffer header) throws ZimException {
        long root = number(header);
        long flags = number(header);
        long entries = number(header);
        long units = number(header);
        number(header); // compression settings
        long free = number(header);
        if (free > header.remaining()) throw invalid();
        header.position(header.position() + (int) free);
        if ((flags & 3) != 0 || flags > 16 || (units != 1 && units != 2 && units != 4 && units != 8)) {
            throw unsupported();
        }
        return new Tree(root, (int) flags / 4, (int) units * 2048, entries);
    }

    private void checkBlock(long block) throws ZimException {
        if (block <= 0 || block >= range.length() / blockSize) throw invalid();
    }

    static ZimException invalid() { return ZimException.invalid("Invalid ZIM full-text index"); }

    private static ZimException unsupported() {
        return ZimException.unsupported("Unsupported ZIM full-text database");
    }

    /** Header and posting integers use base 128, least significant group first. */
    static long number(ByteBuffer data) throws ZimException {
        long value = 0;
        for (int shift = 0; shift <= 56 && data.hasRemaining(); shift += 7) {
            int b = data.get() & 255;
            value |= (long) (b & 127) << shift;
            if (b < 128) return value;
        }
        throw invalid();
    }

    /** Page cache and work budget belong to one query, never to the archive. */
    final class Query {
        private final BooleanSupplier canceled;
        private final LinkedHashMap<Long, Page> pages = new LinkedHashMap<>(16, 0.75f, true);
        private int remaining = 1024;

        Query(BooleanSupplier canceled) { this.canceled = canceled; }

        void check() throws IOException {
            input.checkOpen();
            if (canceled.getAsBoolean()) throw new CancellationException("Full-text search canceled");
        }

        Cursor terms() { return new Cursor(this, posts); }
        Cursor documents() { return new Cursor(this, docs); }

        // Stop expanding a broad query while there is still room to map the best IDs.
        boolean canScan(int candidates) { return remaining > candidates * (docs.depth + 1); }

        private Page page(long block, int level) throws IOException {
            check();
            checkBlock(block);
            Page page = pages.get(block);
            if (page == null) {
                if (--remaining < 0) throw ZimException.limit("Full-text search too broad");
                page = new Page(input.read(range.start() + block * blockSize, blockSize)
                        .order(ByteOrder.BIG_ENDIAN));
                if (pages.size() == 12) pages.remove(pages.keySet().iterator().next());
                pages.put(block, page);
            }
            if (page.level != level) throw invalid();
            return page;
        }
    }

    private static final class Page {
        final ByteBuffer data;
        final int level;
        final int end;
        final int count;

        Page(ByteBuffer data) throws ZimException {
            this.data = data;
            level = data.get(4) & 255;
            end = data.getShort(9) & 65535;
            if (end < 13 || end > data.limit() || (end & 1) == 0) throw invalid();
            count = (end - 11) / 2;
        }

        // Each slot points into the data area. Branch items have a child pointer and
        // a separator. Leaf items have a size/flags word, key and a piece of a value.
        int offset(int slot) throws ZimException {
            int at = data.getShort(11 + slot * 2) & 65535;
            int prefix = level == 0 ? 3 : 5;
            if (at < end || at > data.limit() - prefix) throw invalid();
            int keySize = data.get(at + prefix - 1) & 255;
            int size = level == 0 ? 3 + (data.getShort(at) & 8191) : 7 + keySize;
            if (size < prefix + keySize || size > data.limit() - at) throw invalid();
            return at;
        }

        int compare(int slot, byte[] key) throws ZimException {
            int start = offset(slot) + (level == 0 ? 3 : 5);
            int size = data.get(start - 1) & 255;
            for (int i = 0; i < Math.min(size, key.length); i++) {
                int diff = (data.get(start + i) & 255) - (key[i] & 255);
                if (diff != 0) return diff;
            }
            if (size != key.length) return size - key.length;
            // Seek the first component even when a value straddles two leaves.
            if (level != 0) return (data.getShort(start + size) & 65535) - 1;
            return (data.getShort(start - 3) & 0x2000) != 0 ? 0 : 1;
        }

        int floor(byte[] key) throws ZimException {
            int lo = 0, hi = count;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (compare(mid, key) <= 0) lo = mid + 1;
                else hi = mid;
            }
            return lo - 1;
        }
    }

    /** One path through the tree, with the current leaf at level zero. */
    static final class Cursor {
        private final Query query;
        private final Tree tree;
        private final Page[] path;
        private final int[] slots;
        private byte[] inflated;

        private Cursor(Query query, Tree tree) {
            this.query = query;
            this.tree = tree;
            path = new Page[tree.depth + 1];
            slots = new int[path.length];
        }

        boolean seek(byte[] key) throws IOException {
            long block = tree.root;
            for (int level = tree.depth; level >= 0; level--) {
                Page page = query.page(block, level);
                path[level] = page;
                int slot = slots[level] = page.floor(key);
                // Separators may be shorter than the first key on the right.
                if (level == 0 && slot < 0) return false;
                if (slot < 0) throw invalid();
                if (level != 0) block = Integer.toUnsignedLong(page.data.getInt(page.offset(slot)));
            }
            return path[0].compare(slots[0], key) == 0;
        }

        void seekLaterChunk(byte[] probe) throws IOException {
            byte[] current = key();
            if (seek(probe)) return;
            // The probe can fall between a shortened separator and the first key
            // of its leaf. The preceding leaf can still contain the requested ID.
            if (slots[0] < 0) {
                slots[0] = 0;
                move(-1);
            }
            if (Arrays.equals(current, key())) {
                next();
            } else if ((path[0].data.getShort(path[0].offset(slots[0])) & 0x2000) == 0) {
                // A floor lookup can land on the last component of the preceding key.
                if (!seek(key())) throw invalid();
            }
        }

        void next() throws IOException { move(1); }

        private void move(int direction) throws IOException {
            int level = 0;
            while (level < path.length) {
                int slot = slots[level] + direction;
                if (slot >= 0 && slot < path[level].count) {
                    slots[level] = slot;
                    break;
                }
                level++;
            }
            if (level == path.length) throw invalid();
            while (level > 0) {
                Page parent = path[level];
                long block = Integer.toUnsignedLong(parent.data.getInt(parent.offset(slots[level])));
                level--;
                path[level] = query.page(block, level);
                slots[level] = direction > 0 ? 0 : path[level].count - 1;
            }
        }

        byte[] key() throws ZimException {
            Page leaf = path[0];
            int start = leaf.offset(slots[0]) + 3;
            return Arrays.copyOfRange(leaf.data.array(), start, start + (leaf.data.get(start - 1) & 255));
        }

        /** The next value on this cursor may reuse the same decompression buffer. */
        ByteBuffer value() throws IOException {
            byte[] key = key();
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            for (int part = 1; part <= 64; part++) {
                Page leaf = path[0];
                int at = leaf.offset(slots[0]);
                int flags = leaf.data.getShort(at) & 65535;
                int stop = at + 3 + (flags & 8191);
                int start = at + 3 + key.length;
                if (((flags & 0x2000) != 0) != (part == 1)) throw invalid();
                if (part > 1) {
                    if (!Arrays.equals(key, key()) || start + 2 > stop
                            || (leaf.data.getShort(start) & 65535) != part) throw invalid();
                    start += 2;
                }
                if (stop - start > MAX_TAG - data.size()) throw invalid();
                data.write(leaf.data.array(), start, stop - start);
                if ((flags & 0x4000) != 0) {
                    byte[] bytes = data.toByteArray();
                    return (flags & 0x8000) == 0 ? ByteBuffer.wrap(bytes) : inflate(bytes);
                }
                next();
            }
            throw invalid();
        }

        private ByteBuffer inflate(byte[] bytes) throws ZimException {
            Inflater inflater = new Inflater(true);
            try {
                inflater.setInput(bytes);
                if (inflated == null) inflated = new byte[MAX_TAG];
                int count = inflater.inflate(inflated);
                if (!inflater.finished() || inflater.getRemaining() != 0) throw invalid();
                return ByteBuffer.wrap(inflated, 0, count);
            } catch (DataFormatException badData) {
                throw invalid();
            } finally {
                inflater.end();
            }
        }
    }
}
