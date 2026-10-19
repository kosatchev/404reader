package app.reader404;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.json.*;

/** Installs only the selected bundled profile, validating each model before publication. */
final class OcrModels {
  private final Context context;
  private final JSONObject manifest;

  OcrModels(Context context) throws IOException {
    this.context = context.getApplicationContext();
    try {
      manifest =
          new JSONObject(
              new String(
                  TextCodec.read(context.getAssets().open("ocr/models.json"), 65536),
                  StandardCharsets.UTF_8));
    } catch (JSONException e) {
      throw new IOException("ocr_models", e);
    }
  }

  List<JSONObject> files(OcrProfile profile) {
    try {
      List<JSONObject> result = new ArrayList<>();
      JSONArray files = manifest.getJSONArray("models");
      for (int i = 0; i < files.length(); i++) {
        JSONObject file = files.getJSONObject(i);
        if (profile.id.equals(file.getString("profile"))) result.add(file);
      }
      if (result.size() != 2) throw new IllegalStateException("ocr_models");
      return result;
    } catch (JSONException e) {
      throw new IllegalStateException("ocr_models", e);
    }
  }

  String revision(OcrProfile profile) {
    StringBuilder input = new StringBuilder("t4a-4.9.0-lstm-layout1-");
    for (JSONObject file : files(profile)) input.append(file.optString("sha256"));
    return hex(digest(input.toString().getBytes(StandardCharsets.UTF_8))).substring(0, 24);
  }

  File install(OcrProfile profile, BooleanSupplier cancelled) throws IOException {
    synchronized (OcrModels.class) {
      File root =
          new File(context.getFilesDir(), "ocr-models/" + profile.id + "-" + revision(profile));
      File data = new File(root, "tessdata");
      if (!data.isDirectory() && !data.mkdirs()) throw new IOException("ocr_models");
      for (JSONObject file : files(profile)) {
        check(cancelled);
        String name = file.optString("language") + ".traineddata",
            expected = file.optString("sha256");
        File target = new File(data, name);
        if (target.length() == file.optLong("bytes") && hash(target, cancelled).equals(expected))
          continue;
        File temp = File.createTempFile("model-", ".part", data);
        try (InputStream in = context.getAssets().open(file.optString("asset"));
            OutputStream out = new FileOutputStream(temp)) {
          byte[] buffer = new byte[32768];
          int n;
          while ((n = in.read(buffer)) != -1) {
            check(cancelled);
            out.write(buffer, 0, n);
          }
        } catch (Throwable t) {
          temp.delete();
          throw t;
        }
        try {
          check(cancelled);
          if (temp.length() != file.optLong("bytes") || !hash(temp, cancelled).equals(expected))
            throw new IOException("ocr_models");
          Files.move(
              temp.toPath(),
              target.toPath(),
              StandardCopyOption.ATOMIC_MOVE,
              StandardCopyOption.REPLACE_EXISTING);
        } finally {
          temp.delete();
        }
      }
      return root;
    }
  }

  static void check(BooleanSupplier cancelled) {
    if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
      throw new java.util.concurrent.CancellationException();
  }

  static MessageDigest sha() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  static String hex(byte[] bytes) {
    StringBuilder s = new StringBuilder();
    for (byte b : bytes) s.append(String.format(Locale.ROOT, "%02x", b & 255));
    return s.toString();
  }

  static byte[] digest(byte[] data) {
    return sha().digest(data);
  }

  static String hash(File file, BooleanSupplier cancelled) throws IOException {
    MessageDigest digest = sha();
    try (InputStream in = new FileInputStream(file)) {
      byte[] buffer = new byte[32768];
      int n;
      while ((n = in.read(buffer)) != -1) {
        check(cancelled);
        digest.update(buffer, 0, n);
      }
    }
    return hex(digest.digest());
  }
}
