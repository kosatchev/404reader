package app.reader404.reader

import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import app.reader404.storage.DocRef
import app.reader404.storage.SafePaths

/** Display-only luminance mapping. Original pixels remain available to crop, OCR and caches. */
internal class PageColors(palette: AppPalette) {
    val background = palette.background
    val foreground = palette.foreground
    val filter = ColorMatrixColorFilter(matrix(background, foreground))

    companion object {
        /** Gallery siblings share a choice; archives and individually opened files own theirs. */
        @JvmStatic
        fun key(ref: DocRef, folder: Boolean = false): String =
            "page_colors:" + if (folder && ref.tree.isNotEmpty())
                "folder:${ref.tree}\n${SafePaths.parent(ref.path)}"
            else "document:${ref.id()}"

        internal fun matrix(background: Int, foreground: Int): FloatArray {
            val matrix = FloatArray(20)
            val weights = floatArrayOf(.2126f, .7152f, .0722f)
            val paper = intArrayOf(Color.red(background), Color.green(background), Color.blue(background))
            val ink = intArrayOf(Color.red(foreground), Color.green(foreground), Color.blue(foreground))
            for (channel in 0..2) {
                val span = (paper[channel] - ink[channel]) / 255f
                for (component in 0..2) matrix[channel * 5 + component] = span * weights[component]
                matrix[channel * 5 + 4] = ink[channel].toFloat()
            }
            matrix[18] = 1f
            return matrix
        }
    }
}
