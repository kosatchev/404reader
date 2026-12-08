package app.reader404.formats

import org.json.JSONArray
import org.json.JSONObject

/** A bounded chapter viewport; source documents retain their own styles and resource base URL. */
internal object BookScroll {
    const val PATH = "/__reader404__/scroll.html"

    fun html(
        book: BookContent,
        path: String,
        position: JSONObject,
        script: String,
        background: String,
        frameCss: String,
        paths: List<String> = book.chapters,
    ): String {
        val chapters = JSONArray()
        for (chapter in paths) chapters.put(JSONObject().apply {
            put("path", chapter)
            put("url", book.url(BookContent.Target(chapter, "")))
            put("label", book.label(chapter))
            put("weight", (book.entry(chapter)?.length ?: 1L).coerceAtLeast(1L))
        })
        val config = JSONObject().apply {
            put("chapters", chapters)
            put("index", paths.indexOf(path).coerceAtLeast(0))
            put("position", position)
            put("frameCss", frameCss)
        }.toString().replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        return """<!doctype html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <style>html,body{margin:0;padding:0;overflow-anchor:none;background:$background}
            iframe{display:block;border:0;width:100%;overflow:hidden}section{margin:0;padding:0}</style>
            </head><body><div id="before"></div><main id="chapters"></main><div id="after"></div>
            <script nonce="${book.readerNonce}">window.readerScrollConfig=$config;
            $script</script></body></html>"""
    }
}
