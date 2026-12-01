package app.reader404.media

import android.content.SharedPreferences

/** Preload margins do not change the bitmap and decoder memory limits. */
internal object ImageSettings {
    const val PRELOAD = "image_preload_screens"
    const val AUTO_VIDEO = "media_autoplay_video"
    const val AUTO_ANIMATION = "media_autoplay_animation"

    @JvmStatic
    fun preload(preferences: SharedPreferences): Int = preferences.getInt(PRELOAD, 1).coerceIn(0, 3)
}
