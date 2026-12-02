package app.reader404.reader;

import app.reader404.formats.ChmLayout;
import app.reader404.formats.ThemeArchive;
import app.reader404.ui.TextZoomController;

import static org.junit.Assert.*;

import android.content.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import org.jsoup.Jsoup;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class ReadingThemeTest {
  public SharedPreferences prefs;
  public static final String AUTHOR =
      "<!doctype html><html><head><meta charset='windows-1251'><style>#story"
          + " p{color:magenta!important;background:lime!important;font-family:cursive!important}table{border-collapse:collapse}</style></head><body"
          + " id='story' bgcolor='blue'"
          + " style='background:blue!important;color:red!important'><h1>Космос на бумаге</h1><p"
          + " id='paragraph'"
          + " style='color:yellow!important;font-family:fantasy!important;font-size:22px'>Тёплая"
          + " бумага и читабельный текст <a href='next.html'>следующая"
          + " глава</a>.</p><table><tr><td>Луна</td><td>384 400 км</td></tr></table><pre><code>   "
          + " return &lt;literal&gt;;</code></pre><svg style='background:purple' viewBox='0 0 100"
          + " 30'><text fill='#ffa500' y='20'>Спектр</text></svg><img width='24' height='24'"
          + " src='data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw=='><script>window.authored=1</script></body></html>";

  @Before
  public void setup() {
    prefs = RuntimeEnvironment.getApplication().getSharedPreferences("theme-tests", 0);
    prefs.edit().clear().commit();
  }

  @Test
  public void allPresetsHaveReadableTextAndRemainIndependentOfChrome() {
    for (var theme : ReadingTheme.values())
      for (boolean dark : new boolean[] {false, true}) {
        AppPalette chrome = AppPalette.forMode(dark), page = theme.palette(chrome);
        CoreTest.readable(page.foreground(), page.background());
        CoreTest.readable(page.accent(), page.background());
        CoreTest.readable(page.muted(), page.background());
        if (theme != ReadingTheme.APP) assertEquals(theme.bg, page.background());
        assertEquals(dark, chrome.dark());
      }
    prefs.edit().putString(ReadingTheme.KEY, "night_blue").commit();
    assertTrue(ReadingTheme.selected(prefs).palette(AppPalette.forMode(false)).dark());
    prefs.edit().putString(ReadingTheme.KEY, "missing_future_theme").commit();
    assertEquals(ReadingTheme.APP, ReadingTheme.selected(prefs));
  }

  @Test
  public void overridePreferencesAreIndependentAndKeepLegacyBookDefaults() {
    assertFalse(ReadingTheme.override(prefs, "html"));
    assertFalse(ReadingTheme.override(prefs, "chm"));
    assertTrue(ReadingTheme.override(prefs, "ebooks"));
    assertTrue(ReadingTheme.override(prefs, "office"));
    assertTrue(ReadingTheme.override(prefs, ""));
    prefs
        .edit()
        .putBoolean(ReadingTheme.key("html"), true)
        .putBoolean(ReadingTheme.key("ebooks"), false)
        .commit();
    assertTrue(ReadingTheme.override(prefs, "html"));
    assertFalse(ReadingTheme.override(prefs, "chm"));
    assertFalse(ReadingTheme.override(prefs, "ebooks"));
    assertTrue(ReadingTheme.override(prefs, "office"));
  }

  @Test
  public void renderedCopyOverridesInlineImportantWhilePreservingMediaAndLinks() {
    prefs.edit().putInt("book_font", 1).commit();
    String before = AUTHOR;
    var page = ReadingTheme.NIGHT_BLUE.palette(AppPalette.forMode(false));
    String html = new ReadingStyle(prefs, page, true).html(AUTHOR);
    var doc = Jsoup.parse(html);
    var original = Jsoup.parse(AUTHOR);
    assertTrue(doc.body().attr("style").contains(AppPalette.css(page.background())));
    assertTrue(doc.getElementById("paragraph").attr("style").endsWith("!important;"));
    assertEquals("UTF-8", doc.selectFirst("meta[charset]").attr("charset"));
    assertEquals(original.selectFirst("svg").outerHtml(), doc.selectFirst("svg").outerHtml());
    assertEquals(original.selectFirst("img").outerHtml(), doc.selectFirst("img").outerHtml());
    assertEquals("next.html", doc.selectFirst("a").attr("href"));
    assertEquals("    return <literal>;", doc.selectFirst("code").wholeText());
    assertEquals(before, AUTHOR);
  }

  @Test
  public void authorCspAllowsTheChosenCssWithoutEnablingAuthoredScripts() {
    String source =
        "<html><head><meta http-equiv='Content-Security-Policy' content=\"default-src 'none';"
            + " script-src 'none'; style-src 'nonce-original'; connect-src"
            + " 'none'\"></head><body>Text</body></html>";
    var style = new ReadingStyle(prefs, AppPalette.forMode(false), true);
    String policy = Jsoup.parse(style.html(source)).selectFirst("meta[http-equiv]").attr("content");
    assertTrue(policy.contains("script-src 'none'"));
    assertTrue(policy.contains("connect-src 'none'"));
    assertTrue(policy.contains("style-src-attr"));
    assertTrue(policy.contains("'unsafe-inline'"));
    assertFalse(policy.contains("nonce-original"));
  }

  @Test
  public void mhtmlRetainsBinaryResourcesAcrossAllTextEncodings() throws Exception {
    var style =
        new ReadingStyle(prefs, ReadingTheme.PAPER_BROWN.palette(AppPalette.forMode(false)), false);
    String boundary = "test_bounded_theme",
        binary =
            "\r\n"
                + "Content-Type: image/png\r\n"
                + "Content-ID: <picture>\r\n"
                + "Content-Transfer-Encoding: base64\r\n\r\n"
                + "iVBORw0KGgoAAAANSUhEUg==\r\n";
    byte[] html =
        "<html><body style='color:red!important'>Луна</body></html>"
            .getBytes(Charset.forName("windows-1251"));
    for (String transfer : List.of("base64", "quoted-printable", "8bit")) {
      String encoded =
          transfer.equals("base64")
              ? Base64.getEncoder().encodeToString(html)
              : transfer.equals("8bit")
                  ? new String(html, StandardCharsets.ISO_8859_1)
                  : quote(html);
      String source =
          "MIME-Version: 1.0\r\nContent-Type: multipart/related;\r\n boundary=\""
              + boundary
              + "\"\r\n\r\n--"
              + boundary
              + "\r\nContent-Type: text/html; charset=windows-1251\r\nContent-Transfer-Encoding: "
              + transfer
              + "\r\nContent-Location: https://example.invalid/index.html\r\n\r\n"
              + encoded
              + "\r\n--"
              + boundary
              + binary
              + "--"
              + boundary
              + "--\r\n";
      byte[] original = source.getBytes(StandardCharsets.ISO_8859_1);
      String changed = new String(ThemeArchive.apply(original, style), StandardCharsets.ISO_8859_1);
      assertTrue(changed.contains(binary));
      assertTrue(changed.contains("Content-Location: https://example.invalid/index.html"));
      Matcher part =
          Pattern.compile(
                  "(?s)Content-Transfer-Encoding: base64\\r\\n\\r\\n(.*?)\\r\\n--" + boundary)
              .matcher(changed);
      assertTrue(part.find());
      String themed =
          new String(Base64.getMimeDecoder().decode(part.group(1)), StandardCharsets.UTF_8);
      assertTrue(themed.contains("Луна"));
      assertTrue(themed.contains("#faf3e7"));
      assertArrayEquals(source.getBytes(StandardCharsets.ISO_8859_1), original);
    }
  }

  public static String quote(byte[] bytes) {
    StringBuilder b = new StringBuilder();
    for (byte value : bytes) b.append(String.format(Locale.ROOT, "=%02X", value & 255));
    return b.toString();
  }

  @Test
  public void exportActualThemePagesAndDynamicScriptForChromium() throws Exception {
    Path out = Path.of("../.cache/theme-research");
    Files.createDirectories(out);
    var contracts = new org.json.JSONObject();
    contracts.put("adaptCss", ChmLayout.css("adapt"));
    contracts.put("fitCss", ChmLayout.css("fit"));
    contracts.put("fitJs", ChmLayout.FIT);
    contracts.put("reflow", TextZoomController.REFLOW);
    contracts.put("capture", TextZoomController.CAPTURE);
    contracts.put("restore", TextZoomController.RESTORE);
    Files.writeString(out.resolve("web-contracts.json"), contracts.toString(2));
    prefs.edit().putInt("book_font", 1).commit();
    var colors = new org.json.JSONObject();
    for (var theme : ReadingTheme.values()) {
      AppPalette page = theme.palette(AppPalette.forMode(false));
      var style = new ReadingStyle(prefs, page, true);
      colors.put(
          theme.id,
          new org.json.JSONObject(
              java.util.Map.of(
                  "background",
                  AppPalette.css(page.background()),
                  "foreground",
                  AppPalette.css(page.foreground()),
                  "accent",
                  AppPalette.css(page.accent()),
                  "dark",
                  page.dark())));
      Files.writeString(out.resolve(theme.id + ".html"), style.html(AUTHOR));
      Files.writeString(out.resolve(theme.id + "-dynamic.js"), style.script());
    }
    Files.writeString(out.resolve("palettes.json"), colors.toString(2));
    Files.writeString(
        out.resolve("author.html"), AUTHOR.replace("charset='windows-1251'", "charset='UTF-8'"));
  }
}
