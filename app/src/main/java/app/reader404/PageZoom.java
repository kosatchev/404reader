package app.reader404;

import android.content.*;
import android.view.*;
import java.util.*;
import java.util.function.Consumer;

/** A scale is independent of the thumbnail state and of the surface used to paint a page. */
public final class PageZoom {
  public static final float MIN = .00001f, MAX = 32;
  public static final String CYCLE = "page_zoom_cycle";

  public enum Mode {
    FIT("fit", R.string.pdf_fit),
    WIDTH("width", R.string.zoom_width),
    HEIGHT("height", R.string.zoom_height),
    WIDTH_150("width150", R.string.zoom_150),
    WIDTH_2("width2", R.string.zoom_200),
    WIDTH_3("width3", R.string.zoom_300),
    WIDTH_4("width4", R.string.zoom_400),
    SCREEN("screen", R.string.zoom_screen),
    PIXELS("pixels", R.string.zoom_pixels),
    DPI("dpi", R.string.zoom_dpi);
    public final String id;
    public final int label;

    Mode(String id, int label) {
      this.id = id;
      this.label = label;
    }

    public static Mode from(String id) {
      for (Mode m : values()) if (m.id.equals(id)) return m;
      return null;
    }
  }

  public record Metrics(
      float width,
      float height,
      float viewportWidth,
      float viewportHeight,
      float density,
      float screenDpi,
      float sourceDpi,
      boolean raster) {
    public float factor(Mode mode) {
      float width = Math.max(1, this.width),
          height = Math.max(1, this.height),
          vw = Math.max(1, viewportWidth),
          vh = Math.max(1, viewportHeight);
      float physical =
          screenDpi >= 80 && screenDpi <= 1200 ? screenDpi : Math.max(1, density) * 160;
      float source = sourceDpi >= 36 && sourceDpi <= 4800 ? sourceDpi : 160;
      float value =
          switch (mode) {
            case FIT -> Math.min(1, vh * width / (vw * height));
            case WIDTH -> 1;
            case HEIGHT -> vh * width / (vw * height);
            case WIDTH_150 -> 1.5f;
            case WIDTH_2 -> 2;
            case WIDTH_3 -> 3;
            case WIDTH_4 -> 4;
            case SCREEN -> Math.max(.1f, density) * (raster ? 1 : 96f / 72) * width / vw;
            case PIXELS -> width / vw;
            case DPI -> physical / (raster ? source : 72) * width / vw;
          };
      return clamp(value);
    }
  }

  public static float clamp(float factor) {
    return Float.isFinite(factor) ? Math.max(MIN, Math.min(MAX, factor)) : 1;
  }

  public static boolean same(float a, float b) {
    return Math.abs(a - b) < .0001f || Math.abs(a - b) <= Math.max(a, b) * .02f;
  }

  public static List<Mode> configured(SharedPreferences prefs) {
    List<Mode> result = new ArrayList<>();
    for (String id : prefs.getString(CYCLE, "fit,width,width2").split(",")) {
      Mode mode = Mode.from(id);
      if (mode != null && !result.contains(mode)) result.add(mode);
    }
    return result.isEmpty() ? List.of(Mode.FIT, Mode.WIDTH, Mode.WIDTH_2) : result;
  }

  public static List<Mode> distinct(SharedPreferences prefs, Metrics metrics) {
    List<Mode> result = new ArrayList<>();
    for (Mode mode : configured(prefs)) {
      if (mode == Mode.PIXELS && !metrics.raster()) continue;
      float factor = metrics.factor(mode);
      boolean duplicate = false;
      for (Mode previous : result)
        if (same(factor, metrics.factor(previous))) {
          duplicate = true;
          break;
        }
      if (!duplicate) result.add(mode);
    }
    return result.isEmpty() ? List.of(Mode.FIT) : result;
  }

  public static Mode next(float current, SharedPreferences prefs, Metrics metrics) {
    List<Mode> modes = distinct(prefs, metrics);
    for (int i = 0; i < modes.size(); i++)
      if (same(current, metrics.factor(modes.get(i)))) return modes.get((i + 1) % modes.size());
    for (Mode mode : modes) if (metrics.factor(mode) > current * 1.02f) return mode;
    return modes.get(0);
  }

  public static void menu(
      Menu parent, Context context, boolean raster, Consumer<Mode> select, Runnable thumbnails) {
    SubMenu menu = parent.addSubMenu(R.string.zoom_menu);
    for (Mode mode : Mode.values()) {
      if (mode == Mode.PIXELS && !raster) continue;
      menu.add(70, 6000 + mode.ordinal(), mode.ordinal(), mode.label)
          .setOnMenuItemClickListener(
              item -> {
                select.accept(mode);
                return true;
              });
    }
    menu.add(70, 6050, 30, R.string.zoom_thumbnails)
        .setOnMenuItemClickListener(
            item -> {
              thumbnails.run();
              return true;
            });
    menu.add(70, 6051, 31, R.string.zoom_page_settings)
        .setOnMenuItemClickListener(
            item -> {
              ZoomSettings.pages(context);
              return true;
            });
  }

  public static SharedPreferences preferences(Context context) {
    return context.getSharedPreferences("preferences", Context.MODE_PRIVATE);
  }
}
