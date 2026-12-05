package app.reader404.media

import android.content.SharedPreferences

/** Preload margins do not change the bitmap and decoder memory limits. */
internal object ImageSettings {
    const val PRELOAD = "image_preload_screens"
    const val AUTO_VIDEO = "media_autoplay_video"
    const val AUTO_ANIMATION = "media_autoplay_animation"
    const val LOOP = "media_loop"
    const val CONTINUE = "media_continue"
    const val STILL_TIME = "media_still_time"
    const val ANIMATION_TIME = "media_animation_time"

    fun displayTime(preferences: SharedPreferences, animated: Boolean): Long =
        preferences.getInt(if (animated) ANIMATION_TIME else STILL_TIME, 1000).coerceIn(100, 60000).toLong()

    @JvmStatic
    fun preload(preferences: SharedPreferences): Int = preferences.getInt(PRELOAD, 1).coerceIn(0, 3)
}
