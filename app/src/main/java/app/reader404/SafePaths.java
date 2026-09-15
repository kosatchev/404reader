package app.reader404;

import java.util.*;

final class SafePaths {
  static String normalize(String path) {
    ArrayDeque<String> parts = new ArrayDeque<>();
    for (String p : path.replace('\\', '/').split("/", -1)) {
      if (p.isEmpty() || p.equals(".")) continue;
      if (p.equals("..")) {
        if (parts.isEmpty()) throw new IllegalArgumentException("outside root");
        parts.removeLast();
      } else {
        if (p.indexOf(0) >= 0) throw new IllegalArgumentException("invalid path");
        parts.add(p);
      }
    }
    return String.join("/", parts);
  }

  static String parent(String path) {
    int i = path.lastIndexOf('/');
    return i < 0 ? "" : path.substring(0, i);
  }
}
