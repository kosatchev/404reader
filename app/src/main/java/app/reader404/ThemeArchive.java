package app.reader404;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/**
 * Rewrite HTML MIME parts only, in a private MHTML copy; binary resources remain byte-identical.
 */
final class ThemeArchive {
  static String header(String headers, String name) {
    Matcher m =
        Pattern.compile("(?im)^" + Pattern.quote(name) + ":[ \\t]*(.*(?:\\r?\\n[ \\t]+.*)*)")
            .matcher(headers);
    return m.find() ? m.group(1).replaceAll("\\r?\\n[ \\t]+", " ").trim() : "";
  }

  static String charset(String type) {
    Matcher m = Pattern.compile("(?i)charset\\s*=\\s*(?:\"([^\"]+)\"|([^;\\s]+))").matcher(type);
    return m.find() ? (m.group(1) != null ? m.group(1) : m.group(2)) : null;
  }

  static byte[] quotedPrintable(String input) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (int i = 0; i < input.length(); i++) {
      char c = input.charAt(i);
      if (c != '=') {
        out.write(c);
        continue;
      }
      if (i + 1 < input.length() && input.charAt(i + 1) == '\n') {
        i++;
        continue;
      }
      if (i + 2 < input.length() && input.charAt(i + 1) == '\r' && input.charAt(i + 2) == '\n') {
        i += 2;
        continue;
      }
      if (i + 2 >= input.length()) throw new IOException("archive");
      int a = Character.digit(input.charAt(++i), 16), b = Character.digit(input.charAt(++i), 16);
      if (a < 0 || b < 0) throw new IOException("archive");
      out.write(a * 16 + b);
    }
    return out.toByteArray();
  }

  static byte[] apply(byte[] source, ReadingStyle style) throws IOException {
    String original = new String(source, StandardCharsets.ISO_8859_1);
    int headerEnd = original.indexOf("\r\n\r\n");
    if (headerEnd < 0) headerEnd = original.indexOf("\n\n");
    if (headerEnd < 0) return source;
    Matcher boundary =
        Pattern.compile("(?i)boundary\\s*=\\s*(?:\"([^\"]+)\"|([^;\\s]+))")
            .matcher(header(original.substring(0, headerEnd), "Content-Type"));
    if (!boundary.find()) return source;
    String value = boundary.group(1) != null ? boundary.group(1) : boundary.group(2);
    Matcher marker =
        Pattern.compile("(?m)^--" + Pattern.quote(value) + "(?:--)?[ \\t]*\\r?$").matcher(original);
    List<Integer> begin = new ArrayList<>(), end = new ArrayList<>();
    while (marker.find()) {
      begin.add(marker.start());
      end.add(marker.end());
    }
    StringBuilder result = new StringBuilder(original.length());
    int previous = 0;
    for (int i = 0; i + 1 < begin.size(); i++) {
      result.append(original, previous, end.get(i));
      result.append(part(original.substring(end.get(i), begin.get(i + 1)), style));
      previous = begin.get(i + 1);
    }
    result.append(original.substring(previous));
    return result.toString().getBytes(StandardCharsets.ISO_8859_1);
  }

  static String part(String part, ReadingStyle style) throws IOException {
    int skip = part.startsWith("\r\n") ? 2 : part.startsWith("\n") ? 1 : 0;
    int split = part.indexOf("\r\n\r\n", skip), separator = 4;
    if (split < 0) {
      split = part.indexOf("\n\n", skip);
      separator = 2;
    }
    if (split < 0) return part;
    String headers = part.substring(skip, split), type = header(headers, "Content-Type");
    if (!type.matches("(?is)^(?:text/html|application/xhtml\\+xml)(?:;.*)?$")) return part;
    String transfer = header(headers, "Content-Transfer-Encoding").toLowerCase(Locale.ROOT),
        body = part.substring(split + separator);
    byte[] decoded;
    try {
      decoded =
          switch (transfer) {
            case "base64" -> Base64.getMimeDecoder().decode(body);
            case "quoted-printable" -> quotedPrintable(body);
            case "", "7bit", "8bit", "binary" -> body.getBytes(StandardCharsets.ISO_8859_1);
            default -> throw new IOException("archive");
          };
      if (decoded.length > BookContent.HTML_LIMIT) return part;
      String rendered = style.html(TextCodec.decode(decoded, charset(type)));
      // Keep Content-Location/ID and all other headers, but use unambiguous UTF-8/base64.
      headers =
          headers
              .replaceAll("(?im)^Content-Type:[^\\r\\n]*(?:\\r?\\n[ \\t]+[^\\r\\n]*)*\\r?\\n?", "")
              .replaceAll(
                  "(?im)^Content-Transfer-Encoding:[^\\r\\n]*(?:\\r?\\n[ \\t]+[^\\r\\n]*)*\\r?\\n?",
                  "")
              .stripTrailing();
      return "\r\n"
          + headers
          + "\r\n"
          + "Content-Type: text/html; charset=UTF-8\r\n"
          + "Content-Transfer-Encoding: base64\r\n\r\n"
          + Base64.getMimeEncoder(76, new byte[] {'\r', '\n'})
              .encodeToString(rendered.getBytes(StandardCharsets.UTF_8))
          + "\r\n";
    } catch (IllegalArgumentException | IOException unsupported) {
      return part; // An optional theme must never prevent opening a valid archive.
    }
  }
}
