package app.reader404.storage

import android.net.Uri
import android.os.CancellationSignal
import androidx.core.net.toUri
import app.reader404.formats.zim.ZimSource
import app.reader404.formats.zim.ZimVolumes
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

/** Only a real directory or an explicitly selected SAF tree can supply siblings. */
internal object ZimFiles {
    fun open(storage: StorageAccess, ref: DocRef, cancel: CancellationSignal): ZimSource {
        val uri = ref.uri.toUri()
        val name = ref.name.ifEmpty { storage.name(uri, cancel) }
        when (ZimVolumes.index(name)) {
            -1 -> return SeekableSource.open(storage, uri, cancel)
            0 -> Unit
            else -> throw IOException("zim_first")
        }

        val tree: String
        val directory: String
        if (uri.scheme == "file") {
            val file = File(uri.path ?: throw FileNotFoundException()).absoluteFile
            tree = Uri.fromFile(file.parentFile ?: throw FileNotFoundException()).toString()
            directory = ""
        } else {
            if (uri.scheme != "content" || ref.tree.isEmpty()) throw IOException("zim_folder")
            tree = ref.tree
            directory = SafePaths.parent(ref.path)
        }

        val parts = ZimVolumes.Builder(name)
        var selected = false
        storage.stream(tree, directory, cancel) { entry ->
            if (!entry.directory && parts.accepts(entry.name)) {
                if (entry.name == name && entry.uri == uri) selected = true
                parts.add(entry.name, part(storage, entry.uri, cancel))
            }
        }
        cancel.throwIfCanceled()
        if (!selected) throw IOException("zim_parts")
        return parts.open { cancel.isCanceled }
    }

    private fun part(storage: StorageAccess, uri: Uri, cancel: CancellationSignal): ZimVolumes.Opener {
        // The Java reader serializes opens and evicts old handles before reopening a part.
        var expected: SeekableSource.Identity? = null
        return ZimVolumes.Opener {
            val source = try {
                if (uri.scheme == "file") {
                    val path = File(requireNotNull(uri.path)).toPath()
                    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw FileNotFoundException()
                }
                SeekableSource.open(storage, uri, cancel)
            } catch (missing: FileNotFoundException) {
                if (expected != null) throw SeekableSource.Changed().apply { initCause(missing) }
                throw IOException("zim_parts", missing)
            }
            val identity = source.identity
            if (expected != null && expected != identity) {
                source.close()
                throw SeekableSource.Changed()
            }
            expected = identity
            source
        }
    }
}
