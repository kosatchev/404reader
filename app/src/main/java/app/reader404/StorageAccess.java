package app.reader404;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.*;
import java.io.*;
import java.util.*;

class StorageAccess {
  record Entry(String name, String mime, Uri uri, boolean directory) {}

  final ContentResolver resolver;
  private final Map<String, Uri> cache =
      Collections.synchronizedMap(
          new LinkedHashMap<>(128, .75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Uri> entry) {
              return size() > 256;
            }
          });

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
    if ("file".equals(t.getScheme())) return t;
    return DocumentsContract.buildDocumentUriUsingTree(t, DocumentsContract.getTreeDocumentId(t));
  }

  List<Entry> children(String tree, String path) throws IOException {
    List<Entry> entries = new ArrayList<>();
    stream(
        tree,
        path,
        new android.os.CancellationSignal(),
        e -> {
          entries.add(e);
          remember(tree, path.isEmpty() ? e.name() : path + "/" + e.name(), e.uri());
        });
    entries.sort(
        Comparator.comparing(Entry::directory)
            .reversed()
            .thenComparing(Entry::name, NaturalOrder::compare)
            .thenComparing(e -> e.uri.toString()));
    return entries;
  }

  Uri resolve(String tree, String path) throws IOException {
    path = SafePaths.normalize(path);
    String key = tree + "\n" + path;
    if (path.isEmpty()) return root(tree);
    if ("file".equals(Uri.parse(tree).getScheme())) {
      File root = new File(Uri.parse(tree).getPath()).getCanonicalFile();
      File file = path.isEmpty() ? root : new File(root, path).getCanonicalFile();
      if (!file.equals(root) && !file.getPath().startsWith(root.getPath() + File.separator))
        throw new FileNotFoundException(path);
      return Uri.fromFile(file);
    }
    Uri found = cache.get(key);
    if (found != null) return found;
    String parent = SafePaths.parent(path),
        name = path.substring(parent.isEmpty() ? 0 : parent.length() + 1);
    Uri[] result = {null};
    try {
      stream(
          tree,
          parent,
          new android.os.CancellationSignal(),
          e -> {
            if (e.name().equals(name)) {
              result[0] = e.uri();
              throw new Found();
            }
          });
    } catch (Found done) {
    }
    if (result[0] != null) {
      cache.put(key, result[0]);
      return result[0];
    }
    throw new FileNotFoundException(path);
  }

  File localFile(Uri document) {
    if ("file".equals(document.getScheme())) return new File(document.getPath());
    if ("content".equals(document.getScheme()) && "media".equals(document.getAuthority()))
      try (Cursor cursor =
          resolver.query(
              document,
              new String[] {android.provider.MediaStore.MediaColumns.DATA},
              null,
              null,
              null)) {
        if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0))
          return new File(cursor.getString(0));
      } catch (Exception ignored) {
      }
    return null;
  }

  String relativeDirect(String tree, Uri document) {
    try {
      Uri t = Uri.parse(tree);
      File original = localFile(document);
      if (original == null) return null;
      File base;
      String expectedId = "";
      if ("file".equals(t.getScheme())) base = new File(t.getPath());
      else if ("com.android.externalstorage.documents".equals(t.getAuthority())) {
        String id = DocumentsContract.getTreeDocumentId(t);
        int colon = id.indexOf(':');
        if (colon < 0) return null;
        String volume = id.substring(0, colon);
        File root =
            volume.equals("primary")
                ? android.os.Environment.getExternalStorageDirectory()
                : new File("/storage", volume);
        base = new File(root, id.substring(colon + 1));
        String rootPath = root.getCanonicalPath() + File.separator,
            actual = original.getCanonicalPath();
        if (!actual.startsWith(rootPath)) return null;
        expectedId = volume + ":" + actual.substring(rootPath.length());
      } else return null;
      String prefix = base.getCanonicalPath() + File.separator,
          actual = original.getCanonicalPath();
      if (!actual.startsWith(prefix)) return null;
      String relative = actual.substring(prefix.length());
      Uri resolved = resolve(tree, relative);
      if (!expectedId.isEmpty() && !DocumentsContract.getDocumentId(resolved).equals(expectedId))
        return null;
      return relative;
    } catch (Exception ignored) {
      return null;
    }
  }

  String relative(String tree, Uri document) {
    String direct = relativeDirect(tree, document);
    if (direct != null) return direct;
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
        String[] found = {null};
        try {
          stream(
              tree,
              dir,
              new android.os.CancellationSignal(),
              e -> {
                String path = dir.isEmpty() ? e.name() : dir + "/" + e.name();
                if (DocumentsContract.getDocumentId(e.uri()).equals(did)) {
                  found[0] = path;
                  remember(tree, path, e.uri());
                  throw new Found();
                }
                if (e.directory() && todo.size() < 2000) todo.add(path);
              });
        } catch (Found done) {
          return found[0];
        }
      }
    } catch (Exception ignored) {
    }
    return null;
  }

  static final class Found extends RuntimeException {}

  interface Visitor {
    void entry(Entry entry) throws IOException;
  }

  void remember(String tree, String path, Uri uri) {
    cache.put(tree + "\n" + path, uri);
  }

  void stream(String tree, String path, android.os.CancellationSignal cancel, Visitor visitor)
      throws IOException {
    Uri dir = resolve(tree, path);
    if ("file".equals(dir.getScheme())) {
      try (java.nio.file.DirectoryStream<java.nio.file.Path> list =
          java.nio.file.Files.newDirectoryStream(new File(dir.getPath()).toPath())) {
        for (var child : list) {
          if (Thread.currentThread().isInterrupted()) cancel.cancel();
          cancel.throwIfCanceled();
          String name = child.getFileName().toString();
          boolean folder =
              java.nio.file.Files.isDirectory(child, java.nio.file.LinkOption.NOFOLLOW_LINKS);
          visitor.entry(
              new Entry(
                  name,
                  folder
                      ? DocumentsContract.Document.MIME_TYPE_DIR
                      : ImageKinds.supported(name, "")
                          ? ImageKinds.mime(name)
                          : DocumentKind.mime(name),
                  Uri.fromFile(child.toFile()),
                  folder));
        }
      }
      return;
    }
    Uri query =
        DocumentsContract.buildChildDocumentsUriUsingTree(
            Uri.parse(tree), DocumentsContract.getDocumentId(dir));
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
            null,
            cancel)) {
      if (c == null) throw new IOException("folder");
      while (c.moveToNext()) {
        if (Thread.currentThread().isInterrupted()) cancel.cancel();
        cancel.throwIfCanceled();
        String name = c.getString(1), mime = c.getString(2);
        if (name == null) continue;
        visitor.entry(
            new Entry(
                name,
                mime == null ? "" : mime,
                DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree), c.getString(0)),
                DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)));
      }
    }
  }

  int flags(Uri uri, boolean directory) {
    if ("file".equals(uri.getScheme())) {
      File f = new File(uri.getPath());
      return f.canWrite()
          ? (directory
                  ? DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
                  : DocumentsContract.Document.FLAG_SUPPORTS_WRITE)
              | DocumentsContract.Document.FLAG_SUPPORTS_DELETE
              | DocumentsContract.Document.FLAG_SUPPORTS_RENAME
          : 0;
    }
    // Capabilities are queried when an operation is requested, never once per scanned row.
    return -1;
  }

  void invalidate() {
    cache.clear();
  }
}
