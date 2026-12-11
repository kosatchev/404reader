package app.reader404.formats.rar;

import static org.junit.Assert.*;

import java.io.*;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

/** A failed predecessor is part of decoding, not an optional page preview. */
public class SolidFailureRecoveryTest {
  @Test public void failedPredecessorStopsTheSolidChainAndTheNextRequestReplaysIt() throws Exception {
    Path path = Files.createTempFile("solid-input-failure-", ".rar");
    byte[] valid = Files.readAllBytes(Path.of("../testdata/comics/solid4.cbr"));
    try {
      Files.write(path, valid);
      try (RarArchive archive = new RarArchive(path.toFile())) {
        var first = archive.entries().get(0);
        try (RandomAccessFile input = new RandomAccessFile(path.toFile(), "rw")) {
          input.seek(first.dataOffset()); input.write(new byte[(int) first.packedSize()]);
        }
        AtomicInteger bytes = new AtomicInteger();
        OutputStream output = new OutputStream() {
          @Override public void write(int b) { bytes.incrementAndGet(); }
          @Override public void write(byte[] b, int off, int len) { bytes.addAndGet(len); }
        };
        try {
          archive.extract(2, output);
          fail("A failed predecessor must stop the dependent member");
        } catch (RarException expected) {
          assertEquals(0, bytes.get());
        }
        Files.write(path, valid);
        ByteArrayOutputStream recovered = new ByteArrayOutputStream();
        archive.extract(2, recovered);
        assertArrayEquals(Files.readAllBytes(Path.of("../testdata/comics",
            archive.entries().get(2).name().replace('\\', '/'))), recovered.toByteArray());
      }
    } finally { Files.deleteIfExists(path); }
  }
}
