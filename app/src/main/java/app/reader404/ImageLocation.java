package app.reader404;

import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.*;
import java.util.*;

/** Resolve an already granted parent without recursively searching a directory tree. */
final class ImageLocation {
  static void attach(Context c, StorageAccess storage, LibraryStore store, DocRef ref) {
    if (!ref.tree.isEmpty()) {
      storage.remember(ref.tree, ref.path, Uri.parse(ref.uri));
      return;
    }
    Uri uri = Uri.parse(ref.uri);
    if ("file".equals(uri.getScheme())) {
      File parent = new File(uri.getPath()).getParentFile();
      if (parent != null) {
        ref.tree = Uri.fromFile(parent).toString();
        ref.path = new File(uri.getPath()).getName();
      }
      return;
    }
    if (!"content".equals(uri.getScheme())) return;
    String id;
    try {
      id = DocumentsContract.getDocumentId(uri);
    } catch (IllegalArgumentException e) {
      id = "";
    }
    List<String> roots = new ArrayList<>();
    for (LibraryStore.Folder f : store.folders()) roots.add(f.uri());
    for (android.content.UriPermission grant : storage.resolver.getPersistedUriPermissions())
      if (grant.isReadPermission()
          && DocumentsContract.isTreeUri(grant.getUri())
          && !roots.contains(grant.getUri().toString())) roots.add(grant.getUri().toString());
    roots.sort((a, b) -> Integer.compare(b.length(), a.length()));
    for (String root : roots)
      try {
        String direct = storage.relativeDirect(root, uri);
        if (direct != null) {
          ref.tree = root;
          ref.path = direct;
          ref.uri = storage.resolve(root, direct).toString();
          return;
        }
        if (id.isEmpty()) continue;
        Uri t = Uri.parse(root);
        if (!Objects.equals(t.getAuthority(), uri.getAuthority())) continue;
        String rid = DocumentsContract.getTreeDocumentId(t);
        String prefix = rid.endsWith(":") ? rid : rid + "/";
        if (id.startsWith(prefix)) {
          ref.tree = root;
          ref.path = id.substring(prefix.length());
          storage.remember(root, ref.path, uri);
          return;
        }
        DocumentsContract.Path path =
            DocumentsContract.findDocumentPath(
                storage.resolver, DocumentsContract.buildDocumentUriUsingTree(t, id));
        if (path == null) continue;
        List<String> chain = path.getPath();
        int at = chain.indexOf(rid);
        if (at < 0) continue;
        String relative = "";
        for (int i = at + 1; i < chain.size(); i++) {
          Uri child = DocumentsContract.buildDocumentUriUsingTree(t, chain.get(i));
          relative += (relative.isEmpty() ? "" : "/") + storage.name(child);
          storage.remember(root, relative, child);
        }
        ref.tree = root;
        ref.path = relative;
        return;
      } catch (Exception ignored) {
      }
    File local = storage.localFile(uri);
    if (DeviceStorage.granted(c) && local != null)
      for (File volume : DeviceStorage.volumes(c))
        try {
          String prefix = volume.getCanonicalPath() + File.separator;
          if (local.getCanonicalPath().startsWith(prefix)) {
            ref.tree = Uri.fromFile(local.getParentFile()).toString();
            ref.path = local.getName();
            ref.uri = Uri.fromFile(local).toString();
            return;
          }
        } catch (IOException ignored) {
        }
    if (DeviceStorage.granted(c)
        && "com.android.externalstorage.documents".equals(uri.getAuthority())) {
      int colon = id.indexOf(':');
      if (colon <= 0) return;
      String volume = id.substring(0, colon), relative = id.substring(colon + 1);
      for (File root : DeviceStorage.volumes(c))
        if (volume.equals("primary")
                && root.equals(android.os.Environment.getExternalStorageDirectory())
            || root.getName().equals(volume)) {
          try {
            File file = new File(root, relative).getCanonicalFile();
            if (!file.getPath().startsWith(root.getCanonicalPath() + File.separator)) return;
            ref.tree = Uri.fromFile(root).toString();
            ref.path = relative;
            ref.uri = Uri.fromFile(file).toString();
            return;
          } catch (IOException ignored) {
          }
        }
    }
  }

  private ImageLocation() {}
}
