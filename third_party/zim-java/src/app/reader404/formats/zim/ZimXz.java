/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import org.tukaani.xz.ArrayCache;
import org.tukaani.xz.MemoryLimitException;
import org.tukaani.xz.SingleXZInputStream;
import org.tukaani.xz.UnsupportedOptionsException;
import org.tukaani.xz.XZIOException;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;

import static app.reader404.formats.zim.ZimCluster.MAX_BLOCKS;
import static app.reader404.formats.zim.ZimCluster.MAX_DECODED;
import static app.reader404.formats.zim.ZimCluster.MAX_ENCODED;

/** Decode exactly one XZ stream. The next bytes can be another cluster or the directory. */
final class ZimXz {
    // The XZ estimate includes the full declared dictionary and filter state.
    // Our LZ decoder grows its actual history from at most 32 KiB to 16 MiB.
    private static final int MEMORY_LIMIT_KIB = 64 * 1024 + 256;
    private static final int CHUNK = 32 * 1024;

    private ZimXz() {}

    static ByteBuffer decode(ZimInput input, long start, long end) throws IOException {
        InputStream source = new BufferedInputStream(input.stream(start, end, MAX_ENCODED));
        try (SingleXZInputStream stream = new SingleXZInputStream(
                source, MEMORY_LIMIT_KIB, true, ArrayCache.getDummyCache()) {
            private int blocks;

            @Override protected void onBlock() throws IOException {
                input.checkOpen();
                if (++blocks > MAX_BLOCKS) throw ZimException.limit("Too many XZ blocks");
            }
        }) {
            byte[] chunk = new byte[CHUNK];
            byte[] data = new byte[0];
            int used = 0;
            // Reading to EOF also verifies the block checks, index and footer.
            while (true) {
                input.checkOpen();
                int n = stream.read(chunk, 0, Math.min(CHUNK, MAX_DECODED - used + 1));
                if (n == -1) break;
                if (n == 0) throw ZimException.invalid("XZ decoder made no progress");
                if (n > MAX_DECODED - used) throw ZimException.limit("Decoded XZ cluster exceeds 16 MiB");
                if (used + n > data.length) {
                    int capacity = Math.min(MAX_DECODED, Math.max(used + n, data.length * 2));
                    data = Arrays.copyOf(data, capacity);
                }
                System.arraycopy(chunk, 0, data, used, n);
                used += n;
            }
            input.checkOpen();
            return ByteBuffer.wrap(data, 0, used);
        } catch (MemoryLimitException tooLarge) {
            throw ZimException.limit("XZ decoder memory limit exceeded");
        } catch (UnsupportedOptionsException unsupported) {
            throw ZimException.unsupported("Unsupported XZ options");
        } catch (XZIOException | EOFException invalid) {
            ZimException error = ZimException.invalid("Corrupt or truncated XZ cluster");
            error.initCause(invalid);
            throw error;
        }
    }
}
