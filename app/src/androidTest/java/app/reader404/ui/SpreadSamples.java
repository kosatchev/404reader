package app.reader404.ui;

import app.reader404.AcceptanceRunner;
import android.graphics.*;
import android.graphics.pdf.PdfDocument;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.*;

/** Render independently authored sample scenes as searchable PDF with Android's own fonts. */
public final class SpreadSamples {
  public static void create(AcceptanceRunner r) throws Exception {
    File folder = new File(r.a.getFilesDir(), "spread-samples");
    JSONArray pages = new JSONArray(new String(java.nio.file.Files.readAllBytes(new File(folder, "scenes.json").toPath()), StandardCharsets.UTF_8));
    PdfDocument document = new PdfDocument();
    try {
      for (int i = 0; i < pages.length(); i++) {
        JSONObject scene = pages.getJSONObject(i);
        PdfDocument.Page page = document.startPage(new PdfDocument.PageInfo.Builder(scene.getInt("width"), scene.getInt("height"), i + 1).create());
        Canvas canvas = page.getCanvas(); canvas.drawColor(Color.WHITE);
        JSONArray objects = scene.getJSONArray("objects");
        for (int j = 0; j < objects.length(); j++) {
          JSONObject object = objects.getJSONObject(j);
          Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
          paint.setColor(Color.parseColor(object.optString("color", "#151515")));
          paint.setStrokeWidth((float) object.optDouble("stroke", 2));
          String type = object.getString("type");
          if (type.equals("text")) {
            paint.setTextSize((float) object.getDouble("size"));
            paint.setTypeface(Typeface.create("sans-serif", object.optBoolean("bold") ? Typeface.BOLD : Typeface.NORMAL));
            canvas.drawText(object.getString("text"), (float) object.getDouble("x"), (float) (object.getDouble("y") + object.getDouble("size")), paint);
          } else if (type.equals("rect")) {
            if (object.optBoolean("outline")) paint.setStyle(Paint.Style.STROKE);
            canvas.drawRect((float) object.getDouble("left"), (float) object.getDouble("top"), (float) object.getDouble("right"), (float) object.getDouble("bottom"), paint);
          } else if (type.equals("line")) {
            JSONArray points = object.getJSONArray("points");
            paint.setStyle(Paint.Style.STROKE);
            Path path = new Path();
            path.moveTo((float) points.getDouble(0), (float) points.getDouble(1));
            for (int k = 2; k < points.length(); k += 2) path.lineTo((float) points.getDouble(k), (float) points.getDouble(k + 1));
            canvas.drawPath(path, paint);
          }
        }
        document.finishPage(page);
      }
      try (OutputStream out = new FileOutputStream(new File(folder, "guide.pdf"))) { document.writeTo(out); }
    } finally { document.close(); }
    r.check(new File(folder, "guide.pdf").length() > 1000, "sample PDF written");
    app.reader404.formats.PdfEngine engine = new app.reader404.formats.PdfiumEngine(new File(folder, "guide.pdf"), null);
    JSONArray analyses = new JSONArray();
    try {
      r.check(engine.sizes().size() == 5 && engine.text(0).contains("Прямоугольник"), "searchable Cyrillic PDF with five source pages");
      for (int i = 0; i < engine.sizes().size(); i++) {
        int[] size = PdfReaderSession.rasterSize(engine.sizes().get(i), 640, 260000);
        Bitmap bitmap = engine.render(i, size[0], size[1], 0, 0, size[0], size[1]);
        try {
          int[] pixels = new int[size[0] * size[1]];
          bitmap.getPixels(pixels, 0, size[0], 0, 0, size[0], size[1]);
          app.reader404.reader.SpreadDetector.Result detection = app.reader404.reader.SpreadDetector.INSTANCE.detect(pixels, size[0], size[1]);
          JSONObject row = new JSONObject(); row.put("source", i + 1); row.put("cut", detection.getCut() == null ? JSONObject.NULL : detection.getCut());
          row.put("confidence", detection.getConfidence()); row.put("expectedSplit", i < 2); analyses.put(row);
        } finally { bitmap.recycle(); }
      }
    } finally { engine.close(); }
    try (Writer writer = new OutputStreamWriter(new FileOutputStream(new File(folder, "analysis.json")), StandardCharsets.UTF_8)) {
      writer.write(analyses.toString(2));
    }
  }
}
