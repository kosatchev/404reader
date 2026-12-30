/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** A contiguous view of the parts in a single directory, from .zimaa through .zimzz. */
public final class ZimVolumes implements ZimSource {
    private static final int MAX_OPEN = 4;
    private final List<Opener> parts;
    private final long[] starts;
    private final LinkedHashMap<Integer, ZimSource> handles = new LinkedHashMap<>(8, .75f, true);
    private volatile boolean open = true;

    @FunctionalInterface
    public interface Opener {
        /** Return a fresh owned range each time, including after eviction. */
        ZimSource open() throws IOException;
    }

    /** Zero for the entry point, a positive ordinal for continuations, -1 for other files. */
    public static int index(String name) {
        int dot = name.length() - 6;
        if (dot <= 0 || !name.regionMatches(true, dot, ".zim", 0, 4)) return -1;
        int a = letter(name.charAt(dot + 4)), b = letter(name.charAt(dot + 5));
        return a < 0 || b < 0 ? -1 : 26 * a + b;
    }

    private static int letter(char c) {
        if (c >= 'A' && c <= 'Z') return c - 'A';
        if (c >= 'a' && c <= 'z') return c - 'a';
        return -1;
    }

    /** Only matching entries are retained, independently of listing order and directory size. */
    public static final class Builder {
        private final String base;
        private final TreeMap<Integer, Opener> matches = new TreeMap<>();

        public Builder(String first) throws IOException {
            if (index(first) != 0) throw ZimException.invalid("Select the first ZIM part");
            base = first.substring(0, first.length() - 6);
        }

        public boolean accepts(String name) {
            return name.length() == base.length() + 6 && name.startsWith(base) && index(name) >= 0;
        }

        public void add(String name, Opener opener) throws IOException {
            if (accepts(name) && matches.putIfAbsent(index(name), opener) != null) {
                throw ZimException.invalid("Duplicate ZIM part");
            }
        }

        public ZimVolumes open(BooleanSupplier canceled) throws IOException {
            if (matches.isEmpty() || matches.lastKey() != matches.size() - 1) {
                throw ZimException.invalid("Missing ZIM part");
            }
            return new ZimVolumes(new ArrayList<>(matches.values()), canceled);
        }
    }

    private ZimVolumes(List<Opener> parts, BooleanSupplier canceled) throws IOException {
        this.parts = parts;
        starts = new long[parts.size() + 1];
        try {
            for (int i = 0; i < parts.size(); i++) {
                checkCanceled(canceled);
                long length = acquire(i).size();
                if (length <= 0 || length > Long.MAX_VALUE - starts[i]) {
                    throw ZimException.invalid("Invalid ZIM part size");
                }
                starts[i + 1] = starts[i] + length;
            }
            checkCanceled(canceled);
        } catch (IOException | RuntimeException | Error failure) {
            try {
                close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static void checkCanceled(BooleanSupplier canceled) {
        if (Thread.currentThread().isInterrupted() || canceled.getAsBoolean()) {
            throw new CancellationException("Opening ZIM parts canceled");
        }
    }

    private ZimSource acquire(int index) throws IOException {
        ZimSource source = handles.get(index);
        if (source != null) return source;
        if (handles.size() == MAX_OPEN) {
            Integer eldest = handles.keySet().iterator().next();
            handles.remove(eldest).close();
        }
        source = parts.get(index).open();
        handles.put(index, source);
        return source;
    }

    @Override public long size() { return starts[parts.size()]; }
    @Override public boolean isOpen() { return open; }

    /** One read stops at the next boundary. ZimInput checks cancellation before continuing. */
    @Override public synchronized int read(ByteBuffer target, long position) throws IOException {
        if (!open) throw new ClosedChannelException();
        if (position < 0 || position >= size()) throw ZimException.invalid("Invalid ZIM part offset");
        int found = Arrays.binarySearch(starts, position);
        int index = found >= 0 ? found : -found - 2;
        ZimSource source = acquire(index);
        long end = starts[index + 1];
        if (source.size() != end - starts[index]) throw ZimException.invalid("ZIM part size changed");
        int limit = target.limit();
        try {
            if (end - position < target.remaining()) target.limit(target.position() + (int) (end - position));
            return source.read(target, position - starts[index]);
        } finally {
            target.limit(limit);
        }
    }

    @Override public synchronized void checkAccess() throws IOException {
        for (ZimSource source : handles.values()) source.checkAccess();
    }

    @Override public synchronized void checkCurrent() throws IOException {
        for (ZimSource source : handles.values()) source.checkCurrent();
    }

    @Override public synchronized void close() throws IOException {
        if (!open) return;
        open = false;
        IOException failure = null;
        for (ZimSource source : handles.values()) {
            try {
                source.close();
            } catch (IOException problem) {
                if (failure == null) failure = problem;
                else failure.addSuppressed(problem);
            }
        }
        handles.clear();
        if (failure != null) throw failure;
    }
}
