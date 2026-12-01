package app.reader404.formats;

import static org.junit.Assert.*;

import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.file.Files;
import java.util.*;
import org.junit.Test;

/** Exercise the actual pure-Java RAR decoder with desktop-only Java APIs unavailable. */
public class ComicRuntimeTest {
  @Test
  public void rar4AndRar5DecodeWithoutAwtImageIoOrJava9Runtime() throws Exception {
    List<URL> urls = new ArrayList<>();
    urls.add(new File(System.getProperty("reader404.appClasses")).toURI().toURL());
    for (String file : System.getProperty("reader404.wordClasspath").split(File.pathSeparator))
      urls.add(new File(file).toURI().toURL());
    try (URLClassLoader loader =
        new URLClassLoader(urls.toArray(new URL[0]), getClass().getClassLoader()) {
          @Override
          protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith("java.awt.")
                || name.startsWith("javax.imageio.")
                || name.startsWith("java.lang.StackWalker")
                || name.startsWith("java.lang.ProcessHandle"))
              throw new ClassNotFoundException(name);
            if (name.startsWith("com.github.junrar.")) {
              Class<?> type = findLoadedClass(name);
              if (type == null) type = findClass(name);
              if (resolve) resolveClass(type);
              return type;
            }
            return super.loadClass(name, resolve);
          }
        }) {
      Class<?> type = loader.loadClass("com.github.junrar.Archive"),
          header = loader.loadClass("com.github.junrar.rarfile.FileHeader");
      Constructor<?> constructor = type.getConstructor(File.class);
      Method entries = type.getMethod("getFileHeaders"),
          extract = type.getMethod("extractFile", header, OutputStream.class),
          name = header.getMethod("getFileName");
      for (String archive : List.of("reader4.cbr", "reader5.cbr", "solid4.cbr", "solid5.cbr"))
        try (AutoCloseable opened =
            (AutoCloseable) constructor.newInstance(new File("../testdata/comics/" + archive))) {
          List<?> pages = (List<?>) entries.invoke(opened);
          assertEquals(3, pages.size());
          for (int page : new int[] {2, 0, 1}) {
            Object entry = pages.get(page);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            extract.invoke(opened, entry, bytes);
            assertArrayEquals(
                Files.readAllBytes(
                    new File(
                            "../testdata/comics/"
                                + ((String) name.invoke(entry)).replace('\\', '/'))
                        .toPath()),
                bytes.toByteArray());
          }
        }
    }
  }
}
