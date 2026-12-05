package app.reader404.reader

import app.reader404.storage.DocRef

import org.json.JSONObject
import org.json.JSONTokener

/** A paragraph position is independent of the reader's current typography. */
internal object ReaderPosition {
    const val CAPTURE: String =
        "(function(){if(window.ReaderPages)return JSON.stringify(ReaderPages.capture());var a=document.querySelectorAll('[data-reader-anchor]'),e=null;for(var i=0;i<a.length;i++){var r=a[i].getBoundingClientRect();if(r.height>0&&r.bottom>12){e=a[i];break}}var y=window.scrollY||0,m=Math.max(0,document.documentElement.scrollHeight-window.innerHeight);return JSON.stringify({anchor:e?e.getAttribute('data-reader-anchor'):'',offset:e?(12-e.getBoundingClientRect().top)/Math.max(1,e.getBoundingClientRect().height):0,ratio:m?y/m:0})})()"

    @JvmStatic
    fun clamp(value: Double): Float =
        if (value.isFinite()) value.coerceIn(0.0, 1.0).toFloat() else 0f

    @JvmStatic
    fun apply(raw: String?, ref: DocRef): Boolean {
        return try {
            val value = JSONTokener(raw).nextValue()
            val data = if (value is JSONObject) value else JSONObject(value.toString())
            ref.bookAnchor =
                data.optString("anchor").takeIf { it.matches(Regex("[0-9]{1,8}")) } ?: ""
            ref.bookOffset = clamp(data.optDouble("offset"))
            ref.bookProgress = clamp(data.optDouble("ratio"))
            true
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun restore(ref: DocRef): String {
        val anchor = ref.bookAnchor.takeIf { it.matches(Regex("[0-9]{1,8}")) } ?: ""
        val position = JSONObject().put("anchor", anchor).put("offset", ref.bookOffset).put("ratio", ref.bookProgress)
        return "(function(){if(window.ReaderPages){ReaderPages.restore($position);return}var e=document.querySelector('[data-reader-anchor=\"" +
            anchor +
            "\"]');var y=e?e.getBoundingClientRect().top+window.scrollY+" +
            clamp(ref.bookOffset.toDouble()) +
            "*e.getBoundingClientRect().height-12:" +
            clamp(ref.bookProgress.toDouble()) +
            "*Math.max(0,document.documentElement.scrollHeight-window.innerHeight);window.scrollTo(0,y)})()"
    }
}
