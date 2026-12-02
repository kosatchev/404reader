package app.reader404;

import app.reader404.reader.PageZoom;

import android.app.AlertDialog;
import android.content.*;
import java.util.*;

/** Page scale steps and reflowing text zoom are intentionally separate preferences. */
public final class ZoomSettings {
  public static final String TEXT_VALUE = "reader_text_zoom",
      TEXT_CYCLE = "text_zoom_cycle",
      TEXT_MIN = "text_zoom_min",
      TEXT_MAX = "text_zoom_max";

  public static int min(SharedPreferences p) {
    return Math.max(50, Math.min(200, p.getInt(TEXT_MIN, 75)));
  }

  public static int max(SharedPreferences p) {
    return Math.max(min(p), Math.min(400, p.getInt(TEXT_MAX, 250)));
  }

  public static int clamp(int value, SharedPreferences p) {
    return Math.max(min(p), Math.min(max(p), value));
  }

  public static int textValue(SharedPreferences p) {
    return clamp(p.getInt(TEXT_VALUE, 100), p);
  }

  public static int[] textSteps(SharedPreferences p) {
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

  public static int nextText(int current, SharedPreferences p) {
    int[] values = textSteps(p);
    for (int i = 0; i < values.length; i++)
      if (Math.abs(current - values[i]) < 3) return values[(i + 1) % values.length];
    for (int v : values) if (v > current) return v;
    return values[0];
  }

  public static void pages(Context context) {
    new PageStepsEditor(context).show();
  }

  /** A working copy keeps Cancel transactional and preserves the user's exact cycle order. */
  public static final class PageStepsEditor {
    public final Context context;
    public final SharedPreferences prefs;
    public final List<PageZoom.Mode> modes;
    public final android.widget.LinearLayout rows;
    public final android.widget.Button add;
    public final android.widget.LinearLayout content;

    public PageStepsEditor(Context context) {
      this.context = context;
      prefs = PageZoom.preferences(context);
      modes = new ArrayList<>(PageZoom.configured(prefs));
      content = new android.widget.LinearLayout(context);
      content.setOrientation(android.widget.LinearLayout.VERTICAL);
      content.setPadding(dp(16), dp(8), dp(16), 0);
      android.widget.TextView hint = new android.widget.TextView(context);
      hint.setText(R.string.zoom_page_order_hint);
      hint.setPadding(0, 0, 0, dp(8));
      content.addView(hint);
      android.widget.ScrollView scroll =
          new android.widget.ScrollView(context) {
            @Override
            protected void onMeasure(int width, int height) {
              int cap = Math.min(dp(360), getResources().getDisplayMetrics().heightPixels / 2);
              int available = android.view.View.MeasureSpec.getSize(height);
              if (android.view.View.MeasureSpec.getMode(height)
                  != android.view.View.MeasureSpec.UNSPECIFIED) cap = Math.min(cap, available);
              super.onMeasure(
                  width,
                  android.view.View.MeasureSpec.makeMeasureSpec(
                      cap, android.view.View.MeasureSpec.AT_MOST));
            }
          };
      rows = new android.widget.LinearLayout(context);
      rows.setOrientation(android.widget.LinearLayout.VERTICAL);
      scroll.addView(rows);
      content.addView(scroll, new android.widget.LinearLayout.LayoutParams(-1, -2));
      add = new android.widget.Button(context);
      add.setText(R.string.zoom_add_step);
      add.setTag("zoom-add");
      add.setOnClickListener(view -> addStep());
      content.addView(add, new android.widget.LinearLayout.LayoutParams(-1, dp(48)));
      rebuild();
    }

    public int dp(int value) {
      return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    public void rebuild() {
      rows.removeAllViews();
      for (int index = 0; index < modes.size(); index++) {
        int position = index;
        PageZoom.Mode mode = modes.get(index);
        String label = context.getString(mode.label);
        android.widget.LinearLayout row = new android.widget.LinearLayout(context);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        row.setTag("zoom-step:" + mode.id);
        android.widget.TextView title = new android.widget.TextView(context);
        title.setText((index + 1) + ". " + label);
        title.setTextSize(16);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(title, new android.widget.LinearLayout.LayoutParams(0, -2, 1));
        android.widget.Button up =
            action(
                "↑",
                context.getString(R.string.zoom_move_up, label),
                "up:" + mode.id,
                () -> move(position, -1));
        up.setEnabled(index > 0);
        row.addView(up);
        android.widget.Button down =
            action(
                "↓",
                context.getString(R.string.zoom_move_down, label),
                "down:" + mode.id,
                () -> move(position, 1));
        down.setEnabled(index + 1 < modes.size());
        row.addView(down);
        android.widget.Button remove =
            action(
                "×",
                context.getString(R.string.zoom_remove_step, label),
                "remove:" + mode.id,
                () -> {
                  modes.remove(position);
                  rebuild();
                });
        remove.setEnabled(modes.size() > 1);
        row.addView(remove);
        rows.addView(row, new android.widget.LinearLayout.LayoutParams(-1, -2));
      }
      add.setEnabled(modes.size() < PageZoom.Mode.values().length);
    }

    public android.widget.Button action(String glyph, String description, String tag, Runnable action) {
      android.widget.Button button = new android.widget.Button(context);
      button.setText(glyph);
      button.setContentDescription(description);
      button.setTag(tag);
      button.setMinWidth(0);
      button.setMinimumWidth(0);
      button.setPadding(0, 0, 0, 0);
      button.setLayoutParams(new android.widget.LinearLayout.LayoutParams(dp(48), dp(48)));
      button.setOnClickListener(view -> action.run());
      return button;
    }

    public void move(int from, int delta) {
      int to = from + delta;
      if (to < 0 || to >= modes.size()) return;
      Collections.swap(modes, from, to);
      rebuild();
    }

    public void addStep() {
      List<PageZoom.Mode> available = new ArrayList<>();
      for (var mode : PageZoom.Mode.values()) if (!modes.contains(mode)) available.add(mode);
      String[] labels =
          available.stream().map(mode -> context.getString(mode.label)).toArray(String[]::new);
      new AlertDialog.Builder(context)
          .setTitle(R.string.zoom_add_step)
          .setItems(
              labels,
              (dialog, which) -> {
                modes.add(available.get(which));
                rebuild();
              })
          .setNegativeButton(R.string.cancel, null)
          .show();
    }

    public void show() {
      AlertDialog dialog =
          new AlertDialog.Builder(context)
              .setTitle(R.string.zoom_page_settings)
              .setView(content)
              .setPositiveButton(
                  android.R.string.ok,
                  (d, which) ->
                      prefs
                          .edit()
                          .putString(
                              PageZoom.CYCLE,
                              String.join(
                                  ",", modes.stream().map(mode -> mode.id).toArray(String[]::new)))
                          .apply())
              .setNeutralButton(R.string.zoom_defaults, null)
              .setNegativeButton(R.string.cancel, null)
              .create();
      dialog.setOnShowListener(
          d ->
              dialog
                  .getButton(AlertDialog.BUTTON_NEUTRAL)
                  .setOnClickListener(
                      view -> {
                        modes.clear();
                        modes.addAll(
                            List.of(PageZoom.Mode.FIT, PageZoom.Mode.WIDTH, PageZoom.Mode.WIDTH_2));
                        rebuild();
                      }));
      dialog.show();
    }
  }

  public static void text(Context context) {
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

  public static void textStepsDialog(Context context) {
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

  public static void refresh(Context context) {
    if (context instanceof MainActivity app) {
      if (app.readerSession instanceof BookReaderSession book) book.textZoom.refresh();
      else if (app.readerSession instanceof WebReaderSession web) web.textZoom.refresh();
    }
  }
}
