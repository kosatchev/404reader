package app.reader404;

import app.reader404.formats.DjvuEngine;
import app.reader404.formats.OcrPdfEngine;
import app.reader404.formats.OcrProfile;
import app.reader404.formats.PdfEngine;
import app.reader404.formats.PdfMargins;
import app.reader404.formats.PdfReadMode;
import app.reader404.library.LibraryStore;
import app.reader404.library.ReadingBookmark;
import app.reader404.reader.AppPalette;
import app.reader404.reader.DocumentKind;
import app.reader404.reader.TextSearch;
import app.reader404.storage.DocRef;
import app.reader404.ui.PageZoomCommands;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Owns the PDF document, native tasks, UI, navigation and search for its lifetime. */
public final class PdfReaderSession implements ReaderSession, PdfCanvas.Host {
  public record Host(
      Activity activity,
      AppPalette palette,
      LibraryStore library,
      DocRef ref,
      Runnable changed,
      Consumer<String> openLink) {}

  public final Host host;
  public final PdfEngine engine;
  public final File cache;
  public final LinearLayout root;
  public LinearLayout toolbar;
  public final PdfCanvas canvas;
  public final Button pageButton;
  public final View previous, next;
  public final ExecutorService worker = Executors.newSingleThreadExecutor();
  public final Handler main = new Handler(Looper.getMainLooper());
  public final Map<Integer, List<PdfEngine.Link>> links = new HashMap<>();
  public final Set<PdfCanvas.Tile> failedTiles = new HashSet<>();
  public final List<DocRef> navigation = new ArrayList<>();
  public final AtomicInteger selectionEpoch = new AtomicInteger();
  public volatile boolean closed;
  public int navIndex;
  public boolean renderErrorShown, cropErrorShown;
  public ActionMode selectionMode;
  public Dialog toolDialog;
  public PdfSearch search;
  public LinearLayout ocrBar;
  public TextView ocrStatus;
  public ProgressBar ocrProgress;
  public View ocrCancel;
  public int ocrRun;

  public PdfReaderSession(Host host, PdfEngine engine, File cache) {
    this.host = host;
    this.engine = engine;
    this.cache = cache;
    root = new LinearLayout(host.activity());
    root.setOrientation(LinearLayout.VERTICAL);
    if (engine instanceof OcrPdfEngine) createOcrBar();
    canvas =
        new PdfCanvas(
            host.activity(),
            engine.sizes(),
            host.ref(),
            host.palette(),
            this,
            preferences().getInt("pdf_thumbnail_columns", 3),
            preferences().getBoolean("pdf_crop_margins", false),
            PdfReadMode.from(preferences().getString("pdf_read_mode", "continuous")));
    canvas.rasterUnits = DocumentKind.djvu(host.ref().name, host.ref().mime);
    if (engine instanceof DjvuEngine djvu) canvas.sourceDpi = djvu::dpi;
    canvas.night = preferences().getBoolean("pdf_night", false);
    root.addView(canvas, new LinearLayout.LayoutParams(-1, 0, 1));
    LinearLayout bar = new LinearLayout(host.activity());
    toolbar = bar;
    bar.setGravity(Gravity.CENTER_VERTICAL);
    bar.setBackgroundColor(host.palette().surface());
    previous = icon("back", R.string.pdf_previous_page, () -> turn(-1));
    bar.addView(previous);
    pageButton = button("", () -> navigationDialog(false));
    pageButton.setSingleLine(true);
    pageButton.setEllipsize(android.text.TextUtils.TruncateAt.END);
    bar.addView(pageButton, new LinearLayout.LayoutParams(0, dp(48), 1));
    next = icon("forward", R.string.pdf_next_page, () -> turn(1));
    bar.addView(next);
    View tools = icon("more", R.string.pdf_tools, () -> {});
    tools.setOnClickListener(v -> tools(v));
    bar.addView(tools);
    root.addView(bar, new LinearLayout.LayoutParams(-1, dp(52)));
    navigation.add(host.ref().copy());
    pageChanged(host.ref().pdfPage);
  }

  @Override
  public void fullscreen(boolean on) {
    toolbar.setVisibility(on ? View.GONE : View.VISIBLE);
  }

  @Override
  public String positionLabel() {
    return pageButton.getText().toString();
  }

  public SharedPreferences preferences() {
    return host.activity().getSharedPreferences("preferences", Context.MODE_PRIVATE);
  }

  public int dp(float n) {
    return Math.round(n * host.activity().getResources().getDisplayMetrics().density);
  }

  public String s(int id) {
    if (DocumentKind.djvu(host.ref().name, host.ref().mime)) {
      if (id == R.string.pdf_no_text) return host.activity().getString(R.string.djvu_no_text);
      return host.activity().getString(id).replace("PDF", "DjVu");
    }
    return host.activity().getString(id);
  }

  public Button button(String text, Runnable action) {
    Button b = new Button(host.activity());
    b.setText(text);
    b.setTextColor(host.palette().accent());
    b.setAllCaps(false);
    b.setMinHeight(dp(48));
    b.setOnClickListener(v -> action.run());
    return b;
  }

  public View icon(String glyph, int label, Runnable action) {
    Glyph g = new Glyph(host.activity(), glyph, host.palette().foreground());
    g.setContentDescription(s(label));
    g.setTooltipText(s(label));
    g.setFocusable(true);
    g.setOnClickListener(v -> action.run());
    g.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
    return g;
  }

  public void task(Runnable work) {
    if (!closed)
      try {
        worker.execute(work);
      } catch (RejectedExecutionException ignored) {
      }
  }

  public void error(int message) {
    if (!closed) Toast.makeText(host.activity(), s(message), Toast.LENGTH_LONG).show();
  }

  @Override
  public void scaleChanged() {
    if (!closed) {
      canvas.save(host.ref());
      host.library().save(host.ref());
      host.changed().run();
    }
  }

  @Override
  public void selectionCleared() {
    selectionEpoch.incrementAndGet();
    if (selectionMode != null) {
      ActionMode mode = selectionMode;
      selectionMode = null;
      mode.finish();
    }
  }

  @Override
  public void openPage(int page) {
    go(page);
  }

  public static int[] rasterSize(PdfEngine.PageSize size, int maxEdge, int maxPixels) {
    double scale =
        Math.min(
            (double) maxEdge / Math.max(size.width(), size.height()),
            Math.sqrt((double) maxPixels / ((double) size.width() * size.height())));
    return new int[] {
      Math.max(1, (int) Math.floor(size.width() * scale)),
      Math.max(1, (int) Math.floor(size.height() * scale))
    };
  }

  @Override
  public void preview(int page) {
    task(
        () -> {
          if (closed || !canvas.pageWanted(page)) {
            main.post(() -> canvas.previewReady(page, null, false));
            return;
          }
          try {
            int[] size = rasterSize(engine.sizes().get(page), 256, 40000);
            Bitmap image = engine.render(page, size[0], size[1], 0, 0, size[0], size[1]);
            main.post(() -> canvas.previewReady(page, image, false));
          } catch (RuntimeException | OutOfMemoryError e) {
            main.post(() -> canvas.previewReady(page, null, true));
          }
        });
  }

  @Override
  public void crop(int page) {
    task(
        () -> {
          if (closed || !canvas.pageWanted(page)) {
            main.post(() -> canvas.cropReady(page, null));
            return;
          }
          Bitmap image = null;
          try {
            int[] size = rasterSize(engine.sizes().get(page), 1100, 700000);
            image = engine.render(page, size[0], size[1], 0, 0, size[0], size[1]);
            PdfMargins.Bounds bounds = PdfMargins.detect(image);
            main.post(() -> canvas.cropReady(page, bounds));
          } catch (RuntimeException | OutOfMemoryError e) {
            main.post(
                () -> {
                  canvas.cropReady(page, PdfMargins.Bounds.FULL);
                  if (!closed && !cropErrorShown) {
                    cropErrorShown = true;
                    error(R.string.pdf_crop_error);
                  }
                });
          } finally {
            if (image != null) image.recycle();
          }
        });
  }

  @Override
  public void tile(PdfCanvas.Tile tile) {
    if (failedTiles.contains(tile)) {
      canvas.pending.remove(tile);
      return;
    }
    task(
        () -> {
          if (closed || !canvas.wanted(tile)) {
            main.post(() -> canvas.tileReady(tile, null));
            return;
          }
          try {
            Bitmap bitmap =
                engine.render(
                    tile.page(),
                    tile.width(),
                    tile.height(),
                    tile.x(),
                    tile.y(),
                    tile.w(),
                    tile.h());
            main.post(
                () -> {
                  canvas.tileReady(tile, bitmap);
                  if (!closed && !links.containsKey(tile.page())) loadLinks(tile.page());
                });
          } catch (RuntimeException | OutOfMemoryError e) {
            main.post(
                () -> {
                  canvas.pending.remove(tile);
                  failedTiles.add(tile);
                  if (!renderErrorShown) {
                    renderErrorShown = true;
                    error(R.string.pdf_render_error);
                  }
                });
          }
        });
  }

  public void loadLinks(int page) {
    links.put(page, Collections.emptyList());
    task(
        () -> {
          try {
            List<PdfEngine.Link> result = engine.links(page);
            main.post(
                () -> {
                  if (!closed) links.put(page, result);
                });
          } catch (RuntimeException ignored) {
          }
        });
  }

  @Override
  public void pageChanged(int page) {
    if (closed) return;
    page = Math.max(0, Math.min(engine.sizes().size() - 1, page));
    String label = host.activity().getString(R.string.pdf_page_of, page + 1, engine.sizes().size());
    MainActivity app = host.activity() instanceof MainActivity a ? a : null;
    pageButton.setText(app == null ? label : app.bookmarks.label(label));
    if (app != null) app.bookmarks.decorate(pageButton);
    boolean marks = app != null && app.bookmarks.mode();
    previous.setContentDescription(
        s(marks ? R.string.bookmark_previous : R.string.pdf_previous_page));
    next.setContentDescription(s(marks ? R.string.bookmark_next : R.string.pdf_next_page));
    previous.setEnabled(marks ? app.bookmarks.canStep(-1) : page > 0);
    next.setEnabled(marks ? app.bookmarks.canStep(1) : page < engine.sizes().size() - 1);
    previous.setAlpha(previous.isEnabled() ? 1 : .3f);
    next.setAlpha(next.isEnabled() ? 1 : .3f);
    if (app != null) app.display.hint(positionLabel());
    host.changed().run();
  }

  @Override
  public void tap(int page, float x, float y) {
    if (closed) return;
    for (PdfEngine.Link link : links.getOrDefault(page, Collections.emptyList()))
      if (link.bounds().contains(x, y)) {
        if (link.page() != null) go(link.page());
        else if (link.uri() != null) host.openLink().accept(link.uri());
        return;
      }
  }

  public void go(int page) {
    if (closed || page < 0 || page >= engine.sizes().size()) return;
    savePosition(navigation.get(navIndex));
    while (navigation.size() > navIndex + 1) navigation.remove(navigation.size() - 1);
    canvas.clearSelection();
    if (selectionMode != null) selectionMode.finish();
    canvas.go(page, 0);
    DocRef ref = host.ref().copy();
    savePosition(ref);
    navigation.add(ref);
    navIndex = navigation.size() - 1;
    host.changed().run();
  }

  @Override
  public boolean canNavigate(int direction) {
    return navIndex + direction >= 0 && navIndex + direction < navigation.size();
  }

  @Override
  public void navigate(int direction) {
    if (!canNavigate(direction)) return;
    savePosition(navigation.get(navIndex));
    navIndex += direction;
    canvas.position(navigation.get(navIndex));
    host.changed().run();
  }

  @Override
  public void savePosition(DocRef ref) {
    canvas.save(ref);
  }

  @Override
  public boolean dismissTransientUI() {
    if (selectionMode != null) {
      selectionMode.finish();
      return true;
    }
    return false;
  }

  @Override
  public boolean sourceAvailable() {
    return false;
  }

  @Override
  public TextSearch find(TextSearch.Result result) {
    if (search != null) search.close();
    search = new PdfSearch(result);
    return search;
  }

  public void pageDialog() {
    EditText input = new EditText(host.activity());
    input.setInputType(InputType.TYPE_CLASS_NUMBER);
    input.setSingleLine(true);
    input.setText(String.format(Locale.getDefault(), "%d", canvas.currentPage() + 1));
    input.selectAll();
    input.setContentDescription(s(R.string.pdf_go_page));
    AlertDialog dialog =
        new AlertDialog.Builder(host.activity())
            .setTitle(R.string.pdf_go_page)
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.pdf_go, null)
            .create();
    dialog.setOnShowListener(
        d ->
            dialog
                .getButton(DialogInterface.BUTTON_POSITIVE)
                .setOnClickListener(
                    v -> {
                      try {
                        int page = Integer.parseInt(input.getText().toString());
                        if (page < 1 || page > engine.sizes().size())
                          throw new NumberFormatException();
                        go(page - 1);
                        dialog.dismiss();
                      } catch (NumberFormatException e) {
                        input.setError(
                            host.activity()
                                .getString(R.string.pdf_page_range, engine.sizes().size()));
                      }
                    }));
    toolDialog = dialog;
    dialog.show();
  }

  public PopupMenu tools(View anchor) {
    PopupMenu popup = new PopupMenu(host.activity(), anchor);
    android.view.Menu menu = popup.getMenu();
    menu.add(0, 1, 0, s(R.string.pdf_outline));
    menu.add(R.string.pdf_go_page)
        .setOnMenuItemClickListener(
            item -> {
              pageDialog();
              return true;
            });
    android.view.SubMenu modes = menu.addSubMenu(0, 11, 1, s(R.string.pdf_read_mode));
    for (PdfReadMode mode : PdfReadMode.values())
      modes
          .add(2, mode == PdfReadMode.CONTINUOUS ? 20 : 21, mode.ordinal(), s(mode.label))
          .setCheckable(true)
          .setChecked(canvas.readMode == mode);
    modes.setGroupCheckable(2, true, true);
    menu.add(0, 13, 2, s(R.string.pdf_crop_margins))
        .setCheckable(true)
        .setChecked(canvas.cropEnabled);
    android.view.SubMenu columns =
        menu.addSubMenu(
            0,
            12,
            3,
            host.activity().getString(R.string.pdf_columns_value, canvas.thumbnailColumns));
    for (int count = 2; count <= 6; count++)
      columns
          .add(3, 100 + count, count, Integer.toString(count))
          .setCheckable(true)
          .setChecked(count == canvas.thumbnailColumns);
    columns.setGroupCheckable(3, true, true);
    menu.add(0, 3, 4, s(R.string.pdf_fit));
    PageZoomCommands.menu(menu, host.activity(), canvas.rasterUnits, canvas::zoomTo, canvas::thumbnails);

    menu.add(0, 4, 5, s(R.string.add_reading_bookmark));
    menu.add(0, 5, 6, s(R.string.pdf_page_bookmarks));
    menu.add(0, 6, 7, s(R.string.pdf_page_text));
    menu.add(0, 7, 8, s(R.string.pdf_night)).setCheckable(true).setChecked(canvas.night);
    if (engine instanceof OcrPdfEngine ocr) {
      menu.add(0, 8, 9, s(R.string.ocr_page)).setEnabled(!ocr.busy());
      menu.add(0, 9, 10, s(R.string.ocr_document)).setEnabled(!ocr.busy());
      if (ocr.busy()) menu.add(0, 10, 11, s(R.string.ocr_cancel));
    }
    popup.setOnMenuItemClickListener(
        item -> {
          if (item.getItemId() >= 102 && item.getItemId() <= 106) {
            int count = item.getItemId() - 100;
            canvas.columns(count);
            preferences().edit().putInt("pdf_thumbnail_columns", count).apply();
            host.changed().run();
            return true;
          }
          switch (item.getItemId()) {
            case 1 -> outlineDialog();
            case 3 -> canvas.fit();
            case 4 -> {
              DocRef ref = host.ref().copy();
              savePosition(ref);
              String label = host.activity().getString(R.string.reading_screen, ref.pdfPage + 1);
              host.library().places.add(ref, label, label, "page", false, 0, ref.pdfPage);
              bookmarksChanged();
              host.changed().run();
            }
            case 5 -> bookmarkDialog();
            case 6 -> textDialog(canvas.currentPage());
            case 7 -> nightPages(!canvas.night);
            case 8 -> startOcr(false);
            case 9 -> startOcr(true);
            case 10 -> cancelOcr();
            case 13 -> {
              canvas.crop(!canvas.cropEnabled);
              preferences().edit().putBoolean("pdf_crop_margins", canvas.cropEnabled).apply();
              host.changed().run();
            }
            case 20, 21 -> {
              PdfReadMode mode =
                  item.getItemId() == 20 ? PdfReadMode.CONTINUOUS : PdfReadMode.PAGED;
              canvas.mode(mode);
              preferences().edit().putString("pdf_read_mode", mode.id).apply();
              host.changed().run();
            }
          }
          return true;
        });
    if (host.activity() instanceof MainActivity app) app.display.menu(menu);
    popup.show();
    return popup;
  }

  public void createOcrBar() {
    ocrBar = new LinearLayout(host.activity());
    ocrBar.setOrientation(LinearLayout.VERTICAL);
    ocrBar.setBackgroundColor(host.palette().hintSurface());
    ocrBar.setPadding(dp(12), 0, dp(4), dp(4));
    LinearLayout line = new LinearLayout(host.activity());
    line.setGravity(Gravity.CENTER_VERTICAL);
    ocrStatus = new TextView(host.activity());
    ocrStatus.setTextColor(host.palette().foreground());
    ocrStatus.setTextSize(14);
    ocrStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    line.addView(ocrStatus, new LinearLayout.LayoutParams(0, -2, 1));
    ocrCancel =
        icon(
            "close",
            R.string.ocr_cancel,
            () -> {
              if (engine instanceof OcrPdfEngine ocr && ocr.busy()) cancelOcr();
              else ocrBar.setVisibility(View.GONE);
            });
    line.addView(ocrCancel);
    ocrBar.addView(line);
    ocrProgress = new ProgressBar(host.activity(), null, android.R.attr.progressBarStyleHorizontal);
    ocrProgress.setMax(100);
    ocrBar.addView(ocrProgress, new LinearLayout.LayoutParams(-1, dp(3)));
    ocrBar.setVisibility(View.GONE);
    root.addView(ocrBar, new LinearLayout.LayoutParams(-1, -2));
  }

  public void startOcr(boolean wholeDocument) {
    if (!(engine instanceof OcrPdfEngine ocr) || closed || ocr.busy()) return;
    if (!wholeDocument) {
      beginOcr(canvas.currentPage(), canvas.currentPage(), false);
      return;
    }
    LinearLayout content = new LinearLayout(host.activity());
    content.setOrientation(LinearLayout.VERTICAL);
    content.setPadding(dp(20), dp(8), dp(20), dp(8));
    TextView description = new TextView(host.activity());
    description.setTextColor(host.palette().foreground());
    description.setText(
        host.activity().getString(R.string.ocr_document_desc, s(ocr.profile().label)));
    content.addView(description);
    CheckBox skip = new CheckBox(host.activity());
    skip.setText(R.string.ocr_skip_ready);
    skip.setTextColor(host.palette().foreground());
    skip.setChecked(true);
    skip.setMinHeight(dp(48));
    content.addView(skip);
    toolDialog =
        new AlertDialog.Builder(host.activity())
            .setTitle(R.string.ocr_document)
            .setView(content)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(
                R.string.ocr_start,
                (d, w) -> beginOcr(0, engine.sizes().size() - 1, skip.isChecked()))
            .show();
  }

  public void beginOcr(int first, int last, boolean skip) {
    if (!(engine instanceof OcrPdfEngine ocr) || closed) return;
    int token = ++ocrRun;
    OcrProfile profile = ocr.profile();
    refreshOcr();
    ocrBar.setVisibility(View.VISIBLE);
    ocrProgress.setVisibility(View.VISIBLE);
    ocrProgress.setProgress(0);
    ocrCancel.setEnabled(true);
    ocrCancel.setContentDescription(s(R.string.ocr_cancel));
    ocrCancel.setTooltipText(s(R.string.ocr_cancel));
    ocrStatus.setText(
        host.activity()
            .getString(
                R.string.ocr_progress, s(profile.label), first + 1, engine.sizes().size(), 0));
    ocr.recognize(
        first,
        last,
        skip,
        new OcrPdfEngine.Listener() {
          public void progress(int completed, int total, int page, int percent) {
            main.post(
                () -> {
                  if (closed || token != ocrRun) return;
                  ocrStatus.setText(
                      host.activity()
                          .getString(
                              R.string.ocr_progress,
                              s(profile.label),
                              page + 1,
                              engine.sizes().size(),
                              percent));
                  ocrProgress.setProgress(
                      total == 0 ? 0 : Math.min(100, ((page - first) * 100 + percent) / total));
                  if (percent == 100
                      && canvas.selection != null
                      && canvas.selection.page() == page) {
                    selectionEpoch.incrementAndGet();
                    if (selectionMode != null) selectionMode.finish();
                    canvas.clearSelection();
                  }
                });
          }

          public void finished(OcrPdfEngine.Outcome outcome) {
            main.post(
                () -> {
                  if (closed || token != ocrRun) return;
                  ocrProgress.setVisibility(View.GONE);
                  ocrCancel.setEnabled(true);
                  ocrCancel.setContentDescription(s(R.string.close));
                  ocrCancel.setTooltipText(s(R.string.close));
                  String summary =
                      s(profile.label)
                          + "\n"
                          + host.activity()
                              .getString(
                                  R.string.ocr_summary,
                                  outcome.recognized(),
                                  outcome.skipped(),
                                  outcome.failed());
                  if (outcome.cancelled()) summary += "\n" + s(R.string.ocr_cancelled);
                  else if (outcome.failed() > 0) {
                    int reason =
                        switch (outcome.error()) {
                          case "memory" -> R.string.ocr_memory;
                          case "models" -> R.string.ocr_models_error;
                          case "engine" -> R.string.ocr_engine_error;
                          case "limit" -> R.string.ocr_limit;
                          default -> R.string.ocr_error;
                        };
                    summary += "\n" + s(reason);
                  }
                  ocrStatus.setText(summary);
                  refreshOcr();
                });
          }
        });
  }

  public void cancelOcr() {
    if (engine instanceof OcrPdfEngine ocr && ocr.busy()) {
      ocr.cancel();
      if (ocrStatus != null) {
        ocrStatus.setText(R.string.ocr_cancelling);
        ocrCancel.setEnabled(false);
      }
    }
  }

  public void ocrProfileChanged(OcrProfile profile) {
    if (engine instanceof OcrPdfEngine ocr) {
      cancelOcr();
      ocr.profile(profile);
      refreshOcr();
    }
  }

  public void refreshOcr() {
    selectionEpoch.incrementAndGet();
    if (selectionMode != null) selectionMode.finish();
    canvas.clearSelection();
    canvas.highlight(-1, Collections.emptyList());
    if (search != null && search.active) search.query(search.queryText);
  }

  public void nightPages(boolean enabled) {
    canvas.night = enabled;
    preferences().edit().putBoolean("pdf_night", enabled).apply();
    canvas.invalidate();
  }

  public void navigationDialog(boolean selected) {
    if (host.activity() instanceof MainActivity app)
      app.bookmarks.show(selected || app.bookmarks.mode());
  }

  public void outlineDialog() {
    if (host.activity() instanceof MainActivity app) app.bookmarks.show(false);
  }

  public void bookmarkDialog() {
    if (host.activity() instanceof MainActivity app) app.bookmarks.show(true);
  }

  @Override
  public java.util.List<BookmarkController.Section> sections() {
    List<PdfEngine.Outline> outline = engine.outline();
    if (!outline.isEmpty()) {
      List<BookmarkController.Section> items = new ArrayList<>();
      for (var entry : outline)
        items.add(
            new BookmarkController.Section(
                entry.title(),
                host.activity().getString(R.string.reading_screen, entry.page() + 1),
                entry.depth(),
                () -> go(entry.page())));
      return items;
    }
    return new AbstractList<>() {
      public int size() {
        return engine.sizes().size();
      }

      public BookmarkController.Section get(int page) {
        return new BookmarkController.Section(
            host.activity().getString(R.string.reading_screen, page + 1), "", 0, () -> go(page));
      }
    };
  }

  @Override
  public int sectionTitle() {
    return engine.outline().isEmpty() ? R.string.bookmark_pages : R.string.chm_chapters;
  }

  @Override
  public void bookmarksChanged() {
    pageChanged(canvas.currentPage());
  }

  public void turn(int direction) {
    if (!bookmarkTurn(direction)) go(canvas.currentPage() + direction);
  }

  @Override
  public boolean bookmarkTurn(int direction) {
    return host.activity() instanceof MainActivity app && app.bookmarks.step(direction);
  }

  @Override
  public boolean openBookmark(ReadingBookmark mark) {
    savePosition(navigation.get(navIndex));
    while (navigation.size() > navIndex + 1) navigation.remove(navigation.size() - 1);
    canvas.clearSelection();
    canvas.position(mark.ref());
    canvas.save(host.ref());
    navigation.add(host.ref().copy());
    navIndex = navigation.size() - 1;
    host.changed().run();
    return true;
  }

  @Override
  public void select(int page, float x, float y, Integer anchor) {
    int token = selectionEpoch.incrementAndGet();
    if (anchor != null && canvas.selection != null && canvas.selection.page() != page) return;
    task(
        () -> {
          try {
            PdfEngine.Selection selected = engine.select(page, x, y, anchor);
            main.post(
                () -> {
                  if (closed
                      || token != selectionEpoch.get()
                      || selected == null
                      || selected.text().isEmpty()) return;
                  canvas.selection = selected;
                  canvas.invalidate();
                  if (selectionMode == null) startSelectionMode();
                });
          } catch (RuntimeException e) {
            main.post(() -> error(R.string.pdf_text_limit));
          }
        });
  }

  public void startSelectionMode() {
    selectionMode =
        host.activity()
            .startActionMode(
                new ActionMode.Callback() {
                  public boolean onCreateActionMode(ActionMode mode, android.view.Menu menu) {
                    menu.add(0, 1, 0, s(R.string.pdf_copy_text))
                        .setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM);
                    menu.add(0, 2, 1, s(R.string.pdf_page_text));
                    return true;
                  }

                  public boolean onPrepareActionMode(ActionMode mode, android.view.Menu menu) {
                    return false;
                  }

                  public boolean onActionItemClicked(ActionMode mode, android.view.MenuItem item) {
                    if (canvas.selection == null) return false;
                    if (item.getItemId() == 1) copy(canvas.selection.text());
                    else textDialog(canvas.selection.page());
                    mode.finish();
                    return true;
                  }

                  public void onDestroyActionMode(ActionMode mode) {
                    selectionMode = null;
                    selectionEpoch.incrementAndGet();
                    canvas.clearSelection();
                  }
                });
  }

  public void copy(String text) {
    if (text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 512 * 1024) {
      error(R.string.pdf_copy_limit);
      return;
    }
    try {
      ((ClipboardManager) host.activity().getSystemService(Context.CLIPBOARD_SERVICE))
          .setPrimaryClip(ClipData.newPlainText(host.ref().label(), text));
      error(R.string.pdf_text_copied);
    } catch (RuntimeException e) {
      error(R.string.pdf_copy_limit);
    }
  }

  public void textDialog(int page) {
    task(
        () -> {
          try {
            String text = engine.text(page);
            main.post(
                () -> {
                  if (closed) return;
                  if (text.isEmpty()) {
                    error(
                        engine instanceof OcrPdfEngine
                            ? R.string.ocr_no_text
                            : R.string.pdf_no_text);
                    return;
                  }
                  TextView view = new TextView(host.activity());
                  view.setText(text);
                  view.setTextColor(host.palette().foreground());
                  view.setTextSize(17);
                  view.setTextIsSelectable(true);
                  view.setPadding(dp(20), dp(16), dp(20), dp(24));
                  ScrollView scroll = new ScrollView(host.activity());
                  scroll.addView(view);
                  toolDialog =
                      new AlertDialog.Builder(host.activity())
                          .setTitle(host.activity().getString(R.string.pdf_page_number, page + 1))
                          .setView(scroll)
                          .setPositiveButton(R.string.close, null)
                          .setNeutralButton(R.string.pdf_copy_text, (d, w) -> copy(text))
                          .show();
                });
          } catch (RuntimeException e) {
            main.post(() -> error(R.string.pdf_text_limit));
          }
        });
  }

  public final class PdfSearch implements TextSearch {
    public final Result result;
    public final AtomicInteger epoch = new AtomicInteger();
    public volatile boolean active = true;
    public List<PdfEngine.Match> matches = Collections.emptyList();
    public int index = -1;
    public boolean busy;
    public String queryText = "";

    public PdfSearch(Result result) {
      this.result = result;
    }

    @Override
    public void query(String query) {
      queryText = query;
      int token = epoch.incrementAndGet();
      matches = Collections.emptyList();
      index = -1;
      canvas.highlight(-1, Collections.emptyList());
      busy = !query.isEmpty();
      result.update(0, 0, busy);
      if (busy) scan(query, 0, token, new ArrayList<>());
    }

    public boolean stale(int token) {
      return closed || !active || token != epoch.get();
    }

    public void scan(String query, int page, int token, ArrayList<PdfEngine.Match> found) {
      task(
          () -> {
            if (stale(token)) return;
            try {
              for (var match : engine.search(page, query, () -> stale(token))) {
                if (found.size() >= 100000) break;
                found.add(match);
              }
              if (stale(token)) return;
              boolean done = page + 1 >= engine.sizes().size() || found.size() >= 100000;
              if (done) {
                main.post(
                    () -> {
                      if (stale(token)) return;
                      busy = false;
                      matches = found;
                      index = found.isEmpty() ? -1 : 0;
                      result.update(index + 1, found.size(), false);
                      if (found.size() >= 100000) error(R.string.pdf_search_limit);
                      show(token);
                    });
              } else {
                if (page % 8 == 0)
                  main.post(
                      () -> {
                        if (!stale(token)) result.update(0, found.size(), true);
                      });
                scan(query, page + 1, token, found);
              }
            } catch (RuntimeException e) {
              main.post(
                  () -> {
                    if (!stale(token)) {
                      busy = false;
                      result.update(0, 0, false);
                      error(R.string.pdf_search_error);
                    }
                  });
            }
          });
    }

    public void show(int token) {
      if (index < 0 || index >= matches.size()) return;
      var match = matches.get(index);
      task(
          () -> {
            try {
              List<RectF> bounds = engine.bounds(match);
              main.post(
                  () -> {
                    if (!stale(token)) canvas.highlight(match.page(), bounds);
                  });
            } catch (RuntimeException e) {
              main.post(() -> error(R.string.pdf_search_error));
            }
          });
    }

    @Override
    public void next(boolean forward) {
      if (!active || busy || matches.isEmpty()) return;
      index = (index + (forward ? 1 : matches.size() - 1)) % matches.size();
      int token = epoch.incrementAndGet();
      result.update(index + 1, matches.size(), false);
      show(token);
    }

    @Override
    public void close() {
      active = false;
      epoch.incrementAndGet();
      matches = Collections.emptyList();
      canvas.highlight(-1, Collections.emptyList());
    }
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    ocrRun++;
    if (engine instanceof OcrPdfEngine ocr) ocr.cancel();
    if (search != null) search.close();
    selectionEpoch.incrementAndGet();
    if (selectionMode != null) selectionMode.finish();
    if (toolDialog != null) toolDialog.dismiss();
    canvas.close();
    worker.execute(
        () -> {
          try {
            engine.close();
          } finally {
            if (cache != null) cache.delete();
          }
        });
    worker.shutdown();
  }
}
