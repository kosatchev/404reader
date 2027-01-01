package app.reader404

import android.app.Service
import android.content.Intent
import android.os.*
import androidx.core.os.BundleCompat
import java.util.concurrent.Executors

/** Persistent FD-only decoder without application UID, paths or network permissions. */
class DjvuDecodeService : Service() {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var destroyed = false
    private val documents = HashMap<String, Long>() // Worker confined.
    private val incoming = Messenger(Handler(Looper.getMainLooper(), ::receive))

    private fun receive(message: Message): Boolean {
        val data = message.data.apply { classLoader = ParcelFileDescriptor::class.java.classLoader }
        val document = data.getString("document", "")
        val request = data.getString("request", "")
        val operation = message.what
        val input = BundleCompat.getParcelable(data, "input", ParcelFileDescriptor::class.java)
        val output = BundleCompat.getParcelable(data, "output", ParcelFileDescriptor::class.java)
        val args = data.getIntArray("args")
        val reply = message.replyTo
        if (
            destroyed ||
                document.isEmpty() ||
                operation !in 1..4 ||
                (operation != 4 && output == null) ||
                (operation == 1 && input == null) ||
                args == null ||
                args.size != 7
        ) {
            MobiDecodeService.close(input)
            MobiDecodeService.close(output)
            respond(reply, request, -4)
            return true
        }
        worker.execute {
            val watchdog = Runnable { android.os.Process.killProcess(android.os.Process.myPid()) }
            main.postDelayed(watchdog, 90_000)
            val status =
                try {
                    val handle = documents[document]
                    when {
                        operation == 1 -> {
                            if (handle == null && documents.size < 3) {
                                val opened = DjvuNative.run(1, 0, input!!.fd, output!!.fd, args)
                                if (isNativeHandle(opened)) {
                                    documents[document] = opened
                                    0
                                } else opened.toInt()
                            } else if (documents.size >= 3) -2 else -1
                        }
                        operation == 4 -> {
                            if (handle != null) {
                                DjvuNative.run(4, handle, -1, -1, args)
                                documents.remove(document)
                            }
                            0
                        }
                        handle != null ->
                            DjvuNative.run(operation, handle, -1, output!!.fd, args).toInt()
                        else -> -4
                    }
                } catch (_: LinkageError) {
                    -4
                } catch (_: RuntimeException) {
                    -4
                } finally {
                    MobiDecodeService.close(input)
                    MobiDecodeService.close(output)
                    main.removeCallbacks(watchdog)
                }
            respond(reply, request, status)
        }
        return true
    }

    override fun onBind(intent: Intent): IBinder = incoming.binder

    override fun onDestroy() {
        destroyed = true
        // Drain accepted operations before releasing handles. Android may already reuse this
        // process.
        worker.execute {
            for (handle in documents.values) {
                try {
                    DjvuNative.run(4, handle, -1, -1, IntArray(7))
                } catch (_: LinkageError) {} catch (_: RuntimeException) {}
            }
            documents.clear()
        }
        super.onDestroy()
    }

    companion object {
        // Serial across service recreation: native initialization/accounting are process-wide.
        private val worker = Executors.newSingleThreadExecutor()

        @JvmStatic fun isNativeHandle(value: Long): Boolean = value > 0 || value < -4

        private fun respond(reply: Messenger?, request: String, status: Int) {
            if (reply == null) return
            val response = Message.obtain(null, 1, status, 0)
            response.data = Bundle().apply { putString("request", request) }
            try {
                reply.send(response)
            } catch (_: RemoteException) {}
        }
    }
}
