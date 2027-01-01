package app.reader404

import android.app.Service
import android.content.Intent
import android.os.*
import androidx.core.os.BundleCompat
import java.io.IOException
import java.util.concurrent.Executors

/** Untrusted Kindle bytes are decoded with no app UID, storage or network permissions. */
class MobiDecodeService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var active = ""
    private val incoming = Messenger(Handler(Looper.getMainLooper(), ::receive))

    private fun receive(message: Message): Boolean {
        val data = message.data.apply { classLoader = ParcelFileDescriptor::class.java.classLoader }
        val token = data.getString("token", "")
        if (message.what == CANCEL) {
            if (token.isNotEmpty() && active == token)
                android.os.Process.killProcess(android.os.Process.myPid())
            return true
        }
        if (message.what != DECODE) return false
        val input = BundleCompat.getParcelable(data, "input", ParcelFileDescriptor::class.java)
        val output = BundleCompat.getParcelable(data, "output", ParcelFileDescriptor::class.java)
        val reply = message.replyTo
        if (
            input == null ||
                output == null ||
                reply == null ||
                token.isEmpty() ||
                active.isNotEmpty()
        ) {
            close(input)
            close(output)
            respond(reply, token, 5)
            return true
        }
        active = token
        val deadline = Runnable {
            if (active == token) android.os.Process.killProcess(android.os.Process.myPid())
        }
        main.postDelayed(deadline, 90_000)
        worker.execute {
            val result =
                try {
                    MobiNative.convert(input.fd, output.fd)
                } catch (_: LinkageError) {
                    5
                } catch (_: RuntimeException) {
                    5
                } finally {
                    close(input)
                    close(output)
                }
            main.post {
                main.removeCallbacks(deadline)
                active = ""
                respond(reply, token, result)
            }
        }
        return true
    }

    override fun onBind(intent: Intent): IBinder = incoming.binder

    override fun onUnbind(intent: Intent): Boolean {
        if (active.isNotEmpty()) android.os.Process.killProcess(android.os.Process.myPid())
        return false
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val DECODE = 1
        const val CANCEL = 2

        @JvmStatic
        fun close(fd: ParcelFileDescriptor?) {
            try {
                fd?.close()
            } catch (_: IOException) {}
        }

        private fun respond(reply: Messenger?, token: String, code: Int) {
            if (reply == null) return
            val message = Message.obtain(null, DECODE, code, 0)
            message.data = Bundle().apply { putString("token", token) }
            try {
                reply.send(message)
            } catch (_: RemoteException) {}
        }
    }
}
