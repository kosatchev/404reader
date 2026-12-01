package app.reader404;

import app.reader404.formats.BookContent;
import app.reader404.reader.AppPalette;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.TextView;

/** Page colors are independent of the chrome, with format-specific opt-in for authored styles. */
public enum ReadingTheme {
  APP("app", R.string.reading_theme_app, 0, 0, 0, 0, 0),
  PAPER_BLUE(
      "paper_blue",
      R.string.reading_theme_paper_blue,
      0xffFAF3E7,
      0xff20334D,
      0xff375C89,
      0xff5E6A78,
      0xffF0E8DB),
  PAPER_BROWN(
      "paper_brown",
      R.string.reading_theme_paper_brown,
      0xffFAF3E7,
      0xff402B20,
      0xff795036,
      0xff756151,
      0xffEFE4D5),
  BLACK_WHITE(
      "black_white",
      R.string.reading_theme_black_white,
      0xffFFFFFF,
      0xff000000,
      0xff164EA6,
      0xff626262,
      0xffF2F2F2),
  NIGHT_WARM(
      "night_warm",
      R.string.reading_theme_night_warm,
      0xff221A15,
      0xffEFE0C8,
      0xffDFC29A,
      0xffC2AD92,
      0xff2A2019),
  NIGHT_BLUE(
      "night_blue",
      R.string.reading_theme_night_blue,
      0xff142132,
      0xffDEE8F2,
      0xffACCEEF,
      0xffADBCCB,
      0xff192A3D);

  public static final String KEY = "reading_theme";
  public final String id;
  public final int label, bg, fg, link, muted, code;

  ReadingTheme(String id, int label, int bg, int fg, int link, int muted, int code) {
    this.id = id;
    this.label = label;
    this.bg = bg;
    this.fg = fg;
    this.link = link;
    this.muted = muted;
    this.code = code;
  }

  public static ReadingTheme selected(SharedPreferences prefs) {
    String id = prefs.getString(KEY, "app");
    for (var value : values()) if (value.id.equals(id)) return value;
    return APP;
  }

  public AppPalette palette(AppPalette chrome) {
    if (this == APP) return chrome;
    boolean night = this == NIGHT_WARM || this == NIGHT_BLUE;
    AppPalette base = AppPalette.forMode(night);
    int outline =
        switch (this) {
          case PAPER_BLUE -> 0xffCBD3DF;
          case BLACK_WHITE -> 0xffCCCCCC;
          case NIGHT_BLUE -> 0xff3C526A;
          default -> base.outline();
        };
    int selection =
        switch (this) {
          case PAPER_BLUE -> 0xffD4DFF0;
          case BLACK_WHITE -> 0xffCCE0FF;
          case NIGHT_BLUE -> 0xff354D67;
          default -> base.selectionBackground();
        };
    int selectedText = this == NIGHT_BLUE ? 0xffF0F4F9 : night ? base.selectionText() : fg;
    return new AppPalette(
        bg,
        bg,
        fg,
        muted,
        link,
        outline,
        code,
        code,
        code,
        fg,
        muted,
        link,
        selection,
        selectedText);
  }

  public static AppPalette palette(MainActivity app) {
    return selected(app.prefs).palette(app.palette);
  }

  public static String group(BookContent book) {
    return switch (book.format) {
      case "chm" -> "chm";
      case "epub" -> "ebooks"; // The Kindle adapter also produces EPUB.
      case "doc", "docx", "rtf", "odt", "fodt" -> "office";
      default -> "";
    };
  }

  public static String key(String group) {
    return "reading_override_" + group;
  }

  public static boolean defaultOverride(String group) {
    return group.equals("ebooks") || group.equals("office");
  }

  public static boolean override(SharedPreferences prefs, String group) {
    return group.isEmpty() || prefs.getBoolean(key(group), defaultOverride(group));
  }

  public static void refresh(MainActivity app) {
    app.savePosition();
    if (app.screen.equals("settings")) {
      app.settingsReload = true;
      app.showScreen("settings");
    } else if (app.readerSession instanceof BookReaderSession reader) {
      reader.withPosition(reader::reloadReading);
    } else if (app.readerSession instanceof WebReaderSession && app.current != null) {
      app.open(app.current.copy(), false, false, true);
    }
  }

  public static void choose(MainActivity app) {
    ReadingTheme[] choices = values();
    String[] names =
        java.util.Arrays.stream(choices).map(t -> app.s(t.label)).toArray(String[]::new);
    ArrayAdapter<String> adapter =
        new ArrayAdapter<>(app, android.R.layout.simple_list_item_single_choice, names) {
          @Override
          public View getView(int position, View recycled, android.view.ViewGroup parent) {
            TextView row = (TextView) super.getView(position, recycled, parent);
            var palette = choices[position].palette(app.palette);
            row.setTextColor(palette.foreground());
            row.setBackgroundColor(palette.background());
            if (row instanceof android.widget.CheckedTextView check)
              check.setCheckMarkTintList(
                  android.content.res.ColorStateList.valueOf(palette.accent()));
            row.setMinHeight(app.dp(56));
            row.setPadding(app.dp(18), app.dp(10), app.dp(14), app.dp(10));
            return row;
          }
        };
    new AlertDialog.Builder(app)
        .setTitle(R.string.reading_theme)
        .setSingleChoiceItems(
            adapter,
            selected(app.prefs).ordinal(),
            (d, which) -> {
              d.dismiss();
              app.prefs.edit().putString(KEY, choices[which].id).apply();
              refresh(app);
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }
}
