package app.reader404;

import android.content.*;
import android.os.*;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/** FD-only IPC: the isolated process receives neither a document URI nor cache paths. */
final class MobiConverter {
  private static final ReentrantLock LOCK = new ReentrantLock();

  interface Factory {
    String convert(Context context, File input) throws Exception;
  }

  static String convert(Context context, File input) throws Exception {
    String fingerprint = OcrModels.hash(input, () -> Thread.currentThread().isInterrupted());
    LOCK.lockInterruptibly();
    File output = null;
    try {
      output = File.createTempFile("kindle-", ".epub", context.getCacheDir());
      run(context.getApplicationContext(), input, output);
      if (Thread.currentThread().isInterrupted()) throw new CancellationException();
      Files.move(output.toPath(), input.toPath(), StandardCopyOption.REPLACE_EXISTING);
      return fingerprint;
    } finally {
      if (output != null) output.delete();
      LOCK.unlock();
    }
  }

  static void run(Context context, File input, File output) throws Exception {
    CountDownLatch done = new CountDownLatch(1);
    AtomicInteger status = new AtomicInteger(5);
    String token = UUID.randomUUID().toString();
    Messenger[] remote = new Messenger[1];
    Handler main = new Handler(Looper.getMainLooper());
    Messenger reply =
        new Messenger(
            new Handler(
                Looper.getMainLooper(),
                message -> {
                  if (token.equals(message.getData().getString("token"))) {
                    status.set(message.arg1);
                    done.countDown();
                  }
                  return true;
                }));
    ServiceConnection connection =
        new ServiceConnection() {
          @Override
          public void onServiceConnected(ComponentName name, IBinder binder) {
            remote[0] = new Messenger(binder);
            try (ParcelFileDescriptor in =
                    ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY);
                ParcelFileDescriptor out =
                    ParcelFileDescriptor.open(
                        output,
                        ParcelFileDescriptor.MODE_WRITE_ONLY
                            | ParcelFileDescriptor.MODE_TRUNCATE)) {
              Message message = Message.obtain(null, MobiDecodeService.DECODE);
              Bundle data = new Bundle();
              data.putString("token", token);
              data.putParcelable("input", in);
              data.putParcelable("output", out);
              message.setData(data);
              message.replyTo = reply;
              remote[0].send(message);
            } catch (IOException | RemoteException | RuntimeException failure) {
              done.countDown();
            }
          }

          @Override
          public void onServiceDisconnected(ComponentName name) {
            done.countDown();
          }

          @Override
          public void onBindingDied(ComponentName name) {
            done.countDown();
          }

          @Override
          public void onNullBinding(ComponentName name) {
            done.countDown();
          }
        };
    boolean bound =
        context.bindService(
            new Intent(context, MobiDecodeService.class), connection, Context.BIND_AUTO_CREATE);
    if (!bound) throw new IOException("book_engine");
    boolean completed = false;
    try {
      completed = done.await(100, TimeUnit.SECONDS);
      if (!completed) throw new IOException("book_timeout");
      String error = error(status.get());
      if (error != null) throw new IOException(error);
    } finally {
      // Main-thread ordering ensures cancellation is sent before unbind, even during binding.
      main.post(
          () -> {
            if (!completedStatus(status, done)) {
              Messenger decoder = remote[0];
              if (decoder != null) {
                Message cancel = Message.obtain(null, MobiDecodeService.CANCEL);
                Bundle b = new Bundle();
                b.putString("token", token);
                cancel.setData(b);
                try {
                  decoder.send(cancel);
                } catch (RemoteException ignored) {
                }
              }
            }
            try {
              context.unbindService(connection);
            } catch (IllegalArgumentException ignored) {
            }
          });
    }
  }

  private static boolean completedStatus(AtomicInteger status, CountDownLatch done) {
    return done.getCount() == 0 && status.get() != 5;
  }

  static String error(int code) {
    return switch (code) {
      case 0 -> null;
      case 1 -> "book_invalid";
      case 2 -> "book_drm";
      case 3 -> "book_limit";
      case 4 -> "book_fixed_layout";
      default -> "book_engine";
    };
  }
}
