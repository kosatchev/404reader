package app.reader404;

import android.graphics.RectF;
import java.util.*;
import org.json.*;

/** OCR text offsets use UTF-16, and boxes use the rendered page's normalized coordinates. */
final class OcrPage {
  static final int MAX_TEXT = 500000, MAX_WORDS = 50000;

  record Word(int start, int end, RectF bounds) {}

  final String text;
  final List<Word> words;

  OcrPage(String text, List<Word> words) {
    if (text.length() > MAX_TEXT || words.size() > MAX_WORDS)
      throw new IllegalArgumentException("ocr_limit");
    int previous = 0;
    for (Word word : words) {
      RectF r = word.bounds();
      if (word.start() < previous
          || word.end() <= word.start()
          || word.end() > text.length()
          || !Float.isFinite(r.left)
          || !Float.isFinite(r.top)
          || !Float.isFinite(r.right)
          || !Float.isFinite(r.bottom)
          || r.left < 0
          || r.top < 0
          || r.right > 1
          || r.bottom > 1
          || r.width() <= 0
          || r.height() <= 0) throw new IllegalArgumentException("ocr_invalid");
      previous = word.end();
    }
    this.text = text;
    this.words = Collections.unmodifiableList(new ArrayList<>(words));
  }

  List<PdfEngine.Match> search(
      int page, String query, java.util.function.BooleanSupplier cancelled) {
    List<PdfEngine.Match> result = new ArrayList<>();
    if (query.isEmpty()) return result;
    // regionMatches preserves original UTF-16 offsets, unlike lowercasing into a different string.
    for (int i = 0; i + query.length() <= text.length() && result.size() < 100000; ) {
      if ((i & 1023) == 0 && cancelled.getAsBoolean()) break;
      if (text.regionMatches(true, i, query, 0, query.length())) {
        result.add(new PdfEngine.Match(page, i, query.length(), true));
        i += query.length();
      } else i++;
    }
    return result;
  }

  List<RectF> bounds(int start, int count) {
    List<RectF> result = new ArrayList<>();
    for (Word word : words) {
      if (word.start() >= start + count) break;
      if (word.end() > start) result.add(new RectF(word.bounds()));
    }
    return result;
  }

  PdfEngine.Selection select(int page, float x, float y, Integer anchor) {
    Word hit = null;
    float closest = Float.MAX_VALUE;
    for (Word word : words) {
      RectF box = word.bounds();
      float dx = Math.max(Math.max(box.left - x, 0), x - box.right),
          dy = Math.max(Math.max(box.top - y, 0), y - box.bottom);
      float distance = dx * dx + dy * dy;
      if (distance < closest) {
        closest = distance;
        hit = word;
      }
      if (box.contains(x, y)) {
        hit = word;
        closest = 0;
        break;
      }
    }
    if (hit == null || closest > .0009f) return null;
    int start = anchor == null ? hit.start() : Math.min(hit.start(), Math.max(0, anchor));
    int end = anchor == null ? hit.end() : Math.max(hit.end(), Math.min(text.length(), anchor + 1));
    // A crossed selection handle can anchor at the low half of an emoji (end - 1).
    if (start > 0
        && start < text.length()
        && Character.isLowSurrogate(text.charAt(start))
        && Character.isHighSurrogate(text.charAt(start - 1))) start--;
    if (end > 0
        && end < text.length()
        && Character.isHighSurrogate(text.charAt(end - 1))
        && Character.isLowSurrogate(text.charAt(end))) end++;
    return new PdfEngine.Selection(
        page, start, end, text.substring(start, end), bounds(start, end - start));
  }

  String json() {
    JSONObject j = new JSONObject();
    JSONArray array = new JSONArray();
    try {
      j.put("text", text);
      for (Word w : words) {
        RectF b = w.bounds();
        JSONArray a = new JSONArray();
        a.put(w.start()).put(w.end()).put(b.left).put(b.top).put(b.right).put(b.bottom);
        array.put(a);
      }
      j.put("words", array);
    } catch (JSONException e) {
      throw new IllegalArgumentException(e);
    }
    return j.toString();
  }

  static OcrPage parse(String json) throws JSONException {
    JSONObject j = new JSONObject(json);
    String text = j.getString("text");
    JSONArray array = j.getJSONArray("words");
    if (array.length() > MAX_WORDS || text.length() > MAX_TEXT)
      throw new JSONException("ocr_limit");
    List<Word> words = new ArrayList<>();
    for (int i = 0; i < array.length(); i++) {
      JSONArray a = array.getJSONArray(i);
      words.add(
          new Word(
              a.getInt(0),
              a.getInt(1),
              new RectF(
                  (float) a.getDouble(2),
                  (float) a.getDouble(3),
                  (float) a.getDouble(4),
                  (float) a.getDouble(5))));
    }
    return new OcrPage(text, words);
  }

  static final class Builder {
    final StringBuilder text = new StringBuilder();
    final List<Word> words = new ArrayList<>();

    void word(String value, RectF box, boolean newLine) {
      if (value == null || value.trim().isEmpty()) return;
      value = value.trim();
      if (!words.isEmpty()) text.append(newLine ? '\n' : ' ');
      int start = text.length();
      text.append(value);
      if (text.length() > MAX_TEXT || words.size() >= MAX_WORDS)
        throw new IllegalArgumentException("ocr_limit");
      words.add(new Word(start, text.length(), box));
    }

    OcrPage build() {
      return new OcrPage(text.toString(), words);
    }
  }
}
