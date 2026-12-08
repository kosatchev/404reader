package app.reader404.ui;

import app.reader404.reader.PageZoom;
import app.reader404.reader.ZoomSettings;

import static org.junit.Assert.*;

import android.view.*;
import android.webkit.WebView;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class TextZoomTest {
  public WebView view;
  public TextZoomController zoom;
  public org.robolectric.android.controller.ActivityController<android.app.Activity> activity;

  @Before
  public void setup() {
    var context = RuntimeEnvironment.getApplication();
    PageZoom.preferences(context).edit().clear().commit();
    activity = Robolectric.buildActivity(android.app.Activity.class).setup();
    view = new WebView(activity.get());
    activity.get().setContentView(view);
    zoom = new TextZoomController(view, true, () -> {});
  }

  @After
  public void close() {
    zoom.close();
    view.destroy();
    activity.pause().stop().destroy();
  }

  public void waitForAnimation() {
    org.robolectric.shadows.ShadowLooper.idleMainLooper(
        500, java.util.concurrent.TimeUnit.MILLISECONDS);
  }

  public void doubleTap() {
    long t = android.os.SystemClock.uptimeMillis() + 1000;
    int[] actions = {0, 1, 0, 1};
    for (int i = 0; i < 4; i++) {
      MotionEvent e = MotionEvent.obtain(t, t + i * 40, actions[i], 180, 320, 0);
      zoom.touch(e);
      e.recycle();
    }
    waitForAnimation();
  }

  @Test
  public void doubleTapChangesTypographyAndPersistsWithoutNativePageScale() {
    float pageScale = view.getScale();
    doubleTap();
    assertEquals(125, view.getSettings().getTextZoom());
    assertEquals(pageScale, view.getScale(), 0);
    assertFalse(view.getSettings().supportZoom());
    doubleTap();
    assertEquals(150, view.getSettings().getTextZoom());
    assertEquals(150, PageZoom.preferences(view.getContext()).getInt(ZoomSettings.TEXT_VALUE, 0));
  }

  @Test
  public void obsoleteZoomKeysAreNeitherReadNorWritten() {
    var prefs = PageZoom.preferences(view.getContext());
    prefs.edit().putInt("book_text_zoom", 175).putInt("chm_text_zoom", 200).commit();
    assertEquals(100, ZoomSettings.textValue(prefs));
    doubleTap();
    assertEquals(125, prefs.getInt(ZoomSettings.TEXT_VALUE, 0));
    assertEquals(175, prefs.getInt("book_text_zoom", 0));
    assertEquals(200, prefs.getInt("chm_text_zoom", 0));
  }

  @Test
  public void boundsAndClosingPreventLateJavascriptCallbackFromStartingAnimation() {

    zoom.animateTo(400);
    waitForAnimation();
    assertEquals(400, view.getSettings().getTextZoom());
    zoom.animateTo(75);
    zoom.close();
    waitForAnimation();
    assertEquals(400, view.getSettings().getTextZoom());
  }

  @Test
  public void systemDisabledAnimationsApplyTargetImmediately() throws Exception {
    var scale =
        android.animation.ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
    scale.setAccessible(true);
    try {
      scale.invoke(null, 0f);
      ZoomTransition t = new ZoomTransition();
      float[] value = {1};
      t.start(view.getContext(), 1, 2, n -> value[0] = n, () -> {});
      assertEquals(2, value[0], 0);
      assertFalse(t.running());
    } finally {
      scale.invoke(null, 1f);
    }
  }

  @Test
  public void codeDoubleTapDoesNotWrapOrChangeTypographyAndTextStillZooms() {
    zoom.codeAware = true;
    doubleTap();
    var callback = Shadows.shadowOf(view).getLastEvaluatedJavascriptCallback();
    String script = Shadows.shadowOf(view).getLastEvaluatedJavascript();
    assertTrue(script.contains("window.ReaderScroll||window.ReaderMd"));
    assertTrue(script.contains(".codeAt("));
    callback.onReceiveValue("true");
    waitForAnimation();
    assertEquals(100, view.getSettings().getTextZoom());
    doubleTap();
    Shadows.shadowOf(view).getLastEvaluatedJavascriptCallback().onReceiveValue("false");
    waitForAnimation();
    assertEquals(125, view.getSettings().getTextZoom());
  }


  @Test public void closingAnOutgoingReaderDoesNotOverwriteAnImportedZoom() {
    zoom.apply(125); // Unfinished local gesture, not yet persisted.
    zoom.prefs.edit().putInt(ZoomSettings.TEXT_VALUE, 175).apply();
    zoom.close(); zoom.close();
    assertEquals(175, ZoomSettings.textValue(zoom.prefs));
  }

  @Test public void closingAnUnchangedPreferenceStillSavesAnUnfinishedGesture() {
    zoom.apply(150);
    zoom.close();
    assertEquals(150, ZoomSettings.textValue(zoom.prefs));
  }

  @Test public void refreshingFromPreferencesRetiresAnOlderDelayedZoom() {
    zoom.animateTo(75);
    var delayed = Shadows.shadowOf(view).getLastEvaluatedJavascriptCallback();
    zoom.prefs.edit().putInt(ZoomSettings.TEXT_VALUE, 175).apply();
    zoom.refresh();
    delayed.onReceiveValue("null");
    waitForAnimation();
    assertEquals(175, view.getSettings().getTextZoom());
    assertEquals(175, ZoomSettings.textValue(zoom.prefs));
  }
}
