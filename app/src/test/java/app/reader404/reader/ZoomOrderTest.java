package app.reader404.reader;

import app.reader404.PageZoom;
import app.reader404.R;
import app.reader404.ZoomSettings;

import static org.junit.Assert.*;

import android.app.*;
import android.content.*;
import android.view.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class ZoomOrderTest {
  public org.robolectric.android.controller.ActivityController<Activity> controller;
  public Activity activity;
  public SharedPreferences prefs;
  public AlertDialog dialog;

  @Before
  public void start() {
    controller = Robolectric.buildActivity(Activity.class).setup();
    activity = controller.get();
    prefs = PageZoom.preferences(activity);
    prefs.edit().clear().commit();
  }

  @After
  public void stop() {
    if (dialog != null) dialog.dismiss();
    controller.pause().stop().destroy();
  }

  public void open() {
    ZoomSettings.pages(activity);
    dialog = ShadowAlertDialog.getLatestAlertDialog();
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
  }

  public View tagged(String tag) {
    return dialog.findViewById(android.R.id.content).getRootView().findViewWithTag(tag);
  }

  @Test
  public void reorderingIsSavedInExactCycleOrder() {
    prefs.edit().putString(PageZoom.CYCLE, "width2,fit,width").commit();
    open();
    tagged("up:width").performClick();
    tagged("down:width2").performClick();
    assertEquals("width2,fit,width", prefs.getString(PageZoom.CYCLE, ""));
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    assertEquals(
        java.util.List.of(PageZoom.Mode.WIDTH, PageZoom.Mode.WIDTH_2, PageZoom.Mode.FIT),
        PageZoom.configured(prefs));
    var metrics = new PageZoom.Metrics(800, 2400, 400, 700, 3, 480, 300, true);
    assertEquals(PageZoom.Mode.WIDTH_2, PageZoom.next(1, prefs, metrics));
  }

  @Test
  public void cancelAlsoCancelsDefaultsAndRemoval() {
    prefs.edit().putString(PageZoom.CYCLE, "height,width3,fit").commit();
    open();
    tagged("remove:height").performClick();
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
    assertTrue(dialog.isShowing());
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
    assertEquals("height,width3,fit", prefs.getString(PageZoom.CYCLE, ""));
  }

  @Test
  public void lastStepIsKeptAndAdditionalStepsAreUnique() {
    prefs.edit().putString(PageZoom.CYCLE, "fit").commit();
    open();
    assertFalse(tagged("remove:fit").isEnabled());
    tagged("zoom-add").performClick();
    AlertDialog picker = ShadowAlertDialog.getLatestAlertDialog();
    assertEquals(PageZoom.Mode.values().length - 1, picker.getListView().getCount());
    picker.getListView().performItemClick(null, 0, 0);
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    assertEquals(
        java.util.List.of(PageZoom.Mode.FIT, PageZoom.Mode.WIDTH), PageZoom.configured(prefs));
  }
}
