package app.reader404;

import app.reader404.reader.PageZoom;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.view.*;
import java.io.*;
import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Benchmark-only: injected into isolated release copies, never the shipped source set. */
public final class BenchProvider extends ContentProvider {
  private final Handler main = new Handler(Looper.getMainLooper());
  private volatile Activity active;
  private final long created = SystemClock.uptimeMillis();
  private volatile long readyMs = -1;
  private final List<Long> frames = new ArrayList<>();
  private File fixtures;
  private static Object field(Object object, String name) throws Exception {
    Field f = object.getClass().getDeclaredField(name);
    f.setAccessible(true);
    return f.get(object);
  }
  @Override public boolean onCreate() {
    fixtures = new File(getContext().getFilesDir(), "benchmark-fixtures");
    ((Application)getContext().getApplicationContext()).registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
      @Override public void onActivityCreated(Activity a, Bundle state) {
        if (!a.getClass().getName().equals("app.reader404.MainActivity")) return;
        a.getWindow().addOnFrameMetricsAvailableListener((window, metrics, dropped) -> {
          synchronized(frames) { if (frames.size() < 20000) frames.add(metrics.getMetric(FrameMetrics.TOTAL_DURATION)); }
        }, main);
      }
      @Override public void onActivityResumed(Activity a) {
        if (!a.getClass().getName().equals("app.reader404.MainActivity")) return;
        active = a;
        main.post(new Runnable() { public void run() {
          if (active != a || a.isDestroyed()) return;
          try { if ((boolean)field(a, "ready")) { if (readyMs < 0) readyMs = SystemClock.uptimeMillis() - created; return; } }
          catch (Exception e) { throw new IllegalStateException(e); }
          main.postDelayed(this, 16);
        }});
      }
      @Override public void onActivityPaused(Activity a) { if (active == a) active = null; }
      @Override public void onActivityDestroyed(Activity a) { if (active == a) active = null; }
      @Override public void onActivityStarted(Activity a) {}
      @Override public void onActivityStopped(Activity a) {}
      @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    });
    return true;
  }
  private void copy(String asset, File destination) throws IOException {
    destination.getParentFile().mkdirs();
    try (InputStream in = getContext().getAssets().open("benchmark/" + asset); OutputStream out = new FileOutputStream(destination)) {
      byte[] data = new byte[16384]; int count;
      while ((count = in.read(data)) >= 0) out.write(data, 0, count);
    }
  }
  private <T> T ui(Callable<T> command) throws Exception {
    FutureTask<T> task = new FutureTask<>(command);
    main.post(task); return task.get(20, TimeUnit.SECONDS);
  }
  private Activity foreground() {
    Activity a = active;
    if (a == null || a.isDestroyed() || !a.hasWindowFocus()) throw new IllegalStateException("Benchmark window is not in the foreground");
    return a;
  }
  private void event(Activity a, long start, int action, float[][] points) {
    int count = points.length;
    MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
    MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
    for (int i = 0; i < count; i++) {
      properties[i] = new MotionEvent.PointerProperties(); properties[i].id = i; properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
      coords[i] = new MotionEvent.PointerCoords(); coords[i].x = points[i][0]; coords[i].y = points[i][1]; coords[i].pressure = 1; coords[i].size = 1;
    }
    MotionEvent e = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, count, properties, coords, 0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
    try { a.dispatchTouchEvent(e); } finally { e.recycle(); }
  }
  private void gesture(boolean pinch) {
    Activity a = foreground(); View view = a.getWindow().getDecorView();
    float w = view.getWidth(), h = view.getHeight(); long start = SystemClock.uptimeMillis();
    event(a, start, MotionEvent.ACTION_DOWN, new float[][]{{w*.4f,h*.6f}});
    if (pinch) {
      main.postDelayed(() -> { if (active == a) event(a,start,MotionEvent.ACTION_POINTER_DOWN | (1<<8),new float[][]{{w*.4f,h*.6f},{w*.6f,h*.6f}}); }, 20);
    }
    for (int i = 1; i <= 18; i++) {
      final float fraction = i/18f;
      main.postDelayed(() -> {
        if (active != a) return;
        float[][] points = pinch ? new float[][]{{w*(.4f-.22f*fraction),h*.6f},{w*(.6f+.22f*fraction),h*.6f}} : new float[][]{{w*.4f,h*(.6f-.35f*fraction)}};
        event(a,start,MotionEvent.ACTION_MOVE,points);
      }, 20+i*16);
    }
    main.postDelayed(() -> {
      if (active != a) return;
      if (pinch) event(a,start,MotionEvent.ACTION_POINTER_UP | (1<<8),new float[][]{{w*.18f,h*.6f},{w*.82f,h*.6f}});
      event(a,start,MotionEvent.ACTION_UP,new float[][]{{w*(pinch?.18f:.4f),h*(pinch?.6f:.25f)}});
    }, 340);
  }
  @Override public Bundle call(String method, String arg, Bundle extras) {
    try {
      JSONObject result = new JSONObject();
      if (method.equals("prepare")) {
        File marker = new File(fixtures,"ready");
        if (!marker.isFile()) {
          copy("reader.pdf",new File(fixtures,"reader.pdf"));
          copy("solid5.cbr",new File(fixtures,"solid5.cbr"));
          copy("large.png",new File(fixtures,"large/1.png"));
          for (int i=1;i<=1000;i++) copy("2.jpg",new File(fixtures,"media/"+i+".jpg"));
          copy("2.mp4",new File(fixtures,"media/1001.mp4"));
          copy("15.gif",new File(fixtures,"media/1002.gif"));
          marker.createNewFile();
        }
        getContext().getSharedPreferences("preferences",Context.MODE_PRIVATE).edit().putBoolean("media_autoplay_video",true).putBoolean("media_autoplay_animation",true).putBoolean("media_muted",true).commit();
        result.put("directory",fixtures.getAbsolutePath()).put("mediaEntries",1002);
      } else if (method.equals("fit")) {
        ui(() -> {
          Object canvas = field(field(foreground(), "readerSession"), "canvas");
          Class<?> mode = Class.forName("app.reader404.reader.PageZoom$Mode");
          java.lang.reflect.Method zoomTo = canvas.getClass().getDeclaredMethod("zoomTo", mode);
          zoomTo.setAccessible(true);
          zoomTo.invoke(canvas, mode.getField("FIT").get(null));
          return null;
        });
      } else if (method.equals("reset")) {
        synchronized(frames) { frames.clear(); }
      } else if (method.equals("scroll") || method.equals("pinch")) {
        ui(() -> { gesture(method.equals("pinch")); return null; });
      } else if (method.equals("rotate")) {
        ui(() -> { Activity a=foreground(); a.setRequestedOrientation(Integer.parseInt(arg)); return null; });
      } else if (!method.equals("metrics")) throw new IllegalArgumentException(method);
      if (method.equals("metrics")) {
        List<Long> sample; synchronized(frames) { sample=new ArrayList<>(frames); }
        Collections.sort(sample);
        Debug.MemoryInfo memory = new Debug.MemoryInfo(); Debug.getMemoryInfo(memory);
        result.put("readyMs",readyMs).put("frames",sample.size()).put("pssKb",memory.getTotalPss()).put("nativeHeapBytes",Debug.getNativeHeapAllocatedSize());
        result.put("javaHeapBytes",Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory());
        result.put("frameP50Ms",sample.isEmpty()?0:sample.get((sample.size()-1)/2)/1e6).put("frameP95Ms",sample.isEmpty()?0:sample.get((int)((sample.size()-1)*.95))/1e6);
        result.put("over16_67Ms",sample.stream().filter(n->n>16666667L).count());
        result.put("orientation",getContext().getResources().getConfiguration().orientation);
        result.put("foreground",active != null);
        result.put("documentReady",ui(() -> active != null && !active.isDestroyed() && (boolean)field(active,"ready")));
        result.put("viewportZoom", ui(() -> {
          if (active == null || !(boolean)field(active,"ready")) return -1f;
          return ((Number)field(field(field(active,"readerSession"),"canvas"),"zoom")).floatValue();
        }));
      }
      Bundle answer = new Bundle(); answer.putString("result",result.toString()); return answer;
    } catch (Exception e) { throw new IllegalStateException(e); }
  }
  @Override public Cursor query(Uri u,String[]p,String s,String[]a,String o) { throw new UnsupportedOperationException(); }
  @Override public String getType(Uri u) { return null; }
  @Override public Uri insert(Uri u,ContentValues v) { throw new UnsupportedOperationException(); }
  @Override public int delete(Uri u,String s,String[]a) { throw new UnsupportedOperationException(); }
  @Override public int update(Uri u,ContentValues v,String s,String[]a) { throw new UnsupportedOperationException(); }
}
