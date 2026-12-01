package app.reader404.storage

import app.reader404.DeviceStorage
import app.reader404.library.LibraryStore

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException

/** Resolve a granted parent without recursively enumerating a directory tree. */
internal object ImageLocation {
    @JvmStatic
    fun attach(context: Context, storage: StorageAccess, store: LibraryStore, ref: DocRef) {
        if (ref.tree.isNotEmpty()) {
            storage.remember(ref.tree, ref.path, Uri.parse(ref.uri))
            return
        }
        val uri = Uri.parse(ref.uri)
        if (uri.scheme == "file") {
            val file = File(requireNotNull(uri.path))
            file.parentFile?.let {
                ref.tree = Uri.fromFile(it).toString()
                ref.path = file.name
            }
            return
        }
        if (uri.scheme != "content") return
        val id =
            try {
                DocumentsContract.getDocumentId(uri)
            } catch (_: IllegalArgumentException) {
                ""
            }
        val roots = store.folders().mapTo(ArrayList()) { it.uri }
        for (grant in storage.resolver.persistedUriPermissions) {
            val tree = grant.uri.toString()
            if (grant.isReadPermission && DocumentsContract.isTreeUri(grant.uri) && tree !in roots)
                roots.add(tree)
        }
        roots.sortWith(compareByDescending { it.length })
        for (root in roots) try {
            val direct = storage.relativeDirect(root, uri)
            if (direct != null) {
                ref.tree = root
                ref.path = direct
                ref.uri = storage.resolve(root, direct).toString()
                return
            }
            if (id.isEmpty()) continue
            val tree = Uri.parse(root)
            if (tree.authority != uri.authority) continue
            val rootId = DocumentsContract.getTreeDocumentId(tree)
            val prefix = if (rootId.endsWith(":")) rootId else "$rootId/"
            if (id.startsWith(prefix)) {
                ref.tree = root
                ref.path = id.substring(prefix.length)
                storage.remember(root, ref.path, uri)
                return
            }
            val path =
                DocumentsContract.findDocumentPath(
                    storage.resolver,
                    DocumentsContract.buildDocumentUriUsingTree(tree, id),
                ) ?: continue
            val chain = path.path
            val at = chain.indexOf(rootId)
            if (at < 0) continue
            var relative = ""
            for (i in at + 1 until chain.size) {
                val child = DocumentsContract.buildDocumentUriUsingTree(tree, chain[i])
                relative += (if (relative.isEmpty()) "" else "/") + storage.name(child)
                storage.remember(root, relative, child)
            }
            ref.tree = root
            ref.path = relative
            return
        } catch (_: Exception) {}
        val local = storage.localFile(uri)
        if (DeviceStorage.granted(context) && local != null)
            for (volume in DeviceStorage.volumes(context)) try {
                if (local.canonicalPath.startsWith(volume.canonicalPath + File.separator)) {
                    ref.tree = Uri.fromFile(local.parentFile).toString()
                    ref.path = local.name
                    ref.uri = Uri.fromFile(local).toString()
                    return
                }
            } catch (_: IOException) {}
        if (
            DeviceStorage.granted(context) &&
                uri.authority == "com.android.externalstorage.documents"
        ) {
            val colon = id.indexOf(':')
            if (colon <= 0) return
            val volume = id.substring(0, colon)
            val relative = id.substring(colon + 1)
            for (root in DeviceStorage.volumes(context)) {
                if (
                    volume == "primary" && root == Environment.getExternalStorageDirectory() ||
                        root.name == volume
                ) {
                    try {
                        val file = File(root, relative).canonicalFile
                        if (!file.path.startsWith(root.canonicalPath + File.separator)) return
                        ref.tree = Uri.fromFile(root).toString()
                        ref.path = relative
                        ref.uri = Uri.fromFile(file).toString()
                        return
                    } catch (_: IOException) {}
                }
            }
        }
    }
}
