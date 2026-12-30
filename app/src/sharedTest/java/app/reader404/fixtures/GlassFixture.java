/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.fixtures;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.Deflater;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Original miniature Glass trees for the standalone JVM, Robolectric and Android checks. */
public final class GlassFixture {
    public static final int BLOCK = 2048;
    private final ByteBuffer bytes = ByteBuffer.allocate(5 * BLOCK);
    private int base;
    private int tail;

    private GlassFixture() {}

    private static GlassFixture start(byte[] header, String language) {
        GlassFixture db = new GlassFixture();
        db.bytes.put("\017\rXapian Glass".getBytes(UTF_8)).putShort((short) 0x046e);
        db.bytes.position(32);
        db.bytes.put(header);
        db.page(1, 0);
        db.item(0x6000, new byte[] {0, (byte) 192, 'k', 'i', 'n', 'd'}, "fulltext".getBytes(UTF_8));
        db.item(0x6000, new byte[] {0, (byte) 192, 'l', 'a', 'n', 'g', 'u', 'a', 'g', 'e'}, language.getBytes(UTF_8));
        return db;
    }

    /** The best documents occur beyond both the UI window and the scoring shortlist. */
    public static byte[] ranking() {
        GlassFixture db = start(new byte[] {1, 1, 0, 7, 1, 0, 0, 4, 0, 80, 1, 18, 0}, "eng");
        db.common("orbit", 1);
        db.item(0x6000, "rare".getBytes(UTF_8), new byte[] {2, 6, 0, '1', 74, 1, 73, 5});
        db.common("sie", 31);
        db.common("signal", 75);
        db.common("star", 1);
        db.page(4, 0);
        for (int id = 1; id <= 80; id++) {
            db.item(0x6000, new byte[] {0, (byte) id}, ("C/sample" + (id - 1)).getBytes(UTF_8));
        }
        return db.bytes.array();
    }

    private void common(String word, int frequentId) {
        ByteBuffer tag = ByteBuffer.allocate(5 + 80 * 2 - 1);
        tag.put(new byte[] {80, 84, 0, '1', 79});
        for (int id = 1; id <= 80; id++) {
            if (id > 1) tag.put((byte) 0);
            tag.put((byte) (id == frequentId ? 5 : 1));
        }
        item(0x6000, word.getBytes(UTF_8), tag.array());
    }

    public static byte[] create(String first, String second) {
        return create(first, second, "eng");
    }

    public static byte[] create(String first, String second, String language) {
        GlassFixture db = start(new byte[] {1, 3, 4, 17, 1, 0, 0, 4, 0, 4, 1, 18, 0}, language);
        // Document 32768 is encoded as 32767 + 1 in the first posting.
        db.item(0x6000, "degre".getBytes(UTF_8), new byte[] {1, 1, -1, -1, 1, '1', 0, 1});
        db.item(0x6000, "gap".getBytes(UTF_8), new byte[] {1, 1, -121, 39, '1', 0, 1});
        db.item(0x6000, "share".getBytes(UTF_8), new byte[] {4, 4, 0, '0', 0, 1});
        // The abbreviated branch separator directs ID 32768 to page 2, but
        // its posting is the last one on page 1. Page 2 starts at 32769.
        db.item(0x6000, new byte[] {'s','h','a','r','e',0,127,-8}, new byte[] {'0', 8, 1, 7, 1});
        db.page(2, 0);
        db.item(0x6000, new byte[] {'s','h','a','r','e',0,-128,-128,1}, new byte[] {'1', 0, 1});
        db.item(0x6000, "target".getBytes(UTF_8), new byte[] {1, 1, 0, '1', 0, 1});
        // One posting split into two components. Its second ID follows a multi-byte gap.
        db.item(0x2000, "temperatur".getBytes(UTF_8), new byte[] {2, 6, 0, '1', -1, -1});
        db.item(0x4000, "temperatur".getBytes(UTF_8), new byte[] {0, 2, 1, 1, -2, -1, 1, 5});
        byte[] firstOnly = {1, 1, 0, '1', 0, 1};
        byte[] secondOnly = {1, 1, -1, -1, 1, '1', 0, 1};
        db.item(0x6000, "вводн".getBytes(UTF_8), firstOnly);
        db.item(0x6000, "вводны".getBytes(UTF_8), secondOnly);
        // The two apostrophe spellings have disjoint or overlapping postings.
        db.item(0x6000, "кав'ярня".getBytes(UTF_8), firstOnly);
        db.item(0x6000, "кавʼярня".getBytes(UTF_8), secondOnly);
        db.item(0x6000, "кам'янець".getBytes(UTF_8), secondOnly);
        db.item(0x6000, "п'ятниця".getBytes(UTF_8), firstOnly);
        db.item(0x6000, "пʼятниця".getBytes(UTF_8), firstOnly);
        db.item(0x6000, "урок".getBytes(UTF_8), secondOnly);
        db.page(3, 1);
        db.slot(7).putInt(1).put((byte) 0).putShort((short) 0);
        db.slot(14).putInt(2).put((byte) 7).put("share\0".getBytes(UTF_8)).put((byte) 128).putShort((short) 1);
        db.page(4, 0);
        db.compressedPath(new byte[] {0, 1}, first);
        db.item(0x6000, new byte[] {127, -8}, "M/Title".getBytes(UTF_8));
        db.compressedPath(new byte[] {-128, -128, 0}, second);
        db.item(0x6000, new byte[] {-128, -128, 1}, "X/fulltext/xapian".getBytes(UTF_8));
        return db.bytes.array();
    }

    private void compressedPath(byte[] key, String path) {
        Deflater compressor = new Deflater(6, true);
        try {
            compressor.setInput(path.getBytes(UTF_8));
            compressor.finish();
            byte[] raw = new byte[256];
            int length = compressor.deflate(raw);
            if (!compressor.finished()) throw new AssertionError();
            item(0xe000, key, Arrays.copyOf(raw, length));
        } finally {
            compressor.end();
        }
    }

    private void page(int number, int level) {
        base = BLOCK * number;
        tail = BLOCK;
        bytes.position(base);
        bytes.putInt(1).put((byte) level).putInt(0).putShort((short) 11);
        if (number == 1 || number == 4) item(0x6000, new byte[0], new byte[0]);
    }

    private ByteBuffer slot(int size) {
        int position = bytes.getShort(base + 9);
        tail -= size;
        bytes.putShort(base + 9, (short) (position + 2));
        bytes.putShort(base + position, (short) tail);
        bytes.position(base + tail);
        return bytes;
    }

    private void item(int flags, byte[] key, byte[] tag) {
        int length = key.length + tag.length;
        slot(length + 3).putShort((short) (flags | length)).put((byte) key.length).put(key).put(tag);
    }
}
