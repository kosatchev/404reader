package app.reader404.ui;

import app.reader404.reader.PageThemeScope;

import app.reader404.AcceptanceRunner;
import app.reader404.R;
import app.reader404.reader.DocumentKind;
import app.reader404.reader.PageColors;
import app.reader404.reader.ReadingTheme;
import android.graphics.*;
import android.net.Uri;
import java.io.*;

/** Real Android colour filters and document sessions, using only the isolated QA package. */
public final class PageColorsAcceptance {
  public static void run(AcceptanceRunner r) throws Exception {
    r.step("Page themes map black, white and alpha on Android", () -> {
      Bitmap source = Bitmap.createBitmap(3, 1, Bitmap.Config.ARGB_8888);
      source.setPixel(0, 0, Color.BLACK);
      source.setPixel(1, 0, Color.WHITE);
      source.setPixel(2, 0, Color.TRANSPARENT);
      try {
        for (var theme : ReadingTheme.values()) {
          var palette = theme.palette(r.a.palette);
          var colors = new PageColors(palette);
          Bitmap output = Bitmap.createBitmap(3, 1, Bitmap.Config.ARGB_8888);
          try {
            Paint paint = new Paint();
            paint.setColorFilter(colors.getFilter());
            new Canvas(output).drawBitmap(source, 0, 0, paint);
            r.check(output.getPixel(0, 0) == palette.foreground(), "ink: " + theme.id);
            r.check(output.getPixel(1, 0) == palette.background(), "paper: " + theme.id);
            r.check(Color.alpha(output.getPixel(2, 0)) == 0, "alpha: " + theme.id);
            r.check(source.getPixel(0, 0) == Color.BLACK && source.getPixel(1, 0) == Color.WHITE,
                "source pixels unchanged");
          } finally { output.recycle(); }
        }
      } finally { source.recycle(); }
    });
    for (String asset : new String[]{"pdf/reader.pdf", "djvu/reader.djvu", "comics/reader.cbz"}) {
      r.step("Page theme controls and reopening: " + asset, () -> {
        File file = new File(r.a.getFilesDir(), "page-colors-" + new File(asset).getName());
        try (InputStream in = r.getTargetContext().getAssets().open(asset);
            OutputStream out = new FileOutputStream(file)) {
          byte[] buffer = new byte[32768];
          int length;
          while ((length = in.read(buffer)) != -1) out.write(buffer, 0, length);
        }
        byte[] original = java.nio.file.Files.readAllBytes(file.toPath());
        r.ui(() -> r.a.openUri(Uri.fromFile(file), DocumentKind.mime(file.getName())));
        r.until(() -> r.state(() -> r.a.ready && (r.a.readerSession instanceof PdfReaderSession
            || r.a.readerSession instanceof ImageReaderSession)));
        var session = r.a.readerSession;
        int chrome = r.a.bg;
        r.ui(() -> {
          if (session instanceof PdfReaderSession pdf) pdf.themePages(PageThemeScope.OFF);
          else ((ImageReaderSession) session).themePages(PageThemeScope.OFF);
          if (session instanceof PdfReaderSession pdf) pdf.themePages(PageThemeScope.ALL);
          else ((ImageReaderSession) session).themePages(PageThemeScope.ALL);
          r.check(ReaderToolEntry.find(r.a.documentTools(), R.string.page_colors) == null, "one shared theme setting");
          for (var theme : ReadingTheme.values()) {
            r.a.prefs.edit().putString(ReadingTheme.KEY, theme.id).apply();
            ReadingThemeUi.refresh(r.a);
            PageColors colors = session instanceof PdfReaderSession pdf ? pdf.canvas.pageColors
                : ((ImageReaderSession) session).canvas.pageColors;
            r.check(colors != null && colors.getBackground() == ReadingThemeUi.palette(r.a).background(),
                "current page palette: " + theme.id);
            r.check(r.a.readerSession == session && r.a.bg == chrome, "session and chrome preserved");
          }
          r.a.open(r.a.current.copy(), false, false, false);
        });
        r.until(() -> r.state(() -> r.a.ready && r.a.readerSession != session));
        r.ui(() -> {
          var reopened = r.a.readerSession;
          PageColors colors = reopened instanceof PdfReaderSession pdf ? pdf.canvas.pageColors
              : ((ImageReaderSession) reopened).canvas.pageColors;
          r.check(colors != null, "saved checkbox restored");
          r.check(colors.getScope() == PageThemeScope.ALL, "saved scope restored");
          if (reopened instanceof PdfReaderSession pdf) pdf.themePages(PageThemeScope.OFF);
          else ((ImageReaderSession) reopened).themePages(PageThemeScope.OFF);
        });
        r.check(java.util.Arrays.equals(original, java.nio.file.Files.readAllBytes(file.toPath())),
            "document bytes unchanged");
      });
    }
  }
}
