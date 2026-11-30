package app.reader404;

import android.content.SharedPreferences;
import java.util.*;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;

/** Theme only a disposable presentation copy. Inline important values beat authored colors. */
final class ReadingStyle {
  static final Set<String> MEDIA =
      Set.of(
          "svg", "math", "img", "picture", "video", "audio", "canvas", "iframe", "object", "embed");
  static final Set<String> SKIP = Set.of("script", "style", "link", "meta"),
      PARAGRAPHS = Set.of("p", "li"),
      BORDERS = Set.of("table", "td", "th", "hr");
  final AppPalette palette;
  final String font, body;
  final Map<String, String> root, normal, link, code, paragraph, border;

  ReadingStyle(SharedPreferences prefs, AppPalette palette, boolean book) {
    this(prefs, palette, book, true);
  }

  ReadingStyle(SharedPreferences prefs, AppPalette palette, boolean book, boolean layout) {
    this.palette = palette;
    int family = Math.max(0, Math.min(3, prefs.getInt("book_font", book ? 2 : 0)));
    font = new String[] {"", "sans-serif", "serif", "monospace"}[family];
    String fg = AppPalette.css(palette.foreground()), bg = AppPalette.css(palette.background());
    root =
        Map.of(
            "color",
            fg,
            "background-color",
            bg,
            "background-image",
            "none",
            "color-scheme",
            palette.dark() ? "dark" : "light");
    var text = new LinkedHashMap<String, String>();
    text.put("color", "inherit");
    text.put("background-color", "transparent");
    text.put("background-image", "none");
    text.put("text-shadow", "none");
    if (!font.isEmpty()) text.put("font-family", font);
    normal = Collections.unmodifiableMap(text);
    link = Map.of("color", AppPalette.css(palette.accent()));
    code = Map.of("font-family", "monospace");
    border = Map.of("border-color", AppPalette.css(palette.outline()));
    int height = Math.max(120, Math.min(220, prefs.getInt("book_line_height", book ? 165 : 150)));
    paragraph =
        layout
            ? Map.of(
                "line-height",
                Float.toString(height / 100f),
                "text-align",
                prefs.getBoolean("book_justify", false) ? "justify" : "start",
                "text-indent",
                prefs.getBoolean("book_indent", false) ? "1.2em" : "0")
            : Map.of();
    int margin = Math.max(0, Math.min(48, prefs.getInt("book_margin", book ? 16 : 8)));
    body =
        layout
            ? "margin:" + margin + "px!important;line-height:" + (height / 100f) + "!important;"
            : "";
  }

  static boolean media(Element e) {
    for (Element at = e; at != null; at = at.parent())
      if (MEDIA.contains(at.normalName())) return true;
    return false;
  }

  static void set(Element e, Map<String, String> properties) {
    StringBuilder style = new StringBuilder(e.attr("style"));
    style.append(';');
    properties.forEach(
        (key, value) -> style.append(key).append(':').append(value).append("!important;"));
    e.attr("style", style.toString());
  }

  void apply(Document doc) {
    doc.outputSettings().prettyPrint(false);
    allowThemeStyles(doc);
    set(doc.selectFirst("html"), root);
    set(doc.body(), root);
    if (!font.isEmpty()) set(doc.body(), Map.of("font-family", font));
    doc.body().attr("style", doc.body().attr("style") + body);
    for (Element e : doc.body().getAllElements()) {
      if (e == doc.body() || media(e) || SKIP.contains(e.normalName())) continue;
      set(e, normal);
      if (e.normalName().equals("a")) set(e, link);
      if (e.closest("pre,code,kbd,samp") != null) set(e, code);
      if (PARAGRAPHS.contains(e.normalName())) set(e, paragraph);
      if (BORDERS.contains(e.normalName())) set(e, border);
    }
  }

  static void allowThemeStyles(Document doc) {
    // Change only CSS restrictions in author CSP; script and network policies keep their meaning.
    for (Element meta : doc.select("meta[http-equiv]")) {
      if (!meta.attr("http-equiv").equalsIgnoreCase("content-security-policy")) continue;
      Map<String, String> directives = new LinkedHashMap<>();
      for (String directive : meta.attr("content").split(";")) {
        String[] parts = directive.trim().split("\\s+", 2);
        if (!parts[0].isEmpty())
          directives.putIfAbsent(
              parts[0].toLowerCase(Locale.ROOT), parts.length > 1 ? parts[1] : "");
      }
      String fallback =
          directives.getOrDefault("style-src", directives.getOrDefault("default-src", "*"));
      for (String key : List.of("style-src", "style-src-elem", "style-src-attr")) {
        String allowed =
            directives
                .getOrDefault(key, fallback)
                .replaceAll("(?i)'(?:none|nonce-[^']*|sha(?:256|384|512)-[^']*)'", "")
                .trim();
        directives.put(key, allowed + " 'unsafe-inline'");
      }
      meta.attr(
          "content",
          String.join(
              "; ",
              directives.entrySet().stream()
                  .map(e -> e.getKey() + " " + e.getValue())
                  .collect(java.util.stream.Collectors.toList())));
    }
  }

  String html(String source) {
    Document doc = Jsoup.parse(source);
    apply(doc);
    doc.select("meta[charset]").remove();
    for (Element e : doc.select("meta[http-equiv]"))
      if (e.attr("http-equiv").equalsIgnoreCase("content-type")) e.remove();
    doc.head().prependElement("meta").attr("charset", "UTF-8");
    return doc.outerHtml();
  }

  // The same property sets are applied after load to online HTML and late-inserted elements.
  String script() {
    String data =
        new JSONObject(
                Map.of(
                    "root",
                    root,
                    "normal",
                    normal,
                    "link",
                    link,
                    "code",
                    code,
                    "paragraph",
                    paragraph,
                    "border",
                    border,
                    "body",
                    body,
                    "font",
                    font))
            .toString();
    return "(function(p){if(!document.body)return false;var"
               + " old=window.__readerPageTheme;if(old)old.disconnect();var"
               + " skip='svg,math,img,picture,video,audio,canvas,iframe,object,embed,script,style,link,meta';function"
               + " set(e,props){Object.keys(props).forEach(function(k){e.style.setProperty(k,props[k],'important')})}function"
               + " apply(node){if(!node||node.nodeType!==1||node.closest(skip))return;var"
               + " nodes=[node].concat(Array.from(node.querySelectorAll('*')));nodes.forEach(function(e){if(e.closest(skip))return;if(e===document.documentElement||e===document.body){set(e,p.root);if(e===document.body){if(p.font)e.style.setProperty('font-family',p.font,'important');if(p.body){var"
               + " tmp=document.createElement('div');tmp.style.cssText=p.body;for(var"
               + " i=0;i<tmp.style.length;i++){var"
               + " k=tmp.style[i];e.style.setProperty(k,tmp.style.getPropertyValue(k),'important')}}}return}"
               + "set(e,p.normal);if(e.tagName==='A')set(e,p.link);if(e.closest('pre,code,kbd,samp'))set(e,p.code);if(e.matches('p,li'))set(e,p.paragraph);if(e.matches('table,td,th,hr'))set(e,p.border)})}apply(document.documentElement);var"
               + " pending=new Set(),scheduled=false;var observer=new"
               + " MutationObserver(function(records){records.forEach(function(r){if(r.type==='attributes')pending.add(r.target);else"
               + " r.addedNodes.forEach(function(n){if(n.nodeType===1)pending.add(n)})});if(!scheduled&&pending.size){scheduled=true;setTimeout(function(){observer.disconnect();var"
               + " nodes=Array.from(pending);pending.clear();scheduled=false;if(nodes.length>256)apply(document.documentElement);else"
               + " nodes.forEach(apply);observe()},16)}});function"
               + " observe(){observer.observe(document.documentElement,{subtree:true,childList:true,attributes:true,attributeFilter:['style','bgcolor','color','background']})}observe();window.__readerPageTheme=observer;return"
               + " true;})("
        + data
        + ")";
  }
}
