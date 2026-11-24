package app.reader404;

import android.graphics.RectF;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Converts authoritative UTF-8 zone offsets to the reader's UTF-16 coordinates. */
final class DjvuText {
  record Page(OcrPage text, List<PdfEngine.Link> links) {}

  static Page parse(String json) throws JSONException {
    JSONObject root = new JSONObject(json);
    String value = root.getString("text");
    if (value.length() > OcrPage.MAX_TEXT) throw new JSONException("djvu_limit");
    int byteLength = value.getBytes(StandardCharsets.UTF_8).length;
    int[] offsets = new int[byteLength + 1];
    int at = 0;
    for (int i = 0; i < value.length(); ) {
      int cp = value.codePointAt(i),
          chars = Character.charCount(cp),
          bytes = cp < 128 ? 1 : cp < 2048 ? 2 : cp < 65536 ? 3 : 4;
      for (int b = 0; b < bytes; b++) offsets[at++] = i;
      i += chars;
      offsets[at] = i;
    }
    value =
        value
            .replace('\u001f', '\n')
            .replace('\u001e', '\n')
            .replace('\u000b', '\n')
            .replace('\f', '\n');
    JSONArray zones = root.getJSONArray("zones");
    if (zones.length() > OcrPage.MAX_WORDS) throw new JSONException("djvu_limit");
    List<OcrPage.Word> words = new ArrayList<>();
    for (int i = 0; i < zones.length(); i++) {
      JSONArray z = zones.getJSONArray(i);
      int start = z.getInt(0), length = z.getInt(1);
      if (start < 0 || length < 0 || (long) start + length > byteLength) continue;
      int from = offsets[start], end = offsets[start + length];
      while (from < end
          && (Character.isWhitespace(value.charAt(from))
              || Character.isISOControl(value.charAt(from)))) from++;
      while (end > from
          && (Character.isWhitespace(value.charAt(end - 1))
              || Character.isISOControl(value.charAt(end - 1)))) end--;
      RectF box =
          new RectF(
              (float) z.getDouble(2),
              (float) z.getDouble(3),
              (float) z.getDouble(4),
              (float) z.getDouble(5));
      if (end > from && valid(box)) words.add(new OcrPage.Word(from, end, box));
    }
    words.sort(Comparator.comparingInt(OcrPage.Word::start).thenComparingInt(OcrPage.Word::end));
    List<OcrPage.Word> ordered = new ArrayList<>();
    int previous = 0;
    for (var word : words)
      if (word.start() >= previous) {
        ordered.add(word);
        previous = word.end();
      }
    List<PdfEngine.Link> links = new ArrayList<>();
    JSONArray array = root.getJSONArray("links");
    if (array.length() > 10000) throw new JSONException("djvu_limit");
    for (int i = 0; i < array.length(); i++) {
      JSONArray link = array.getJSONArray(i);
      RectF rect =
          new RectF(
              (float) link.getDouble(0),
              (float) link.getDouble(1),
              (float) link.getDouble(2),
              (float) link.getDouble(3));
      if (!valid(rect)) continue;
      int page = link.getInt(4);
      links.add(new PdfEngine.Link(rect, page < 0 ? null : page, link.getString(5)));
    }
    return new Page(new OcrPage(value, ordered), Collections.unmodifiableList(links));
  }

  static boolean valid(RectF r) {
    return Float.isFinite(r.left)
        && Float.isFinite(r.top)
        && Float.isFinite(r.right)
        && Float.isFinite(r.bottom)
        && r.left >= 0
        && r.top >= 0
        && r.right <= 1
        && r.bottom <= 1
        && r.width() > 0
        && r.height() > 0;
  }

  private DjvuText() {}
}
