package app.reader404;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.*;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/**
 * Streaming file operations. A move deletes its source only after two independent verifications.
 */
class FileOperations {
  enum Collision {
    KEEP_BOTH,
    REPLACE,
    SKIP
  }

  record Result(Uri target, String name, boolean moved, boolean skipped) {}

  interface Progress {
    void bytes(long bytes) throws IOException;
  }

  final StorageAccess storage;

  FileOperations(StorageAccess s) {
    storage = s;
  }

  static void validName(String name) throws IOException {
    if (name == null
        || name.trim().isEmpty()
        || name.equals(".")
        || name.equals("..")
        || name.indexOf('/') >= 0
        || name.indexOf('\\') >= 0
        || name.indexOf('\0') >= 0) throw new IOException("file_name_invalid");
  }

  boolean local(Uri uri) {
    return "file".equals(uri.getScheme());
  }

  Uri find(Uri parent, String name, CancellationSignal cancel) throws IOException {
    if (local(parent)) {
      File f = new File(parent.getPath(), name);
      return f.exists() ? Uri.fromFile(f) : null;
    }
    Uri query =
        DocumentsContract.buildChildDocumentsUriUsingTree(
            parent, DocumentsContract.getDocumentId(parent));
    try (Cursor c =
        storage.resolver.query(
            query,
            new String[] {
              DocumentsContract.Document.COLUMN_DOCUMENT_ID,
              DocumentsContract.Document.COLUMN_DISPLAY_NAME
            },
            null,
            null,
            null,
            cancel)) {
      if (c == null) throw new IOException("access");
      while (c.moveToNext()) {
        cancel.throwIfCanceled();
        if (name.equals(c.getString(1)))
          return DocumentsContract.buildDocumentUriUsingTree(parent, c.getString(0));
      }
    }
    return null;
  }

  Uri create(Uri parent, String mime, String name) throws IOException {
    validName(name);
    if (local(parent)) {
      File f = new File(parent.getPath(), name);
      if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
        if (!f.mkdir()) throw new IOException("file_create_failed");
      } else if (!f.createNewFile()) throw new IOException("file_exists");
      return Uri.fromFile(f);
    }
    Uri uri = DocumentsContract.createDocument(storage.resolver, parent, mime, name);
    if (uri == null) throw new IOException("file_create_failed");
    return uri;
  }

  Uri rename(Uri source, String name) throws IOException {
    validName(name);
    if (local(source)) {
      File old = new File(source.getPath()), dest = new File(old.getParentFile(), name);
      if (!old.equals(dest)) Files.move(old.toPath(), dest.toPath());
      return Uri.fromFile(dest);
    }
    Uri uri = DocumentsContract.renameDocument(storage.resolver, source, name);
    if (uri == null) throw new IOException("file_rename_failed");
    return uri;
  }

  void delete(Uri uri) throws IOException {
    if (local(uri)) Files.delete(new File(uri.getPath()).toPath());
    else if (!DocumentsContract.deleteDocument(storage.resolver, uri))
      throw new IOException("file_delete_failed");
  }

  OutputStream output(Uri uri) throws IOException {
    OutputStream out =
        local(uri)
            ? new FileOutputStream(uri.getPath())
            : storage.resolver.openOutputStream(uri, "wt");
    if (out == null) throw new IOException("access");
    return out;
  }

  boolean directory(Uri uri) {
    if (local(uri)) return new File(uri.getPath()).isDirectory();
    return DocumentsContract.Document.MIME_TYPE_DIR.equals(storage.mime(uri));
  }

  String unique(Uri parent, String name, CancellationSignal cancel) throws IOException {
    int dot = name.lastIndexOf('.');
    String stem = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
    String candidate = name;
    for (int i = 1; find(parent, candidate, cancel) != null; i++) {
      cancel.throwIfCanceled();
      candidate = stem + " (" + i + ")" + ext;
    }
    return candidate;
  }

  byte[] digest(Uri uri, CancellationSignal cancel) throws IOException {
    try (InputStream in = storage.open(uri)) {
      return transfer(in, null, cancel, n -> {});
    }
  }

  static byte[] transfer(
      InputStream in, OutputStream out, CancellationSignal cancel, Progress progress)
      throws IOException {
    MessageDigest hash;
    try {
      hash = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
    byte[] bytes = new byte[65536];
    long total = 0;
    int n;
    while ((n = in.read(bytes)) != -1) {
      cancel.throwIfCanceled();
      if (Thread.currentThread().isInterrupted()) {
        cancel.cancel();
        cancel.throwIfCanceled();
      }
      if (out != null) out.write(bytes, 0, n);
      hash.update(bytes, 0, n);
      total += n;
      progress.bytes(total);
    }
    cancel.throwIfCanceled();
    return hash.digest();
  }

  Result copy(
      Uri source,
      Uri parent,
      String name,
      String mime,
      boolean move,
      Collision policy,
      CancellationSignal cancel,
      Progress progress)
      throws IOException {
    validName(name);
    cancel.throwIfCanceled();
    if (directory(source)) throw new IOException("file_regular_only");
    Uri existing = find(parent, name, cancel);
    if (existing != null
        && (new DocRef(existing.toString()).id().equals(new DocRef(source.toString()).id())
            || local(existing)
                && local(source)
                && new File(existing.getPath())
                    .getCanonicalFile()
                    .equals(new File(source.getPath()).getCanonicalFile())))
      throw new IOException("file_same");
    if (existing != null && directory(existing)) {
      if (policy == Collision.REPLACE) throw new IOException("file_is_directory");
    }
    if (existing != null && policy == Collision.SKIP) return new Result(null, name, false, true);
    if (existing != null && policy == Collision.KEEP_BOTH) {
      name = unique(parent, name, cancel);
      existing = null;
    }
    Uri stage = null, backup = null, committed = null;
    boolean verifiedCommit = false;
    try {
      stage =
          create(
              parent,
              mime.isEmpty() ? "application/octet-stream" : mime,
              ".404reader-" + UUID.randomUUID() + ".part");
      byte[] expected;
      try (InputStream in = storage.open(source);
          OutputStream out = output(stage)) {
        expected = transfer(in, out, cancel, progress);
        out.flush();
      }
      if (!MessageDigest.isEqual(expected, digest(stage, cancel)))
        throw new IOException("file_verify_failed");
      // A source that changes during a transfer must never be deleted by a move.
      if (move && !MessageDigest.isEqual(expected, digest(source, cancel)))
        throw new IOException("file_source_changed");
      cancel.throwIfCanceled();
      if (existing != null) backup = rename(existing, ".404reader-backup-" + UUID.randomUUID());
      else if (find(parent, name, cancel) != null) throw new IOException("file_exists");
      committed = rename(stage, name);
      stage = null;
      if (!MessageDigest.isEqual(expected, digest(committed, cancel)))
        throw new IOException("file_verify_failed");
      verifiedCommit = true;
      if (backup != null) {
        try {
          delete(backup);
          backup = null;
        } catch (IOException ignored) {
          /* Keep recoverable backup. */
        }
      }
      boolean moved = false;
      if (move && !cancel.isCanceled()) {
        // Verify the committed destination as well: a provider may transform a renamed file.
        if (!MessageDigest.isEqual(expected, digest(committed, cancel)))
          throw new IOException("file_verify_failed");
        if (!MessageDigest.isEqual(expected, digest(source, cancel)))
          throw new IOException("file_source_changed");
        delete(source);
        moved = true;
      }
      return new Result(committed, storage.name(committed), moved, false);
    } finally {
      if (!verifiedCommit && committed != null)
        try {
          delete(committed);
          committed = null;
        } catch (IOException | SecurityException ignored) {
        }
      if (stage != null)
        try {
          delete(stage);
        } catch (IOException | SecurityException ignored) {
        }
      if (backup != null && committed == null)
        try {
          rename(backup, name);
        } catch (IOException | SecurityException ignored) {
        }
    }
  }
}
