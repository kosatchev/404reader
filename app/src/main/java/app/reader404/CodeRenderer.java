package app.reader404;

import java.util.regex.*;

final class CodeRenderer {
  static final Pattern TOKENS =
      Pattern.compile(
          "(&lt;!--.*?--&gt;|/\\*.*?\\*/|//[^\\r"
              + "\\n"
              + "]*|&quot;.*?&quot;|&#39;.*?&#39;|&lt;/?[\\w:-]+|\\b(?:const|let|var|function|return|if|else|true|false|null|class|import|export|new|async|await)\\b|\\b\\d+(?:\\.\\d+)?\\b)",
          Pattern.DOTALL);

  static String escape(String s) {
    return s.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;");
  }

  static String render(String source, boolean dark)
      throws InterruptedException, java.io.IOException {
    return render(source, AppPalette.forMode(dark));
  }

  static String render(String source, AppPalette palette)
      throws InterruptedException, java.io.IOException {
    String display = source.replace("\r\n", "\n").replace("\r", "\n");
    long lines = display.chars().filter(c -> c == '\n').count() + 1;
    if (lines > 20000) throw new java.io.IOException("limit");
    boolean highlight =
        source.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= TextCodec.HIGHLIGHT_LIMIT
            && lines <= 4000;
    StringBuilder b = new StringBuilder(source.length() * 2);
    b.append(
            "<!doctype html><html><head><meta charset='utf-8'><meta name='viewport'"
                + " content='width=device-width,initial-scale=1'><style>")
        .append("body{margin:0;background:")
        .append(AppPalette.css(palette.codeBackground()))
        .append(";color:")
        .append(AppPalette.css(palette.codeText()))
        .append(
            ";font:14px/1.65 monospace;--code-digits:"
                + Long.toString(lines).length()
                + "ch}pre{margin:0;padding:12px 16px 40px calc(var(--code-digits,5ch) +"
                + " 32px);counter-reset:line;tab-size:4;min-width:max-content}"
                + " .line{display:block;min-height:1.65em;position:relative;counter-increment:line}.line:before{content:counter(line);position:absolute;right:calc(100%"
                + " + 16px);width:var(--code-digits,5ch);white-space:nowrap!important;overflow-wrap:normal!important;word-break:normal!important;text-align:right;color:")
        .append(AppPalette.css(palette.codeLine()))
        .append(";user-select:none;-webkit-user-select:none} .token{color:")
        .append(AppPalette.css(palette.codeToken()))
        .append("}::selection{background:")
        .append(AppPalette.css(palette.selectionBackground()))
        .append(";color:")
        .append(AppPalette.css(palette.selectionText()))
        .append("}")
        .append(CodeLayout.CSS)
        .append("</style></head><body><pre>");
    // Text stays literal; generated markup cannot execute source content.
    for (String line : display.split("\n", -1)) {
      if (Thread.interrupted()) throw new InterruptedException();
      String text = escape(line);
      if (highlight) text = TOKENS.matcher(text).replaceAll("<span class='token'>$1</span>");
      b.append("<span class='line'>").append(text).append("</span>");
    }
    return b.append("</pre></body></html>").toString();
  }
}
