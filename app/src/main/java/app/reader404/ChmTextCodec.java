package app.reader404;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.*;
import java.util.regex.*;

/**
 * Decode old help files without treating a compiler's English locale as an encoding declaration.
 */
final class ChmTextCodec {
  static final String[] OPTIONS = {"", "windows-1251", "UTF-8", "windows-1252", "KOI8-R", "IBM866"};
  private static final Pattern WORD = Pattern.compile("[А-Яа-яЁё]{3,}");
  private static final Pattern PAIR =
      Pattern.compile(
          "ст|но|то|на|ен|ов|ни|ра|во|ко|ро|по|пр|ер|ре|ос|го|ал|ли|та|ор|от|ть|ла|ка|ва|ле|ми|ки|че|де|те|ри|ан|ол|ло|мо|ск|кн|иг");

  static String option(String encoding) {
    if (encoding != null)
      for (String value : OPTIONS) if (value.equalsIgnoreCase(encoding)) return value;
    return "";
  }

  static boolean western(String encoding) {
    String name = Charset.forName(encoding).name();
    return name.equalsIgnoreCase("windows-1252")
        || name.equalsIgnoreCase("ISO-8859-1")
        || name.equalsIgnoreCase("US-ASCII");
  }

  static String detect(byte[] bytes, String fallback) {
    if (TextCodec.bom(bytes)) return TextCodec.encoding(bytes);
    String declared = TextCodec.declaredEncoding(bytes);
    if (declared != null) {
      try {
        TextCodec.decode(bytes, declared);
        return declared;
      } catch (IOException ignored) {
      }
    }
    try {
      TextCodec.decode(bytes, "UTF-8");
      return "UTF-8";
    } catch (IOException ignored) {
    }
    // Accented Latin words have isolated high bytes. Russian prose has whole Cyrillic words.
    // Keep a conservative threshold and only override a Western fallback, never other locales.
    if (western(fallback) && russian1251(bytes)) return "windows-1251";
    return fallback;
  }

  static boolean russian1251(byte[] bytes) {
    String sample =
        new String(bytes, 0, Math.min(bytes.length, 32768), Charset.forName("windows-1251"));
    Matcher words = WORD.matcher(sample);
    int count = 0, letters = 0, pairs = 0;
    while (words.find()) {
      String word = words.group().toLowerCase(Locale.ROOT);
      count++;
      letters += word.length();
      Matcher pair = PAIR.matcher(word);
      while (pair.find()) pairs++;
    }
    return letters >= 8 && count >= 2 && pairs >= 2;
  }

  static String decode(byte[] bytes, String fallback, String forced) throws IOException {
    if (TextCodec.bom(bytes)) return TextCodec.decode(bytes);
    if (!forced.isEmpty()) return new String(bytes, Charset.forName(forced));
    return TextCodec.decode(bytes, detect(bytes, fallback));
  }
}
