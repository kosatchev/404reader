package app.reader404.formats;

import app.reader404.R;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class ChmTextCodecTest {
  @Test
  public void russianTextOverridesEnglishContainerLocale() throws Exception {
    String text = "<h1>Русская книга</h1><p>Москва, ёжик, начало. Поиск по главам.</p>";
    assertEquals(text, ChmTextCodec.decode(text.getBytes("windows-1251"), "windows-1252", ""));
  }

  @Test
  public void sitemapAttributeValuesAlsoDetectRussian() throws Exception {
    String text =
        "<object><param name='Name' value='Первая глава'><param name='Local'"
            + " value='глава.htm'></object>";
    assertEquals(text, ChmTextCodec.decode(text.getBytes("windows-1251"), "windows-1252", ""));
  }

  @Test
  public void declaredWindows1251WinsOverContainerLocale() throws Exception {
    String text =
        "<meta http-equiv='Content-Type' content='text/html; charset=windows-1251'><p>Код</p>";
    assertEquals(text, ChmTextCodec.decode(text.getBytes("windows-1251"), "windows-1252", ""));
  }

  @Test
  public void brokenUtf8DeclarationFallsBackToRussianBytes() throws Exception {
    String text = "<meta charset='UTF-8'><h1>Русская книга</h1><p>Вторая глава</p>";
    assertEquals(text, ChmTextCodec.decode(text.getBytes("windows-1251"), "windows-1252", ""));
  }

  @Test
  public void westernLanguagesAreNotReinterpretedAsRussian() throws Exception {
    for (String text :
        new String[] {
          "Français: été, Noël, résumé, déjà vu.",
          "Größe, Straße, schönes Wetter.",
          "Español: mañana, canción, acción.",
          "“Quoted text” — £20; €10."
        })
      assertEquals(text, ChmTextCodec.decode(text.getBytes("windows-1252"), "windows-1252", ""));
  }

  @Test
  public void utf8IsRecognizedDespiteRussianLocale() throws Exception {
    String text = "Русская книга и café 中文";
    assertEquals(
        text, ChmTextCodec.decode(text.getBytes(StandardCharsets.UTF_8), "windows-1251", ""));
  }

  @Test
  public void explicitOtherLanguageEncodingIsPreserved() throws Exception {
    String text = "<meta charset='windows-1253'><p>Ελληνική γλώσσα</p>";
    assertEquals(text, ChmTextCodec.decode(text.getBytes("windows-1253"), "windows-1252", ""));
  }

  @Test
  public void bomHasPriorityOverPageDeclarationAndUserOverride() throws Exception {
    String text = "<meta charset='windows-1251'>Привет";
    byte[] bytes = ("\uFEFF" + text).getBytes(StandardCharsets.UTF_8);
    assertEquals(text, ChmTextCodec.decode(bytes, "windows-1252", "windows-1251"));
    assertEquals(
        "Мир",
        ChmTextCodec.decode(
            "Мир".getBytes(StandardCharsets.UTF_16), "windows-1251", "windows-1252"));
  }

  @Test
  public void manualSelectionFixesWrongButDecodableDeclaration() throws Exception {
    String text = "<meta charset='windows-1252'><p>Москва</p>";
    assertEquals(
        text, ChmTextCodec.decode(text.getBytes("windows-1251"), "windows-1252", "windows-1251"));
  }

  @Test
  public void manualOtherRussianEncodingsWorkAndCanAlwaysBeChangedBack() throws Exception {
    for (String encoding : new String[] {"KOI8-R", "IBM866"}) {
      String text = "Справочник: поиск по главам";
      assertEquals(text, ChmTextCodec.decode(text.getBytes(encoding), "windows-1252", encoding));
    }
    assertFalse(ChmTextCodec.decode(new byte[] {(byte) 0xff}, "windows-1252", "UTF-8").isEmpty());
    assertEquals("", ChmTextCodec.option("unsupported-charset"));
  }
}
