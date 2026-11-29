package app.reader404;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** One binary key for Java and SQLite: digit runs compare by numeric value without overflow. */
final class NaturalOrder {
  static byte[] key(String name) {
    String text = name.toLowerCase(Locale.ROOT);
    ByteArrayOutputStream out = new ByteArrayOutputStream(text.length() * 2);
    for (int at = 0; at < text.length(); ) {
      int cp = text.codePointAt(at);
      if (Character.digit(cp, 10) >= 0) {
        StringBuilder digits = new StringBuilder();
        while (at < text.length()) {
          cp = text.codePointAt(at);
          int digit = Character.digit(cp, 10);
          if (digit < 0) break;
          digits.append((char) ('0' + digit));
          at += Character.charCount(cp);
        }
        int first = 0;
        while (first < digits.length() - 1 && digits.charAt(first) == '0') first++;
        out.write(1);
        integer(out, digits.length() - first);
        for (int i = first; i < digits.length(); i++) out.write(digits.charAt(i));
        out.write(0);
        integer(out, digits.length());
      } else {
        out.write(2);
        byte[] bytes = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8);
        out.write(bytes, 0, bytes.length);
        out.write(0);
        at += Character.charCount(cp);
      }
    }
    return out.toByteArray();
  }

  static void integer(ByteArrayOutputStream out, int value) {
    for (int shift = 24; shift >= 0; shift -= 8) out.write(value >>> shift & 255);
  }

  static int compare(String a, String b) {
    byte[] left = key(a), right = key(b);
    int value = 0;
    for (int i = 0; i < Math.min(left.length, right.length); i++)
      if (left[i] != right[i]) {
        value = Integer.compare(left[i] & 255, right[i] & 255);
        break;
      }
    if (value == 0) value = Integer.compare(left.length, right.length);
    return value != 0 ? value : a.compareTo(b);
  }

  private NaturalOrder() {}
}
