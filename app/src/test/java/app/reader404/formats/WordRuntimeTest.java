package app.reader404.formats;

import app.reader404.reader.DocumentKind;

import static org.junit.Assert.*;
import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Function;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

/** Host compatibility guard: desktop libraries are deliberately unavailable to the real adapter. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class WordRuntimeTest {
  @Test public void realDocAndDocxAdapterDoesNotRequireAwtImageIoOrDesktopStackWalker() throws Exception {
    List<URL> urls = new ArrayList<>();
    List<File> temporaryJars = new ArrayList<>();
    urls.add(new File(System.getProperty("reader404.appClasses")).toURI().toURL());
    // Desktop Java selects META-INF/versions/9, while Android DEX uses the root classes.
    // Build the same view before blocking Java APIs that Android does not provide.
    for (String jar : System.getProperty("reader404.wordClasspath", "").split(File.pathSeparator)) {
      if (jar.isEmpty()) continue;
      File input = new File(jar);
      try (java.util.jar.JarFile archive = new java.util.jar.JarFile(input)) {
        if (archive.stream().anyMatch(e -> e.getName().startsWith("META-INF/versions/"))) {
          File filtered = File.createTempFile("word-android-runtime-", ".jar", RuntimeEnvironment.getApplication().getCacheDir());
          temporaryJars.add(filtered);
          try (java.util.jar.JarOutputStream out = new java.util.jar.JarOutputStream(new FileOutputStream(filtered))) {
            var entries = archive.entries();
            while (entries.hasMoreElements()) {
              var entry = entries.nextElement();
              if (entry.isDirectory() || entry.getName().startsWith("META-INF/versions/")) continue;
              out.putNextEntry(new java.util.jar.JarEntry(entry.getName()));
              try (InputStream in = archive.getInputStream(entry)) { in.transferTo(out); }
              out.closeEntry();
            }
          }
          input = filtered;
        }
      }
      urls.add(input.toURI().toURL());
    }
    assertTrue("Runtime jars supplied by Gradle", urls.size() > 2);
    try (URLClassLoader isolated = new URLClassLoader(urls.toArray(new URL[0]), getClass().getClassLoader()) {
      @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (name.startsWith("java.awt.") || name.startsWith("javax.imageio.") || name.startsWith("javax.swing.")
            || name.startsWith("javax.xml.stream.") || name.startsWith("java.lang.StackWalker")
            || name.startsWith("java.lang.ProcessHandle")) throw new ClassNotFoundException("Unavailable on Android: " + name);
        if (name.startsWith("app.reader404.") || name.startsWith("org.apache.poi.")
            || name.startsWith("org.apache.commons.") || name.startsWith("org.apache.logging.")
            || name.startsWith("com.zaxxer.") || name.startsWith("org.jsoup.") || name.startsWith("org.commonmark.")
            || name.startsWith("org.nibor.") || name.startsWith("com.rtfparserkit.")) {
          Class<?> found = findLoadedClass(name);
          if (found == null) try { found = findClass(name); } catch (ClassNotFoundException missing) { }
          if (found != null) { if (resolve) resolveClass(found); return found; }
        }
        return super.loadClass(name, resolve);
      }
    }) {
      Class<?> type = isolated.loadClass("app.reader404.formats.EbookBook");
      Class<?> neighbours = isolated.loadClass("app.reader404.formats.EbookBook$Neighbours");
      Constructor<?> constructor = type.getDeclaredConstructor(File.class, String.class, String.class, Function.class, neighbours);
      constructor.setAccessible(true);
      Method plain = isolated.loadClass("app.reader404.formats.BookContent").getDeclaredMethod("plainText", String.class);
      plain.setAccessible(true);
      Field home = isolated.loadClass("app.reader404.formats.BookContent").getDeclaredField("home"); home.setAccessible(true);
      Method close = type.getDeclaredMethod("close"); close.setAccessible(true);
      for (String name : List.of("simple.doc", "simple-table.doc", "Lists.doc", "PngPicture.doc", "footnote.doc", "hyperlink.doc", "Word95.doc", "reader.docx", "reader.rtf", "reader.odt", "reader.fodt")) {
        File file = File.createTempFile("word-runtime-", ".data", RuntimeEnvironment.getApplication().getCacheDir());
        Files.copy((name.matches(".*\\.(rtf|odt|fodt)") ? OfficeTest.fixture(name) : WordTest.fixture(name)).toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Object book;
        try { book = constructor.newInstance(file, name, DocumentKind.extension(name), (Function<String,String>) f -> "", null); }
        catch (InvocationTargetException e) { throw new AssertionError(name + " requires an unavailable runtime API", e.getCause()); }
        try { assertFalse(name, ((String) plain.invoke(book, home.get(book))).isBlank()); }
        finally { close.invoke(book); file.delete(); }
      }
    } finally { for (File file : temporaryJars) file.delete(); }
  }
}
