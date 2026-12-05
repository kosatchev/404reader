package app.reader404.ui;

import app.reader404.AcceptanceRunner;
import app.reader404.R;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.WindowManager;

/** Uses only the isolated QA Activity's window and preferences. */
public final class ScreenControlsAcceptance {
  private static boolean held(AcceptanceRunner r) {
    return (r.a.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0;
  }

  public static void run(AcceptanceRunner r) throws Exception {
    ReaderScreen control = r.a.getScreenControls();
    ReaderScreen.Options original = control.getOptions();
    try {
      r.step("Screen settings are accessible in the application menu", () -> {
        r.ui(() -> { r.a.display.set(false); control.change(new ReaderScreen.Options(true, 40, false, 5)); });
        r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.application_menu)));
        r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.screen_controls)));
        r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.screen_system_brightness)));
        r.check(r.state(() -> !control.getOptions().getSystem()), "system brightness can be disabled");
        r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.screen_brightness_gesture)));
        r.check(r.state(() -> control.getOptions().getGesture()), "edge gesture checkbox works");
        r.dismissDialog();
        r.until(() -> r.state(() -> r.a.hasWindowFocus()));
      });
      r.step("Reader brightness gesture and screen policy stay local to the document", () -> {
        r.ui(() -> {
          control.change(new ReaderScreen.Options(false, 40, true, 0));
          r.check(Math.abs(r.a.getWindow().getAttributes().screenBrightness - .4f) < .001f, "manual reader brightness");
          r.check(!held(r), "system timeout releases the screen flag");
          r.a.keepReadingScreenOn(true);
          r.check(held(r), "video can hold the screen independently");
          r.a.keepReadingScreenOn(false);
          r.check(!held(r), "paused video releases its hold");
          long down = SystemClock.uptimeMillis();
          float x = r.a.getResources().getDisplayMetrics().density * 12;
          float y = r.a.root.getHeight() * .65f;
          for (int i = 0; i < 3; i++) {
            int action = i == 0 ? MotionEvent.ACTION_DOWN : i == 1 ? MotionEvent.ACTION_MOVE : MotionEvent.ACTION_UP;
            MotionEvent event = MotionEvent.obtain(down, down + i * 30, action, x,
                y - (i == 0 ? 0 : r.a.root.getHeight() * .15f), 0);
            try { r.a.dispatchTouchEvent(event); } finally { event.recycle(); }
          }
          r.check(control.getOptions().getPercent() > 40, "upward edge stroke increases brightness");
          r.check(!control.getOptions().getSystem(), "edge value is saved as reader brightness");
          control.change(new ReaderScreen.Options(false, 30, true, 5));
          r.check(held(r), "reading timer holds the foreground document");
          r.a.showScreen("history");
          r.check(!held(r) && r.a.getWindow().getAttributes().screenBrightness == -1f, "lists use system brightness and sleep");
          r.a.showScreen("home");
          r.check(held(r) && Math.abs(r.a.getWindow().getAttributes().screenBrightness - .3f) < .001f,
              "returning to the document restores reader settings");
          control.foreground(false);
          r.check(!held(r) && r.a.getWindow().getAttributes().screenBrightness == -1f, "background restores system policy");
          control.foreground(true);
        });
      });
    } finally { r.ui(() -> control.change(original)); }
  }
}
