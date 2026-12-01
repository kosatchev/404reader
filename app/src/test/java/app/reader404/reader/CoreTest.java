package app.reader404.reader;

import app.reader404.formats.CodeRenderer;
import app.reader404.formats.TextCodec;
import app.reader404.storage.SafePaths;

import static org.junit.Assert.*;

import java.io.*;
import java.nio.charset.*;
import org.junit.Test;

public class CoreTest {
  @Test
  public void cssDeclaresItsCharset() throws Exception {
    String css = "@charset \"windows-1251\"; /* Кириллица */";
    assertEquals(css, TextCodec.decode(css.getBytes("windows-1251")));
  }

  @Test
  public void transportCharsetHonorsBomPriority() throws Exception {
    assertEquals(
        "Кириллица", TextCodec.decode("Кириллица".getBytes("windows-1251"), "windows-1251"));
    assertEquals(
        "Привет",
        TextCodec.decode(
            "\uFEFFПривет".getBytes(java.nio.charset.StandardCharsets.UTF_8), "windows-1251"));
  }

  @Test
  public void mimeIdentifiesFolderDocuments() {
    assertTrue(DocumentKind.supported("page", "text/html"));
    assertTrue(DocumentKind.supported("help.chm", "text/plain"));
    assertFalse(DocumentKind.supported("unknown.bin", "application/octet-stream"));
  }

  @Test
  public void crlfHasOneVisualLineBreak() throws Exception {
    String result = CodeRenderer.render("a\r\nb", false);
    assertFalse(result.contains("\r"));
    assertEquals(2, result.split("class='line'", -1).length - 1);
  }

  @Test
  public void mimeCanIdentifyTextWithAnUnknownExtension() {
    assertTrue(DocumentKind.text("notes.log", "text/plain"));
    assertFalse(DocumentKind.text("index.html", "text/plain"));
  }

  @Test
  public void utf8AndBom() throws Exception {
    assertEquals("Привет\n", TextCodec.decode("Привет\n".getBytes(StandardCharsets.UTF_8)));
    assertEquals("Код", TextCodec.decode("\uFEFFКод".getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  public void utf16Bom() throws Exception {
    assertEquals("Кириллица", TextCodec.decode("Кириллица".getBytes(StandardCharsets.UTF_16)));
    assertEquals("LE", TextCodec.decode(new byte[] {(byte) 0xff, (byte) 0xfe, 76, 0, 69, 0}));
  }

  @Test
  public void declaredWindows1251() throws Exception {
    String s = "<meta charset='windows-1251'><h1>Справка</h1>";
    assertEquals(s, TextCodec.decode(s.getBytes("windows-1251")));
  }

  @Test
  public void declaredXml() throws Exception {
    String s = "<?xml version='1.0' encoding='windows-1251'?><x>Мир</x>";
    assertEquals(s, TextCodec.decode(s.getBytes("windows-1251")));
  }

  @Test
  public void httpEquivCharset() {
    assertEquals(
        "windows-1251",
        TextCodec.encoding(
            "<meta http-equiv='Content-Type' content='text/html; charset=windows-1251'>"
                .getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  public void malformedTextFails() {
    assertThrows(IOException.class, () -> TextCodec.decode(new byte[] {(byte) 0xc3, 0x28}));
  }

  @Test
  public void sourceLimitIsInclusive() throws Exception {
    assertEquals(4, TextCodec.read(new ByteArrayInputStream(new byte[4]), 4).length);
    assertThrows(IOException.class, () -> TextCodec.read(new ByteArrayInputStream(new byte[5]), 4));
  }

  @Test
  public void emptyTextIsValid() throws Exception {
    assertEquals("", TextCodec.decode(new byte[0]));
  }

  @Test
  public void relativePaths() {
    assertEquals("docs/index.html", SafePaths.normalize("/docs/chapter/../index.html"));
    assertEquals("Кириллица/с пробелом.html", SafePaths.normalize("Кириллица/./с пробелом.html"));
  }

  @Test
  public void traversalIsRejected() {
    assertThrows(IllegalArgumentException.class, () -> SafePaths.normalize("../secret"));
    assertThrows(IllegalArgumentException.class, () -> SafePaths.normalize("a/../../secret"));
    assertThrows(IllegalArgumentException.class, () -> SafePaths.normalize("a\\..\\..\\secret"));
  }

  @Test
  public void nulIsRejected() {
    assertThrows(IllegalArgumentException.class, () -> SafePaths.normalize("a\0b"));
  }

  @Test
  public void extensionAndMime() {
    assertTrue(DocumentKind.supported("A.MHTML"));
    assertTrue(DocumentKind.supported("КОД.JS"));
    assertTrue(DocumentKind.supported("help.chm"));
    assertFalse(DocumentKind.supported("blob"));
    assertTrue(DocumentKind.supported("photo.png"));
    assertEquals("image/png", DocumentKind.mime("photo.PNG"));
  }

  @Test
  public void standaloneJsNeverRenders() {
    assertTrue(DocumentKind.text("script.js", "application/octet-stream"));
    assertFalse(DocumentKind.text("index.html", "text/html"));
  }

  @Test
  public void localDependencies() {
    assertTrue(TextCodec.localDependencies("<img src='images/a.png'>"));
    assertTrue(TextCodec.localDependencies("<link href='../style.css'>"));
    assertFalse(
        TextCodec.localDependencies(
            "<a href='#x'>x</a><img src='https://a/b'><img src='data:image/png;base64,AA'>"));
  }

  @Test
  public void mailIsNotArchive() {
    assertFalse(
        TextCodec.isArchive(
            "Content-Type: text/plain\r\n\r\nEmail".getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  public void archiveMustHaveHtmlAndTerminator() {
    String valid =
        "MIME-Version: 1.0\r\n"
            + "Content-Type: multipart/related; boundary=\"test\"\r\n\r\n"
            + "--test\r\n"
            + "Content-Type: text/html\r\n\r\n"
            + "<html>ok</html>\r\n"
            + "--test--\r\n";
    assertTrue(TextCodec.isArchive(valid.getBytes(StandardCharsets.UTF_8)));
    assertFalse(
        TextCodec.isArchive(valid.replace("--test--", "").getBytes(StandardCharsets.UTF_8)));
    assertFalse(
        TextCodec.isArchive(
            valid.replace("text/html", "text/plain").getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  public void sourceCannotInjectMarkup() throws Exception {
    String rendered =
        CodeRenderer.render("<script>alert('x')</script>\n<a href='https://example.com'>", false);
    assertFalse(rendered.contains("<script>"));
    assertFalse(rendered.contains("<a href="));
    assertTrue(rendered.contains("&lt;"));
    assertEquals(2, rendered.split("class='line'", -1).length - 1);
  }

  @Test
  public void sourcePreservesTrailingEmptyLine() throws Exception {
    assertEquals(3, CodeRenderer.render("a\n\n", true).split("class='line'", -1).length - 1);
  }

  @Test
  public void excessiveLineCountIsRejected() {
    assertThrows(IOException.class, () -> CodeRenderer.render("\n".repeat(20002), false));
    assertThrows(IOException.class, () -> CodeRenderer.render("\r".repeat(20002), false));
  }

  @Test
  public void cancelledHighlightStops() {
    Thread.currentThread().interrupt();
    try {
      assertThrows(InterruptedException.class, () -> CodeRenderer.render("hello", false));
    } finally {
      Thread.interrupted();
    }
  }

  public static double luminance(int color) {
    double[] weights = {0.2126, 0.7152, 0.0722};
    double result = 0;
    for (int channel = 0; channel < 3; channel++) {
      double value = ((color >> (16 - channel * 8)) & 255) / 255.0;
      value = value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
      result += value * weights[channel];
    }
    return result;
  }

  public static void readable(int text, int background) {
    double a = luminance(text), b = luminance(background);
    double contrast = (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    assertTrue("Insufficient text contrast: " + contrast, contrast >= 4.5);
  }

  @Test
  public void bothPalettesKeepSmallTextReadable() {
    for (boolean dark : new boolean[] {false, true}) {
      AppPalette p = AppPalette.forMode(dark);
      for (int background : new int[] {p.background(), p.surface(), p.hintSurface()}) {
        readable(p.foreground(), background);
        readable(p.muted(), background);
        readable(p.accent(), background);
      }
      readable(p.accent(), p.accentContainer());
      readable(p.codeText(), p.codeBackground());
      readable(p.codeLine(), p.codeBackground());
      readable(p.codeToken(), p.codeBackground());
      readable(p.selectionText(), p.selectionBackground());
    }
  }

  @Test
  public void sourceUsesCurrentPaletteAndKeepsLiteralText() throws Exception {
    for (boolean dark : new boolean[] {false, true}) {
      AppPalette p = AppPalette.forMode(dark);
      String rendered = CodeRenderer.render("<title>404reader</title>", dark);
      assertTrue(rendered.contains("background:" + AppPalette.css(p.codeBackground())));
      assertTrue(rendered.contains("color:" + AppPalette.css(p.codeText())));
      assertTrue(rendered.contains("color:" + AppPalette.css(p.codeLine())));
      assertTrue(rendered.contains("color:" + AppPalette.css(p.codeToken())));
      assertTrue(
          rendered.contains("::selection{background:" + AppPalette.css(p.selectionBackground())));
      assertFalse(rendered.contains("<title>"));
    }
  }
}
