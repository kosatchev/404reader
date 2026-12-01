package app.reader404;

import android.os.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;

/** Header-only filtering, scoped to the currently displayed list, never document content. */
public final class ListFilter {
  public static final class State {
    public String query = "";
    public boolean open;
    public Parcelable unfiltered;
  }

  public final MainActivity app;
  public final Map<String, State> states = new LinkedHashMap<>();
  public EditText input;
  public View action;
  public String inputKey = "", boundKey = "";
  public ListView boundList;
  public Consumer<String> apply;
  public boolean changing, requestKeyboard;

  public ListFilter(MainActivity app) {
    this.app = app;
  }

  public boolean available() {
    return app.screen.equals("folders")
        || app.screen.equals("bookmarks")
        || app.screen.equals("history");
  }

  public String key() {
    return switch (app.screen) {
      case "folders" ->
          "folders:" + app.folderTree.length() + ":" + app.folderTree + ":" + app.folderPath;
      case "bookmarks" -> "bookmarks:" + app.bookmarkLibrary.document;
      case "history" -> "history";
      default -> "";
    };
  }

  public State state() {
    return states.computeIfAbsent(key(), ignored -> new State());
  }

  public String query() {
    return available() ? state().query : "";
  }

  public String needle() {
    return query().trim();
  }

  public String needle(String context) {
    State state = states.get(context);
    return state == null ? "" : state.query.trim();
  }

  public boolean active() {
    return available() && state().open;
  }

  public static boolean matches(String query, String... fields) {
    String needle = query.trim().toLowerCase(Locale.ROOT);
    if (needle.isEmpty()) return true;
    for (String field : fields)
      if (field != null && field.toLowerCase(Locale.ROOT).contains(needle)) return true;
    return false;
  }

  public void bind(String key, ListView list, Consumer<String> filter) {
    boundKey = key;
    boundList = list;
    apply = filter;
    if (available() && key.equals(key())) filter.accept(needle());
  }

  public void leave() {
    if (input != null) {
      ((InputMethodManager) app.getSystemService(android.content.Context.INPUT_METHOD_SERVICE))
          .hideSoftInputFromWindow(input.getWindowToken(), 0);
      input.clearFocus();
    }
    apply = null;
    boundKey = "";
    boundList = null;
    requestKeyboard = false;
  }

  public void open() {
    if (!available()) return;
    state().open = true;
    requestKeyboard = true;
    app.updateHeader();
  }

  public void change(String value) {
    if (!available()) return;
    State state = state();
    if (state.query.equals(value)) return;
    if (state.query.trim().isEmpty() && !value.trim().isEmpty() && boundList != null)
      state.unfiltered = boundList.onSaveInstanceState();
    state.query = value;
    if (apply != null && boundKey.equals(key())) apply.accept(needle());
    if (action != null)
      action.setContentDescription(
          app.s(value.isEmpty() ? R.string.close_list_filter : R.string.clear_filter));
  }

  public void published(String context, String query) {
    if (!context.equals(key()) || boundList == null || !boundKey.equals(context)) return;
    if (!query.equals(needle())) return;
    State state = state();
    if (query.isEmpty() && state.unfiltered != null) {
      boundList.onRestoreInstanceState(state.unfiltered);
      state.unfiltered = null;
    } else if (!query.isEmpty()) boundList.setSelection(0);
  }

  public void close() {
    if (!available()) return;
    change("");
    state().open = false;
    if (input != null) {
      ((InputMethodManager) app.getSystemService(android.content.Context.INPUT_METHOD_SERVICE))
          .hideSoftInputFromWindow(input.getWindowToken(), 0);
      input.clearFocus();
    }
    requestKeyboard = false;
    app.updateHeader();
  }

  public boolean back() {
    if (!active()) return false;
    close();
    return true;
  }

  public boolean ownsHeader() {
    return active() && input != null && inputKey.equals(key()) && input.getParent() == app.header;
  }

  public void title(TextView normal, boolean wasFocused) {
    if (!active()) {
      app.header.addView(normal, new LinearLayout.LayoutParams(0, -2, 1));
      return;
    }
    String context = key();
    if (input == null || !inputKey.equals(context)) {
      input = new EditText(app);
      inputKey = context;
      input.setTag("list-filter-input");
      input.setSingleLine(true);
      input.setTextSize(18);
      input.setMinHeight(app.dp(48));
      input.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
      input.setInputType(
          android.text.InputType.TYPE_CLASS_TEXT
              | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
      input.addTextChangedListener(
          BookReaderSession.watcher(
              () -> {
                if (!changing && context.equals(key()) && inputKey.equals(context))
                  change(input.getText().toString());
              }));
      input.setOnEditorActionListener(
          (view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            ((InputMethodManager)
                    app.getSystemService(android.content.Context.INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(input.getWindowToken(), 0);
            input.clearFocus();
            return true;
          });
    }
    input.setTextColor(app.fg);
    input.setHintTextColor(app.muted);
    input.setHint(R.string.filter_current_list);
    input.setContentDescription(app.s(R.string.filter_current_list));
    if (!input.getText().toString().equals(query())) {
      changing = true;
      input.setText(query());
      input.setSelection(input.length());
      changing = false;
    }
    if (input.getParent() instanceof ViewGroup parent) parent.removeView(input);
    app.header.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
    if (wasFocused || requestKeyboard) input.requestFocus();
    if (requestKeyboard) {
      requestKeyboard = false;
      EditText editor = input;
      editor.post(
          () -> {
            if (editor == input && active() && context.equals(key()) && editor.hasFocus())
              ((InputMethodManager)
                      app.getSystemService(android.content.Context.INPUT_METHOD_SERVICE))
                  .showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT);
          });
    }
  }

  public void action() {
    if (!available()) return;
    action =
        app.icon(
            active() ? "close" : "search",
            active()
                ? (query().isEmpty() ? R.string.close_list_filter : R.string.clear_filter)
                : R.string.filter_current_list,
            () -> {
              if (!active()) open();
              else if (!query().isEmpty()) {
                input.setText("");
                input.requestFocus();
              } else close();
            });
    action.setTag("list-filter-action");
    app.header.addView(action);
  }

  public record Row(View view, String[] fields) {}

  public void rows(List<Row> rows, TextView empty, int emptyMessage) {
    bind(
        key(),
        null,
        query -> {
          int count = 0;
          for (Row row : rows) {
            boolean visible = matches(query, row.fields());
            row.view().setVisibility(visible ? View.VISIBLE : View.GONE);
            if (visible) count++;
          }
          empty.setText(query.isEmpty() ? emptyMessage : R.string.no_list_results);
          empty.setVisibility(count == 0 ? View.VISIBLE : View.GONE);
        });
  }

  public void save(Bundle out) {
    Bundle data = new Bundle();
    for (var entry : states.entrySet()) {
      if (!entry.getValue().open && entry.getValue().query.isEmpty()) continue;
      Bundle item = new Bundle();
      item.putString("query", entry.getValue().query);
      item.putBoolean("open", entry.getValue().open);
      data.putBundle(entry.getKey(), item);
    }
    out.putBundle("listFilter", data);
  }

  public void restore(Bundle saved) {
    Bundle data = saved.getBundle("listFilter");
    if (data == null) return;
    for (String key : data.keySet()) {
      Bundle item = data.getBundle(key);
      if (item == null) continue;
      State state = new State();
      state.query = item.getString("query", "");
      state.open = item.getBoolean("open");
      states.put(key, state);
    }
  }
}
