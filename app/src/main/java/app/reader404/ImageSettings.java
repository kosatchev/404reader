package app.reader404;

import android.content.SharedPreferences;

/** Screen margins never change the hard bitmap/decoder memory limits. */
final class ImageSettings {
  static final String PRELOAD = "image_preload_screens";

  static final String AUTO_VIDEO = "media_autoplay_video";
  static final String AUTO_ANIMATION = "media_autoplay_animation";

  static int preload(SharedPreferences p) {
    return Math.max(0, Math.min(3, p.getInt(PRELOAD, 1)));
  }

  private ImageSettings() {}
}
