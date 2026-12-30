/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channel;
import java.nio.channels.FileChannel;

/** A stable, independently closeable logical range. Reads never move a shared file cursor. */
public interface ZimSource extends Channel {
    long size() throws IOException;
    int read(ByteBuffer target, long position) throws IOException;

    /** Providers can recheck access and detect changed backing files between resource requests. */
    default void checkAccess() throws IOException {}
    default void checkCurrent() throws IOException { checkAccess(); }

    static ZimSource file(FileChannel channel) {
        return new ZimSource() {
            @Override public boolean isOpen() { return channel.isOpen(); }
            @Override public void close() throws IOException { channel.close(); }
            @Override public long size() throws IOException { return channel.size(); }
            @Override public int read(ByteBuffer target, long position) throws IOException {
                return channel.read(target, position);
            }
        };
    }
}
