package app.reader404.storage

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File

/** User storage; broad access does not grant access to other apps' private directories. */
internal object DeviceStorage {
    const val ROOT = "device:///"

    @JvmStatic
    fun granted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else
            context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED &&
                context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                    PackageManager.PERMISSION_GRANTED


    @JvmStatic
    fun volumes(context: Context): List<File> {
        val roots = linkedSetOf(Environment.getExternalStorageDirectory())
        if (Build.VERSION.SDK_INT >= 30) {
            context.getSystemService(StorageManager::class.java)?.storageVolumes?.forEach { volume
                ->
                volume.directory?.let(roots::add)
            }
        } else
            for (dir in context.getExternalFilesDirs(null)) {
                if (dir == null) continue
                val path = dir.absolutePath
                val at = path.indexOf("/Android/data/")
                if (at > 0) roots.add(File(path.substring(0, at)))
            }
        roots.removeAll { !it.isDirectory || !it.canRead() }
        return ArrayList(roots)
    }
}
