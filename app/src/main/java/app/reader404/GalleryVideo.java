package app.reader404;

import app.reader404.media.ImageSettings;
import app.reader404.media.VideoKinds;
import app.reader404.storage.DirectoryIndex;
import app.reader404.storage.DocRef;

import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.*;
import java.util.Locale;

/** One lazy player and one texture for the centred clip, never one player per album row. */
public @androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class GalleryVideo extends FrameLayout implements AutoCloseable {
  public interface Events {
    public void changed();

    public void firstFrame();

    public void size(int width, int height);

    public void failed();

    public void interrupted();
  }

  public interface Backend extends AutoCloseable {
    public void load(String uri, long position);

    public void play(boolean value);

    public void seek(long position);

    public long position();

    public long duration();

    public boolean playing();

    public boolean ended();

    public boolean seekable();

    public void mute(boolean value);

    public void stop();

    public void close();
  }

  public interface Factory {
    public Backend create(TextureView texture, Events events);
  }

  public static Factory factory = ExoBackend::new;

  public record State(long position, boolean paused, boolean ended) {}

  public final ImageReaderSession host;
  public final FrameLayout frame, controls;
  public final TextureView texture;
  public final ImageButton play, sound;
  public final SeekBar progress;
  public final TextView time, error;
  public final android.util.LruCache<String, State> states = new android.util.LruCache<>(64);
  public final RectF area = new RectF();
  public Backend backend;
  public String uri = "";
  public long savedPosition, knownDuration, lastSaved;
  public int shownPlay = -1, shownSound = -1;
  public String shownTime = "", shownError = "";
  public boolean loaded, commandedPlay, requestedPlay, pausedByUser, finished, moving, seeking;
  public boolean lastAutoplay;
  public boolean foreground, controlsVisible = true, updating, closed;
  public String failure = "";
  public final Runnable ticker =
      new Runnable() {
        public void run() {
          if (closed || !foreground || !loaded) return;
          refreshControls();
          if (android.os.SystemClock.uptimeMillis() - lastSaved > 5000) {
            remember();
            if (host.a.current != null && uri.equals(host.a.current.uri))
              host.a.store.save(host.a.current);
            lastSaved = android.os.SystemClock.uptimeMillis();
          }
          if (commandedPlay) postDelayed(this, 250);
        }
      };

  public GalleryVideo(ImageReaderSession session) {
    super(session.a);
    host = session;
    foreground = host.foreground;
    lastAutoplay = autoplay();
    setClipChildren(true);
    frame = new FrameLayout(getContext());
    frame.setClipChildren(true);
    frame.setVisibility(GONE);
    addView(frame, new LayoutParams(1, 1));
    texture = new TextureView(getContext());
    texture.setOpaque(false);
    texture.setAlpha(0);
    frame.addView(texture, new LayoutParams(-1, -1));
    controls = new FrameLayout(getContext());
    frame.addView(controls, new LayoutParams(-1, -1));
    play = icon(R.string.video_play, () -> togglePlay());
    play.setOnTouchListener((v, e) -> forwardTouch(v, e));
    LayoutParams middle = new LayoutParams(host.a.dp(56), host.a.dp(56), Gravity.CENTER);
    controls.addView(play, middle);
    LinearLayout bottom = new LinearLayout(getContext());
    bottom.setOrientation(LinearLayout.VERTICAL);
    bottom.setBackgroundColor(0x66000000);
    LinearLayout line = new LinearLayout(getContext());
    line.setGravity(Gravity.CENTER_VERTICAL);
    time = new TextView(getContext());
    time.setTextColor(Color.WHITE);
    time.setTextSize(12);
    time.setPadding(host.a.dp(8), 0, 0, 0);
    line.addView(time, new LinearLayout.LayoutParams(0, host.a.dp(40), 1));
    sound =
        icon(
            R.string.video_mute,
            () -> {
              boolean muted = !host.a.prefs.getBoolean("media_muted", false);
              host.a.prefs.edit().putBoolean("media_muted", muted).apply();
              if (backend != null) backend.mute(muted);
              refreshControls();
            });
    line.addView(sound, new LinearLayout.LayoutParams(host.a.dp(44), host.a.dp(40)));
    bottom.addView(line);
    progress = new SeekBar(getContext());
    progress.setMax(1000);
    progress.setProgressTintList(ColorStateList.valueOf(Color.WHITE));
    progress.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
    progress.setContentDescription(host.a.s(R.string.video_progress));
    progress.setPadding(host.a.dp(6), 0, host.a.dp(6), 0);
    bottom.addView(progress, new LinearLayout.LayoutParams(-1, host.a.dp(28)));
    controls.addView(bottom, new LayoutParams(-1, -2, Gravity.BOTTOM));
    error = new TextView(getContext());
    error.setTextSize(13);
    error.setTextColor(Color.WHITE);
    error.setGravity(Gravity.CENTER);
    error.setBackgroundColor(0xbb000000);
    error.setPadding(host.a.dp(8), host.a.dp(4), host.a.dp(8), host.a.dp(4));
    error.setVisibility(GONE);
    LayoutParams message = new LayoutParams(-1, -2, Gravity.TOP);
    controls.addView(error, message);
    progress.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          public void onStartTrackingTouch(SeekBar bar) {
            seeking = true;
            if (backend != null) backend.play(false);
          }

          public void onProgressChanged(SeekBar bar, int value, boolean user) {
            if (!user || updating || backend == null || !loaded || !backend.seekable()) return;
            long duration = duration();
            if (duration > 0) {
              finished = false;
              if (!commandedPlay) pausedByUser = true;
              savedPosition = (long) ((double) duration * value / 1000);
              backend.seek(savedPosition);
              time.setText(clock(savedPosition) + " / " + clock(duration));
            }
          }

          public void onStopTrackingTouch(SeekBar bar) {
            seeking = false;
            if (backend != null) backend.play(commandedPlay && foreground && !moving);
            remember();
            refreshControls();
          }
        });
  }

  public ImageButton icon(int description, Runnable action) {
    ImageButton button = new ImageButton(getContext());
    button.setContentDescription(host.a.s(description));
    button.setBackground(host.a.shape(0x66000000, 28));
    button.setPadding(host.a.dp(13), host.a.dp(13), host.a.dp(13), host.a.dp(13));
    button.setOnClickListener(v -> action.run());
    return button;
  }

  public boolean forwardTouch(View source, MotionEvent event) {
    int[] from = new int[2], to = new int[2];
    source.getLocationOnScreen(from);
    host.canvas.getLocationOnScreen(to);
    MotionEvent copy = MotionEvent.obtain(event);
    copy.offsetLocation(from[0] - to[0], from[1] - to[1]);
    boolean result = host.canvas.onTouchEvent(copy);
    copy.recycle();
    return result;
  }

  @Override
  public boolean onTouchEvent(MotionEvent event) {
    return host.canvas.onTouchEvent(event);
  }

  @Override
  public boolean performClick() {
    super.performClick();
    return true;
  }

  public void bind(DirectoryIndex.Row row, RectF bounds, boolean grid, long duration) {
    String next =
        row != null && VideoKinds.supported(row.name(), row.mime()) && !grid && bounds != null
            ? row.uri()
            : "";
    boolean changed = !next.equals(uri);
    boolean durationChanged = knownDuration != duration;
    if (changed) {
      remember();
      stopLoaded();
      uri = next;
      State state = states.get(uri);
      savedPosition =
          state == null
              ? host.a.current != null && uri.equals(host.a.current.uri)
                  ? host.a.current.videoPosition
                  : 0
              : state.position();
      pausedByUser = state != null && state.paused();
      finished = state != null && state.ended();
      requestedPlay = false;
      failure = "";
      controlsVisible = true;
    }
    knownDuration = duration;
    if (uri.isEmpty()) {
      frame.setVisibility(GONE);
      host.canvas.setKeepScreenOn(false);
      return;
    }
    area.set(bounds);
    // The zoomed rectangle can span tens of thousands of pixels. Keep the GPU surface bounded.
    float rw = Math.max(1, host.canvas.getWidth()),
        rh = rw * bounds.height() / Math.max(1, bounds.width());
    float sample =
        Math.min(
            1, Math.min(4096f / Math.max(rw, rh), (float) Math.sqrt(4f * 1024 * 1024 / (rw * rh))));
    int renderWidth = Math.max(1, Math.round(rw * sample)),
        renderHeight = Math.max(1, Math.round(rh * sample));
    LayoutParams surface = (LayoutParams) texture.getLayoutParams();
    if (surface.width != renderWidth || surface.height != renderHeight) {
      surface.width = renderWidth;
      surface.height = renderHeight;
      texture.setLayoutParams(surface);
    }
    texture.setPivotX(0);
    texture.setPivotY(0);
    texture.setScaleX(bounds.width() / renderWidth);
    texture.setScaleY(bounds.height() / renderHeight);
    RectF visible = new RectF(bounds);
    if (visible.intersect(0, 0, host.canvas.getWidth(), host.canvas.getHeight())) {
      play.setTranslationX(visible.centerX() - bounds.centerX());
      play.setTranslationY(visible.centerY() - bounds.centerY());
    }

    int width = Math.max(1, Math.round(bounds.width())),
        height = Math.max(1, Math.round(bounds.height()));
    LayoutParams params = (LayoutParams) frame.getLayoutParams();
    if (params.width != width || params.height != height) {
      params.width = width;
      params.height = height;
      frame.setLayoutParams(params);
    }
    if (frame.getTranslationX() != bounds.left) frame.setTranslationX(bounds.left);
    if (frame.getTranslationY() != bounds.top) frame.setTranslationY(bounds.top);
    if (frame.getVisibility() != VISIBLE) frame.setVisibility(VISIBLE);
    if (changed) sync();
    else if (durationChanged) refreshControls();
  }

  public boolean autoplay() {
    return host.a.prefs.getBoolean(ImageSettings.AUTO_VIDEO, false);
  }

  public void sync() {
    if (closed) return;
    boolean desired =
        !uri.isEmpty()
            && foreground
            && !moving
            && !seeking
            && failure.isEmpty()
            && (requestedPlay || autoplay() && !pausedByUser && !finished);
    if (desired) {
      try {
        if (backend == null)
          backend =
              factory.create(
                  texture,
                  new Events() {
                    public void changed() {
                      if (closed) return;
                      if (loaded && backend != null && backend.ended()) {
                        finished = true;
                        requestedPlay = false;
                        commandedPlay = false;
                        remember();
                      }
                      refreshControls();
                    }

                    public void firstFrame() {
                      if (!closed && loaded) texture.setAlpha(1);
                    }

                    public void size(int w, int h) {
                      if (!closed && loaded) host.videoSize(uri, w, h);
                    }

                    public void failed() {
                      if (!closed && loaded) fail();
                    }

                    public void interrupted() {
                      if (closed || !foreground || !loaded) return;
                      requestedPlay = false;
                      pausedByUser = true;
                      sync();
                      remember();
                    }
                  });
        if (!loaded) {
          loaded = true;
          backend.mute(host.a.prefs.getBoolean("media_muted", false));
          backend.load(uri, savedPosition);
        }
      } catch (RuntimeException | LinkageError failure) {
        fail();
        return;
      }
    }
    if (backend != null && loaded && commandedPlay != desired) {
      commandedPlay = desired;
      backend.play(desired);
    }
    removeCallbacks(ticker);
    if (desired) postDelayed(ticker, 250);
    refreshControls();
  }

  public void fail() {
    if (closed) return;
    remember();
    failure = host.a.s(R.string.video_invalid);
    requestedPlay = false;
    pausedByUser = true;
    stopLoaded();
    controlsVisible = true;
    refreshControls();
  }

  public void togglePlay() {
    if (closed || uri.isEmpty() || !foreground || moving) return;
    if (commandedPlay) {
      requestedPlay = false;
      pausedByUser = true;
    } else {
      if (finished || backend != null && loaded && backend.ended()) {
        savedPosition = 0;
        if (backend != null && loaded) backend.seek(0);
      }
      finished = false;
      failure = "";
      pausedByUser = false;
      requestedPlay = true;
    }
    sync();
    remember();
  }

  public void toggleControls() {
    if (uri.isEmpty()) return;
    controlsVisible = !controlsVisible;
    refreshControls();
  }

  public boolean singleTap(float x, float y) {
    if (uri.isEmpty() || !area.contains(x, y)) return false;
    float radius = host.a.dp(36);
    // Match the last bound button position, even between a resize and the next draw.
    if (Math.abs(x - area.centerX() - play.getTranslationX()) <= radius
        && Math.abs(y - area.centerY() - play.getTranslationY()) <= radius) togglePlay();
    else toggleControls();
    return true;
  }

  public void motionStarted() {
    if (moving) return;
    moving = true;
    requestedPlay = false;
    sync();
    remember();
  }

  public void motionEnded() {
    if (!moving) return;
    moving = false;
    sync();
  }

  public void active(boolean value) {
    foreground = value && !closed;
    if (!foreground) {
      requestedPlay = false;
      remember();
      if (host.a.current != null && uri.equals(host.a.current.uri))
        host.a.store.save(host.a.current);
      stopLoaded();
      if (backend != null) {
        backend.close();
        backend = null;
      }
    } else {
      lastAutoplay = autoplay();
      sync();
    }
    refreshControls();
  }

  public void settingsChanged() {
    boolean next = autoplay();
    if (lastAutoplay && !next) requestedPlay = false;
    lastAutoplay = next;
    sync();
  }

  public long duration() {
    return loaded && backend != null && backend.duration() > 0 ? backend.duration() : knownDuration;
  }

  public void remember() {
    if (uri.isEmpty()) return;
    if (loaded && backend != null) savedPosition = Math.max(0, backend.position());
    states.put(uri, new State(savedPosition, pausedByUser, finished));
    if (host.a.current != null && uri.equals(host.a.current.uri))
      host.a.current.videoPosition = savedPosition;
  }

  public void position(long value) {
    savedPosition = Math.max(0, value);
    finished = false;
    if (loaded && backend != null) backend.seek(savedPosition);
    if (!uri.isEmpty()) states.put(uri, new State(savedPosition, pausedByUser, false));
    if (host.a.current != null) host.a.current.videoPosition = savedPosition;
    refreshControls();
  }

  public void save(DocRef ref) {
    if (!uri.equals(ref.uri)) return;
    remember();
    ref.videoPosition = savedPosition;
  }

  public void stopLoaded() {
    removeCallbacks(ticker);
    commandedPlay = false;
    loaded = false;
    if (backend != null) backend.stop();
    texture.setAlpha(0);
    host.canvas.setKeepScreenOn(false);
  }

  public void reset() {
    remember();
    stopLoaded();
    uri = "";
    failure = "";
    frame.setVisibility(GONE);
  }

  public void refreshControls() {
    boolean playing = backend != null && loaded && backend.playing() && foreground && !moving;
    host.canvas.setKeepScreenOn(playing);
    controls.setVisibility(controlsVisible ? VISIBLE : GONE);
    int playKind = commandedPlay ? 1 : 0;
    if (shownPlay != playKind) {
      shownPlay = playKind;
      play.setImageDrawable(new Symbol(playKind));
      play.setContentDescription(
          host.a.s(commandedPlay ? R.string.video_pause : R.string.video_play));
    }
    boolean muted = host.a.prefs.getBoolean("media_muted", false);
    int soundKind = muted ? 3 : 2;
    if (shownSound != soundKind) {
      shownSound = soundKind;
      sound.setImageDrawable(new Symbol(soundKind));
      sound.setContentDescription(host.a.s(muted ? R.string.video_unmute : R.string.video_mute));
    }
    long position = backend != null && loaded ? backend.position() : savedPosition;
    long duration = duration();
    if (!seeking) {
      String label = clock(position) + " / " + clock(duration);
      if (!label.equals(shownTime)) {
        shownTime = label;
        time.setText(label);
      }
      updating = true;
      progress.setProgress(
          duration > 0 ? (int) Math.min(1000, (double) position * 1000 / duration) : 0);
      updating = false;
    }
    progress.setEnabled(loaded && backend != null && backend.seekable() && duration > 0);
    if (!failure.equals(shownError)) {
      shownError = failure;
      error.setText(failure);
    }
    error.setVisibility(failure.isEmpty() ? GONE : VISIBLE);
  }

  public static String clock(long millis) {
    long seconds = Math.max(0, millis) / 1000;
    return seconds >= 3600
        ? String.format(
            Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
        : String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
  }

  @Override
  public void close() {
    if (closed) return;
    remember();
    closed = true;
    foreground = false;
    stopLoaded();
    if (backend != null) {
      backend.close();
      backend = null;
    }
    states.evictAll();
  }

  public static final class Symbol extends Drawable {
    public final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    public final int kind;

    public Symbol(int kind) {
      this.kind = kind;
      paint.setColor(Color.WHITE);
    }

    @Override
    public void draw(Canvas c) {
      c.save();
      Rect b = getBounds();
      c.translate(b.left, b.top);
      c.scale(b.width() / 24f, b.height() / 24f);
      if (kind == 0) {
        Path p = new Path();
        p.moveTo(6, 3);
        p.lineTo(21, 12);
        p.lineTo(6, 21);
        p.close();
        c.drawPath(p, paint);
      } else if (kind == 1) {
        c.drawRect(5, 3, 10, 21, paint);
        c.drawRect(14, 3, 19, 21, paint);
      } else {
        Path p = new Path();
        p.moveTo(2, 9);
        p.lineTo(6, 9);
        p.lineTo(12, 4);
        p.lineTo(12, 20);
        p.lineTo(6, 15);
        p.lineTo(2, 15);
        p.close();
        c.drawPath(p, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2);
        if (kind == 3) {
          c.drawLine(16, 8, 22, 16, paint);
          c.drawLine(22, 8, 16, 16, paint);
        } else {
          c.drawArc(8, 5, 22, 19, -60, 120, false, paint);
        }
        paint.setStyle(Paint.Style.FILL);
      }
      c.restore();
    }

    @Override
    public void setAlpha(int alpha) {
      paint.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter filter) {
      paint.setColorFilter(filter);
    }

    @Override
    public int getOpacity() {
      return PixelFormat.TRANSLUCENT;
    }
  }

  public static final class ExoBackend implements Backend {
    public final ExoPlayer player;
    public String currentUri = "";

    public ExoBackend(TextureView texture, Events events) {
      DefaultLoadControl load =
          new DefaultLoadControl.Builder()
              .setBufferDurationsMsForLocalPlayback(1000, 5000, 250, 500)
              .setBufferDurationsMsForStreaming(1000, 5000, 250, 500)
              .setTargetBufferBytes(12 * 1024 * 1024)
              .setPrioritizeTimeOverSizeThresholdsForLocalPlayback(false)
              .setPrioritizeTimeOverSizeThresholdsForStreaming(false)
              .setBackBuffer(0, false)
              .build();
      player =
          new ExoPlayer.Builder(
                  texture.getContext(),
                  new DefaultRenderersFactory(texture.getContext()).setEnableDecoderFallback(true))
              .setLoadControl(load)
              .build();
      player.setWakeMode(C.WAKE_MODE_NONE);
      player.setAudioAttributes(
          new AudioAttributes.Builder()
              .setUsage(C.USAGE_MEDIA)
              .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
              .build(),
          true);
      player.setHandleAudioBecomingNoisy(true);
      player.setTrackSelectionParameters(
          player
              .getTrackSelectionParameters()
              .buildUpon()
              .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
              .build());
      player.setVideoTextureView(texture);
      player.addListener(
          new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
              events.changed();
            }

            @Override
            public void onIsPlayingChanged(boolean playing) {
              events.changed();
            }

            @Override
            public void onPlayWhenReadyChanged(boolean ready, int reason) {
              if (!ready
                  && (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
                      || reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY))
                events.interrupted();
            }
          });
      player.addAnalyticsListener(
          new androidx.media3.exoplayer.analytics.AnalyticsListener() {
            public boolean current(EventTime event) {
              if (currentUri.isEmpty()) return false;
              if (event.timeline.isEmpty()) {
                MediaItem item = player.getCurrentMediaItem();
                return item != null && currentUri.equals(item.mediaId);
              }
              return event.windowIndex >= 0
                  && event.windowIndex < event.timeline.getWindowCount()
                  && currentUri.equals(
                      event.timeline.getWindow(event.windowIndex, new Timeline.Window())
                          .mediaItem
                          .mediaId);
            }

            @Override
            public void onPlayerError(EventTime event, PlaybackException error) {
              if (current(event)) events.failed();
            }

            @Override
            public void onRenderedFirstFrame(EventTime event, Object output, long time) {
              if (current(event)) events.firstFrame();
            }

            @Override
            public void onVideoSizeChanged(EventTime event, VideoSize size) {
              if (current(event))
                events.size(
                    Math.max(1, Math.round(size.width * size.pixelWidthHeightRatio)), size.height);
            }
          });
    }

    public void load(String uri, long position) {
      Uri parsed = Uri.parse(uri);
      if (!"file".equals(parsed.getScheme()) && !"content".equals(parsed.getScheme()))
        throw new IllegalArgumentException("Local clips only");
      currentUri = uri;
      player.setMediaItem(new MediaItem.Builder().setUri(parsed).setMediaId(uri).build(), position);
      player.prepare();
    }

    public void play(boolean value) {
      player.setPlayWhenReady(value);
    }

    public void seek(long position) {
      player.seekTo(position);
    }

    public long position() {
      return Math.max(0, player.getCurrentPosition());
    }

    public long duration() {
      return Math.max(0, player.getDuration());
    }

    public boolean playing() {
      return player.isPlaying();
    }

    public boolean ended() {
      return player.getPlaybackState() == Player.STATE_ENDED;
    }

    public boolean seekable() {
      return player.isCurrentMediaItemSeekable();
    }

    public void mute(boolean value) {
      player.setVolume(value ? 0 : 1);
    }

    public void stop() {
      currentUri = "";
      player.pause();
      player.stop();
      player.clearMediaItems();
    }

    public void close() {
      player.release();
    }
  }
}
