package app.reader404;

import android.app.Instrumentation;
import android.content.res.AssetManager;
import android.os.Build;
import android.os.Debug;
import java.io.*;
import java.lang.reflect.*;
import java.nio.file.Files;
import java.security.*;
import java.util.*;
import org.json.*;

/** The same test APK measures both engines with the QA home activity in the foreground. */
final class RarBenchmark {
  private record Sample(String archive, LinkedHashMap<String, String> hashes, boolean comic) {}
  private final Instrumentation runner;
  private final boolean port;
  private final Constructor<?> constructor;
  private final Method entries, extract, name;

  private RarBenchmark(Instrumentation runner) throws Exception {
    this.runner = runner;
    Class<?> archive;
    boolean found;
    try { archive = Class.forName("app.reader404.formats.rar.RarArchive"); found = true; }
    catch (ClassNotFoundException old) { archive = Class.forName("com.github.junrar.Archive"); found = false; }
    port = found;
    constructor = archive.getConstructor(File.class);
    entries = archive.getMethod(port ? "entries" : "getFileHeaders");
    Class<?> entry = Class.forName(port ? "app.reader404.formats.rar.RarEntry" : "com.github.junrar.rarfile.FileHeader");
    extract = archive.getMethod(port ? "extract" : "extractFile", port ? int.class : entry, OutputStream.class);
    name = entry.getMethod(port ? "name" : "getFileName");
  }

  static void run(Instrumentation runner, String selected) throws Exception { new RarBenchmark(runner).run(selected); }

  private void run(String selected) throws Exception {
    File work = new File(runner.getTargetContext().getCacheDir(), "rar-benchmark");
    if (!work.isDirectory() && !work.mkdirs()) throw new IOException("Cannot create benchmark directory");
    JSONObject result = new JSONObject();
    result.put("engine", port ? "rars Java 0.13.3 port" : "Junrar 8.1.2");
    result.put("device", Build.MODEL); result.put("sdk", Build.VERSION.SDK_INT);
    result.put("archiveSelection", selected);
    result.put("method", "QA home activity in foreground; two warmups, ten samples; decode and SHA-256; same test APK and inputs for both engines.");
    result.put("limits", "Original CBRs and synthetic codec/stress payloads; PSS and Java heap sampled between runs include UI and garbage; CPU time is not an energy measurement.");
    JSONArray timings = new JSONArray();
    List<Sample> samples = new ArrayList<>();
    for (String file : new String[] {"reader4.cbr", "reader5.cbr", "solid4.cbr", "solid5.cbr",
        "reader7.cbr", "solid7.cbr", "mixed57.cbr", "compat7.cbr", "fractional7.cbr"}) {
      LinkedHashMap<String,String> hashes = new LinkedHashMap<>();
      for (String page : new String[] {"pages/1.png", "pages/2.png", "pages/11.png"}) {
        try (InputStream source = runner.getTargetContext().getAssets().open("comics/" + page)) {
          hashes.put(page, digest(source));
        }
      }
      samples.add(new Sample(file, hashes, true));
    }
    JSONObject provenance;
    try (InputStream input = runner.getContext().getAssets().open("provenance.json")) {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      for (int count; (count = input.read(buffer)) != -1;) bytes.write(buffer, 0, count);
      provenance = new JSONObject(bytes.toString("UTF-8"));
    }
    for (String file : new String[] {"ppmd-solid.rar", "ppmd-lorem.rar", "filter4-e8.rar", "modern5-normal.rar"}) {
      LinkedHashMap<String,String> hashes = new LinkedHashMap<>();
      JSONArray files = provenance.getJSONArray("files");
      for (int i = 0; i < files.length(); i++) {
        JSONObject item = files.getJSONObject(i);
        if (file.equals(item.getString("archive"))) hashes.put(item.getString("member").replace('\\','/'), item.getString("expectedSha256"));
      }
      if (hashes.isEmpty()) throw new AssertionError("No benchmark references: " + file);
      samples.add(new Sample(file, hashes, false));
    }
    boolean external = Arrays.asList("large4.cbr", "large5.cbr", "large4solid.cbr", "large5solid.cbr").contains(selected);
    File externalDirectory = new File(runner.getTargetContext().getFilesDir(), "rar-benchmark-inputs");
    if (external) {
      JSONObject manifest = new JSONObject(new String(Files.readAllBytes(new File(externalDirectory, "provenance.json").toPath()),
          java.nio.charset.StandardCharsets.UTF_8));
      LinkedHashMap<String,String> hashes = new LinkedHashMap<>();
      for (String member : new String[] {"1.png", "2.png", "3.png"}) hashes.put(member, manifest.getJSONObject("members").getString(member));
      samples.add(new Sample(selected, hashes, false));
    }
    try {
      for (Sample sample : samples) {
        if (!selected.isEmpty() && !selected.equals(sample.archive)) continue;
        File file = new File(external ? externalDirectory : work, sample.archive);
        AssetManager assets = sample.comic ? runner.getTargetContext().getAssets() : runner.getContext().getAssets();
        if (!external) try (InputStream source = assets.open((sample.comic ? "comics/" : "") + sample.archive);
             OutputStream output = new FileOutputStream(file)) {
          byte[] bytes = new byte[65536];
          for (int n; (n = source.read(bytes)) != -1;) output.write(bytes,0,n);
        }
        for (boolean late : new boolean[] {false, true}) {
          long[] wall = new long[10], cpu = new long[10], opening = new long[10];
          long heap = 0, pss = 0;
          for (int run = -2; run < 10; run++) {
            long start = System.nanoTime(), cpuStart = Debug.threadCpuTimeNanos();
            long opened;
            try (AutoCloseable archive = (AutoCloseable) constructor.newInstance(file)) {
              @SuppressWarnings("unchecked") List<Object> headers = (List<Object>) entries.invoke(archive);
              opened = System.nanoTime() - start;
              if (headers.size() != sample.hashes.size()) throw new AssertionError("Member count: " + sample.archive);
              for (int index = late ? headers.size() - 1 : 0; index < headers.size(); index++) {
                Object header = headers.get(index);
                String member = ((String) name.invoke(header)).replace('\\','/');
                MessageDigest hash = MessageDigest.getInstance("SHA-256");
                try (OutputStream sink = new DigestOutputStream(new OutputStream() {
                    @Override public void write(int b) { }
                    @Override public void write(byte[] bytes, int offset, int count) { }
                  }, hash)) {
                  invoke(extract, archive, port ? index : header, sink);
                }
                if (!hex(hash.digest()).equals(sample.hashes.get(member))) throw new AssertionError("Decoded bytes differ: " + sample.archive + "/" + member);
              }
              if (run >= 0) {
                wall[run] = System.nanoTime() - start;
                cpu[run] = Debug.threadCpuTimeNanos() - cpuStart;
                opening[run] = opened;
                Runtime runtime = Runtime.getRuntime();
                heap = Math.max(heap, runtime.totalMemory() - runtime.freeMemory());
                pss = Math.max(pss, Debug.getPss());
              }
            }
          }
          Arrays.sort(wall); Arrays.sort(cpu); Arrays.sort(opening);
          timings.put(new JSONObject().put("archive",sample.archive).put("mode",late ? "last member from fresh archive" : "sequential members")
              .put("openMedianMs", opening[5] / 1e6).put("wallMedianMs",wall[5] / 1e6).put("wallP95Ms",wall[9] / 1e6)
              .put("cpuMedianMs",cpu[5] / 1e6).put("sampledJavaHeapBytes",heap).put("sampledPssKiB",pss));
          result.put("status", "running"); result.put("measurements", timings);
          Files.write(new File(runner.getTargetContext().getFilesDir(), "rar-benchmark.json").toPath(),
              result.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        if (!external) file.delete();
      }
      result.put("status","passed"); result.put("measurements", timings);
      Files.write(new File(runner.getTargetContext().getFilesDir(), "rar-benchmark.json").toPath(),
          result.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    } finally {
      File[] temporary = work.listFiles();
      if (temporary != null) for (File file : temporary) file.delete();
      work.delete();
    }
  }

  private static void invoke(Method method, Object target, Object argument, OutputStream sink) throws Exception {
    try { method.invoke(target, argument, sink); }
    catch (InvocationTargetException failed) {
      Throwable cause = failed.getCause();
      if (cause instanceof Exception exception) throw exception;
      if (cause instanceof Error error) throw error;
      throw failed;
    }
  }
  private static String digest(InputStream input) throws Exception {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    byte[] bytes = new byte[65536];
    for (int n; (n = input.read(bytes)) != -1;) digest.update(bytes,0,n);
    return hex(digest.digest());
  }
  private static String hex(byte[] bytes) {
    StringBuilder text = new StringBuilder();
    for (byte b : bytes) text.append(String.format(Locale.ROOT,"%02x", b & 255));
    return text.toString();
  }
}
