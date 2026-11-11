package app.reader404;

import org.json.*;

/** A paragraph anchor survives font, line-height and margin changes. Pixels remain a fallback. */
final class ReaderPosition {
  static final String CAPTURE =
      "(function(){var a=document.querySelectorAll('[data-reader-anchor]'),e=null;for(var"
          + " i=0;i<a.length;i++){var"
          + " r=a[i].getBoundingClientRect();if(r.height>0&&r.bottom>12){e=a[i];break}}var"
          + " y=window.scrollY||0,m=Math.max(0,document.documentElement.scrollHeight-window.innerHeight);return"
          + " JSON.stringify({anchor:e?e.getAttribute('data-reader-anchor'):'',offset:e?(12-e.getBoundingClientRect().top)/Math.max(1,e.getBoundingClientRect().height):0,ratio:m?y/m:0})})()";

  static float clamp(double n) {
    return Double.isFinite(n) ? (float) Math.max(0, Math.min(1, n)) : 0;
  }

  static boolean apply(String raw, DocRef ref) {
    try {
      Object value = new JSONTokener(raw).nextValue();
      JSONObject json =
          value instanceof JSONObject ? (JSONObject) value : new JSONObject(String.valueOf(value));
      String anchor = json.optString("anchor");
      if (!anchor.matches("[0-9]{1,8}")) anchor = "";
      ref.bookAnchor = anchor;
      ref.bookOffset = clamp(json.optDouble("offset"));
      ref.bookProgress = clamp(json.optDouble("ratio"));
      return true;
    } catch (Exception ignored) {
      return false;
    }
  }

  static String restore(DocRef r) {
    String anchor = r.bookAnchor.matches("[0-9]{1,8}") ? r.bookAnchor : "";
    return "(function(){var e=document.querySelector('[data-reader-anchor=\""
        + anchor
        + "\"]');var y=e?e.getBoundingClientRect().top+window.scrollY+"
        + clamp(r.bookOffset)
        + "*e.getBoundingClientRect().height-12:"
        + clamp(r.bookProgress)
        + "*Math.max(0,document.documentElement.scrollHeight-window.innerHeight);window.scrollTo(0,y)})()";
  }
}
