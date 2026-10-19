package app.reader404;

import android.content.SharedPreferences;

/** Stable IDs are shared by preferences, model directories and cached results. */
enum OcrProfile {
  FAST("fast", R.string.ocr_fast),
  BEST("best", R.string.ocr_best);
  final String id;
  final int label;

  OcrProfile(String id, int label) {
    this.id = id;
    this.label = label;
  }

  static OcrProfile from(String value) {
    return "best".equals(value) ? BEST : FAST;
  }

  static OcrProfile selected(SharedPreferences prefs) {
    return from(prefs.getString("ocr_profile", "fast"));
  }
}
