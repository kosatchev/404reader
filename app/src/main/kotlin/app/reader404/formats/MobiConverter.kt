package app.reader404.formats

import app.reader404.MobiDecodeService

import android.content.*
import android.os.*
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock

/** FD-only IPC: the isolated process receives neither a document URI nor cache paths. */
internal object MobiConverter {
    private val lock = ReentrantLock()

    fun interface Factory {
        @Throws(Exception::class) fun convert(context: Context, input: File): String
    }

    @JvmStatic
    @Throws(Exception::class)
    fun convert(context: Context, input: File): String {
        val fingerprint = OcrModels.hash(input) { Thread.currentThread().isInterrupted }
        lock.lockInterruptibly()
        var output: File? = null
        try {
            output = File.createTempFile("kindle-", ".epub", context.cacheDir)
            run(context.applicationContext, input, output)
            if (Thread.currentThread().isInterrupted) throw CancellationException()
            Files.move(output.toPath(), input.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return fingerprint
        } finally {
            output?.delete()
            lock.unlock()
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun run(context: Context, input: File, output: File) {
        val done = CountDownLatch(1)
        val status = AtomicInteger(5)
        val token = UUID.randomUUID().toString()
        var remote: Messenger? = null // Main thread only.
        val main = Handler(Looper.getMainLooper())
        val reply =
            Messenger(
                Handler(Looper.getMainLooper()) { message ->
                    if (token == message.data.getString("token")) {
                        status.set(message.arg1)
                        done.countDown()
                    }
                    true
                }
            )
        val connection =
            object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    val decoder = Messenger(binder)
                    remote = decoder
                    try {
                        ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY).use {
                            source ->
                            ParcelFileDescriptor.open(
                                    output,
                                    ParcelFileDescriptor.MODE_WRITE_ONLY or
                                        ParcelFileDescriptor.MODE_TRUNCATE,
                                )
                                .use { target ->
                                    val message = Message.obtain(null, MobiDecodeService.DECODE)
                                    message.data =
                                        Bundle().apply {
                                            putString("token", token)
                                            putParcelable("input", source)
                                            putParcelable("output", target)
                                        }
                                    message.replyTo = reply
                                    decoder.send(message)
                                }
                        }
                    } catch (_: IOException) {
                        done.countDown()
                    } catch (_: RemoteException) {
                        done.countDown()
                    } catch (_: RuntimeException) {
                        done.countDown()
                    }
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    done.countDown()
                }

                override fun onBindingDied(name: ComponentName) {
                    done.countDown()
                }

                override fun onNullBinding(name: ComponentName) {
                    done.countDown()
                }
            }
        if (
            !context.bindService(
                Intent(context, MobiDecodeService::class.java),
                connection,
                Context.BIND_AUTO_CREATE,
            )
        )
            throw IOException("book_engine")
        try {
            if (!done.await(100, TimeUnit.SECONDS)) throw IOException("book_timeout")
            error(status.get())?.let { throw IOException(it) }
        } finally {
            // Keep cancellation ahead of unbind even when binding completes during cancellation.
            main.post {
                if (!(done.count == 0L && status.get() != 5)) {
                    val cancel = Message.obtain(null, MobiDecodeService.CANCEL)
                    cancel.data = Bundle().apply { putString("token", token) }
                    try {
                        remote?.send(cancel)
                    } catch (_: RemoteException) {}
                }
                try {
                    context.unbindService(connection)
                } catch (_: IllegalArgumentException) {}
            }
        }
    }

    @JvmStatic
    fun error(code: Int): String? =
        when (code) {
            0 -> null
            1 -> "book_invalid"
            2 -> "book_drm"
            3 -> "book_limit"
            4 -> "book_fixed_layout"
            else -> "book_engine"
        }
}
