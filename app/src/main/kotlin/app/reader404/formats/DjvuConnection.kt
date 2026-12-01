package app.reader404.formats

import app.reader404.DjvuDecodeService

import android.content.*
import android.os.*
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

/** Blocking worker API over Messenger. Pixel/text payloads travel through bounded cache FDs. */
internal class DjvuConnection @Throws(IOException::class) constructor(context: Context) :
    AutoCloseable {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val document = UUID.randomUUID().toString()
    private val connected = CountDownLatch(1)
    private val pending = ConcurrentHashMap<String, Reply>()
    private val closed = AtomicBoolean()
    @Volatile private var remote: Messenger? = null
    @Volatile private var dead = false
    @Volatile private var bound = false

    private class Reply {
        val done = CountDownLatch(1)
        @Volatile var status = -4
    }

    private val replies =
        Messenger(
            Handler(Looper.getMainLooper()) { message ->
                pending[message.data.getString("request", "")]?.let {
                    it.status = message.arg1
                    it.done.countDown()
                }
                true
            }
        )
    private val connection =
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                remote = Messenger(binder)
                connected.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = died()

            override fun onBindingDied(name: ComponentName) = died()

            override fun onNullBinding(name: ComponentName) = died()
        }

    init {
        check(Looper.myLooper() != Looper.getMainLooper()) { "DjVu must open on a worker" }
        try {
            bound =
                this.context.bindService(
                    Intent(this.context, DjvuDecodeService::class.java),
                    connection,
                    Context.BIND_AUTO_CREATE,
                )
            if (!bound || !connected.await(15, TimeUnit.SECONDS) || dead)
                throw IOException("djvu_engine")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            close()
            throw CancellationException()
        } catch (failure: IOException) {
            close()
            throw failure
        } catch (failure: RuntimeException) {
            close()
            throw failure
        }
    }

    private fun died() {
        dead = true
        connected.countDown()
        pending.values.forEach { it.done.countDown() }
    }

    @Synchronized
    @Throws(IOException::class)
    fun request(operation: Int, input: File?, vararg args: Int): ByteArray {
        val decoder = remote
        if (closed.get() || dead || decoder == null) throw IOException("djvu_engine")
        val output = File.createTempFile("djvu-ipc-", ".data", context.cacheDir)
        val request = UUID.randomUUID().toString()
        val wait = Reply()
        pending[request] = wait
        try {
            val source = input?.let {
                ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            source.use {
                ParcelFileDescriptor.open(
                        output,
                        ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE,
                    )
                    .use { target ->
                        val message = Message.obtain(null, operation)
                        message.data =
                            Bundle().apply {
                                putString("document", document)
                                putString("request", request)
                                putIntArray("args", args)
                                if (source != null) putParcelable("input", source)
                                putParcelable("output", target)
                            }
                        message.replyTo = replies
                        decoder.send(message)
                        if (!wait.done.await(100, TimeUnit.SECONDS)) {
                            close()
                            throw IOException("djvu_timeout")
                        }
                        if (closed.get() || dead) throw IOException("djvu_engine")
                        if (wait.status != 0) throw IOException(error(wait.status))
                        if (output.length() > RESULT_LIMIT) throw IOException("djvu_limit")
                        return Files.readAllBytes(output.toPath())
                    }
            }
        } catch (failure: RemoteException) {
            died()
            throw IOException("djvu_engine", failure)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            close()
            throw CancellationException()
        } finally {
            pending.remove(request)
            output.delete()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        pending.values.forEach { it.done.countDown() }
        // Never wait for callbacks: stale Prepared results can be discarded on the UI thread.
        main.post {
            val decoder = remote
            if (decoder != null && !dead) {
                val message = Message.obtain(null, 4)
                message.data =
                    Bundle().apply {
                        putString("document", document)
                        putIntArray("args", IntArray(7))
                    }
                try {
                    decoder.send(message)
                } catch (_: RemoteException) {}
            }
            if (bound) {
                try {
                    context.unbindService(connection)
                } catch (_: IllegalArgumentException) {}
            }
            bound = false
        }
    }

    companion object {
        const val RESULT_LIMIT = 8 * 1024 * 1024

        @JvmStatic
        fun error(status: Int): String =
            when (status) {
                -1 -> "djvu_invalid"
                -2 -> "djvu_limit"
                -3 -> "djvu_indirect"
                else -> "djvu_engine"
            }
    }
}
