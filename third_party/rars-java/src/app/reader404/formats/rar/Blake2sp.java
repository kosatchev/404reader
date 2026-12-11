/*
 * SPDX-License-Identifier: Apache-2.0
 * Scalar Java adaptation of rar50/blake2sp.rs and simd/blake2s.rs in bitplane/rars.
 * The fixed unkeyed 256-bit tree is the one used by RAR5. No JNI/SIMD dependency.
 * Exact source and modifications: UPSTREAM.txt.
 */
package app.reader404.formats.rar;

import java.util.Arrays;

final class Blake2sp {
    private static final int[] IV = {0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19};
    private static final int[][] SIGMA = {
        {0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15},
        {14,10,4,8,9,15,13,6,1,12,0,2,11,7,5,3},
        {11,8,12,0,5,2,15,13,10,14,3,6,7,1,9,4},
        {7,9,3,1,13,12,11,14,2,6,5,10,4,0,15,8},
        {9,0,5,7,2,4,10,15,14,1,11,12,6,8,3,13},
        {2,12,6,10,0,11,8,3,4,13,7,5,15,14,1,9},
        {12,5,1,15,14,13,4,10,0,7,6,3,9,2,8,11},
        {13,11,7,14,12,1,3,9,5,0,15,4,8,6,2,10},
        {6,15,14,9,11,3,0,8,12,2,13,7,1,4,10,5},
        {10,2,8,4,7,6,1,5,15,11,9,14,3,12,13,0}};
    private final Node[] leaves = new Node[8];
    private int lane, blockBytes;
    private boolean finished;

    Blake2sp() {
        for (int i = 0; i < leaves.length; i++) leaves[i] = new Node(i, 0, i == 7);
    }

    void update(byte[] data, int offset, int size) {
        if (finished) throw new IllegalStateException("BLAKE2sp already finalized");
        if (offset < 0 || size < 0 || offset > data.length || size > data.length - offset) {
            throw new IndexOutOfBoundsException();
        }
        while (size != 0) {
            int count = Math.min(64 - blockBytes, size);
            leaves[lane].update(data, offset, count);
            blockBytes += count;
            offset += count;
            size -= count;
            if (blockBytes == 64) { blockBytes = 0; lane = (lane + 1) & 7; }
        }
    }

    byte[] finish() {
        if (finished) throw new IllegalStateException("BLAKE2sp already finalized");
        finished = true;
        Node root = new Node(0, 1, true);
        for (Node leaf : leaves) root.update(leaf.finish(), 0, 32);
        return root.finish();
    }

    private static final class Node {
        private final int[] h = IV.clone();
        private final int[] words = new int[16];
        private final int[] work = new int[16];
        private final byte[] buffer = new byte[64];
        private final boolean lastNode;
        private int buffered;
        private long count;

        Node(int offset, int depth, boolean lastNode) {
            h[0] ^= 32 | (8 << 16) | (2 << 24);
            h[2] ^= offset;
            h[3] ^= (32 << 24) | (depth << 16);
            this.lastNode = lastNode;
        }

        void update(byte[] data, int offset, int size) {
            while (size != 0) {
                if (buffered == 64) {
                    count += 64;
                    compress(false);
                    buffered = 0;
                }
                int take = Math.min(64 - buffered, size);
                System.arraycopy(data, offset, buffer, buffered, take);
                buffered += take;
                offset += take;
                size -= take;
            }
        }

        byte[] finish() {
            count += buffered;
            Arrays.fill(buffer, buffered, buffer.length, (byte) 0);
            compress(true);
            byte[] digest = new byte[32];
            for (int i = 0; i < h.length; i++) {
                for (int b = 0; b < 4; b++) digest[i * 4 + b] = (byte) (h[i] >>> (b * 8));
            }
            return digest;
        }

        private void compress(boolean lastBlock) {
            for (int i = 0; i < 16; i++) {
                int p = i * 4;
                words[i] = (buffer[p] & 255) | ((buffer[p + 1] & 255) << 8)
                        | ((buffer[p + 2] & 255) << 16) | (buffer[p + 3] << 24);
            }
            System.arraycopy(h, 0, work, 0, 8);
            System.arraycopy(IV, 0, work, 8, 8);
            work[12] ^= (int) count;
            work[13] ^= (int) (count >>> 32);
            if (lastBlock) {
                work[14] ^= -1;
                if (lastNode) work[15] ^= -1;
            }
            for (int[] s : SIGMA) {
                mix(0,4,8,12, words[s[0]], words[s[1]]);
                mix(1,5,9,13, words[s[2]], words[s[3]]);
                mix(2,6,10,14, words[s[4]], words[s[5]]);
                mix(3,7,11,15, words[s[6]], words[s[7]]);
                mix(0,5,10,15, words[s[8]], words[s[9]]);
                mix(1,6,11,12, words[s[10]], words[s[11]]);
                mix(2,7,8,13, words[s[12]], words[s[13]]);
                mix(3,4,9,14, words[s[14]], words[s[15]]);
            }
            for (int i = 0; i < h.length; i++) h[i] ^= work[i] ^ work[i + 8];
        }

        private void mix(int a, int b, int c, int d, int x, int y) {
            work[a] += work[b] + x;
            work[d] = Integer.rotateRight(work[d] ^ work[a], 16);
            work[c] += work[d];
            work[b] = Integer.rotateRight(work[b] ^ work[c], 12);
            work[a] += work[b] + y;
            work[d] = Integer.rotateRight(work[d] ^ work[a], 8);
            work[c] += work[d];
            work[b] = Integer.rotateRight(work[b] ^ work[c], 7);
        }
    }
}
