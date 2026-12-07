package app.reader404.storage;
import android.content.*;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import java.io.*;
import org.robolectric.shadows.ShadowContentResolver;
/** Reuse the existing real-file-backed DocumentsProvider test fixture. */
public final class TestFolderProvider {
  public static Uri install(Context context, File root) {
    FileNameTest.Provider provider = new FileNameTest.Provider(); provider.root = root;
    String authority = "reader404.test.folder-rule-audit";
    ProviderInfo info = new ProviderInfo(); info.authority = authority;
    info.exported = true; info.grantUriPermissions = true;
    info.readPermission = info.writePermission = "android.permission.MANAGE_DOCUMENTS";
    provider.attachInfo(context, info);
    ContentProvider bridge = new ContentProvider() {
      public boolean onCreate() { return true; }
      public Cursor query(Uri uri, String[] columns, String selection, String[] args, String order) { return provider.query(uri, columns, (Bundle)null, null); }
      public String getType(Uri uri) { return provider.getType(uri); }
      public Bundle call(String method, String arg, Bundle extras) { return provider.call(method, arg, extras); }
      public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException { return provider.openFile(uri, mode); }
      public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
      public int update(Uri uri, ContentValues values, String where, String[] args) { throw new UnsupportedOperationException(); }
      public int delete(Uri uri, String where, String[] args) { throw new UnsupportedOperationException(); }
    };
    bridge.attachInfo(context, info); ShadowContentResolver.registerProviderInternal(authority, bridge);
    return DocumentsContract.buildTreeDocumentUri(authority, "root");
  }
}
