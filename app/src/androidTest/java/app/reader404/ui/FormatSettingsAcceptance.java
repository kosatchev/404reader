package app.reader404.ui;

import app.reader404.AcceptanceRunner;
import app.reader404.R;
import app.reader404.formats.PdfReadMode;
import android.net.Uri;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import java.util.concurrent.atomic.AtomicReference;

/** Shared quick/settings controls on the real Compose UI and Android WebView. */
public final class FormatSettingsAcceptance {
  private static void choose(AcceptanceRunner r, String label) throws Exception {
    r.until(() -> r.accessibleBounds(label) != null);
    r.waitForIdleSync();
    var bounds = r.accessibleBounds(label);
    r.check(bounds != null && !bounds.isEmpty(), "visible option: " + label);
    long time = SystemClock.uptimeMillis();
    for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
      var event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, bounds.centerX(), bounds.centerY(), 0);
      event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
      try { r.sendPointerSync(event); } finally { event.recycle(); }
    }
  }

  private static void formats(AcceptanceRunner r) throws Exception {
    r.ui(() -> r.a.openAux("settings"));
    r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.format_settings)));
    r.check(r.state(() -> r.a.getFormatSettings()), "format screen opened");
    r.check(r.accessibleBounds(r.a.s(R.string.application_menu)) == null, "settings have no overflow menu");
  }

  public static void run(AcceptanceRunner r) throws Exception {
    r.step("Format settings use a nested screen and both back actions return one level", () -> {
      formats(r);
      String help = r.a.getString(R.string.setting_help, r.a.s(R.string.zoom_text_settings));
      r.until(() -> r.clickAccessibleDescriptionOrScroll(help));
      r.until(() -> r.accessibleBounds(r.a.s(R.string.setting_help_text_steps)) != null);
      r.until(() -> r.clickAccessibleDescription(r.a.getString(android.R.string.ok)));
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.back)));
      r.check(r.state(() -> r.a.screen.equals("settings") && !r.a.getFormatSettings()), "toolbar returns to root settings");
      r.check(r.accessibleBounds(r.a.s(R.string.application_menu)) == null, "root has no overflow menu");
      var appTheme = r.accessibleBounds(r.a.s(R.string.theme));
      var pageTheme = r.accessibleBounds(r.a.s(R.string.reading_theme));
      var format = r.accessibleBounds(r.a.s(R.string.format_settings));
      r.check(appTheme != null && pageTheme != null && format != null
          && appTheme.top < pageTheme.top && pageTheme.top < format.top, "both themes precede format settings");
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.format_settings)));
      r.ui(() -> r.a.getOnBackPressedDispatcher().onBackPressed());
      r.check(r.state(() -> !r.a.getFormatSettings() && r.a.screen.equals("settings")), "Android Back returns to root");
      r.ui(() -> r.a.leaveAux());
    });
    r.step("PDF quick settings and central controls share mode, margins and page position", () -> {
      var fixture = r.pdfFixture("reader.pdf");
      AtomicReference<ReaderSession> previous = new AtomicReference<>();
      r.ui(() -> { previous.set(r.a.readerSession); r.a.openUri(Uri.fromFile(fixture), "application/pdf"); });
      r.until(() -> r.state(() -> r.a.ready && r.a.readerSession != previous.get() && r.a.readerSession instanceof PdfReaderSession));
      PdfReaderSession pdf = (PdfReaderSession) r.a.readerSession;
      r.ui(() -> { pdf.go(1); ViewerSettingsUi.INSTANCE.setPageMode(r.a, false, PdfReadMode.PAGED); });
      boolean crop = r.state(() -> pdf.canvas.cropEnabled);
      formats(r);
      r.until(() -> r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.pdf_crop_margins)));
      r.check(r.state(() -> pdf.canvas.cropEnabled != crop), "central crop updates the existing renderer");
      r.ui(() -> FormatSettingsUi.INSTANCE.scale(r.a, false));
      choose(r, r.a.s(R.string.pdf_fit));
      r.ui(() -> { r.a.leaveAux(); r.a.leaveAux(); });
      r.until(() -> r.state(() -> r.a.screen.equals("home") && r.a.ready));
      r.ui(() -> {
        r.check(r.a.readerSession == pdf && pdf.canvas.currentPage() == 1, "PDF owner and page preserved");
        r.check(Boolean.TRUE.equals(ReaderToolEntry.find(pdf.tools(), 21).getChecked()), "quick menu shows paged mode");
        r.check(Boolean.valueOf(!crop).equals(ReaderToolEntry.find(pdf.tools(), 13).getChecked()), "quick menu shows central crop");
      });
    });
    r.step("Fullscreen is in the application menu and screen controls are shared with Settings", () -> {
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.application_menu)));
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.fullscreen)));
      r.check(r.state(() -> r.a.display.active()), "menu enables fullscreen");
      r.ui(() -> r.a.getOnBackPressedDispatcher().onBackPressed());
      r.check(r.state(() -> !r.a.display.active()), "Back exits fullscreen");
      r.ui(() -> r.a.openAux("settings"));
      r.until(() -> r.accessibleBounds(r.a.s(R.string.screen_controls)) != null);
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.screen_controls)));
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.screen_system_brightness)));
      boolean system = r.state(() -> r.a.getScreenControls().getOptions().getSystem());
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.close)));
      r.ui(() -> r.a.leaveAux());
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.application_menu)));
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.screen_controls)));
      r.check(r.state(() -> r.a.getScreenControls().getOptions().getSystem()) == system, "same screen options in both locations");
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.close)));
    });
    r.step("CHM layout can be changed from settings and restores the same chapter", () -> {
      r.chmOpen("manual-cp1251-english.chm");
      BookReaderSession book = (BookReaderSession) r.a.readerSession;
      String path = r.a.current.chmPath;
      formats(r);
      r.until(() -> r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.chm_layout)));
      choose(r, r.a.s(R.string.chm_layout_original));
      r.check(r.state(() -> ChmLayoutUi.mode(r.a, book.book).equals("original") && r.a.settingsReload), "layout stored for this CHM");
      r.ui(() -> { r.a.leaveAux(); r.a.leaveAux(); });
      r.until(() -> r.state(() -> r.a.ready && r.a.readerSession != book && r.a.readerSession instanceof BookReaderSession));
      r.check(r.state(() -> r.a.current.chmPath.equals(path)), "chapter preserved after layout reload");
    });
    r.step("Text encoding selected in central settings is applied to the current CHM", () -> {
      BookReaderSession book = (BookReaderSession) r.a.readerSession;
      formats(r);
      r.until(() -> r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.chm_encoding)));
      choose(r, "Windows-1251");
      r.check(r.state(() -> r.a.prefs.getString(ViewerSettingsUi.INSTANCE.encodingKey(book), "").equals("windows-1251")), "encoding stored for this document");
      r.ui(() -> { r.a.leaveAux(); r.a.leaveAux(); });
      r.until(() -> r.state(() -> r.a.ready && r.a.readerSession != book && r.a.readerSession instanceof BookReaderSession));
      r.check(r.state(() -> ((BookReaderSession) r.a.readerSession).book.forcedEncoding.equals("windows-1251")), "new encoding applied");
    });
  }
}
