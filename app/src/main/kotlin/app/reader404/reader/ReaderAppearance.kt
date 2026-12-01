package app.reader404.reader

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration

internal object ReaderAppearance {
    fun dark(context: Context, preferences: SharedPreferences): Boolean {
        val mode = preferences.getInt("theme", 0)
        return mode == 2 ||
            mode == 0 &&
                context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                    Configuration.UI_MODE_NIGHT_YES
    }

    fun palette(context: Context, preferences: SharedPreferences): AppPalette =
        AppPalette.forMode(dark(context, preferences))
}
