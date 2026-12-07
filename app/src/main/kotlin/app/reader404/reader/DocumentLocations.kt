package app.reader404.reader

import app.reader404.library.DocumentSnapshot
import app.reader404.media.ImageKinds
import app.reader404.storage.DocRef

import java.io.Closeable
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Runtime document identities are distinct from paths, which a file operation can change. */
internal class DocumentLocations {
    internal data class Location(
        val id: String,
        val uri: String,
        val tree: String,
        val path: String,
        val name: String,
        val mime: String,
    ) {
        constructor(ref: DocRef) : this(ref.id(), ref.uri, ref.tree, ref.path, ref.name, ref.mime)
    }

    internal class Record
    internal constructor(
        internal var value: Location,
        internal var owners: Int = 1,
        internal var moved: Boolean = false,
        internal var contentVersion: Long = 0,
    )

    private val lock = Any()
    private val records = IdentityHashMap<Record, Unit>()

    /** Only live readers/preparations need invalidation; no history of file paths is retained. */
    fun contentChanged(uri: String, replacement: String = uri) = synchronized(lock) {
        val id = DocRef(uri).id()
        val nextId = DocRef(replacement).id()
        records.keys.forEach {
            if (it.value.id == id || it.value.id == nextId) {
                if (it.value.id == id && id != nextId) {
                    // SAF providers may assign a new document ID to the verified replacement.
                    it.value = it.value.copy(id = nextId, uri = replacement)
                    it.moved = true
                }
                it.contentVersion++
            }
        }
    }

    fun attach(snapshot: DocumentSnapshot): Lease =
        synchronized(lock) {
            val record = Record(Location(snapshot.restore()))
            records[record] = Unit
            Lease(this, record)
        }

    /** Runs inside the repository's serial write, before later queued positions are saved. */
    fun relocate(oldUri: String, destination: DocumentSnapshot) =
        synchronized(lock) {
            val old = DocRef(oldUri).id()
            val next = Location(destination.restore())
            records.keys.forEach { record ->
                if (record.value.id == old) {
                    record.value = next
                    record.moved = true
                }
            }
        }

    private fun retain(lease: Lease): Lease =
        synchronized(lock) {
            check(!lease.released.get()) { "Document location lease is closed" }
            check(lease.record in records)
            lease.record.owners++
            Lease(this, lease.record)
        }

    private fun release(record: Record) =
        synchronized(lock) {
            check(record.owners > 0)
            if (--record.owners == 0) records.remove(record)
        }

    private fun apply(lease: Lease, snapshot: DocumentSnapshot): DocumentSnapshot {
        val location =
            synchronized(lock) {
                check(!lease.released.get()) { "Document location lease is closed" }
                if (!lease.record.moved) return snapshot
                lease.record.value
            }
        val ref = snapshot.restore()
        if (
            ref.id() == location.id &&
                ref.uri == location.uri &&
                ref.tree == location.tree &&
                ref.path == location.path &&
                ref.name == location.name
        )
            return snapshot
        ref.uri = location.uri
        ref.tree = location.tree
        ref.path = location.path
        ref.name = location.name
        if (location.mime.isNotEmpty()) ref.mime = location.mime
        if (ImageKinds.supported(ref.name, ref.mime)) ref.title = ""
        return DocumentSnapshot.capture(ref)
    }

    class Lease
    internal constructor(private val owner: DocumentLocations, internal val record: Record) :
        Closeable {
        internal val released = AtomicBoolean()

        val contentVersion: Long
            get() = synchronized(owner.lock) {
                check(!released.get())
                record.contentVersion
            }

        fun resolve(snapshot: DocumentSnapshot) =
            synchronized(owner.lock) {
                check(!released.get())
                if (!record.moved) record.value = Location(snapshot.restore())
            }

        fun retain(): Lease = owner.retain(this)

        fun apply(snapshot: DocumentSnapshot): DocumentSnapshot = owner.apply(this, snapshot)

        override fun close() {
            if (released.compareAndSet(false, true)) owner.release(record)
        }
    }
}
