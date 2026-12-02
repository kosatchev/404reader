package app.reader404;

import app.reader404.formats.PdfEngine;
import app.reader404.formats.PdfMargins;
import app.reader404.formats.PdfReadMode;
import app.reader404.formats.PdfiumEngine;
import app.reader404.reader.AppPalette;
import app.reader404.storage.DocRef;
import app.reader404.ui.PdfCanvas;
import app.reader404.ui.PdfReaderSession;

import android.content.Context;
import android.content.res.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import java.io.*;
import java.util.*;

/**
 * Headless Android view probe: real PDFium, Canvas pixels and ScaleGestureDetector, no Activity.
 */
public final class PdfViewportProbe {
  static PdfCanvas view;
  static File output;
  static long lastGesture;

  static final class Renderer implements PdfCanvas.Host {
    final PdfEngine engine;
    final List<Runnable> jobs = new ArrayList<>();
    boolean blocked;
    int opened = -1;

    Renderer(PdfEngine engine) {
      this.engine = engine;
    }

    public void tile(PdfCanvas.Tile tile) {
      if (blocked) return;
      jobs.add(
          () ->
              view.tileReady(
                  tile,
                  engine.render(
                      tile.page(),
                      tile.width(),
                      tile.height(),
                      tile.x(),
                      tile.y(),
                      tile.w(),
                      tile.h())));
    }

    public void preview(int page) {
      if (blocked) return;
      jobs.add(
          () -> {
            int[] s = PdfReaderSession.rasterSize(engine.sizes().get(page), 256, 40000);
            view.previewReady(page, engine.render(page, s[0], s[1], 0, 0, s[0], s[1]), false);
          });
    }

    public void crop(int page) {
      if (blocked) return;
      jobs.add(
          () -> {
            int[] s = PdfReaderSession.rasterSize(engine.sizes().get(page), 1100, 700000);
            Bitmap bitmap = engine.render(page, s[0], s[1], 0, 0, s[0], s[1]);
            try {
              view.cropReady(page, PdfMargins.detect(bitmap));
            } finally {
              bitmap.recycle();
            }
          });
    }

    public void openPage(int page) {
      opened = page;
      view.go(page, 0);
    }

    public void pageChanged(int page) {}

    public void tap(int page, float x, float y) {}

    public void select(int page, float x, float y, Integer anchor) {}

    void flush() {
      List<Runnable> pending = new ArrayList<>(jobs);
      jobs.clear();
      for (Runnable job : pending) job.run();
    }
  }

  static Bitmap frame(Renderer renderer) {
    Bitmap bitmap = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888);
    for (int pass = 0; pass < 3; pass++) {
      view.draw(new Canvas(bitmap));
      renderer.flush();
    }
    return bitmap;
  }

  static int ink(Bitmap bitmap) {
    int page = view.currentPage(), count = 0;
    int x0 = Math.max(0, (int) view.pageLeft(page));
    int x1 = Math.min(bitmap.getWidth(), (int) Math.ceil(view.pageLeft(page) + view.layout.width));
    int y0 = Math.max(0, (int) (view.layout.top[page] - view.sy));
    int y1 =
        Math.min(
            bitmap.getHeight(),
            (int) Math.ceil(view.layout.top[page] - view.sy + view.layout.height[page]));
    int[] pixels = new int[bitmap.getWidth() * bitmap.getHeight()];
    bitmap.getPixels(pixels, 0, bitmap.getWidth(), 0, 0, bitmap.getWidth(), bitmap.getHeight());
    for (int y = y0; y < y1; y++)
      for (int x = x0; x < x1; x++) {
        int color = pixels[y * bitmap.getWidth() + x];
        if (Color.red(color) + Color.green(color) + Color.blue(color) < 420) count++;
      }
    return count;
  }

  static void save(Bitmap image, String name) throws IOException {
    try (OutputStream out = new FileOutputStream(new File(output, name))) {
      if (!image.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new IOException("PNG");
    }
    image.recycle();
  }

  static void check(boolean ok, String name) {
    if (!ok) throw new AssertionError(name);
    System.out.println("PASS " + name);
  }

  static void motion(long down, long time, int action, float firstX, float secondX, int count) {
    MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
    MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
    for (int p = 0; p < count; p++) {
      properties[p] = new MotionEvent.PointerProperties();
      properties[p].id = p;
      properties[p].toolType = MotionEvent.TOOL_TYPE_FINGER;
      coords[p] = new MotionEvent.PointerCoords();
      coords[p].x = p == 0 ? firstX : secondX;
      coords[p].y = 240;
      coords[p].pressure = 1;
      coords[p].size = 1;
    }
    MotionEvent event =
        MotionEvent.obtain(
            down,
            time,
            action,
            count,
            properties,
            coords,
            0,
            0,
            1,
            1,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0);
    view.onTouchEvent(event);
    event.recycle();
  }

  static void pinchOut() {
    long time = Math.max(SystemClock.uptimeMillis(), lastGesture + 500);
    lastGesture = time;
    motion(time, time, MotionEvent.ACTION_DOWN, 30, 330, 1);
    motion(time, time + 30, MotionEvent.ACTION_POINTER_DOWN | 256, 30, 330, 2);
    motion(time, time + 90, MotionEvent.ACTION_MOVE, 10, 350, 2);
    motion(time, time + 150, MotionEvent.ACTION_MOVE, 35, 325, 2);
    motion(time, time + 210, MotionEvent.ACTION_MOVE, 60, 300, 2);
    motion(time, time + 270, MotionEvent.ACTION_MOVE, 80, 280, 2);
    motion(time, time + 330, MotionEvent.ACTION_MOVE, 90, 270, 2);
    motion(time, time + 360, MotionEvent.ACTION_POINTER_UP | 256, 90, 270, 2);
    motion(time, time + 390, MotionEvent.ACTION_UP, 90, 270, 1);
  }

  public static void main(String[] args) {
    try {
      System.load(args[0] + "/libpdfium.so");
      System.load(args[0] + "/libpdfiumandroid.so");
      if (Looper.myLooper() == null) {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        else Looper.prepare();
      }
      Class<?> activityThread = Class.forName("android.app.ActivityThread");
      Object thread = activityThread.getMethod("systemMain").invoke(null);
      Context system = (Context) activityThread.getMethod("getSystemContext").invoke(thread);
      android.hardware.display.DisplayManager displays =
          (android.hardware.display.DisplayManager)
              system.getSystemService(Context.DISPLAY_SERVICE);
      if (displays != null && displays.getDisplay(Display.DEFAULT_DISPLAY) != null)
        system = system.createDisplayContext(displays.getDisplay(Display.DEFAULT_DISPLAY));
      AssetManager assets = AssetManager.class.getDeclaredConstructor().newInstance();
      int cookie =
          (Integer)
              AssetManager.class.getMethod("addAssetPath", String.class).invoke(assets, args[2]);
      if (cookie == 0) throw new AssertionError("APK resources");
      Resources resources =
          new Resources(
              assets,
              system.getResources().getDisplayMetrics(),
              system.getResources().getConfiguration());
      Context context =
          new ContextThemeWrapper(system, android.R.style.Theme_Material_Light_NoActionBar) {
            @Override
            public Resources getResources() {
              return resources;
            }

            @Override
            public AssetManager getAssets() {
              return assets;
            }
          };
      output = new File(args[3]);
      output.mkdirs();
      try (PdfEngine engine = new PdfiumEngine(new File(args[1]), null)) {
        Renderer renderer = new Renderer(engine);
        view =
            new PdfCanvas(
                context,
                engine.sizes(),
                new DocRef("file:///fixture.pdf"),
                AppPalette.forMode(false),
                renderer,
                3,
                false,
                PdfReadMode.PAGED);
        view.layout(0, 0, 360, 640);
        Bitmap initial = frame(renderer);
        check(ink(initial) > 80, "native_initial_pixels");
        save(initial, "pdf-page.png");
        renderer.blocked = true;
        view.scaling = true;
        view.setZoom(1.8f, 180, 160);
        Bitmap zoom = frame(renderer);
        check(ink(zoom) > 40, "zoom_keeps_rendered_pixels");
        save(zoom, "pdf-zoom.png");
        view.scaling = false;
        renderer.blocked = false;
        view.fit();
        view.crop(true);
        view.go(0, 0);
        save(frame(renderer), "pdf-cropped.png");
        view.go(1, 0);
        Bitmap second = frame(renderer);
        second.recycle();
        var a = view.margins[0];
        var b = view.margins[1];
        check(
            a != null
                && b != null
                && !a.equals(b)
                && a.left() > 0
                && a.top() > 0
                && a.right() < 1
                && a.bottom() < 1,
            "four_sided_individual_crops");
        view.mode(PdfReadMode.CONTINUOUS);
        view.go(0, 0);
        check(
            Math.abs(view.layout.top[1] - view.layout.top[0] - view.layout.height[0]) < .01f,
            "cropped_continuous_has_no_gaps");
        save(frame(renderer), "pdf-scroll.png");
        view.mode(PdfReadMode.PAGED);
        view.go(0, 0);
        Bitmap single = frame(renderer);
        single.recycle();
        check(
            view.layout.paged && view.wantedPages.equals(Collections.singleton(0)),
            "paged_shows_one_page");
        for (int attempt = 0; attempt < 4 && view.layout.columns != 3; attempt++) pinchOut();
        check(view.layout.columns == 3 && !view.layout.paged, "pinch_enters_configured_grid");
        view.go(0, 0);
        save(frame(renderer), "pdf-grid.png");
        int page = 1;
        view.openThumbnail(
            view.pageLeft(page) + view.layout.width / 2,
            view.layout.top[page] - view.sy + view.layout.height[page] / 2);
        check(
            renderer.opened == page
                && view.currentPage() == page
                && view.layout.paged
                && view.zoom == 1,
            "thumbnail_returns_to_reading");
        view.close();
      }
      System.out.println("PDF VIEWPORT PASSED");
      System.exit(0);
    } catch (Throwable e) {
      e.printStackTrace(System.out);
      System.exit(1);
    }
  }
}
