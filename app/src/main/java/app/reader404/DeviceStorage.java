package app.reader404;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.*;
import android.os.storage.*;
import android.provider.Settings;
import java.io.File;
import java.util.*;

/** User storage only; broad access never grants access to other apps' private directories. */
public final class DeviceStorage {
  public static final String ROOT = "device:///";

  public static boolean granted(Context c) {
    return Build.VERSION.SDK_INT >= 30
        ? Environment.isExternalStorageManager()
        : c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED
            && c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
  }

  public static void request(Activity a) {
    if (Build.VERSION.SDK_INT >= 30) {
      try {
        a.startActivity(
            new Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + a.getPackageName())));
      } catch (android.content.ActivityNotFoundException e) {
        a.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
      }
    } else
      a.requestPermissions(
          new String[] {
            Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE
          },
          31);
  }

  public static List<File> volumes(Context c) {
    LinkedHashSet<File> roots = new LinkedHashSet<>();
    roots.add(Environment.getExternalStorageDirectory());
    if (Build.VERSION.SDK_INT >= 30) {
      StorageManager sm = c.getSystemService(StorageManager.class);
      if (sm != null)
        for (StorageVolume v : sm.getStorageVolumes()) {
          File dir = v.getDirectory();
          if (dir != null) roots.add(dir);
        }
    } else
      for (File dir : c.getExternalFilesDirs(null)) {
        if (dir == null) continue;
        String path = dir.getAbsolutePath();
        int at = path.indexOf("/Android/data/");
        if (at > 0) roots.add(new File(path.substring(0, at)));
      }
    roots.removeIf(f -> !f.isDirectory() || !f.canRead());
    return new ArrayList<>(roots);
  }

  private DeviceStorage() {}
}
