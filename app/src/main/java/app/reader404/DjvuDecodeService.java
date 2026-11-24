package app.reader404;

import android.app.Service;
import android.content.Intent;
import android.os.*;
import java.util.*;
import java.util.concurrent.*;

/** A persistent, FD-only decoder; no application UID, storage paths or network permissions. */
public final class DjvuDecodeService extends Service {
  final Handler main = new Handler(Looper.getMainLooper());
  // Serial across service recreation too: djvudec's initialization and allocator accounting
  // are process-wide. A new binding must not race an old instance finishing cleanup.
  static final ExecutorService worker = Executors.newSingleThreadExecutor();
  volatile boolean destroyed;
  final Map<String, Long> documents = new HashMap<>(); // worker confined
  final Messenger incoming = new Messenger(new Handler(Looper.getMainLooper(), this::receive));

  boolean receive(Message message) {
    Bundle data = message.getData();
    data.setClassLoader(ParcelFileDescriptor.class.getClassLoader());
    String document = data.getString("document", ""), request = data.getString("request", "");
    int operation = message.what;
    ParcelFileDescriptor input = data.getParcelable("input"), output = data.getParcelable("output");
    int[] args = data.getIntArray("args");
    Messenger reply = message.replyTo;
    if (destroyed
        || document.isEmpty()
        || operation < 1
        || operation > 4
        || operation != 4 && output == null
        || operation == 1 && input == null
        || args == null
        || args.length != 7) {
      MobiDecodeService.close(input);
      MobiDecodeService.close(output);
      respond(reply, request, -4);
      return true;
    }
    worker.execute(
        () -> {
          Runnable watchdog = () -> android.os.Process.killProcess(android.os.Process.myPid());
          main.postDelayed(watchdog, 90000);
          int status = -4;
          try {
            Long handle = documents.get(document);
            if (operation == 1) {
              status = documents.size() >= 3 ? -2 : -1;
              if (handle == null && documents.size() < 3) {
                long opened = DjvuNative.run(1, 0, input.getFd(), output.getFd(), args);
                if (isNativeHandle(opened)) {
                  documents.put(document, opened);
                  status = 0;
                } else status = (int) opened;
              }
            } else if (operation == 4) {
              if (handle != null) {
                DjvuNative.run(4, handle, -1, -1, args);
                documents.remove(document);
              }
              status = 0;
            } else if (handle != null)
              status = (int) DjvuNative.run(operation, handle, -1, output.getFd(), args);
          } catch (LinkageError | RuntimeException failure) {
            status = -4;
          } finally {
            MobiDecodeService.close(input);
            MobiDecodeService.close(output);
            main.removeCallbacks(watchdog);
          }
          respond(reply, request, status);
        });
    return true;
  }

  static boolean isNativeHandle(long value) {
    // Android ARM64 heap pointers may have a nonzero top-byte tag and be negative
    // as Java longs. Preserve every bit; only the protocol's error sentinels fail.
    return value > 0 || value < -4;
  }

  static void respond(Messenger reply, String request, int status) {
    if (reply == null) return;
    Message response = Message.obtain(null, 1, status, 0);
    Bundle data = new Bundle();
    data.putString("request", request);
    response.setData(data);
    try {
      reply.send(response);
    } catch (RemoteException ignored) {
    }
  }

  @Override
  public IBinder onBind(Intent intent) {
    return incoming.getBinder();
  }

  @Override
  public void onDestroy() {
    destroyed = true;
    // Drain accepted operations, then release all abandoned documents. Do not kill a
    // process that Android may already be reusing for another binding.
    worker.execute(
        () -> {
          for (long handle : documents.values()) {
            try {
              DjvuNative.run(4, handle, -1, -1, new int[7]);
            } catch (LinkageError | RuntimeException ignored) {
            }
          }
          documents.clear();
        });
    super.onDestroy();
  }
}
