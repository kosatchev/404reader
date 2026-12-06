package app.reader404.ui;

import app.reader404.AcceptanceRunner;
import app.reader404.R;
import app.reader404.formats.PdfReadMode;
import app.reader404.media.ImageSettings;
import app.reader404.reader.SpreadSettings;
import app.reader404.storage.DocRef;
import android.net.Uri;
import android.os.SystemClock;
import android.view.MotionEvent;
import java.io.*;

/** Actual Media3 completion, centring and image deadlines in the isolated QA package. */
public final class MediaPlaybackAcceptance {
  public static void run(AcceptanceRunner r) throws Exception {
    int spread = r.a.prefs.getInt(SpreadSettings.IMAGES, 0);
    File folder = new File(r.a.getFilesDir(), "media-playback");
    folder.mkdirs();
    String[] assets = {"video/2.mp4", "images/1.png", "images/15.gif", "video/2.mp4"};
    String[] names = {"0.mp4", "1.png", "2.gif", "3.mp4"};
    for (int i = 0; i < names.length; i++) {
      try (InputStream in = r.getTargetContext().getAssets().open(assets[i]);
          OutputStream out = new FileOutputStream(new File(folder, names[i]))) {
        byte[] buffer = new byte[32768];
        int length;
        while ((length = in.read(buffer)) != -1) out.write(buffer, 0, length);
      }
    }
    ReaderSession[] previous = {null};
    r.ui(() -> {
      r.a.prefs.edit().putBoolean(ImageSettings.AUTO_VIDEO, false)
          .putInt(SpreadSettings.IMAGES, 0)
          .putBoolean(ImageSettings.AUTO_ANIMATION, true)
          .putBoolean(ImageSettings.CONTINUE, true).putBoolean(ImageSettings.LOOP, false)
          .putInt(ImageSettings.STILL_TIME, 1000).putInt(ImageSettings.ANIMATION_TIME, 2000)
          .putString("image_read_mode", PdfReadMode.CONTINUOUS.id).apply();
      File first = new File(folder, names[0]);
      DocRef ref = new DocRef(Uri.fromFile(first).toString());
      ref.name = names[0]; ref.mime = "video/mp4";
      ref.tree = Uri.fromFile(folder).toString(); ref.path = names[0];
      previous[0] = r.a.readerSession;
      r.a.open(ref, true, true, false);
    });
    r.until(() -> r.state(() -> r.a.ready && r.a.readerSession != previous[0]
        && r.a.current != null && r.a.current.uri.equals(Uri.fromFile(new File(folder, names[0])).toString())
        && r.a.readerSession instanceof ImageReaderSession));
    ImageReaderSession reader = (ImageReaderSession) r.a.readerSession;
    r.until(() -> r.state(() -> reader.index != null && reader.index.images == 4 && reader.index.videos == 2
        && reader.video.getViewState().getVisible()));
    r.check(reader.sequence.getMode() == app.reader404.reader.PageSequence.Mode.OFF && reader.count == 4,
        "playback scenario uses one item per source file");
    try {
      r.step("Gallery view uses radio modes and separate playback checkboxes", () -> {
        r.ui(() -> {
          r.check(ReaderToolEntry.find(reader.tools(), 1).getExclusive(), "paged is exclusive");
          r.check(ReaderToolEntry.find(reader.tools(), 2).getExclusive(), "continuous is exclusive");
          r.check(ReaderToolEntry.find(reader.tools(), 3).getDividerBefore(), "mode group has a divider");
          r.check(!ReaderToolEntry.find(reader.tools(), R.string.media_loop).getExclusive(), "loop is independent");
          r.check(Boolean.TRUE.equals(ReaderToolEntry.find(reader.tools(), R.string.media_continue).getChecked()), "continue selected");
          reader.video.togglePlay();
        });
        r.until(() -> r.state(() -> reader.video.getViewState().getPlaying()));
      });
      r.step("Continuation centres intermediate images and plays the next video with autoplay off", () -> {
        r.until(() -> r.state(() -> reader.canvas.currentPage() == 1 && !reader.canvas.getPlaybackMoving()
            && reader.photo(1) != null));
        r.ui(() -> centred(r, reader, 1));
        Thread.sleep(400);
        r.check(r.state(() -> reader.canvas.currentPage() == 1), "still image stays for its interval");
        r.until(() -> r.state(() -> reader.canvas.currentPage() == 2 && reader.animation != null
            && !reader.canvas.getPlaybackMoving()));
        Thread.sleep(800);
        r.check(r.state(() -> reader.canvas.currentPage() == 2), "animation uses its own longer interval");
        r.until(() -> r.state(() -> reader.canvas.currentPage() == 3 && reader.video.getViewState().getPlaying()));
        r.ui(() -> centred(r, reader, 3));
        r.until(() -> r.state(() -> !reader.getPlayback().getRunning() && !reader.video.getViewState().getPlaying()));
        r.check(r.state(() -> reader.canvas.currentPage() == 3), "last video stays stopped");
      });
      r.step("Loop repeats one video or wraps the entire sequence according to continuation", () -> {
        r.ui(() -> {
          r.a.prefs.edit().putBoolean(ImageSettings.LOOP, true).putBoolean(ImageSettings.CONTINUE, false).apply();
          reader.settingsChanged(); reader.video.togglePlay();
        });
        r.until(() -> r.state(() -> reader.getPlayback().getRunning() && reader.video.getViewState().getPlaying()));
        r.check(r.state(() -> reader.canvas.currentPage() == 3), "only current video repeats");
        r.ui(() -> {
          reader.video.togglePlay();
          r.a.prefs.edit().putBoolean(ImageSettings.CONTINUE, true).apply();
          reader.settingsChanged(); reader.video.togglePlay();
        });
        r.until(() -> r.state(() -> reader.canvas.currentPage() == 0 && reader.video.getViewState().getPlaying()));
        r.ui(() -> centred(r, reader, 0));
      });
      r.step("A touch on an intermediate image cancels continuation and its pending deadline", () -> {
        r.until(() -> r.state(() -> reader.canvas.currentPage() == 1 && !reader.canvas.getPlaybackMoving()));
        r.ui(() -> {
          long time = SystemClock.uptimeMillis();
          for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent e = MotionEvent.obtain(time, time + 10, action, 24, 24, 0);
            try { reader.canvas.touch(e); } finally { e.recycle(); }
          }
        });
        Thread.sleep(2500);
        r.check(r.state(() -> reader.canvas.currentPage() == 1 && !reader.getPlayback().getRunning()
            && !reader.video.getViewState().getPlaying()), "touch cancels the timer and player");
      });
    } finally {
      r.ui(() -> {
        reader.getPlayback().cancel();
        r.a.prefs.edit().putBoolean(ImageSettings.CONTINUE, false).putBoolean(ImageSettings.LOOP, false)
            .remove(ImageSettings.STILL_TIME).remove(ImageSettings.ANIMATION_TIME).apply();
        reader.settingsChanged();
      });
      r.check(r.a.prefs.edit().putInt(SpreadSettings.IMAGES, spread).commit(), "QA gallery default restored");
    }
  }

  private static void centred(AcceptanceRunner r, ImageReaderSession reader, int page) {
    GalleryCanvas.Cell cell = reader.canvas.cells.stream().filter(c -> c.page() == page).findFirst().orElseThrow();
    r.check(Math.abs(cell.content().centerY() - reader.canvas.getHeight() / 2f) < 3, "media is vertically centred");
    r.check(Math.abs(cell.content().centerX() - reader.canvas.getWidth() / 2f) < 3, "media is horizontally centred");
  }
}
