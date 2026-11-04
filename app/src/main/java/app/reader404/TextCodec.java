package app.reader404;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.regex.*;

final class TextCodec {
  static final int SOURCE_LIMIT = 2 * 1024 * 1024,
      HIGHLIGHT_LIMIT = 128 * 1024,
      ARCHIVE_LIMIT = 32 * 1024 * 1024;

  static String encoding(byte[] b) {
    if (b.length >= 3 && b[0] == (byte) 0xef && b[1] == (byte) 0xbb && b[2] == (byte) 0xbf)
      return "UTF-8";
    if (b.length >= 2 && b[0] == (byte) 0xff && b[1] == (byte) 0xfe) return "UTF-16LE";
    if (b.length >= 2 && b[0] == (byte) 0xfe && b[1] == (byte) 0xff) return "UTF-16BE";
    String declared = declaredEncoding(b);
    return declared == null ? "UTF-8" : declared;
  }

  static boolean bom(byte[] b) {
    return b.length >= 2
            && ((b[0] == (byte) 0xff && b[1] == (byte) 0xfe)
                || (b[0] == (byte) 0xfe && b[1] == (byte) 0xff))
        || b.length >= 3 && b[0] == (byte) 0xef && b[1] == (byte) 0xbb && b[2] == (byte) 0xbf;
  }

  static String declaredEncoding(byte[] b) {
    String head = new String(b, 0, Math.min(b.length, 8192), StandardCharsets.ISO_8859_1);
    Matcher css = Pattern.compile("(?is)^\\s*@charset\\s+[\"']([^\"']+)").matcher(head);
    if (css.find())
      try {
        return Charset.forName(css.group(1)).name();
      } catch (Exception ignored) {
      }
    Matcher m =
        Pattern.compile(
                "(?is)(?:<meta\\b[^>]*?charset\\s*=\\s*[\"']?\\s*|<\\?xml\\b[^>]*?encoding\\s*=\\s*[\"'])([a-zA-Z0-9_:-]+)")
            .matcher(head);
    if (m.find())
      try {
        return Charset.forName(m.group(1)).name();
      } catch (Exception ignored) {
      }
    return null;
  }

  static String decode(byte[] bytes) throws IOException {
    return decode(bytes, null);
  }

  static String decode(byte[] bytes, String declared) throws IOException {
    try {
      boolean bom =
          bytes.length >= 2
                  && ((bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xfe)
                      || (bytes[0] == (byte) 0xfe && bytes[1] == (byte) 0xff))
              || bytes.length >= 3
                  && bytes[0] == (byte) 0xef
                  && bytes[1] == (byte) 0xbb
                  && bytes[2] == (byte) 0xbf;
      String charset = declared != null && !declared.isEmpty() && !bom ? declared : encoding(bytes);
      String s =
          Charset.forName(charset)
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(bytes))
              .toString();
      return s.startsWith("\uFEFF") ? s.substring(1) : s;
    } catch (Exception e) {
      throw new IOException("encoding", e);
    }
  }

  static byte[] read(InputStream in, int limit) throws IOException {
    try (in;
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] b = new byte[16384];
      int n, total = 0;
      while ((n = in.read(b)) != -1) {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        total += n;
        if (total > limit) throw new IOException("limit");
        out.write(b, 0, n);
      }
      return out.toByteArray();
    }
  }

  static boolean isArchive(byte[] b) {
    String s = new String(b, StandardCharsets.ISO_8859_1);
    int end = s.indexOf("\r\n\r\n");
    if (end < 0) end = s.indexOf("\n\n");
    if (end < 0 || end > 65536) return false;
    String head = s.substring(0, end);
    if (!Pattern.compile("(?is)content-type:\\s*multipart/related\\b").matcher(head).find())
      return false;
    Matcher m = Pattern.compile("(?is)boundary\\s*=\\s*(?:\"([^\"]+)\"|([^;\\s]+))").matcher(head);
    if (!m.find()) return false;
    String boundary = m.group(1) != null ? m.group(1) : m.group(2);
    return s.contains("--" + boundary + "--")
        && Pattern.compile("(?im)^Content-Type:\\s*(text/html|application/xhtml\\+xml)\\b")
            .matcher(s.substring(end))
            .find();
  }

  static boolean localDependencies(String text) {
    Matcher m = Pattern.compile("(?is)(?:src|href|poster)\\s*=\\s*[\"']([^\"']+)").matcher(text);
    while (m.find()) {
      String p = m.group(1).trim();
      if (!p.isEmpty()
          && !p.startsWith("#")
          && !p.startsWith("//")
          && !p.matches("(?i)^[a-z][a-z0-9+.-]*:.*")) return true;
    }
    return false;
  }
}
