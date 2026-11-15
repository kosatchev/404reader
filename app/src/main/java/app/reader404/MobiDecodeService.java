package app.reader404;

import android.app.Service;
import android.content.Intent;
import android.os.*;
import java.util.concurrent.*;

/** Untrusted Kindle bytes are decoded with no app UID, storage or network permissions. */
public final class MobiDecodeService extends Service {
  static final int DECODE = 1, CANCEL = 2;
  final Handler main = new Handler(Looper.getMainLooper());
  final ExecutorService worker = Executors.newSingleThreadExecutor();
  String active = "";
  final Messenger incoming = new Messenger(new Handler(Looper.getMainLooper(), this::receive));

  boolean receive(Message message) {
    Bundle b = message.getData();
    b.setClassLoader(ParcelFileDescriptor.class.getClassLoader());
    String token = b.getString("token", "");
    if (message.what == CANCEL) {
      if (!token.isEmpty() && active.equals(token))
        android.os.Process.killProcess(android.os.Process.myPid());
      return true;
    }
    if (message.what != DECODE) return false;
    ParcelFileDescriptor input = b.getParcelable("input"), output = b.getParcelable("output");
    Messenger reply = message.replyTo;
    if (input == null || output == null || reply == null || token.isEmpty() || !active.isEmpty()) {
      close(input);
      close(output);
      respond(reply, token, 5);
      return true;
    }
    active = token;
    Runnable deadline =
        () -> {
          if (active.equals(token)) android.os.Process.killProcess(android.os.Process.myPid());
        };
    main.postDelayed(deadline, 90000);
    worker.execute(
        () -> {
          int code = 5;
          try {
            code = MobiNative.convert(input.getFd(), output.getFd());
          } catch (LinkageError | RuntimeException failure) {
            code = 5;
          } finally {
            close(input);
            close(output);
          }
          int result = code;
          main.post(
              () -> {
                main.removeCallbacks(deadline);
                active = "";
                respond(reply, token, result);
              });
        });
    return true;
  }

  static void close(ParcelFileDescriptor fd) {
    if (fd != null)
      try {
        fd.close();
      } catch (java.io.IOException ignored) {
      }
  }

  static void respond(Messenger reply, String token, int code) {
    if (reply == null) return;
    Message message = Message.obtain(null, DECODE, code, 0);
    Bundle b = new Bundle();
    b.putString("token", token);
    message.setData(b);
    try {
      reply.send(message);
    } catch (RemoteException ignored) {
    }
  }

  @Override
  public IBinder onBind(Intent intent) {
    return incoming.getBinder();
  }

  @Override
  public boolean onUnbind(Intent intent) {
    if (!active.isEmpty()) android.os.Process.killProcess(android.os.Process.myPid());
    return false;
  }

  @Override
  public void onDestroy() {
    worker.shutdownNow();
    super.onDestroy();
  }
}
