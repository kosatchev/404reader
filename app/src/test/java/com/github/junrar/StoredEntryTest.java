package com.github.junrar;

import static org.junit.Assert.*;
import com.github.junrar.exception.CrcErrorException;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.CRC32;
import org.junit.Test;

/** Original PNGs and compressed blocks from the project's own RAR fixtures; no user comic. */
public class StoredEntryTest {
  private static final Path FIXTURES = Path.of("../testdata/comics");

  private static byte[] block(int type, int flags, byte[] body) {
    byte[] header = ByteBuffer.allocate(5 + body.length).order(ByteOrder.LITTLE_ENDIAN)
        .put((byte)type).putShort((short)flags).putShort((short)(7 + body.length)).put(body).array();
    CRC32 crc = new CRC32(); crc.update(header);
    return ByteBuffer.allocate(header.length + 2).order(ByteOrder.LITTLE_ENDIAN)
        .putShort((short)crc.getValue()).put(header).array();
  }

  private static byte[] stored(byte[] payload, int version, boolean solid, boolean badCrc) {
    byte[] name = "pages/5.png".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    CRC32 crc = new CRC32(); crc.update(payload);
    byte[] body = ByteBuffer.allocate(25 + name.length).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(payload.length).putInt(payload.length).put((byte)3)
        .putInt((int)crc.getValue() ^ (badCrc ? 1 : 0)).putInt(0)
        .put((byte)version).put((byte)0x30).putShort((short)name.length).putInt(32).put(name).array();
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    bytes.writeBytes(block(0x74, 0x8000 | (solid ? 0x10 : 0), body)); bytes.writeBytes(payload);
    return bytes.toByteArray();
  }

  /** Insert a stored page between two independently generated compressed PNG blocks. */
  private static byte[] archive(boolean solid, int version, boolean badCrc) throws IOException {
    byte[] input = Files.readAllBytes(FIXTURES.resolve(solid ? "solid4.cbr" : "reader4.cbr"));
    byte[] main = null;
    List<byte[]> compressed = new ArrayList<>();
    for (int at = 7; at < input.length;) {
      ByteBuffer header = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN);
      int type = input[at + 2] & 255;
      int flags = Short.toUnsignedInt(header.getShort(at + 3));
      int size = Short.toUnsignedInt(header.getShort(at + 5));
      int packed = (flags & 0x8000) != 0 ? header.getInt(at + 7) : 0;
      byte[] bytes = Arrays.copyOfRange(input, at, at + size + packed);
      if (type == 0x73) main = bytes;
      if (type == 0x74) compressed.add(bytes);
      at += size + packed;
    }
    assertNotNull(main); assertEquals(3, compressed.size());
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    bytes.write(input, 0, 7); bytes.writeBytes(main); bytes.writeBytes(compressed.get(0));
    bytes.writeBytes(stored(Files.readAllBytes(FIXTURES.resolve("pages/2.png")), version, solid, badCrc));
    bytes.writeBytes(compressed.get(1)); bytes.writeBytes(block(0x7b, 0, new byte[0]));
    return bytes.toByteArray();
  }

  @Test(timeout = 20000)
  public void compressedStoredCompressedPagesKeepTheirBytesAndSolidDictionary() throws Exception {
    Path file = Files.createTempFile("stored-rar-regression-", ".cbr");
    try {
      for (boolean solid : new boolean[] {false, true}) {
        for (int version : new int[] {15, 20, 26, 29}) {
          Files.write(file, archive(solid, version, false));
          try (Archive archive = new Archive(file.toFile(),
              ArchiveOptions.builder().maxDictionarySize(64L * 1024 * 1024).build())) {
            var pages = archive.getFileHeaders(); assertEquals(3, pages.size());
            for (int page : new int[] {0, 1, 2, 1, 0, 2}) {
              var header = pages.get(page);
              ByteArrayOutputStream output = new ByteArrayOutputStream();
              archive.extractFile(header, output);
              String name = page == 1 ? "pages/2.png" : header.getFileName().replace('\\', '/');
              assertArrayEquals("solid=" + solid + " version=" + version + " page=" + page,
                  Files.readAllBytes(FIXTURES.resolve(name)), output.toByteArray());
            }
          }
        }
      }
    } finally { Files.deleteIfExists(file); }
  }

  @Test public void storedEntryStillRequiresItsArchiveCrc() throws Exception {
    Path file = Files.createTempFile("stored-rar-crc-", ".cbr");
    try {
      Files.write(file, archive(false, 29, true));
      try (Archive archive = new Archive(file.toFile(),
          ArchiveOptions.builder().maxDictionarySize(64L * 1024 * 1024).build())) {
        try {
          archive.extractFile(archive.getFileHeaders().get(1), new ByteArrayOutputStream());
          fail("Returning after stored data must not bypass Archive's CRC check");
        } catch (CrcErrorException expected) { /* Required even for an uncompressed entry. */ }
      }
    } finally { Files.deleteIfExists(file); }
  }
}
