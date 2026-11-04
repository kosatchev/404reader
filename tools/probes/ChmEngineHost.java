import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.jchmlib.*;

/** Run the exact vendored Android decoder against independent CHM fixtures. */
public class ChmEngineHost {
  public static void main(String[] args) throws Exception {
    try (ChmFile book = new ChmFile(args[0])) {
      List<ChmUnitInfo> files = new ArrayList<>();
      Set<String> seen = new HashSet<>();
      book.enumerate(
          ChmFile.CHM_ENUMERATE_ALL,
          unit -> {
            String path = unit.getPath();
            if (seen.add(path)
                && path.startsWith("/")
                && !path.startsWith("/#")
                && !path.startsWith("/$")
                && !path.endsWith("/")) files.add(unit);
          });
      Collections.reverse(files); // Exercise resets and cache hits, independent of archive order.
      for (ChmUnitInfo unit : files) {
        ByteBuffer data = book.retrieveObject(unit);
        if (data == null || data.remaining() != unit.getLength())
          throw new Exception("Incomplete: " + unit.getPath());
        byte[] bytes = new byte[data.remaining()];
        data.get(bytes);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest(bytes)) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
        // Also exercise partial reads used by the WebView resource stream.
        for (int at = 0; at < bytes.length; at += 65536) {
          int count = Math.min(65536, bytes.length - at);
          ByteBuffer partial = book.retrieveObject(unit, at, count);
          byte[] chunk = new byte[count];
          partial.get(chunk);
          if (!Arrays.equals(chunk, Arrays.copyOfRange(bytes, at, at + count)))
            throw new Exception("Partial read: " + unit.getPath());
        }
        System.out.println(
            "MEMBER\t"
                + Base64.getEncoder()
                    .encodeToString(unit.getPath().getBytes(StandardCharsets.UTF_8))
                + "\t"
                + hex
                + "\t"
                + bytes.length);
      }
    }
  }
}
