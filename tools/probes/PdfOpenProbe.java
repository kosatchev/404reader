package app.reader404;

import app.reader404.formats.PdfEngine;
import app.reader404.formats.PdfiumEngine;

import java.io.File;

public final class PdfOpenProbe {
  public static void main(String[] args) {
    try {
      System.out.println("Android API " + android.os.Build.VERSION.SDK_INT);
      System.load(args[0] + "/libpdfium.so");
      System.load(args[0] + "/libpdfiumandroid.so");
      System.out.println("Native libraries loaded");
      try (PdfEngine pdf = new PdfiumEngine(new File(args[1]), null)) {
        if (pdf.sizes().size() != 4) throw new AssertionError("Expected four pages");
        System.out.println("Pages " + pdf.sizes().size());
        if (!pdf.text(0).contains("ёжик")) throw new AssertionError("Cyrillic PDF text");
        System.out.println("Text " + pdf.text(0));
        if (pdf.search(0, "needle", () -> false).size() != 1)
          throw new AssertionError("PDF search");
        System.out.println("Search " + pdf.search(0, "needle", () -> false).size());
        var bitmap = pdf.render(0, 420, 600, 0, 0, 420, 600);
        System.out.println("Rendered " + bitmap.getWidth() + "x" + bitmap.getHeight());
        bitmap.recycle();
      }
      System.out.println("PDF OPEN PASSED");
    } catch (Throwable e) {
      e.printStackTrace(System.out);
      System.exit(1);
    }
  }
}
