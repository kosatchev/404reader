package com.github.junrar;

import static org.junit.Assert.*;
import java.io.*;
import java.nio.file.Files;
import org.junit.Test;
import com.github.junrar.exception.RarException;

/** A skipped predecessor is part of decoding, not an optional page preview. */
public class SolidFailureRecoveryTest {
  @Test public void failedPredecessorStopsTheSolidChainAndTheNextRequestReplaysIt() throws Exception {
    File file = new File("../testdata/comics/solid4.cbr");
    class InterruptedArchive extends Archive {
      int calls;
      boolean fail = true;
      InterruptedArchive() throws Exception { super(file); }
      @Override void invokeDoUnpack(int version, boolean solid) throws IOException, RarException {
        calls++;
        if (fail) { fail = false; throw new IOException("Predecessor decode failed"); }
        super.invokeDoUnpack(version, solid);
      }
    }
    try (var archive = new InterruptedArchive()) {
      var target = archive.getFileHeaders().get(2);
      try {
        archive.extractFile(target, new ByteArrayOutputStream());
        fail("A skipped predecessor failure must reach the caller");
      } catch (RarException expected) {
        assertEquals("No later file may consume the incomplete dictionary", 1, archive.calls);
      }
      ByteArrayOutputStream output = new ByteArrayOutputStream();
      archive.extractFile(target, output);
      assertArrayEquals(Files.readAllBytes(new File("../testdata/comics/", target.getFileName().replace('\\', '/')).toPath()), output.toByteArray());
    }
  }
}
