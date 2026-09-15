package app.reader404;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

final class StorageAccess {
  record Entry(String name, String mime, Uri uri, boolean directory) {}

  final ContentResolver resolver;
  private final Map<String, Uri> cache = new ConcurrentHashMap<>();

  StorageAccess(Context c) {
    resolver = c.getContentResolver();
  }

  String name(Uri uri) {
    if ("content".equals(uri.getScheme()))
      try (Cursor c =
          resolver.query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
        if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
      } catch (Exception ignored) {
      }
    String name = uri.getLastPathSegment();
    return name == null ? uri.toString() : name;
  }

  String mime(Uri uri) {
    try {
      String m = resolver.getType(uri);
      return m == null ? "" : m;
    } catch (Exception e) {
      return "";
    }
  }

  InputStream open(Uri uri) throws IOException {
    if ("file".equals(uri.getScheme()))
      return new FileInputStream(Objects.requireNonNull(uri.getPath()));
    if (!"content".equals(uri.getScheme())) throw new IOException("unsupported");
    InputStream in = resolver.openInputStream(uri);
    if (in == null) throw new FileNotFoundException();
    return in;
  }

  Uri root(String tree) {
    Uri t = Uri.parse(tree);
    return DocumentsContract.buildDocumentUriUsingTree(t, DocumentsContract.getTreeDocumentId(t));
  }

  List<Entry> children(String tree, String path) throws IOException {
    Uri dir = resolve(tree, path);
    Uri t = Uri.parse(tree);
    Uri query =
        DocumentsContract.buildChildDocumentsUriUsingTree(t, DocumentsContract.getDocumentId(dir));
    List<Entry> entries = new ArrayList<>();
    try (Cursor c =
        resolver.query(
            query,
            new String[] {
              DocumentsContract.Document.COLUMN_DOCUMENT_ID,
              DocumentsContract.Document.COLUMN_DISPLAY_NAME,
              DocumentsContract.Document.COLUMN_MIME_TYPE
            },
            null,
            null,
            null)) {
      if (c == null) throw new IOException("access");
      while (c.moveToNext()) {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        String name = c.getString(1), mime = c.getString(2);
        Uri uri = DocumentsContract.buildDocumentUriUsingTree(t, c.getString(0));
        boolean directory = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
        entries.add(new Entry(name, mime == null ? "" : mime, uri, directory));
        cache.put(tree + "\n" + (path.isEmpty() ? name : path + "/" + name), uri);
      }
    } catch (SecurityException e) {
      throw e;
    } catch (Exception e) {
      throw new IOException("folder", e);
    }
    entries.sort(
        Comparator.comparing(Entry::directory)
            .reversed()
            .thenComparing(Entry::name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(e -> e.uri.toString()));
    return entries;
  }

  Uri resolve(String tree, String path) throws IOException {
    path = SafePaths.normalize(path);
    String key = tree + "\n" + path;
    if (path.isEmpty()) return root(tree);
    Uri found = cache.get(key);
    if (found != null) return found;
    String parent = SafePaths.parent(path),
        name = path.substring(parent.isEmpty() ? 0 : parent.length() + 1);
    for (Entry e : children(tree, parent)) if (e.name.equals(name)) return e.uri;
    throw new FileNotFoundException(path);
  }

  String relative(String tree, Uri document) {
    try {
      Uri t = Uri.parse(tree);
      if (!Objects.equals(t.getAuthority(), document.getAuthority())) return null;
      String rid = DocumentsContract.getTreeDocumentId(t),
          did = DocumentsContract.getDocumentId(document);
      if (did.startsWith(rid.endsWith(":") ? rid : rid + "/")) {
        String path = did.substring(rid.length());
        if (path.startsWith("/")) path = path.substring(1);
        Uri candidate = resolve(tree, path);
        if (DocumentsContract.getDocumentId(candidate).equals(did)) return path;
      }
      // Opaque document IDs: compare real provider IDs, never just file names.
      ArrayDeque<String> todo = new ArrayDeque<>();
      todo.add("");
      int visited = 0;
      while (!todo.isEmpty() && visited++ < 2000) {
        String dir = todo.removeFirst();
        for (Entry e : children(tree, dir)) {
          String path = dir.isEmpty() ? e.name : dir + "/" + e.name;
          if (DocumentsContract.getDocumentId(e.uri).equals(did)) return path;
          if (e.directory) todo.add(path);
        }
      }
    } catch (Exception ignored) {
    }
    return null;
  }

  void invalidate() {
    cache.clear();
  }
}
