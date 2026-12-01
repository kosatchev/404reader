package app.reader404.reader;

import app.reader404.PageZoom;
import app.reader404.ZoomSettings;
import app.reader404.storage.DocRef;

import static org.junit.Assert.*;

import android.content.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class PageZoomTest {
  public SharedPreferences p;

  @Before
  public void setup() {
    p = RuntimeEnvironment.getApplication().getSharedPreferences("zoom-tests", 0);
    p.edit().clear().commit();
  }

  public PageZoom.Metrics metrics(float w, float h, boolean raster) {
    return new PageZoom.Metrics(w, h, 400, 700, 3, 480, 300, raster);
  }

  @Test
  public void defaultCycleUsesWholePageWidthAndDoubleWidthForTallPages() {
    var m = metrics(800, 2400, true);
    assertEquals(700f * 800 / (400 * 2400), m.factor(PageZoom.Mode.FIT), .0001);
    assertEquals(
        List.of(PageZoom.Mode.FIT, PageZoom.Mode.WIDTH, PageZoom.Mode.WIDTH_2),
        PageZoom.distinct(p, m));
    assertEquals(PageZoom.Mode.WIDTH, PageZoom.next(m.factor(PageZoom.Mode.FIT), p, m));
    assertEquals(PageZoom.Mode.WIDTH_2, PageZoom.next(1, p, m));
    assertEquals(PageZoom.Mode.FIT, PageZoom.next(2, p, m));
  }

  @Test
  public void coincidingFitAndWidthAreVisitedOnlyOnce() {
    var m = metrics(1200, 600, true);
    assertEquals(List.of(PageZoom.Mode.FIT, PageZoom.Mode.WIDTH_2), PageZoom.distinct(p, m));
    assertEquals(PageZoom.Mode.WIDTH_2, PageZoom.next(1, p, m));
  }

  @Test
  public void customStepsRetainTheirOrderAndSkipUnsupportedPixelModeForPdf() {
    p.edit().putString(PageZoom.CYCLE, "pixels,height,width3,fit").commit();
    var raster = metrics(800, 2400, true);
    assertEquals(PageZoom.Mode.PIXELS, PageZoom.distinct(p, raster).get(0));
    assertFalse(PageZoom.distinct(p, metrics(612, 792, false)).contains(PageZoom.Mode.PIXELS));
  }

  @Test
  public void hundredPercentPixelsAndPhysicalDpiHaveDifferentDefinitions() {
    var image = metrics(1200, 2400, true);
    assertEquals(9, image.factor(PageZoom.Mode.SCREEN), .0001);
    assertEquals(3, image.factor(PageZoom.Mode.PIXELS), .0001);
    assertEquals(4.8, image.factor(PageZoom.Mode.DPI), .0001);
    var pdf = metrics(612, 792, false);
    assertEquals(6.12, pdf.factor(PageZoom.Mode.SCREEN), .0001);
    assertEquals(10.2, pdf.factor(PageZoom.Mode.DPI), .0001);
  }

  @Test
  public void unknownImageDpiUsesDocumentedFallback() {
    var unknown = new PageZoom.Metrics(1200, 2400, 400, 700, 3, 480, 0, true);
    assertEquals(9, unknown.factor(PageZoom.Mode.DPI), .0001);
  }

  @Test
  public void invalidSettingsAndGeometryStayFiniteAndNonempty() {
    p.edit().putString(PageZoom.CYCLE, "invalid,,nothing").commit();
    assertEquals(3, PageZoom.configured(p).size());
    for (var mode : PageZoom.Mode.values()) {
      float n = new PageZoom.Metrics(0, Float.NaN, 0, 0, Float.NaN, 0, 0, true).factor(mode);
      assertTrue(Float.isFinite(n) && n > 0);
    }
  }

  @Test
  public void savedSmallFitScaleIsNotAnImplicitThumbnailFlag() {
    DocRef r = new DocRef("file:///long.cbz");
    r.pdfZoom = .08f;
    r.pageZoomMode = "fit";
    r.pdfPage = 17;
    DocRef copy = r.copy();
    assertEquals("fit", copy.pageZoomMode);
    assertEquals(.08f, copy.pdfZoom, 0);
    assertEquals(17, copy.pdfPage);
  }

  @Test
  public void missingZoomModeDoesNotInferAPresetOrThumbnailsFromTheScale() throws Exception {
    var data = new org.json.JSONObject().put("uri", "file:///long.pdf").put("pdfZoom", .1);
    var ref = DocRef.fromJson(data);
    assertEquals("", ref.pageZoomMode);
    assertEquals(.1f, ref.pdfZoom, 0);
  }

  @Test
  public void textZoomHasItsOwnCycleAndLimits() {
    p.edit()
        .putString(ZoomSettings.TEXT_CYCLE, "100,125,150,400")
        .putInt(ZoomSettings.TEXT_MIN, 100)
        .putInt(ZoomSettings.TEXT_MAX, 200)
        .commit();
    assertArrayEquals(new int[] {100, 125, 150, 200}, ZoomSettings.textSteps(p));
    assertEquals(125, ZoomSettings.nextText(100, p));
    assertEquals(100, ZoomSettings.nextText(200, p));
    assertEquals(200, ZoomSettings.clamp(500, p));
    assertEquals(3, PageZoom.configured(p).size());
  }
}
