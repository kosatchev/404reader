package app.reader404;

import android.app.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Virtual image album: disk metadata, one decoder, bounded posters/regions, one active animation.
 */
final class ImageReaderSession implements ReaderSession {
  record Photo(ImageCodec.Metadata metadata, PdfMargins.Bounds margins, String error) {}

  record Key(String uri, int version, int pixels, int l, int t, int r, int b) {
    RectF area() {
      return new RectF(l / 32f, t / 32f, r / 32f, b / 32f);
    }
  }

  record Want(int page, RectF area, int pixels, boolean visible) {}

  final MainActivity a;
  final LinearLayout root;
  final GalleryCanvas canvas;
  final Button pageButton;
  final ImageCodec codec;
  final String tree, path;
  final ExecutorService decoder = Executors.newSingleThreadExecutor();
  final Handler ui = new Handler(Looper.getMainLooper());
  final CancellationSignal scanning = new CancellationSignal();
  final AtomicBoolean draining = new AtomicBoolean();
  final LruCache<Integer, DirectoryIndex.Row> rows = new LruCache<>(512);
  final LruCache<String, Photo> photos = new LruCache<>(512);
  final LruCache<String, Integer> revisions = new LruCache<>(512);
  volatile int imageRevision;
  final LruCache<String, ImageCodec.Raster> posters =
      new LruCache<>(12 * 1024 * 1024) {
        protected int sizeOf(String k, ImageCodec.Raster v) {
          return v.bitmap().getAllocationByteCount();
        }
      };
  final LruCache<Key, ImageCodec.Raster> regions =
      new LruCache<>(16 * 1024 * 1024) {
        protected int sizeOf(Key k, ImageCodec.Raster v) {
          return v.bitmap().getAllocationByteCount();
        }
      };
  final LruCache<Key, Boolean> failedRegions = new LruCache<>(256);
  final LruCache<String, Key> display = new LruCache<>(256);
  volatile DirectoryIndex index;
  volatile List<Want> wants = Collections.emptyList();
  volatile boolean closed, foreground = true;
  volatile int animationPage = -1;
  volatile String animationIdentity = "", animationAttempt = "";
  ImageCodec.Animation animation;
  volatile int scanEpoch, dataEpoch;
  int count = 1, focused = 0;
  boolean relocating, skipPreviousSave;
  final Runnable settled = this::persistSettled;

  void persistSettled() {
    if (!closed && a.ready) {
      a.savePosition();
      a.store.visited(a.current);
      a.prefs.edit().putString("last", a.current.id()).apply();
    }
  }

  ImageReaderSession(MainActivity activity, DocRef initial) {
    a = activity;
    foreground = a.resumed && a.screen.equals("home");
    codec = new ImageCodec(a, a.storage);
    tree = initial.tree;
    path = initial.tree.isEmpty() ? "" : SafePaths.parent(initial.path);
    rows.put(0, new DirectoryIndex.Row(0, 0, initial.name, initial.mime, initial.uri, false, -1));
    root = a.column();
    canvas = new GalleryCanvas(this, initial);
    root.addView(canvas, new LinearLayout.LayoutParams(-1, 0, 1));
    LinearLayout bar = a.row();
    bar.setBackgroundColor(a.surface);
    bar.addView(a.icon("back", R.string.pdf_previous_page, () -> go(canvas.currentPage() - 1)));
    pageButton = a.button(R.string.wait, this::pageDialog);
    pageButton.setSingleLine(true);
    pageButton.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
    bar.addView(pageButton, new LinearLayout.LayoutParams(0, a.dp(50), 1));
    bar.addView(a.icon("forward", R.string.pdf_next_page, () -> go(canvas.currentPage() + 1)));
    View tools = a.icon("more", R.string.image_tools, () -> {});
    tools.setOnClickListener(v -> tools(v));
    bar.addView(tools);
    root.addView(bar, new LinearLayout.LayoutParams(-1, a.dp(52)));
    updateLabel();
    scan(false);
  }

  DirectoryIndex.Row row(int page) {
    return rows.get(page);
  }

  Photo photo(int page) {
    DirectoryIndex.Row r = row(page);
    return r == null ? null : photos.get(r.uri());
  }

  ImageCodec.Raster poster(int page) {
    DirectoryIndex.Row r = row(page);
    return r == null ? null : posters.get(r.uri());
  }

  ImageCodec.Raster region(int page) {
    DirectoryIndex.Row r = row(page);
    if (r == null) return null;
    Key key = display.get(r.uri());
    return key == null ? null : regions.get(key);
  }

  Key key(String uri, RectF area, int pixels) {
    return key(uri, area, pixels, imageRevision);
  }

  static Key key(String uri, RectF area, int pixels, int version) {
    return new Key(
        uri,
        version,
        pixels >= 2000000
            ? 2000000
            : pixels >= 1280000
                ? 1280000
                : pixels >= 640000 ? 640000 : pixels >= 320000 ? 320000 : 160000,
        Math.max(0, (int) Math.floor(area.left * 32)),
        Math.max(0, (int) Math.floor(area.top * 32)),
        Math.min(32, (int) Math.ceil(area.right * 32)),
        Math.min(32, (int) Math.ceil(area.bottom * 32)));
  }

  void wanted(List<Want> requests, int center) {
    if (closed || relocating) return;
    animationPage = center;
    focus(center);
    DirectoryIndex.Row focusedRow = row(center);
    String identity = focusedRow == null ? "" : focusedRow.uri();
    if (!identity.equals(animationIdentity)) {
      stopAnimation();
      animationIdentity = identity;
      animationAttempt = "";
    }
    wants = requests;
    Photo centerPhoto = focusedRow == null ? null : photos.get(identity);
    if (missing()
        || centerPhoto != null
            && centerPhoto.metadata().animated()
            && !identity.equals(animationAttempt)) drain();
  }

  void drain() {
    if (closed || !foreground || !draining.compareAndSet(false, true)) return;
    decoder.execute(
        () -> {
          List<Want> batch = wants;
          int batchEpoch = dataEpoch;
          int revision = imageRevision;
          try {
            for (Want want : batch) {
              if (closed || !foreground || batchEpoch != dataEpoch || !wantedNow(want.page()))
                break;
              DirectoryIndex.Row row;
              synchronized (ImageReaderSession.this) {
                if (batchEpoch != dataEpoch) break;
                row = rows.get(want.page());
                DirectoryIndex source = index;
                if (row == null && source != null) {
                  for (DirectoryIndex.Row entry :
                      source.window(Math.max(0, want.page() - 16), 64, true, "", null))
                    rows.put(entry.imagePosition(), entry);
                  row = rows.get(want.page());
                }
              }
              if (row == null) continue;
              Photo photo = photos.get(row.uri());
              boolean refreshing = !Objects.equals(revisions.get(row.uri()), revision);
              Uri uri = Uri.parse(row.uri());
              try {
                if (photo == null
                    || refreshing
                    || photo.error().isEmpty() && posters.get(row.uri()) == null) {
                  ImageCodec.Metadata meta =
                      photo == null || refreshing
                          ? codec.inspect(uri, row.name())
                          : photo.metadata();
                  ImageCodec.Raster poster =
                      codec.decode(
                          uri, meta, new RectF(0, 0, 1, 1), Math.min(120000, want.pixels()));
                  photo = new Photo(meta, PdfMargins.detect(poster.bitmap()), "");
                  photos.put(row.uri(), photo);
                  revisions.put(row.uri(), revision);
                  posters.put(row.uri(), poster);
                  ui.post(
                      () -> {
                        if (!closed && batchEpoch == dataEpoch) canvas.dataChanged();
                      });
                }
                if (photo.error().isEmpty()
                    && want.visible()
                    && want.pixels() > 160000
                    && wantedNow(want.page())) {
                  Key key = key(row.uri(), want.area(), want.pixels(), revision);
                  if (regions.get(key) == null && failedRegions.get(key) == null)
                    regions.put(key, codec.decode(uri, photo.metadata(), key.area(), key.pixels()));
                  display.put(row.uri(), key);
                }
              } catch (Exception | LinkageError | OutOfMemoryError failure) {
                if (photo != null && posters.get(row.uri()) != null)
                  failedRegions.put(key(row.uri(), want.area(), want.pixels(), revision), true);
                // Keep a usable poster if a high-resolution region fails.
                if (photo == null || refreshing || posters.get(row.uri()) == null)
                  photos.put(
                      row.uri(),
                      new Photo(
                          new ImageCodec.Metadata(800, 1100, 1, false, ""),
                          PdfMargins.Bounds.FULL,
                          "image_invalid"));
              }
              revisions.put(row.uri(), revision);
              if (want.visible())
                ui.post(
                    () -> {
                      if (!closed) canvas.invalidate();
                    });
            }
            prepareAnimation();
          } finally {
            draining.set(false);
            ui.post(
                () -> {
                  if (!closed) {
                    canvas.invalidate();
                    if (batch != wants && missing()) drain();
                  }
                });
          }
        });
  }

  boolean wantedNow(int page) {
    for (Want w : wants) if (w.page() == page) return true;
    return false;
  }

  boolean missing() {
    for (Want w : wants) {
      DirectoryIndex.Row r = rows.get(w.page());
      if (r == null) return true;
      Photo p = photos.get(r.uri());
      if (p == null || !Objects.equals(revisions.get(r.uri()), imageRevision)) return true;
      if (!p.error().isEmpty()) continue;
      if (posters.get(r.uri()) == null) return true;
      if (w.visible()
          && w.pixels() > 160000
          && regions.get(key(r.uri(), w.area(), w.pixels())) == null
          && failedRegions.get(key(r.uri(), w.area(), w.pixels())) == null) return true;
    }
    return false;
  }

  void prepareAnimation() {
    int revision = imageRevision;
    int page = animationPage;
    DirectoryIndex.Row row = rows.get(page);
    if (row == null) return;
    Photo photo = photos.get(row.uri());
    if (photo == null
        || !Objects.equals(revisions.get(row.uri()), revision)
        || !photo.error().isEmpty()
        || !photo.metadata().animated()
        || closed
        || !foreground) return;
    synchronized (this) {
      if (row.uri().equals(animationAttempt)) return;
      animationAttempt = row.uri();
    }
    try {
      ImageCodec.Animation next = codec.animation(Uri.parse(row.uri()), photo.metadata());
      ui.post(
          () -> {
            if (closed
                || revision != imageRevision
                || !foreground
                || !row.uri().equals(animationIdentity)
                || next == null) {
              if (next != null) next.close();
              return;
            }
            stopAnimation();
            animation = next;
            next.drawable().setCallback(canvas);
            next.drawable().start();
            canvas.invalidate();
          });
    } catch (Exception | LinkageError | OutOfMemoryError ignored) {
      /* Static poster remains available. */
    }
  }

  void stopAnimation() {
    if (animation != null) {
      animation.close();
      animation = null;
    }
  }

  void active(boolean value) {
    foreground = value && a.resumed && !closed;
    if (!foreground) stopAnimation();
    else {
      animationAttempt = "";
      canvas.invalidate();
    }
  }

  void focus(int page) {
    if (relocating) return;
    DirectoryIndex.Row r = rows.get(page);
    if (r == null) return;
    if (a.current.uri.equals(r.uri())) {
      focused = page;
      if (!a.current.name.equals(r.name())) {
        a.current.name = r.name();
        a.updateHeader();
      }
      updateLabel();
      return;
    }
    if (!skipPreviousSave) {
      canvas.save(a.current, focused);
      a.store.save(a.current);
    }
    skipPreviousSave = false;
    focused = page;
    DocRef next = a.store.get(r.uri());
    if (next == null) next = new DocRef(r.uri());
    next.uri = r.uri();
    next.name = r.name();
    next.title = "";
    next.mime = r.mime();
    next.tree = tree;
    next.path = path.isEmpty() ? r.name() : path + "/" + r.name();
    next.pdfZoom = canvas.zoom;
    a.current = next;
    a.navigation.update(next);
    a.updateHeader();
    updateLabel();
    ui.removeCallbacks(settled);
    ui.postDelayed(settled, 500);
  }

  void positionChanged() {
    ui.removeCallbacks(settled);
    ui.postDelayed(settled, 500);
  }

  void updateLabel() {
    DirectoryIndex.Row r = row(canvas.currentPage());
    pageButton.setText(
        (r == null ? a.current.name : r.name())
            + " · "
            + (canvas.currentPage() + 1)
            + " / "
            + count);
    pageButton.setContentDescription(pageButton.getText());
  }

  void go(int page) {
    if (page < 0 || page >= count) return;
    a.savePosition();
    canvas.go(page);
    updateLabel();
  }

  void pageDialog() {
    EditText input = new EditText(a);
    input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
    input.setHint("1–" + count);
    new AlertDialog.Builder(a)
        .setTitle(R.string.pdf_go_page)
        .setView(input)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(
            android.R.string.ok,
            (d, w) -> {
              try {
                go(Integer.parseInt(input.getText().toString()) - 1);
              } catch (NumberFormatException ignored) {
              }
            })
        .show();
  }

  void tools(View anchor) {
    PopupMenu menu = new PopupMenu(a, anchor);
    android.view.Menu m = menu.getMenu();
    m.add(0, 1, 0, a.s(R.string.pdf_mode_paged))
        .setCheckable(true)
        .setChecked(canvas.mode == PdfReadMode.PAGED);
    m.add(0, 2, 1, a.s(R.string.pdf_mode_continuous))
        .setCheckable(true)
        .setChecked(canvas.mode == PdfReadMode.CONTINUOUS);
    m.add(0, 3, 2, a.s(R.string.pdf_crop_margins)).setCheckable(true).setChecked(canvas.crop);
    m.add(0, 4, 3, a.s(R.string.pdf_fit));
    m.add(0, 5, 4, a.getString(R.string.pdf_columns_value, canvas.columns));
    m.add(0, 6, 5, a.s(R.string.file_actions));
    menu.setOnMenuItemClickListener(
        item -> {
          switch (item.getItemId()) {
            case 1, 2 -> {
              canvas.setMode(item.getItemId() == 1 ? PdfReadMode.PAGED : PdfReadMode.CONTINUOUS);
              a.prefs.edit().putString("image_read_mode", canvas.mode.id).apply();
            }
            case 3 -> {
              canvas.crop = !canvas.crop;
              a.prefs.edit().putBoolean("image_crop_margins", canvas.crop).apply();
              canvas.dataChanged();
            }
            case 4 -> {
              canvas.setZoom(1, canvas.getWidth() / 2f, canvas.getHeight() / 2f);
            }
            case 5 ->
                new AlertDialog.Builder(a)
                    .setTitle(a.getString(R.string.pdf_columns_value, canvas.columns))
                    .setSingleChoiceItems(
                        new String[] {"2", "3", "4", "5", "6"},
                        canvas.columns - 2,
                        (d, w) -> {
                          canvas.columns = w + 2;
                          a.prefs.edit().putInt("image_thumbnail_columns", canvas.columns).apply();
                          canvas.dataChanged();
                          d.dismiss();
                        })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            case 6 -> a.fileActions.documentMenu(anchor);
          }
          return true;
        });
    menu.show();
  }

  void scan(boolean refresh) {
    if (tree.isEmpty()) return;
    int epoch = ++scanEpoch;
    String selected = a.current.uri;
    a.io.execute(
        () -> {
          try {
            DirectoryIndex built =
                DirectoryIndex.build(
                    a,
                    a.storage,
                    tree,
                    path,
                    scanning,
                    n ->
                        ui.post(
                            () -> {
                              if (!closed && epoch == scanEpoch)
                                pageButton.setText(a.getString(R.string.files_scanned, n));
                            }));
            // A newly selected file may have been added after the cached folder was built.
            if (!refresh && built.imagePosition(selected) < 0) {
              built.close();
              DirectoryIndex.invalidate();
              built = DirectoryIndex.build(a, a.storage, tree, path, scanning, n -> {});
            }
            final DirectoryIndex next = built;
            ui.post(
                () -> {
                  if (closed || epoch != scanEpoch) {
                    next.close();
                    return;
                  }
                  int selectedPage = next.imagePosition(a.current.uri);
                  if (!refresh && selectedPage < 0) {
                    next.close();
                    updateLabel();
                    return;
                  }
                  int position =
                      selectedPage >= 0
                          ? selectedPage
                          : Math.min(Math.max(0, next.images - 1), canvas.currentPage());
                  DocRef saved = a.current.copy();
                  canvas.save(saved);
                  DirectoryIndex.Row selectedRow = next.images == 0 ? null : next.image(position);
                  DirectoryIndex previous;
                  synchronized (ImageReaderSession.this) {
                    previous = index;
                    index = next;
                    ++dataEpoch;
                    rows.evictAll();
                    if (selectedRow != null) rows.put(position, selectedRow);
                    count = next.images;
                    relocating = false;
                    if (selectedPage >= 0) skipPreviousSave = false;
                  }
                  if (previous != null) decoder.execute(previous::close);
                  stopAnimation();
                  animationIdentity = "";
                  animationAttempt = "";
                  canvas.reindex(position, count, refresh);
                  if (refresh && selectedPage >= 0) canvas.restorePosition(saved.pdfOffset);
                  updateLabel();
                  if (count == 0) pageButton.setText(R.string.empty_directory);
                });
          } catch (Exception e) {
            ui.post(
                () -> {
                  if (!closed && !scanning.isCanceled())
                    pageButton.setText(a.s(R.string.image_folder_unavailable));
                });
          }
        });
  }

  void fileRelocated(String old, DocRef next) {
    relocating = true;
    skipPreviousSave = true;
    ui.removeCallbacks(settled);
    stopAnimation();
    a.current = next.copy();
  }

  void refresh() {
    if (!closed) {
      if (tree.isEmpty() && relocating) {
        a.open(a.current.copy(), false, false, false);
        return;
      }
      synchronized (this) {
        ++imageRevision;
        ++dataEpoch;
      }
      stopAnimation();
      animationIdentity = "";
      animationAttempt = "";
      canvas.invalidate();
      scan(true);
    }
  }

  @Override
  public void savePosition(DocRef ref) {
    canvas.save(ref);
    a.prefs.edit().putString("last", ref.id()).apply();
    if (!foreground) a.store.visited(ref);
  }

  @Override
  public boolean sourceAvailable() {
    return false;
  }

  @Override
  public TextSearch find(TextSearch.Result result) {
    return new TextSearch() {
      public void query(String text) {
        result.update(0, 0, false);
      }

      public void next(boolean forward) {}

      public void close() {}
    };
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    foreground = false;
    scanning.cancel();
    ++scanEpoch;
    stopAnimation();
    ui.removeCallbacksAndMessages(null);
    decoder.execute(
        () -> {
          DirectoryIndex old = index;
          if (old != null) old.close();
          rows.evictAll();
          photos.evictAll();
          posters.evictAll();
          regions.evictAll();
        });
    decoder.shutdown();
  }
}
