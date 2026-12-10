package app.reader404.library

import android.content.SharedPreferences
import app.reader404.reader.SpreadSettings
import app.reader404.reader.ContentRotation
import app.reader404.reader.ExternalOpening
import app.reader404.reader.DocumentButtons
import app.reader404.reader.ReadingHintOptions
import app.reader404.reader.NavigationMode
import org.json.JSONObject

/** Public preferences only: device URIs, transient navigation and private identifiers stay local. */
internal object PortableSettings {
    private val application = mapOf<String,Any>("theme" to 0,"autohide" to false,"reader_fullscreen_exit_fab" to true,"code_wrap" to false,
        NavigationMode.KEY to NavigationMode.NORMAL.id,
        ListCoverMode.KEY to ListCoverMode.SMALL.id,
        "reader_screen_system_brightness" to true,"reader_screen_brightness_percent" to 50,
        "reader_screen_brightness_gesture" to false,"reader_screen_awake_minutes" to 5,
        ReadingHintOptions.ENABLED to false,ReadingHintOptions.FIELDS to ReadingHintOptions.DEFAULT_FIELDS,
        ReadingHintOptions.DURATION to 1800,ReadingHintOptions.TEXT_SIZE to 14,
        ReadingHintOptions.OPACITY to 100,ReadingHintOptions.ALIGNMENT to "center")
    private val formats = mapOf<String,Any>("book_scroll" to false,"book_paged" to false,"book_font" to 2,"book_line_height" to 165,
        ContentRotation.DOCUMENTS to false,ContentRotation.IMAGES to false,ContentRotation.MEDIA to false,
        ExternalOpening.TEXT to false,ExternalOpening.DOCUMENTS to false,ExternalOpening.IMAGES to false,
        ExternalOpening.MEDIA to false,ExternalOpening.WEB to false,
        *DocumentButtons.Group.entries.map { it.key to it.defaultMask }.toTypedArray(),
        "book_margin" to 16,"book_justify" to false,"book_indent" to false,
        "pdf_read_mode" to "continuous","image_read_mode" to "continuous","pdf_crop_margins" to false,"image_crop_margins" to false,
        "javascript" to true,"network" to false,"ocr_profile" to "fast","reading_theme" to "app","reading_theme_web" to false,
        "page_theme_documents" to 0,"page_theme_images" to 0,"image_preload_screens" to 1,
        "media_autoplay_video" to false,"media_autoplay_animation" to true,"media_loop" to false,"media_continue" to false,
        "media_still_time" to 1000,"media_animation_time" to 1000,
        SpreadSettings.DOCUMENTS to 0,SpreadSettings.IMAGES to 0,SpreadSettings.DOCUMENTS+":order" to 0,SpreadSettings.IMAGES+":order" to 0)
    private val zoom = mapOf<String,Any>("reader_text_zoom" to 100,"text_zoom_cycle" to "100,125,150,200",
        "page_zoom_cycle" to "fit,width,width2","page_pinch_layouts" to "strip50,grid3","page_thumbnail_columns" to 3)
    private val sections = mapOf("application" to application,"formats" to formats,"zoom" to zoom)
    val keys = sections.values.flatMap {it.keys}.toSet()
    fun profile(prefs: SharedPreferences) = JSONObject().apply {
        val all=prefs.all
        for((name,defaults) in sections)
            put(name,JSONObject().apply {for(key in defaults.keys) put(key,all[key] ?: JSONObject.NULL)})
    }
    fun apply(prefs: SharedPreferences, profile: JSONObject) {
        val edit=prefs.edit()
        for((section,defaults) in sections) {
            val data=profile.optJSONObject(section) ?: continue
            for(key in data.keys()) {
                val value=data.get(key)
                if(key in defaults && value==JSONObject.NULL) {edit.remove(key);continue}
                when(defaults[key]) {
                    is Boolean -> if(value is Boolean) edit.putBoolean(key,value)
                    is Int -> if(value is Number && value.toDouble().isFinite() && value.toLong() in Int.MIN_VALUE..Int.MAX_VALUE)
                        edit.putInt(key,value.toInt())
                    is String -> if(value is String && value.length<=4096) edit.putString(key,value)
                }
            }
        }
        edit.apply()
    }
}
