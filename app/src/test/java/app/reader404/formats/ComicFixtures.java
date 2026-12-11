package app.reader404.formats;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.CRC32;

/** Shared format matrix and original stored archives for adapter tests. */
public final class ComicFixtures {
  public static final List<String> RAR_ARCHIVES = List.of(
      "reader4.cbr", "reader5.cbr", "solid4.cbr", "solid5.cbr",
      "reader7.cbr", "solid7.cbr", "mixed57.cbr", "compat7.cbr", "fractional7.cbr");
  public static final List<String> SOLID_ARCHIVES = List.of(
      "solid4.cbr", "solid5.cbr", "solid7.cbr", "mixed57.cbr", "compat7.cbr", "fractional7.cbr");
  public static final List<String> ALL_ARCHIVES = java.util.stream.Stream.concat(
      java.util.stream.Stream.of("reader.cbz"), RAR_ARCHIVES.stream()).toList();
  private ComicFixtures() { }
  record Page(String name, byte[] bytes) {}

  private static byte[] join(byte[]... parts) {
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    for (byte[] part : parts) output.writeBytes(part);
    return output.toByteArray();
  }

  private static long crc(byte[] bytes) { CRC32 crc = new CRC32(); crc.update(bytes); return crc.getValue(); }
  private static byte[] word(long value) {
    return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt((int) value).array();
  }

  private static byte[] vint(long value) {
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    do { int next = (int) (value & 127); value >>>= 7; output.write(next | (value == 0 ? 0 : 128)); }
    while (value != 0);
    return output.toByteArray();
  }

  private static byte[] block4(int type, int flags, byte[] body) {
    byte[] header = join(ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
        .put((byte) type).putShort((short) flags).putShort((short) (7 + body.length)).array(), body);
    return join(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) crc(header)).array(), header);
  }

  private static byte[] block5(int type, byte[] body, byte[] data) {
    byte[] fields = join(vint(type), vint(data.length == 0 ? 0 : 2),
        data.length == 0 ? new byte[0] : vint(data.length), body);
    byte[] header = join(vint(fields.length), fields);
    return join(word(crc(header)), header, data);
  }

  static byte[] archive(int family, List<Page> pages, boolean emptyEnd) {
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    output.writeBytes(family == 4 ? new byte[] {'R','a','r','!',26,7,0} : new byte[] {'R','a','r','!',26,7,1,0});
    output.writeBytes(family == 4 ? block4(0x73, 0, new byte[6]) : block5(1, vint(0), new byte[0]));
    for (Page page : pages) {
      byte[] name = page.name().getBytes(StandardCharsets.UTF_8), data = page.bytes();
      boolean directory = page.name().endsWith("/");
      if (family == 4) {
        byte[] fields = ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(data.length).putInt(data.length).put((byte) 3).putInt((int) crc(data)).putInt(0)
            .put((byte) 29).put((byte) 0x30).putShort((short) name.length).putInt(directory ? 040755 : 0100644).array();
        output.writeBytes(block4(0x74, 0x8000 | (directory ? 0xe0 : 0), join(fields, name)));
        output.writeBytes(data);
      } else {
        output.writeBytes(block5(2, join(vint(4 | (directory ? 1 : 0)), vint(data.length), vint(0),
            word(crc(data)), vint(0), vint(1), vint(name.length), name), data));
      }
    }
    output.writeBytes(family == 4 ? block4(0x7b, 0, new byte[0])
        : block5(5, emptyEnd ? new byte[0] : vint(0), new byte[0]));
    return output.toByteArray();
  }
}
