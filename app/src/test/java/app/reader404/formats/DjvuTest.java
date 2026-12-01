package app.reader404.formats;

import app.reader404.DjvuDecodeService;
import app.reader404.reader.DocumentKind;

import static org.junit.Assert.*;

import android.graphics.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class DjvuTest {
  public final List<DjvuEngine> engines = new ArrayList<>();

  public static File fixture(String name) {
    return new File("../testdata/djvu/" + name);
  }

  public static class NativeResults implements DjvuEngine.Transport {
    public boolean closed;
    public int textRequests;

    public byte[] request(int op, File input, int... args) throws IOException {
      if (closed) throw new IOException("closed");
      if (op == 1) return Files.readAllBytes(fixture("decoded/info.json").toPath());
      if (op == 3) {
        textRequests++;
        return Files.readAllBytes(fixture("decoded/page" + args[0] + ".json").toPath());
      }
      if (op != 2) throw new IOException("operation");
      int page = args[0],
          w = page == 2 ? 768 : 512,
          h = page == 2 ? 512 : 768,
          tw = args[5],
          th = args[6];
      byte[] source = Files.readAllBytes(fixture("decoded/page" + page + ".rgba").toPath()),
          out = new byte[tw * th * 4];
      for (int y = 0; y < th; y++)
        for (int x = 0; x < tw; x++) {
          int sx = Math.min(w - 1, (args[3] + x) * w / args[1]),
              sy = Math.min(h - 1, (args[4] + y) * h / args[2]);
          System.arraycopy(source, (sy * w + sx) * 4, out, (y * tw + x) * 4, 4);
        }
      return out;
    }

    public void close() {
      closed = true;
    }
  }

  public DjvuEngine engine() throws Exception {
    return engine(new NativeResults());
  }

  public DjvuEngine engine(NativeResults transport) throws Exception {
    DjvuEngine engine = new DjvuEngine(transport, fixture("reader.djvu"));
    engines.add(engine);
    return engine;
  }

  @After
  public void close() {
    for (var e : engines) e.close();
  }

  @Test
  public void taggedArm64HandlesKeepTheirSignBitAndErrorCodesStayDistinct() {
    assertTrue(DjvuDecodeService.isNativeHandle(0xb400007400000010L));
    assertTrue(DjvuDecodeService.isNativeHandle(0x7400000010L));
    for (long error : new long[] {0, -1, -2, -3, -4})
      assertFalse(DjvuDecodeService.isNativeHandle(error));
  }

  @Test
  public void suffixesAndMimeRouteToFixedPageDocuments() {
    for (String name : new String[] {"book.djvu", "page.DJV"}) {
      assertTrue(DocumentKind.supported(name));
      assertTrue(DocumentKind.djvu(name, ""));
      assertFalse(DocumentKind.ebook(name, "text/plain"));
    }
    for (String mime :
        new String[] {
          "image/vnd.djvu", "image/x-djvu", "application/x-djvu", "image/vnd.djvu+multipage"
        }) {
      assertTrue(DocumentKind.supported("download", mime));
      assertTrue(DocumentKind.djvu("download", mime));
    }
    assertFalse(DocumentKind.djvu("page.pdf", "application/pdf"));
  }

  @Test
  public void bundledPageSizesIncludeInfoRotationAndNestedNcxEquivalent() throws Exception {
    DjvuEngine e = engine();
    assertEquals(
        Arrays.asList(
            new PdfEngine.PageSize(512, 768),
            new PdfEngine.PageSize(512, 768),
            new PdfEngine.PageSize(768, 512)),
        e.sizes());
    assertEquals(3, e.outline().size());
    assertEquals("Начало", e.outline().get(0).title());
    assertEquals(1, e.outline().get(1).depth());
    assertEquals(2, e.outline().get(2).page());
  }

  @Test
  public void nativeCyrillicTextSearchKeepsUtf16Offsets() throws Exception {
    DjvuEngine e = engine();
    assertTrue(e.text(0).contains("Москва ёжик 😀 DJVU707"));
    var found = e.search(0, "ЁЖИК", () -> false);
    assertEquals(1, found.size());
    assertEquals(e.text(0).indexOf("ёжик"), found.get(0).start());
    assertFalse(found.get(0).ocr());
    assertEquals(4, found.get(0).count());
  }

  @Test
  public void supplementaryUnicodeUsesTwoUtf16UnitsAndCorrectZone() throws Exception {
    DjvuEngine e = engine();
    var match = e.search(0, "😀", () -> false).get(0);
    assertEquals(2, match.count());
    assertEquals(e.text(0).indexOf("😀"), match.start());
    RectF box = e.bounds(match).get(0);
    assertEquals(.43945312f, box.left, .000001);
    assertEquals(.5078125f, box.right, .000001);
  }

  @Test
  public void rotatedTextBoundsMatchPixelOrientation() throws Exception {
    DjvuEngine e = engine();
    RectF original = e.bounds(e.search(0, "Москва", () -> false).get(0)).get(0),
        rotated = e.bounds(e.search(2, "Москва", () -> false).get(0)).get(0);
    assertEquals(original.top, rotated.left, .000001);
    assertEquals(1 - original.right, rotated.top, .000001);
    assertEquals(original.bottom, rotated.right, .000001);
    assertEquals(1 - original.left, rotated.bottom, .000001);
  }

  @Test
  public void selectionReturnsWordsAndExtendedUnicodeText() throws Exception {
    DjvuEngine e = engine();
    RectF box = e.bounds(e.search(0, "Москва", () -> false).get(0)).get(0);
    var first = e.select(0, box.centerX(), box.centerY(), null);
    assertEquals("Москва", first.text());
    RectF last = e.bounds(e.search(0, "DJVU707", () -> false).get(0)).get(0);
    var range = e.select(0, last.centerX(), last.centerY(), first.start());
    assertEquals("Москва ёжик 😀 DJVU707", range.text());
    assertEquals(4, range.bounds().size());
  }

  @Test
  public void crossingSelectionHandlesDoesNotSplitEmoji() throws Exception {
    DjvuEngine e = engine();
    int anchor = e.text(0).indexOf("😀") + 1;
    RectF later = e.bounds(e.search(0, "DJVU707", () -> false).get(0)).get(0);
    assertTrue(e.select(0, later.centerX(), later.centerY(), anchor).text().startsWith("😀"));
    RectF earlier = e.bounds(e.search(0, "Москва", () -> false).get(0)).get(0);
    assertTrue(e.select(0, earlier.centerX(), earlier.centerY(), anchor - 1).text().endsWith("😀"));
  }

  @Test
  public void pageWithoutTextHasEmptySearchAndNoSelection() throws Exception {
    DjvuEngine e = engine();
    assertEquals("", e.text(1));
    assertTrue(e.search(1, "DJVU707", () -> false).isEmpty());
    assertNull(e.select(1, .3f, .3f, null));
  }

  @Test
  public void nativeLinksResolvePagesAndPreserveHttpTargets() throws Exception {
    var links = engine().links(0);
    assertEquals(2, links.size());
    assertEquals(Integer.valueOf(1), links.get(0).page());
    assertEquals("https://example.org", links.get(1).uri());
    assertNull(links.get(1).page());
  }

  @Test
  public void rgbaConversionDoesNotSwapRedAndBlue() throws Exception {
    DjvuEngine e = engine();
    Bitmap tile = e.render(1, 512, 768, 50, 80, 1, 1);
    try {
      byte[] rgba = Files.readAllBytes(fixture("decoded/page1.rgba").toPath());
      int pos = (80 * 512 + 50) * 4;
      int color =
          0xff000000 | (rgba[pos] & 255) << 16 | (rgba[pos + 1] & 255) << 8 | (rgba[pos + 2] & 255);
      assertEquals(color, tile.getPixel(0, 0));
      assertTrue(Color.red(tile.getPixel(0, 0)) > 150);
      assertTrue(Color.blue(tile.getPixel(0, 0)) < 100);
    } finally {
      tile.recycle();
    }
  }

  @Test
  public void tilePixelsMatchTheSameRegionOfThePage() throws Exception {
    DjvuEngine e = engine();
    Bitmap full = e.render(1, 512, 768, 0, 0, 512, 768),
        tile = e.render(1, 512, 768, 200, 100, 64, 64);
    try {
      for (int y = 0; y < 64; y += 7)
        for (int x = 0; x < 64; x += 7)
          assertEquals(full.getPixel(200 + x, 100 + y), tile.getPixel(x, y));
    } finally {
      full.recycle();
      tile.recycle();
    }
  }

  @Test
  public void searchBoundsAndSelectionShareBoundedMetadataCache() throws Exception {
    NativeResults t = new NativeResults();
    DjvuEngine e = engine(t);
    e.links(0);
    e.text(0);
    var m = e.search(0, "Москва", () -> false).get(0);
    e.bounds(m);
    e.select(0, .1f, .1f, null);
    assertEquals(1, t.textRequests);
  }

  @Test
  public void cancelledSearchSkipsNativeMetadataRequest() throws Exception {
    NativeResults t = new NativeResults();
    DjvuEngine e = engine(t);
    assertTrue(e.search(0, "Москва", () -> true).isEmpty());
    assertEquals(0, t.textRequests);
  }

  @Test
  public void closingEngineIsIdempotentAndRejectsFurtherReads() throws Exception {
    NativeResults t = new NativeResults();
    DjvuEngine e = engine(t);
    e.close();
    e.close();
    assertTrue(t.closed);
    try {
      e.text(0);
      fail();
    } catch (IllegalStateException expected) {
      assertEquals("closed", expected.getMessage());
    }
  }

  @Test
  public void invalidMetadataClosesTransportBeforeReportingOpenFailure() throws Exception {
    NativeResults t =
        new NativeResults() {
          @Override
          public byte[] request(int op, File in, int... a) {
            return "{\"sizes\":[],\"outline\":[]}".getBytes(StandardCharsets.UTF_8);
          }
        };
    try {
      engine(t);
      fail();
    } catch (IOException expected) {
      assertEquals("djvu_limit", expected.getMessage());
    }
    assertTrue(t.closed);
  }

  @Test
  public void utf8OffsetsStayExactAcrossControlSeparators() throws Exception {
    var page =
        DjvuText.parse(
            "{\"text\":\"abc\\u001f😀\",\"zones\":[[0,3,0,0,.3,.1],[4,4,.4,0,.6,.1]],\"links\":[]}");
    assertEquals("abc\n😀", page.text().text);
    assertEquals(4, page.text().words.get(1).start());
    assertEquals(6, page.text().words.get(1).end());
  }

  @Test
  public void repeatedWordsUseAuthoritativeOffsets() throws Exception {
    var page =
        DjvuText.parse(
            "{\"text\":\"Москва"
                + " Москва\",\"zones\":[[0,12,0,0,.3,.1],[13,12,.4,0,.8,.1]],\"links\":[]}");
    assertEquals(2, page.text().words.size());
    assertEquals(7, page.text().words.get(1).start());
    assertEquals("Москва", page.text().select(0, .6f, .05f, null).text());
  }

  @Test
  public void invalidGeometryIsIgnoredWithoutLosingSearchableText() throws Exception {
    var page = DjvuText.parse("{\"text\":\"abc\",\"zones\":[[0,3,-1,0,2,1]],\"links\":[]}");
    assertTrue(page.text().words.isEmpty());
    assertEquals(1, page.text().search(0, "abc", () -> false).size());
  }
}
