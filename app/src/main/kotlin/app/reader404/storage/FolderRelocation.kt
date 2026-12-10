package app.reader404.storage

import android.net.Uri
import java.io.File

/** Path rebasing for known documents; no enumeration of the moved folder is required. */
internal class FolderRelocation(val source: DocRef, val target: DocRef) {
    fun contains(ref: DocRef): Boolean =
        source.tree.isNotEmpty() && ref.tree == source.tree &&
            (ref.path == source.path || ref.path.startsWith(source.path + "/")) ||
            Uri.parse(source.uri).scheme == "file" && Uri.parse(ref.uri).scheme == "file" &&
            File(Uri.parse(ref.uri).path!!).toPath().normalize().startsWith(File(Uri.parse(source.uri).path!!).toPath().normalize())

    fun apply(ref: DocRef, storage: StorageAccess): DocRef {
        require(contains(ref))
        return ref.copy().apply {
            if (source.tree.isNotEmpty() && tree == source.tree) {
                tree = target.tree
                path = target.path + path.removePrefix(source.path)
                uri = storage.resolve(tree, path).toString()
            } else {
                val oldRoot = File(Uri.parse(source.uri).path!!).toPath().normalize()
                val newRoot = File(Uri.parse(target.uri).path!!).toPath().normalize()
                uri = Uri.fromFile(newRoot.resolve(oldRoot.relativize(File(Uri.parse(ref.uri).path!!).toPath().normalize())).toFile()).toString()
                val treeUri = Uri.parse(tree)
                if (treeUri.scheme == "file") {
                    val root = File(treeUri.path!!).toPath().normalize()
                    if (root.startsWith(oldRoot)) tree = Uri.fromFile(newRoot.resolve(oldRoot.relativize(root)).toFile()).toString()
                }
            }
            if (ref.uri == source.uri) name = target.name
        }
    }
}
