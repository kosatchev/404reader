package app.reader404.reader

import android.content.SharedPreferences
import java.util.Collections
import java.util.Locale
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** Theme only a presentation copy. Authored source remains available separately. */
internal class ReadingStyle
@JvmOverloads
constructor(
    prefs: SharedPreferences,
    @JvmField val palette: AppPalette,
    book: Boolean,
    layout: Boolean = true,
) {
    @JvmField val font: String
    @JvmField val body: String
    @JvmField val root: Map<String, String>
    @JvmField val normal: Map<String, String>
    @JvmField val link: Map<String, String>
    @JvmField val code: Map<String, String>
    @JvmField val paragraph: Map<String, String>
    @JvmField val border: Map<String, String>

    init {
        val family = prefs.getInt("book_font", if (book) 2 else 0).coerceIn(0, 3)
        font = arrayOf("", "sans-serif", "serif", "monospace")[family]
        root =
            mapOf(
                "color" to AppPalette.css(palette.foreground),
                "background-color" to AppPalette.css(palette.background),
                "background-image" to "none",
                "color-scheme" to if (palette.dark()) "dark" else "light",
            )
        val text =
            linkedMapOf(
                "color" to "inherit",
                "background-color" to "transparent",
                "background-image" to "none",
                "text-shadow" to "none",
            )
        if (font.isNotEmpty()) text["font-family"] = font
        normal = Collections.unmodifiableMap(text)
        link = mapOf("color" to AppPalette.css(palette.accent))
        code = mapOf("font-family" to "monospace")
        border = mapOf("border-color" to AppPalette.css(palette.outline))
        val height = prefs.getInt("book_line_height", if (book) 165 else 150).coerceIn(120, 220)
        paragraph =
            if (layout)
                mapOf(
                    "line-height" to (height / 100f).toString(),
                    "text-align" to
                        if (prefs.getBoolean("book_justify", false)) "justify" else "start",
                    "text-indent" to if (prefs.getBoolean("book_indent", false)) "1.2em" else "0",
                )
            else emptyMap()
        val margin = prefs.getInt("book_margin", if (book) 16 else 8).coerceIn(0, 48)
        body =
            if (layout)
                "margin:" + margin + "px!important;line-height:" + (height / 100f) + "!important;"
            else ""
    }

    fun apply(document: Document) {
        document.outputSettings().prettyPrint(false)
        allowThemeStyles(document)
        set(document.selectFirst("html")!!, root)
        set(document.body(), root)
        if (font.isNotEmpty()) set(document.body(), mapOf("font-family" to font))
        document.body().attr("style", document.body().attr("style") + body)
        for (element in document.body().allElements) {
            if (element === document.body() || media(element) || element.normalName() in SKIP)
                continue
            set(element, normal)
            if (element.normalName() == "a") set(element, link)
            if (element.closest("pre,code,kbd,samp") != null) set(element, code)
            if (element.normalName() in PARAGRAPHS) set(element, paragraph)
            if (element.normalName() in BORDERS) set(element, border)
        }
    }

    fun html(source: String): String {
        val document = Jsoup.parse(source)
        apply(document)
        document.select("meta[charset]").remove()
        for (element in document.select("meta[http-equiv]")) if (
            element.attr("http-equiv").equals("content-type", ignoreCase = true)
        )
            element.remove()
        document.head().prependElement("meta").attr("charset", "UTF-8")
        return document.outerHtml()
    }

    fun script(): String {
        val data =
            JSONObject(
                    mapOf(
                        "root" to root,
                        "normal" to normal,
                        "link" to link,
                        "code" to code,
                        "paragraph" to paragraph,
                        "border" to border,
                        "body" to body,
                        "font" to font,
                    )
                )
                .toString()
        return SCRIPT_START + data + ")"
    }

    companion object {
        @JvmField
        val MEDIA: Set<String> =
            java.util.Set.of(
                "svg",
                "math",
                "img",
                "picture",
                "video",
                "audio",
                "canvas",
                "iframe",
                "object",
                "embed",
            )
        @JvmField val SKIP: Set<String> = java.util.Set.of("script", "style", "link", "meta")
        @JvmField val PARAGRAPHS: Set<String> = java.util.Set.of("p", "li")
        @JvmField val BORDERS: Set<String> = java.util.Set.of("table", "td", "th", "hr")

        @JvmStatic
        fun media(element: Element): Boolean {
            var at: Element? = element
            while (at != null) {
                if (at.normalName() in MEDIA) return true
                at = at.parent()
            }
            return false
        }

        @JvmStatic
        fun set(element: Element, properties: Map<String, String>) {
            val style = StringBuilder(element.attr("style")).append(';')
            properties.forEach { (key, value) ->
                style.append(key).append(':').append(value).append("!important;")
            }
            element.attr("style", style.toString())
        }

        @JvmStatic
        fun allowThemeStyles(document: Document) {
            for (meta in document.select("meta[http-equiv]")) {
                if (!meta.attr("http-equiv").equals("content-security-policy", ignoreCase = true))
                    continue
                val directives = LinkedHashMap<String, String>()
                for (directive in meta.attr("content").split(';')) {
                    val parts = directive.trim { it <= ' ' }.split(Regex("\\s+"), limit = 2)
                    if (parts[0].isNotEmpty())
                        directives.putIfAbsent(
                            parts[0].lowercase(Locale.ROOT),
                            parts.getOrElse(1) { "" },
                        )
                }
                val default = directives["style-src"] ?: directives["default-src"] ?: "*"
                for (key in listOf("style-src", "style-src-elem", "style-src-attr")) {
                    val allowed =
                        (directives[key] ?: default)
                            .replace(
                                Regex("(?i)'(?:none|nonce-[^']*|sha(?:256|384|512)-[^']*)'"),
                                "",
                            )
                            .trim { it <= ' ' }
                    directives[key] = "$allowed 'unsafe-inline'"
                }
                meta.attr(
                    "content",
                    directives.entries.joinToString("; ") { it.key + " " + it.value },
                )
            }
        }

        private const val SCRIPT_START =
            "(function(p){if(!document.body)return false;var" +
                " old=window.__readerPageTheme;if(old)old.disconnect();var" +
                " skip='svg,math,img,picture,video,audio,canvas,iframe,object,embed,script,style,link,meta';function" +
                " set(e,props){Object.keys(props).forEach(function(k){if(e.style.getPropertyValue(k)!==props[k]||e.style.getPropertyPriority(k)!=='important')e.style.setProperty(k,props[k],'important')})}var" +
                " stamps=new WeakMap(),keys=['color','background-color','background-image','color-scheme','font-family','line-height','text-align','text-indent','text-shadow','border-color'];function" +
                " signature(e){return keys.map(function(k){return e.style.getPropertyValue(k)+'!'+e.style.getPropertyPriority(k)}).join('|')}function" +
                " apply(node){if(!node||node.nodeType!==1||node.closest(skip))return;var" +
                " nodes=[node].concat(Array.from(node.querySelectorAll('*')));nodes.forEach(function(e){if(e.closest(skip))return;if(e===document.documentElement||e===document.body){set(e,p.root);if(e===document.body){if(p.font)e.style.setProperty('font-family',p.font,'important');if(p.body){var" +
                " tmp=document.createElement('div');tmp.style.cssText=p.body;for(var" +
                " i=0;i<tmp.style.length;i++){var" +
                " k=tmp.style[i];e.style.setProperty(k,tmp.style.getPropertyValue(k),'important')}}}return}" +
                "set(e,p.normal);if(e.tagName==='A')set(e,p.link);if(e.closest('pre,code,kbd,samp'))set(e,p.code);if(e.matches('p,li'))set(e,p.paragraph);if(e.matches('table,td,th,hr'))set(e,p.border);stamps.set(e,signature(e))})}apply(document.documentElement);var" +
                " pending=new Set(),scheduled=false;var observer=new" +
                " MutationObserver(function(records){records.forEach(function(r){if(r.type==='attributes'){var e=r.target;if(r.attributeName==='style'&&(e.id==='reader-page-flow'||e.id==='reader-page-viewport')&&stamps.get(e)===signature(e))return;pending.add(e)}else" +
                " r.addedNodes.forEach(function(n){if(n.nodeType===1)pending.add(n)})});if(!scheduled&&pending.size){scheduled=true;setTimeout(function(){observer.disconnect();var" +
                " nodes=Array.from(pending);pending.clear();scheduled=false;if(nodes.length>256)apply(document.documentElement);else" +
                " nodes.filter(function(n){return !nodes.some(function(parent){return parent!==n&&parent.contains(n)})}).forEach(apply);observe()},16)}});function" +
                " observe(){observer.observe(document.documentElement,{subtree:true,childList:true,attributes:true,attributeFilter:['style','bgcolor','color','background']})}observe();window.__readerPageTheme=observer;return" +
                " true;})("
    }
}
