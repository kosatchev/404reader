package app.reader404;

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
  WebView view;
  TextZoomController zoom;
  org.robolectric.android.controller.ActivityController<android.app.Activity> activity;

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

  void waitForAnimation() {
    org.robolectric.shadows.ShadowLooper.idleMainLooper(
        500, java.util.concurrent.TimeUnit.MILLISECONDS);
  }

  void doubleTap() {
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
  public void boundsAndClosingPreventLateJavascriptCallbackFromStartingAnimation() {
    PageZoom.preferences(view.getContext()).edit().putInt(ZoomSettings.TEXT_MAX, 150).commit();
    zoom.animateTo(400);
    waitForAnimation();
    assertEquals(150, view.getSettings().getTextZoom());
    zoom.animateTo(75);
    zoom.close();
    waitForAnimation();
    assertEquals(150, view.getSettings().getTextZoom());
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
}
