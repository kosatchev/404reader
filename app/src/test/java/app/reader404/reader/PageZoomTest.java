package app.reader404.reader;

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
  public void customScalesUseChecklistOrderAndSkipUnsupportedPixelModeForPdf() {
    p.edit().putString(PageZoom.CYCLE, "pixels,height,width3,fit").commit();
    var raster = metrics(800, 2400, true);
    assertEquals(PageZoom.Mode.FIT, PageZoom.distinct(p, raster).get(0));
    assertTrue(PageZoom.distinct(p, raster).contains(PageZoom.Mode.PIXELS));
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
  public void stripsAreOnlyPinchLayoutsAndNeverDoubleTapScales() {
    var m = metrics(800, 1200, true);
    assertEquals(.5f, m.factor(PageZoom.Mode.STRIP_50), .0001f);
    assertFalse(PageZoom.distinct(p, m, true).contains(PageZoom.Mode.STRIP_50));
    assertFalse(PageZoom.distinct(p, m, false).contains(PageZoom.Mode.STRIP_50));
    assertEquals(PageZoom.Mode.FIT, PageZoom.next(2f, p, m, true));
    assertEquals(PageZoom.Mode.WIDTH_2, PageZoom.next(1f, p, m, false));
  }

  @Test
  public void heldThumbnailProgressIsReversibleAndStopsAtHalfReveal() {
    assertEquals(0f, PageZoom.INSTANCE.thumbnailProgress(1f, 1f, 1f, false), 0);
    assertEquals(.4f, PageZoom.INSTANCE.thumbnailProgress(.6f, 1f, 1f, false), .0001f);
    assertEquals(.5f, PageZoom.INSTANCE.thumbnailProgress(.1f, 1f, 1f, false), 0);
    assertEquals(.05f, PageZoom.INSTANCE.thumbnailProgress(.95f, 1f, 1f, false), .0001f);
    assertEquals(0f, PageZoom.INSTANCE.thumbnailProgress(.5f, 1f, 1f, true), 0);
    assertEquals(.5f, PageZoom.INSTANCE.thumbnailProgress(.25f, 1f, .5f, true), 0);
    assertEquals(.05f, PageZoom.INSTANCE.pinchFloor(.2f, .1f, false), .0001f);
    assertEquals(.5f, PageZoom.INSTANCE.thumbnailProgress(.05f, .2f, .1f, false), .0001f);
  }

  @Test
  public void textZoomHasAnIndependentCycleAndFixedSafetyBounds() {
    p.edit()
        .putString(ZoomSettings.TEXT_CYCLE, "100,125,150,400")
        .commit();
    assertArrayEquals(new int[] {100, 125, 150, 400}, ZoomSettings.textSteps(p));
    assertEquals(125, ZoomSettings.nextText(100, p));
    assertEquals(100, ZoomSettings.nextText(400, p));
    assertEquals(400, ZoomSettings.clamp(500, p));
    assertEquals(3, PageZoom.configured(p).size());
  }
}
