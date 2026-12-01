package app.reader404;

import app.reader404.reader.DocumentKind;
import app.reader404.storage.SafePaths;

import android.database.*;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;
import java.io.*;

/** Only the debug APK includes this deterministic, read-only SAF provider. */
public final class FixtureProvider extends DocumentsProvider {
  File root;

  @Override
  public boolean onCreate() {
    root = new File(getContext().getFilesDir(), "fixtures");
    root.mkdirs();
    try {
      copy("", root);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
    return true;
  }

  void copy(String path, File target) throws IOException {
    String[] names = getContext().getAssets().list(path);
    if (names != null && names.length > 0) {
      target.mkdirs();
      for (String name : names)
        copy(path.isEmpty() ? name : path + "/" + name, new File(target, name));
    } else {
      try (InputStream in = getContext().getAssets().open(path);
          OutputStream out = new FileOutputStream(target)) {
        byte[] bytes = new byte[8192];
        int n;
        while ((n = in.read(bytes)) != -1) out.write(bytes, 0, n);
      }
    }
  }

  File file(String id) throws FileNotFoundException {
    try {
      if (!id.equals("root") && !id.startsWith("root/")) throw new FileNotFoundException();
      File f = id.equals("root") ? root : new File(root, SafePaths.normalize(id.substring(5)));
      if (!f.getCanonicalPath().startsWith(root.getCanonicalPath() + "/") && !f.equals(root))
        throw new FileNotFoundException();
      if (!f.exists()) throw new FileNotFoundException();
      return f;
    } catch (IOException | IllegalArgumentException e) {
      throw new FileNotFoundException(id);
    }
  }

  final String[] columns = {
    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
    DocumentsContract.Document.COLUMN_MIME_TYPE,
    DocumentsContract.Document.COLUMN_FLAGS,
    DocumentsContract.Document.COLUMN_SIZE
  };

  void add(MatrixCursor c, String id, File f) {
    MatrixCursor.RowBuilder row = c.newRow();
    for (String name : c.getColumnNames()) {
      Object value =
          switch (name) {
            case DocumentsContract.Document.COLUMN_DOCUMENT_ID -> id;
            case DocumentsContract.Document.COLUMN_DISPLAY_NAME ->
                f.equals(root) ? "404reader fixtures" : f.getName();
            case DocumentsContract.Document.COLUMN_MIME_TYPE ->
                f.isDirectory()
                    ? DocumentsContract.Document.MIME_TYPE_DIR
                    : DocumentKind.mime(f.getName());
            case DocumentsContract.Document.COLUMN_FLAGS -> 0;
            case DocumentsContract.Document.COLUMN_SIZE -> f.length();
            default -> null;
          };
      row.add(value);
    }
  }

  @Override
  public Cursor queryRoots(String[] projection) {
    String[] p =
        projection == null
            ? new String[] {
              DocumentsContract.Root.COLUMN_ROOT_ID,
              DocumentsContract.Root.COLUMN_DOCUMENT_ID,
              DocumentsContract.Root.COLUMN_TITLE,
              DocumentsContract.Root.COLUMN_FLAGS,
              DocumentsContract.Root.COLUMN_MIME_TYPES
            }
            : projection;
    MatrixCursor c = new MatrixCursor(p);
    MatrixCursor.RowBuilder row = c.newRow();
    for (String name : p)
      row.add(
          switch (name) {
            case DocumentsContract.Root.COLUMN_ROOT_ID -> "fixtures";
            case DocumentsContract.Root.COLUMN_DOCUMENT_ID -> "root";
            case DocumentsContract.Root.COLUMN_TITLE -> "404reader fixtures";
            case DocumentsContract.Root.COLUMN_FLAGS ->
                DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD;
            case DocumentsContract.Root.COLUMN_MIME_TYPES -> "*/*";
            default -> null;
          });
    return c;
  }

  @Override
  public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
    MatrixCursor c = new MatrixCursor(projection == null ? columns : projection);
    add(c, id, file(id));
    return c;
  }

  @Override
  public Cursor queryChildDocuments(String id, String[] projection, String order)
      throws FileNotFoundException {
    MatrixCursor c = new MatrixCursor(projection == null ? columns : projection);
    File[] files = file(id).listFiles();
    if (files != null) for (File f : files) add(c, id + "/" + f.getName(), f);
    return c;
  }

  @Override
  public boolean isChildDocument(String parent, String document) {
    return document.startsWith(parent + "/");
  }

  @Override
  public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal)
      throws FileNotFoundException {
    if (!mode.equals("r")) throw new FileNotFoundException();
    if (signal != null) signal.throwIfCanceled();
    return ParcelFileDescriptor.open(file(id), ParcelFileDescriptor.MODE_READ_ONLY);
  }
}
