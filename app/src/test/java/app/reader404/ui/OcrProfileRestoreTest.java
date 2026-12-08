package app.reader404.ui;

import static org.junit.Assert.*;

import android.net.Uri;
import android.os.Looper;
import app.reader404.MainActivity;
import app.reader404.R;
import app.reader404.formats.OcrProfile;
import app.reader404.formats.OcrTest;
import app.reader404.library.PortableSettings;
import java.io.*;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

/** Retained OCR engine follows preferences after UI recreation and ordinary settings changes. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, qualifiers = "en", shadows = ActivityTest.Workers.class)
public class OcrProfileRestoreTest {
  @Rule public final ReaderUiRule readerUi = new ReaderUiRule();
  private org.robolectric.android.controller.ActivityController<MainActivity> controller;
  private MainActivity app;
  private final ArrayList<OcrTest.Harness> engines = new ArrayList<>();

  @Before public void start() {
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    app = controller.get();
  }
  @After public void stop() throws Exception {
    app.closeReader();
    app.getLibraryState().clearReading();
    controller.pause().stop().destroy();
    for (var engine : engines) {
      await(() -> engine.nativePdf.closed);
      engine.engine.awaitClosed();
    }
  }
  private void await(BooleanSupplier done) throws Exception {
    long until = System.currentTimeMillis() + 12000;
    while (System.currentTimeMillis() < until) {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      if (done.getAsBoolean()) return;
      Thread.sleep(5);
    }
    fail("OCR profile restoration did not settle");
  }
  private OcrTest.Harness openOcr() throws Exception {
    var fixture = new OcrTest(); fixture.context = app;
    var harness = fixture.new Harness("profile-model-audit"); engines.add(harness);
    harness.run(0, 0, false);
    harness.engine.profile(OcrProfile.BEST); harness.run(0, 0, false); harness.engine.profile(OcrProfile.FAST);
    app.pdfFactory = (file, password) -> harness.engine;
    File file = new File(app.getFilesDir(), "ocr.pdf"); Files.writeString(file.toPath(), "%PDF-1.7 fixture");
    app.openUri(Uri.fromFile(file), "application/pdf");
    await(() -> app.ready && app.readerSession instanceof PdfReaderSession);
    assertEquals(OcrProfile.FAST, harness.engine.profile());
    assertTrue(harness.engine.text(0).contains("FAST"));
    return harness;
  }

  @Test public void importingBestOcrProfileMustSwitchTheRetainedPdfEngineAndTextLayer() throws Exception {
    var harness = openOcr();
    var previous = app.readerSession;
    PortableSettings.INSTANCE.apply(app.prefs, new JSONObject().put("formats", new JSONObject().put("ocr_profile", "best")));
    app.applyTheme();
    await(() -> app.ready && app.readerSession instanceof PdfReaderSession && app.readerSession != previous);
    assertEquals(OcrProfile.BEST, OcrProfile.selected(app.prefs));
    System.out.println("IMPORTED_OCR_PROFILE prefs=" + OcrProfile.selected(app.prefs) + " engine=" + harness.engine.profile()
        + " layer=" + harness.engine.text(0));
    assertEquals("An imported OCR profile must reach the retained engine", OcrProfile.BEST, harness.engine.profile());
    assertTrue(harness.engine.text(0).contains("BEST"));
  }

  @Test public void choosingBestThroughNormalSettingsSwitchesTheRetainedEngine() throws Exception {
    var harness = openOcr();
    app.openAux("settings"); app.ocrQualityDialog();
    readerUi.choose(app.getString(R.string.ocr_best));
    assertEquals(OcrProfile.BEST, OcrProfile.selected(app.prefs));
    assertEquals(OcrProfile.BEST, harness.engine.profile());
    assertTrue(harness.engine.text(0).contains("BEST"));
  }
}
