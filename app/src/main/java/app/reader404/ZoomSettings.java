package app.reader404;

import android.app.AlertDialog;
import android.content.*;
import java.util.*;

/** Page scale steps and reflowing text zoom are intentionally separate preferences. */
final class ZoomSettings {
  static final String TEXT_VALUE = "reader_text_zoom",
      TEXT_CYCLE = "text_zoom_cycle",
      TEXT_MIN = "text_zoom_min",
      TEXT_MAX = "text_zoom_max";

  static int min(SharedPreferences p) {
    return Math.max(50, Math.min(200, p.getInt(TEXT_MIN, 75)));
  }

  static int max(SharedPreferences p) {
    return Math.max(min(p), Math.min(400, p.getInt(TEXT_MAX, 250)));
  }

  static int clamp(int value, SharedPreferences p) {
    return Math.max(min(p), Math.min(max(p), value));
  }

  static int textValue(SharedPreferences p) {
    return clamp(
        p.getInt(TEXT_VALUE, p.getInt("book_text_zoom", p.getInt("chm_text_zoom", 100))), p);
  }

  static int[] textSteps(SharedPreferences p) {
    Set<Integer> result = new LinkedHashSet<>();
    for (String text : p.getString(TEXT_CYCLE, "100,125,150,200").split(","))
      try {
        int n = clamp(Integer.parseInt(text), p);
        result.add(n);
      } catch (NumberFormatException ignored) {
      }
    if (result.isEmpty()) result.add(clamp(100, p));
    return result.stream().mapToInt(Integer::intValue).toArray();
  }

  static int nextText(int current, SharedPreferences p) {
    int[] values = textSteps(p);
    for (int i = 0; i < values.length; i++)
      if (Math.abs(current - values[i]) < 3) return values[(i + 1) % values.length];
    for (int v : values) if (v > current) return v;
    return values[0];
  }

  static void pages(Context context) {
    SharedPreferences prefs = PageZoom.preferences(context);
    PageZoom.Mode[] modes = PageZoom.Mode.values();
    String[] labels = new String[modes.length];
    boolean[] selected = new boolean[modes.length];
    List<PageZoom.Mode> current = PageZoom.configured(prefs);
    for (int i = 0; i < modes.length; i++) {
      labels[i] = context.getString(modes[i].label);
      selected[i] = current.contains(modes[i]);
    }
    new AlertDialog.Builder(context)
        .setTitle(R.string.zoom_page_settings)
        .setMultiChoiceItems(labels, selected, (d, w, on) -> selected[w] = on)
        .setPositiveButton(
            android.R.string.ok,
            (d, w) -> {
              List<String> ids = new ArrayList<>();
              for (int i = 0; i < modes.length; i++) if (selected[i]) ids.add(modes[i].id);
              prefs
                  .edit()
                  .putString(
                      PageZoom.CYCLE, ids.isEmpty() ? "fit,width,width2" : String.join(",", ids))
                  .apply();
            })
        .setNeutralButton(
            R.string.zoom_defaults, (d, w) -> prefs.edit().remove(PageZoom.CYCLE).apply())
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  static void text(Context context) {
    SharedPreferences prefs = PageZoom.preferences(context);
    String[] labels = {
      context.getString(R.string.zoom_text_steps),
      context.getString(R.string.zoom_text_min) + ": " + min(prefs) + "%",
      context.getString(R.string.zoom_text_max) + ": " + max(prefs) + "%",
      context.getString(R.string.zoom_defaults)
    };
    new AlertDialog.Builder(context)
        .setTitle(R.string.zoom_text_settings)
        .setItems(
            labels,
            (d, w) -> {
              if (w == 0) textStepsDialog(context);
              else if (w == 3) {
                prefs.edit().remove(TEXT_CYCLE).remove(TEXT_MIN).remove(TEXT_MAX).apply();
                refresh(context);
              } else {
                int[] choices =
                    w == 1
                        ? new int[] {50, 75, 100, 125, 150, 200}
                        : new int[] {150, 200, 250, 300, 400};
                String[] names =
                    Arrays.stream(choices).mapToObj(n -> n + "%").toArray(String[]::new);
                new AlertDialog.Builder(context)
                    .setTitle(w == 1 ? R.string.zoom_text_min : R.string.zoom_text_max)
                    .setItems(
                        names,
                        (sub, index) -> {
                          prefs.edit().putInt(w == 1 ? TEXT_MIN : TEXT_MAX, choices[index]).apply();
                          refresh(context);
                        })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
              }
            })
        .setNegativeButton(R.string.close, null)
        .show();
  }

  static void textStepsDialog(Context context) {
    SharedPreferences prefs = PageZoom.preferences(context);
    int[] choices =
        Arrays.stream(new int[] {50, 75, 100, 125, 150, 175, 200, 250, 300, 400})
            .filter(n -> n >= min(prefs) && n <= max(prefs))
            .toArray();
    int[] current = textSteps(prefs);
    String[] labels = Arrays.stream(choices).mapToObj(n -> n + "%").toArray(String[]::new);
    boolean[] checked = new boolean[choices.length];
    for (int i = 0; i < choices.length; i++)
      for (int v : current) if (v == choices[i]) checked[i] = true;
    new AlertDialog.Builder(context)
        .setTitle(R.string.zoom_text_steps)
        .setMultiChoiceItems(labels, checked, (d, w, on) -> checked[w] = on)
        .setPositiveButton(
            android.R.string.ok,
            (d, w) -> {
              List<String> selected = new ArrayList<>();
              for (int i = 0; i < choices.length; i++)
                if (checked[i]) selected.add("" + choices[i]);
              prefs
                  .edit()
                  .putString(
                      TEXT_CYCLE,
                      selected.isEmpty() ? "100,125,150,200" : String.join(",", selected))
                  .apply();
              refresh(context);
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  static void refresh(Context context) {
    if (context instanceof MainActivity app) {
      if (app.readerSession instanceof BookReaderSession book) book.textZoom.refresh();
      else if (app.readerSession instanceof WebReaderSession web) web.textZoom.refresh();
    }
  }
}
