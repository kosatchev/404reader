package app.reader404.ui;

import app.reader404.MainActivity;
import app.reader404.storage.DocRef;
import android.webkit.WebView;
import android.widget.FrameLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=29, shadows=ActivityTest.Workers.class)
public class WindowTimersTest {
  @Rule public final ReaderUiRule readerUi = new ReaderUiRule();
  static boolean globalClockPaused;
  static int pauses, resumes;
  // Model only the documented process-wide effect. The Activity/session/power calls are real.
  private static class Browser extends WebView {
    boolean pausedAtDestroy;
    boolean attachedAtDestroy;
    Browser(MainActivity app) { super(app); }
    @Override public void pauseTimers() { pauses++; globalClockPaused = true; }
    @Override public void resumeTimers() { resumes++; globalClockPaused = false; }
    @Override public void destroy() {
      pausedAtDestroy = globalClockPaused;
      attachedAtDestroy = getParent() != null;
      super.destroy();
    }
  }
  private Browser attach(MainActivity app, String name) {
    Browser browser = new Browser(app);
    app.current = new DocRef("file:///"+name+".html");
    app.page = browser;
    app.readerSession = new WebReaderSession(browser);
    app.ready = true;
    app.syncWebActivity();
    return browser;
  }
  @Test public void replacingAReaderDetachesItsPageBeforeDestroy() {
    var window = Robolectric.buildActivity(MainActivity.class).setup();
    try {
      MainActivity app = window.get();
      Browser browser = attach(app, "outgoing");
      FrameLayout holder = new FrameLayout(app);
      holder.addView(browser);
      app.closeReader();
      assertFalse(browser.attachedAtDestroy);
      assertNull(browser.getParent());
    } finally {
      window.pause().stop().destroy();
    }
  }
  @Test public void closingTheLastHiddenPageReleasesTheClockBeforeDestroy() {
    var window = Robolectric.buildActivity(MainActivity.class).setup();
    try {
      MainActivity app = window.get();
      Browser browser = attach(app, "last-page");
      app.showScreen("history");
      assertTrue(globalClockPaused);
      int before = resumes;
      app.closeReader();
      assertNull(app.page);
      assertFalse(browser.pausedAtDestroy);
      assertFalse(globalClockPaused);
      app.syncWebActivity();
      assertEquals(before + 1, resumes);
    } finally {
      window.pause().stop().destroy();
    }
  }
  @Test public void hidingOneReaderWindowMustNotPauseAnotherResumedReaderWindow() {
    var first = Robolectric.buildActivity(MainActivity.class).setup();
    var second = Robolectric.buildActivity(MainActivity.class).setup();
    try {
      globalClockPaused=false; pauses=0; resumes=0;
      attach(first.get(),"first-window");
      attach(second.get(),"second-window");
      assertFalse(globalClockPaused);
      first.get().showScreen("settings");
      assertTrue(second.get().resumed);
      assertEquals("home",second.get().screen);
      System.out.println("WINDOW_TIMERS_AUDIT={\"globalClockPaused\":"+globalClockPaused+",\"pauses\":"+pauses+",\"resumes\":"+resumes+",\"secondReaderResumed\":true}");
      assertFalse("A hidden reader window must not pause the process clock needed by another visible reader",globalClockPaused);
    } finally {
      first.pause().stop().destroy();
      second.pause().stop().destroy();
    }
  }
}
