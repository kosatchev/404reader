package app.reader404;

import app.reader404.formats.ComicArchive;
import app.reader404.formats.PdfMargins;
import app.reader404.formats.PdfReadMode;
import app.reader404.library.ReadingBookmark;
import app.reader404.media.ImageCodec;
import app.reader404.media.ImageSettings;
import app.reader404.media.VideoCodec;
import app.reader404.media.VideoKinds;
import app.reader404.reader.PageZoom;
import app.reader404.reader.TextSearch;
import app.reader404.storage.DirectoryIndex;
import app.reader404.storage.DocRef;
import app.reader404.storage.SafePaths;
import app.reader404.ui.PageZoomCommands;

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
public final class ImageReaderSession implements ReaderSession {
  public record Photo(
      ImageCodec.Metadata metadata, PdfMargins.Bounds margins, String error, long duration) {
    public Photo(ImageCodec.Metadata metadata, PdfMargins.Bounds margins, String error) {
      this(metadata, margins, error, 0);
    }
  }

  public record Key(String uri, int version, int pixels, int l, int t, int r, int b) {
    public RectF area() {
      return new RectF(l / 32f, t / 32f, r / 32f, b / 32f);
    }
  }

  public record Want(int page, RectF area, int pixels, boolean visible) {}

  public final MainActivity a;
  public final LinearLayout root;
  public LinearLayout toolbar;
  public final GalleryCanvas canvas;
  public final GalleryVideo video;
  public final Button pageButton;
  public final ImageCodec codec;
  public final String tree, path;
  public final ComicArchive comic;
  public final ExecutorService decoder = Executors.newSingleThreadExecutor();
  public final Handler ui = new Handler(Looper.getMainLooper());
  public final CancellationSignal scanning = new CancellationSignal();
  public final AtomicBoolean draining = new AtomicBoolean();
  public final LruCache<Integer, DirectoryIndex.Row> rows = new LruCache<>(512);
  public final LruCache<String, Photo> photos = new LruCache<>(512);
  public final LruCache<String, Float> resolutions = new LruCache<>(512);
  public final LruCache<String, Integer> revisions = new LruCache<>(512);
  public volatile int imageRevision;
  public final LruCache<String, ImageCodec.Raster> posters =
      new LruCache<>(12 * 1024 * 1024) {
        protected int sizeOf(String k, ImageCodec.Raster v) {
          return v.bitmap().getAllocationByteCount();
        }
      };
  public final LruCache<Key, ImageCodec.Raster> regions =
      new LruCache<>(16 * 1024 * 1024) {
        protected int sizeOf(Key k, ImageCodec.Raster v) {
          return v.bitmap().getAllocationByteCount();
        }
      };
  public final LruCache<Key, Boolean> failedRegions = new LruCache<>(256);
  public final LruCache<String, Key> display = new LruCache<>(256);
  public volatile DirectoryIndex index;
  public volatile List<Want> wants = Collections.emptyList();
  public volatile boolean closed, foreground = true, animationsEnabled = true;
  public final LruCache<String, Integer> unavailableVideoPosters = new LruCache<>(512);
  public volatile int animationPage = -1;
  public volatile String animationIdentity = "", animationAttempt = "";
  public ImageCodec.Animation animation;
  public volatile int scanEpoch, dataEpoch;
  public int count = 1, focused = 0;
  public boolean relocating, skipPreviousSave;
  public final Runnable settled = this::persistSettled;

  public void persistSettled() {
    if (!closed && a.ready) {
      a.savePosition();
      a.store.visited(a.current);
      a.prefs.edit().putString("last", a.current.id()).apply();
    }
  }

  public ImageReaderSession(MainActivity activity, DocRef initial) {
    this(activity, initial, null);
  }

  public ImageReaderSession(MainActivity activity, DocRef initial, ComicArchive archive) {
    comic = archive;
    a = activity;
    foreground = a.resumed && a.screen.equals("home");
    codec = new ImageCodec(a, a.storage);
    tree = initial.tree;
    path = initial.tree.isEmpty() ? "" : SafePaths.parent(initial.path);
    if (comic == null)
      rows.put(0, new DirectoryIndex.Row(0, 0, initial.name, initial.mime, initial.uri, false, -1));
    else {
      count = comic.pages.size();
      focused = Math.max(0, Math.min(count - 1, initial.pdfPage));
      rows.put(focused, comic.row(focused));
    }
    root = a.column();
    canvas = new GalleryCanvas(this, initial);
    video = new GalleryVideo(this);
    FrameLayout viewport = new FrameLayout(a);
    viewport.setClipChildren(true);
    viewport.addView(canvas, new FrameLayout.LayoutParams(-1, -1));
    viewport.addView(video, new FrameLayout.LayoutParams(-1, -1));
    root.addView(viewport, new LinearLayout.LayoutParams(-1, 0, 1));
    animationsEnabled = a.prefs.getBoolean(ImageSettings.AUTO_ANIMATION, true);
    LinearLayout bar = a.row();
    toolbar = bar;
    bar.setBackgroundColor(a.surface);
    bar.addView(a.icon("back", R.string.pdf_previous_page, () -> turn(-1)));
    pageButton = a.button(R.string.wait, () -> a.bookmarks.show(a.bookmarks.mode()));
    pageButton.setSingleLine(true);
    pageButton.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
    bar.addView(pageButton, new LinearLayout.LayoutParams(0, a.dp(50), 1));
    bar.addView(a.icon("forward", R.string.pdf_next_page, () -> turn(1)));
    View tools = a.icon("more", R.string.image_tools, () -> {});
    tools.setOnClickListener(v -> tools(v));
    bar.addView(tools);
    root.addView(bar, new LinearLayout.LayoutParams(-1, a.dp(52)));
    updateLabel();
    if (comic == null) scan(false);
    else canvas.reindex(focused, count, false);
  }

  @Override
  public void fullscreen(boolean on) {
    toolbar.setVisibility(on ? View.GONE : View.VISIBLE);
  }

  @Override
  public String positionLabel() {
    return pageButton.getText().toString();
  }

  public DirectoryIndex.Row row(int page) {
    return rows.get(page);
  }

  public Photo photo(int page) {
    DirectoryIndex.Row r = row(page);
    return r == null ? null : photos.get(r.uri());
  }

  public ImageCodec.Raster poster(int page) {
    DirectoryIndex.Row r = row(page);
    return r == null ? null : posters.get(r.uri());
  }

  public ImageCodec.Raster region(int page) {
    DirectoryIndex.Row r = row(page);
    if (r == null) return null;
    Key key = display.get(r.uri());
    return key == null ? null : regions.get(key);
  }

  public Key key(String uri, RectF area, int pixels) {
    return key(uri, area, pixels, imageRevision);
  }

  public static Key key(String uri, RectF area, int pixels, int version) {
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

  public void wanted(List<Want> requests, int center) {
    if (closed || relocating) return;
    animationPage = canvas.grid() ? -1 : center;
    focus(center);
    DirectoryIndex.Row focusedRow = row(center);
    String identity = focusedRow == null ? "" : focusedRow.uri();
    if (!identity.equals(animationIdentity)) {
      video.reset();
      stopAnimation();
      animationIdentity = identity;
      animationAttempt = "";
    }
    if (animationPage < 0) {
      stopAnimation();
      animationAttempt = "";
    }
    wants = requests;
    GalleryCanvas.Cell centerCell = null;
    for (GalleryCanvas.Cell cell : canvas.cells) if (cell.page() == center) centerCell = cell;
    Photo centerPhoto = focusedRow == null ? null : photos.get(identity);
    video.bind(
        focusedRow,
        centerCell == null ? null : centerCell.content(),
        canvas.grid(),
        centerPhoto == null ? 0 : centerPhoto.duration());
    if (!canvas.touching && !canvas.scaling && canvas.scroller.isFinished()) video.motionEnded();
    if (missing()
        || animationsEnabled
            && animationPage >= 0
            && centerPhoto != null
            && centerPhoto.metadata().animated()
            && !identity.equals(animationAttempt)) drain();
  }

  public void drain() {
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
              if (row == null && comic != null) {
                row = comic.row(want.page());
                if (row != null) rows.put(want.page(), row);
              }
              if (row == null) continue;
              Photo photo = photos.get(row.uri());
              boolean refreshing = !Objects.equals(revisions.get(row.uri()), revision);
              Uri uri = Uri.parse(row.uri());
              try {
                if (VideoKinds.supported(row.name(), row.mime())) {
                  if (photo == null
                      || refreshing
                      || posters.get(row.uri()) == null
                          && !Objects.equals(unavailableVideoPosters.get(row.uri()), revision)) {
                    VideoCodec.Result result = VideoCodec.inspect(a, uri, want.pixels());
                    if (closed || batchEpoch != dataEpoch) break;
                    photos.put(
                        row.uri(),
                        new Photo(
                            result.metadata(), PdfMargins.Bounds.FULL, "", result.duration()));
                    revisions.put(row.uri(), revision);
                    if (result.poster() != null) posters.put(row.uri(), result.poster());
                    else {
                      posters.remove(row.uri());
                      unavailableVideoPosters.put(row.uri(), revision);
                    }
                    ui.post(
                        () -> {
                          if (!closed && batchEpoch == dataEpoch) canvas.dataChanged();
                        });
                  }
                  continue;
                }
                if (photo == null
                    || refreshing
                    || photo.error().isEmpty() && posters.get(row.uri()) == null) {
                  if (comic != null) uri = comic.extract(want.page());
                  ImageCodec.Metadata meta =
                      photo == null || refreshing
                          ? codec.inspect(uri, row.name())
                          : photo.metadata();
                  resolutions.put(row.uri(), codec.dpi(uri));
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
                  if (regions.get(key) == null && failedRegions.get(key) == null) {
                    if (comic != null) uri = comic.extract(want.page());
                    regions.put(key, codec.decode(uri, photo.metadata(), key.area(), key.pixels()));
                  }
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

  public boolean wantedNow(int page) {
    for (Want w : wants) if (w.page() == page) return true;
    return false;
  }

  public boolean missing() {
    for (Want w : wants) {
      DirectoryIndex.Row r = rows.get(w.page());
      if (r == null) return true;
      Photo p = photos.get(r.uri());
      if (p == null || !Objects.equals(revisions.get(r.uri()), imageRevision)) return true;
      if (VideoKinds.supported(r.name(), r.mime())) {
        if (posters.get(r.uri()) == null
            && !Objects.equals(unavailableVideoPosters.get(r.uri()), imageRevision)) return true;
        continue;
      }
      if (!p.error().isEmpty()) continue;
      if (posters.get(r.uri()) == null) return true;
      if (w.visible()
          && w.pixels() > 160000
          && regions.get(key(r.uri(), w.area(), w.pixels())) == null
          && failedRegions.get(key(r.uri(), w.area(), w.pixels())) == null) return true;
    }
    return false;
  }

  public void prepareAnimation() {
    int revision = imageRevision;
    int page = animationPage;
    DirectoryIndex.Row row = rows.get(page);
    if (row == null) return;
    Photo photo = photos.get(row.uri());
    if (!animationsEnabled
        || page < 0
        || photo == null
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
      ImageCodec.Animation next =
          codec.animation(
              comic == null ? Uri.parse(row.uri()) : comic.extract(page), photo.metadata());
      ui.post(
          () -> {
            if (closed
                || revision != imageRevision
                || !foreground
                || !animationsEnabled
                || animationPage != page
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

  public void stopAnimation() {
    if (animation != null) {
      animation.close();
      animation = null;
    }
  }

  public void active(boolean value) {
    foreground = value && a.resumed && !closed;
    video.active(foreground);
    animationsEnabled = a.prefs.getBoolean(ImageSettings.AUTO_ANIMATION, true);
    if (!foreground || !animationsEnabled) stopAnimation();
    else {
      animationAttempt = "";
      canvas.invalidate();
    }
    if (foreground) canvas.invalidate();
  }

  public boolean isVideo(int page) {
    DirectoryIndex.Row row = row(page);
    return row != null && VideoKinds.supported(row.name(), row.mime());
  }

  public void videoSize(String uri, int width, int height) {
    if (closed || width <= 0 || height <= 0 || width > 65536 || height > 65536) return;
    Photo before = photos.get(uri);
    if (before != null
        && before.metadata().width() == width
        && before.metadata().height() == height) return;
    photos.put(
        uri,
        new Photo(
            new ImageCodec.Metadata(width, height, 1, false, "video"),
            PdfMargins.Bounds.FULL,
            "",
            before == null ? 0 : before.duration()));
    canvas.dataChanged();
  }

  public void settingsChanged() {
    boolean next = a.prefs.getBoolean(ImageSettings.AUTO_ANIMATION, true);
    if (next != animationsEnabled) {
      animationsEnabled = next;
      stopAnimation();
      animationAttempt = "";
    }
    video.settingsChanged();
    canvas.invalidate();
  }

  public void focus(int page) {
    if (relocating) return;
    if (comic != null) {
      boolean changed = focused != page;
      focused = page;
      a.current.pdfPage = page;
      updateLabel();
      if (changed) positionChanged();
      return;
    }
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
      video.save(a.current);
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
    next.pageZoomMode = canvas.zoomMode;
    a.current = next;
    a.navigation.update(next);
    a.updateHeader();
    updateLabel();
    ui.removeCallbacks(settled);
    ui.postDelayed(settled, 500);
  }

  public void positionChanged() {
    ui.removeCallbacks(settled);
    ui.postDelayed(settled, 500);
  }

  public void updateLabel() {
    DirectoryIndex.Row r = row(canvas.currentPage());
    pageButton.setText(
        a.bookmarks.label(
            (r == null ? a.current.name : r.name())
                + " · "
                + (canvas.currentPage() + 1)
                + " / "
                + count));
    a.bookmarks.decorate(pageButton);
    if (toolbar != null) {
      boolean marks = a.bookmarks.mode();
      toolbar
          .getChildAt(0)
          .setContentDescription(
              a.s(marks ? R.string.bookmark_previous : R.string.pdf_previous_page));
      toolbar
          .getChildAt(2)
          .setContentDescription(a.s(marks ? R.string.bookmark_next : R.string.pdf_next_page));
      toolbar.getChildAt(0).setEnabled(marks ? a.bookmarks.canStep(-1) : canvas.currentPage() > 0);
      toolbar
          .getChildAt(2)
          .setEnabled(marks ? a.bookmarks.canStep(1) : canvas.currentPage() + 1 < count);
    }
    a.display.hint(positionLabel());
  }

  public void go(int page) {
    if (page < 0 || page >= count) return;
    a.savePosition();
    canvas.go(page);
    updateLabel();
  }

  public void pageDialog() {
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

  public void tools(View anchor) {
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
    PageZoomCommands.menu(m, a, true, canvas::zoomTo, canvas::thumbnails);
    m.add(0, 9, 8, a.s(R.string.add_reading_bookmark));
    m.add(0, 10, 9, a.s(R.string.chm_bookmarks));
    m.add(R.string.pdf_go_page)
        .setOnMenuItemClickListener(
            item -> {
              pageDialog();
              return true;
            });
    m.add(0, 5, 4, a.getString(R.string.pdf_columns_value, canvas.columns));
    m.add(0, 6, 5, a.s(R.string.file_actions));
    m.add(0, 7, 6, a.s(R.string.video_autoplay))
        .setCheckable(true)
        .setChecked(a.prefs.getBoolean(ImageSettings.AUTO_VIDEO, false));
    m.add(0, 8, 7, a.s(R.string.animation_autoplay))
        .setCheckable(true)
        .setChecked(a.prefs.getBoolean(ImageSettings.AUTO_ANIMATION, true));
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
              canvas.zoomTo(PageZoom.Mode.FIT);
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
            case 9 -> a.bookmarks.add(null);
            case 10 -> comicBookmarks();
            case 6 -> a.fileActions.documentMenu(anchor);
            case 7, 8 -> {
              String key =
                  item.getItemId() == 7 ? ImageSettings.AUTO_VIDEO : ImageSettings.AUTO_ANIMATION;
              a.prefs.edit().putBoolean(key, !item.isChecked()).apply();
              settingsChanged();
            }
          }
          return true;
        });
    a.display.menu(m);
    menu.show();
  }

  public void comicBookmarks() {
    a.bookmarks.show(true);
  }

  public void turn(int direction) {
    if (!a.bookmarks.step(direction)) go(canvas.currentPage() + direction);
  }

  @Override
  public void bookmarksChanged() {
    updateLabel();
  }

  @Override
  public int sectionTitle() {
    return R.string.bookmark_pages;
  }

  @Override
  public java.util.List<BookmarkController.Section> sections() {
    final int total = count;
    return new AbstractList<>() {
      public int size() {
        return total;
      }

      public BookmarkController.Section get(int page) {
        return new BookmarkController.Section(
            a.getString(R.string.reading_screen, page + 1), "", 0, () -> go(page));
      }
    };
  }

  @Override
  public boolean openBookmark(ReadingBookmark mark) {
    if (comic == null && !a.current.id().equals(mark.ref().id())) return false;
    if (comic != null) canvas.go(mark.ref().pdfPage);
    canvas.zoom = mark.ref().pdfZoom;
    canvas.zoomMode = mark.ref().pageZoomMode;
    canvas.startOffset = mark.ref().pdfOffset;
    canvas.panX = mark.ref().pdfX * Math.max(1, canvas.getWidth());
    canvas.restoring = true;
    a.current.pdfPage = comic == null ? 0 : mark.ref().pdfPage;
    a.current.pdfZoom = mark.ref().pdfZoom;
    a.current.pageZoomMode = mark.ref().pageZoomMode;
    a.current.pdfOffset = mark.ref().pdfOffset;
    a.current.pdfX = mark.ref().pdfX;
    if (VideoKinds.supported(a.current.name, a.current.mime))
      video.position(mark.ref().videoPosition);
    a.store.save(a.current);
    canvas.invalidate();
    updateLabel();
    return true;
  }

  public void scan(boolean refresh) {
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
                  // Publishing the sorted index can change the ordinal while the same URI is
                  // playing.
                  boolean keepVideo = selectedRow != null && selectedRow.uri().equals(video.uri);
                  if (!keepVideo) video.reset();
                  stopAnimation();
                  animationIdentity = keepVideo ? selectedRow.uri() : "";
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

  public void fileRelocated(String old, DocRef next) {
    relocating = true;
    skipPreviousSave = true;
    ui.removeCallbacks(settled);
    video.reset();
    stopAnimation();
    a.current = next.copy();
  }

  public void refresh() {
    if (comic != null && !closed) {
      a.open(a.current.copy(), false, false, false);
      return;
    }
    if (!closed) {
      if (tree.isEmpty() && relocating) {
        a.open(a.current.copy(), false, false, false);
        return;
      }
      synchronized (this) {
        ++imageRevision;
        ++dataEpoch;
      }
      video.reset();
      stopAnimation();
      animationIdentity = "";
      animationAttempt = "";
      canvas.invalidate();
      scan(true);
    }
  }

  @Override
  public void savePosition(DocRef ref) {
    video.save(ref);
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
    canvas.zoomTransition.close();
    video.close();
    if (comic != null) comic.cancel();
    scanning.cancel();
    ++scanEpoch;
    stopAnimation();
    ui.removeCallbacksAndMessages(null);
    decoder.execute(
        () -> {
          if (comic != null) comic.close();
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
