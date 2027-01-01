package app.reader404.ui;

import static org.junit.Assert.*;

import android.net.Uri;
import android.os.Looper;
import android.webkit.ServiceWorkerController;
import app.reader404.MainActivity;
import app.reader404.library.PortableSettings;
import app.reader404.reader.ZoomSettings;
import java.io.File;
import java.nio.file.Files;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

/** Profile regressions. Exercises production profile application followed by the UI's applyTheme. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, qualifiers = "en", shadows = ReaderProfileTest.StableWorkers.class)
public class ReaderProfileTest {
  @Implements(ServiceWorkerController.class)
  public static class StableWorkers {
    private static ServiceWorkerController instance;
    @Implementation protected static ServiceWorkerController getInstance() {
      // Android supplies a singleton; retain the project's existing mock instead of recreating it.
      if (instance == null) instance = ActivityTest.Workers.getInstance();
      return instance;
    }
  }

  @Rule public final ReaderUiRule readerUi = new ReaderUiRule();
  private org.robolectric.android.controller.ActivityController<MainActivity> controller;
  private MainActivity app;
  @Before public void start() {
    StableWorkers.instance = null;
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    app = controller.get();
  }
  @After public void stop() { controller.pause().stop().destroy(); }
  private void await(BooleanSupplier condition) throws Exception {
    long until = System.currentTimeMillis() + 10000;
    while (System.currentTimeMillis() < until) {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      if (condition.getAsBoolean()) return;
      Thread.sleep(5);
    }
    fail("Profile application did not settle");
  }
  private void html() throws Exception {
    app.prefs.edit().putInt(ZoomSettings.TEXT_VALUE, 100).apply();
    File file = new File(app.getFilesDir(), "reading.html");
    Files.writeString(file.toPath(), "<!doctype html><meta charset='utf-8'><p>Local reading profile</p>");
    app.openUri(Uri.fromFile(file), "text/html");
    await(() -> app.page != null && app.readerSession instanceof WebReaderSession);
    finishPage();
    assertEquals(100, app.page.getSettings().getTextZoom());
  }
  private void finishPage() {
    app.page.getWebViewClient().onPageFinished(app.page, app.page.getUrl());
    assertTrue(app.ready);
  }
  private JSONObject zoomProfile() throws Exception {
    return new JSONObject().put("zoom", new JSONObject().put(ZoomSettings.TEXT_VALUE, 175));
  }

  @Test public void applyingAProfileMustKeepTheNewZoomWhenTheOldTextReaderIsClosed() throws Exception {
    html();
    var before = app.page;
    // Same production sequence as PortableFolderUi: apply profile, then recreate themed UI.
    PortableSettings.INSTANCE.apply(app.prefs, zoomProfile());
    assertEquals(175, ZoomSettings.textValue(app.prefs));
    app.applyTheme();
    await(() -> app.page != null && app.page != before);
    finishPage();
    assertEquals("Closing the old view must not overwrite the imported preference", 175, ZoomSettings.textValue(app.prefs));
    assertEquals(175, app.page.getSettings().getTextZoom());
  }

  @Test public void applyingAProfileWithoutAnOpenTextViewKeepsItsZoom() throws Exception {
    PortableSettings.INSTANCE.apply(app.prefs, zoomProfile());
    app.applyTheme();
    assertEquals(175, ZoomSettings.textValue(app.prefs));
  }

  @Test public void ordinaryTextSizeSettingsAreStillAppliedAndSurviveThemeRebuild() throws Exception {
    html();
    app.openAux("settings");
    ViewerSettingsUi.INSTANCE.textSize(app, ((WebReaderSession) app.readerSession).textZoom);
    readerUi.choose("75%");
    assertEquals(75, ZoomSettings.textValue(app.prefs));
    assertEquals(75, app.page.getSettings().getTextZoom());
    app.applyTheme(); finishPage();
    assertEquals(75, ZoomSettings.textValue(app.prefs));
    assertEquals(75, app.page.getSettings().getTextZoom());
  }

  @Test public void applyingANetworkProfileMustUpdateServiceWorkerLoadsAsWellAsTheVisibleView() throws Exception {
    html();
    var worker = ServiceWorkerController.getInstance().getServiceWorkerWebSettings();
    assertTrue(worker.getBlockNetworkLoads());
    PortableSettings.INSTANCE.apply(app.prefs,
        new JSONObject().put("formats", new JSONObject().put("network", true)));
    app.applyTheme(); finishPage();
    assertTrue(app.prefs.getBoolean("network", false));
    assertFalse(app.page.getSettings().getBlockNetworkLoads());
    assertFalse("The imported policy must also reach the existing ServiceWorkerController", worker.getBlockNetworkLoads());
  }

  @Test public void aFolderCannotGrantOrRevokeLocalNetworkAccess() throws Exception {
    JSONObject formats = new JSONObject().put("local_network", true).put("network", true);
    PortableSettings.INSTANCE.apply(app.prefs, new JSONObject().put("formats", formats));
    assertFalse(app.prefs.getBoolean("local_network", false));
    assertTrue(app.prefs.getBoolean("network", false));
    app.setBooleanPreference("network", false, true);
    app.setBooleanPreference("local_network", true, true);
    assertFalse(ServiceWorkerController.getInstance().getServiceWorkerWebSettings().getBlockNetworkLoads());
    assertFalse(PortableSettings.INSTANCE.profile(app.prefs).getJSONObject("formats").has("local_network"));
    PortableSettings.INSTANCE.apply(app.prefs, new JSONObject().put("formats", formats.put("local_network", false)));
    assertTrue(app.prefs.getBoolean("local_network", false));
  }

  @Test public void ordinaryNetworkSettingsUpdateServiceWorkers() throws Exception {
    assertTrue(ServiceWorkerController.getInstance().getServiceWorkerWebSettings().getBlockNetworkLoads());
    app.setBooleanPreference("network", true, true);
    assertFalse(ServiceWorkerController.getInstance().getServiceWorkerWebSettings().getBlockNetworkLoads());
    app.setBooleanPreference("network", false, true);
    assertTrue(ServiceWorkerController.getInstance().getServiceWorkerWebSettings().getBlockNetworkLoads());
  }

  @Test public void importingANetworkDisabledProfileBlocksTheExistingWorker() throws Exception {
    html();
    app.setBooleanPreference("network", true, true);
    var worker = ServiceWorkerController.getInstance().getServiceWorkerWebSettings();
    assertFalse(worker.getBlockNetworkLoads());
    PortableSettings.INSTANCE.apply(app.prefs,
        new JSONObject().put("formats", new JSONObject().put("network", false)));
    app.applyTheme(); finishPage();
    assertTrue(app.page.getSettings().getBlockNetworkLoads());
    assertTrue(worker.getBlockNetworkLoads());
  }
}
