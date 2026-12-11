/*
 * SPDX-License-Identifier: Apache-2.0
 * Java adaptation of codec/canonical.rs in bitplane/rars; see UPSTREAM.txt.
 */
package app.reader404.formats.rar;

import java.io.IOException;
import java.util.Arrays;

/** Small canonical decoder; empty or incomplete alphabets fail on an invalid prefix. */
final class Huffman {
    private final int[] counts = new int[16];
    private final int[] firstCode = new int[16];
    private final int[] firstIndex = new int[16];
    private final int[] symbols;
    private final int[] quick = new int[1024];

    Huffman(int[] lengths) throws RarException {
        for (int length : lengths) {
            if (length < 0 || length > 15) throw RarException.invalid("Invalid Huffman length");
            if (length != 0) counts[length]++;
        }
        int code = 0;
        int index = 0;
        for (int length = 1; length <= 15; length++) {
            code = (code + counts[length - 1]) << 1;
            if (code + counts[length] > (1 << length)) {
                throw RarException.invalid("Oversubscribed Huffman alphabet");
            }
            firstCode[length] = code;
            firstIndex[length] = index;
            index += counts[length];
        }
        symbols = new int[index];
        int[] next = firstIndex.clone();
        for (int symbol = 0; symbol < lengths.length; symbol++) {
            int length = lengths[symbol];
            if (length != 0) symbols[next[length]++] = symbol;
        }
        // The same 10-bit lookup used by upstream canonical.rs; long codes
        // retain the checked canonical path. Four KiB per alphabet, no growth.
        for (int length = 1; length <= 10; length++) {
            int span = 1 << (10 - length);
            for (int n = 0; n < counts[length]; n++) {
                int start = (firstCode[length] + n) << (10 - length);
                Arrays.fill(quick, start, start + span, (length << 16) | symbols[firstIndex[length] + n]);
            }
        }
    }

    int decode(BitInput input) throws IOException {
        int decoded = prefix(input);
        input.bits(decoded >>> 16);
        return decoded & 65535;
    }

    int peek(BitInput input) throws IOException { return prefix(input) & 65535; }

    private int prefix(BitInput input) throws IOException {
        int first = 1;
        if (input.remaining() >= 10) {
            int decoded = quick[input.peek(10)];
            if (decoded != 0) return decoded;
            first = 11;
        }
        for (int length = first; length <= 15; length++) {
            int code = input.peek(length);
            int index = code - firstCode[length];
            if (index >= 0 && index < counts[length]) return (length << 16) | symbols[firstIndex[length] + index];
        }
        throw RarException.invalid("Invalid Huffman prefix");
    }
}
