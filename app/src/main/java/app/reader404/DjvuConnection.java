package app.reader404;

import android.content.*;
import android.os.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Blocking worker API over Messenger. Pixel/text payloads travel through bounded cache FDs. */
final class DjvuConnection implements AutoCloseable {
  static final int RESULT_LIMIT = 8 * 1024 * 1024;
  final Context context;
  final Handler main = new Handler(Looper.getMainLooper());
  final String document = UUID.randomUUID().toString();
  final CountDownLatch connected = new CountDownLatch(1);
  final ConcurrentHashMap<String, Reply> pending = new ConcurrentHashMap<>();
  final AtomicBoolean closed = new AtomicBoolean();
  volatile Messenger remote;
  volatile boolean dead, bound;

  static final class Reply {
    final CountDownLatch done = new CountDownLatch(1);
    volatile int status = -4;
  }

  final Messenger replies =
      new Messenger(
          new Handler(
              Looper.getMainLooper(),
              message -> {
                Reply reply = pending.get(message.getData().getString("request", ""));
                if (reply != null) {
                  reply.status = message.arg1;
                  reply.done.countDown();
                }
                return true;
              }));
  final ServiceConnection connection =
      new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
          remote = new Messenger(binder);
          connected.countDown();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
          died();
        }

        @Override
        public void onBindingDied(ComponentName name) {
          died();
        }

        @Override
        public void onNullBinding(ComponentName name) {
          died();
        }
      };

  DjvuConnection(Context context) throws IOException {
    this.context = context.getApplicationContext();
    if (Looper.myLooper() == Looper.getMainLooper())
      throw new IllegalStateException("DjVu must open on a worker");
    try {
      bound =
          this.context.bindService(
              new Intent(this.context, DjvuDecodeService.class),
              connection,
              Context.BIND_AUTO_CREATE);
      if (!bound || !connected.await(15, TimeUnit.SECONDS) || dead)
        throw new IOException("djvu_engine");
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      close();
      throw new CancellationException();
    } catch (IOException | RuntimeException failure) {
      close();
      throw failure;
    }
  }

  void died() {
    dead = true;
    connected.countDown();
    for (Reply reply : pending.values()) reply.done.countDown();
  }

  synchronized byte[] request(int operation, File input, int... args) throws IOException {
    if (closed.get() || dead || remote == null) throw new IOException("djvu_engine");
    File output = File.createTempFile("djvu-ipc-", ".data", context.getCacheDir());
    String request = UUID.randomUUID().toString();
    Reply wait = new Reply();
    pending.put(request, wait);
    try (ParcelFileDescriptor in =
            input == null
                ? null
                : ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY);
        ParcelFileDescriptor out =
            ParcelFileDescriptor.open(
                output,
                ParcelFileDescriptor.MODE_WRITE_ONLY | ParcelFileDescriptor.MODE_TRUNCATE)) {
      Message message = Message.obtain(null, operation);
      Bundle data = new Bundle();
      data.putString("document", document);
      data.putString("request", request);
      data.putIntArray("args", args);
      if (in != null) data.putParcelable("input", in);
      data.putParcelable("output", out);
      message.setData(data);
      message.replyTo = replies;
      remote.send(message);
      if (!wait.done.await(100, TimeUnit.SECONDS)) {
        close();
        throw new IOException("djvu_timeout");
      }
      if (closed.get() || dead) throw new IOException("djvu_engine");
      if (wait.status != 0) throw new IOException(error(wait.status));
      if (output.length() > RESULT_LIMIT) throw new IOException("djvu_limit");
      return Files.readAllBytes(output.toPath());
    } catch (RemoteException failure) {
      died();
      throw new IOException("djvu_engine", failure);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      close();
      throw new CancellationException();
    } finally {
      pending.remove(request);
      output.delete();
    }
  }

  static String error(int status) {
    return switch (status) {
      case -1 -> "djvu_invalid";
      case -2 -> "djvu_limit";
      case -3 -> "djvu_indirect";
      default -> "djvu_engine";
    };
  }

  @Override
  public void close() {
    if (!closed.compareAndSet(false, true)) return;
    for (Reply reply : pending.values()) reply.done.countDown();
    // Never wait for a callback here: stale Prepared results can be discarded on the UI thread.
    main.post(
        () -> {
          if (remote != null && !dead) {
            Message message = Message.obtain(null, 4);
            Bundle data = new Bundle();
            data.putString("document", document);
            data.putIntArray("args", new int[7]);
            message.setData(data);
            try {
              remote.send(message);
            } catch (RemoteException ignored) {
            }
          }
          if (bound)
            try {
              context.unbindService(connection);
            } catch (IllegalArgumentException ignored) {
            }
          bound = false;
        });
  }
}
