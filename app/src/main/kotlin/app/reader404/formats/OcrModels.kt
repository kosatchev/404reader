package app.reader404.formats

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.function.BooleanSupplier
import org.json.JSONException
import org.json.JSONObject

/** Install the selected bundled OCR profile, validating every model before publication. */
internal class OcrModels @Throws(IOException::class) constructor(context: Context) {
    private val context = context.applicationContext
    private val manifest: JSONObject

    init {
        manifest =
            try {
                JSONObject(
                    String(
                        TextCodec.read(context.assets.open("ocr/models.json"), 65536),
                        StandardCharsets.UTF_8,
                    )
                )
            } catch (failure: JSONException) {
                throw IOException("ocr_models", failure)
            }
    }

    fun files(profile: OcrProfile): List<JSONObject> {
        try {
            val result = ArrayList<JSONObject>()
            val files = manifest.getJSONArray("models")
            for (i in 0 until files.length()) {
                val file = files.getJSONObject(i)
                if (profile.id == file.getString("profile")) result.add(file)
            }
            if (result.size != 2) throw IllegalStateException("ocr_models")
            return result
        } catch (failure: JSONException) {
            throw IllegalStateException("ocr_models", failure)
        }
    }

    fun revision(profile: OcrProfile): String {
        val input = StringBuilder("t4a-4.9.0-lstm-layout1-")
        for (file in files(profile)) input.append(file.optString("sha256"))
        return hex(digest(input.toString().toByteArray(StandardCharsets.UTF_8))).substring(0, 24)
    }

    @Throws(IOException::class)
    fun install(profile: OcrProfile, cancelled: BooleanSupplier): File {
        synchronized(OcrModels::class.java) {
            val root = File(context.filesDir, "ocr-models/" + profile.id + "-" + revision(profile))
            val data = File(root, "tessdata")
            if (!data.isDirectory && !data.mkdirs()) throw IOException("ocr_models")
            for (file in files(profile)) {
                check(cancelled)
                val target = File(data, file.optString("language") + ".traineddata")
                val expected = file.optString("sha256")
                if (target.length() == file.optLong("bytes") && hash(target, cancelled) == expected)
                    continue
                val temp = File.createTempFile("model-", ".part", data)
                try {
                    context.assets.open(file.optString("asset")).use { input ->
                        FileOutputStream(temp).use { output ->
                            val buffer = ByteArray(32768)
                            while (true) {
                                val count = input.read(buffer)
                                if (count == -1) break
                                check(cancelled)
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                } catch (failure: Throwable) {
                    temp.delete()
                    throw failure
                }
                try {
                    check(cancelled)
                    if (temp.length() != file.optLong("bytes") || hash(temp, cancelled) != expected)
                        throw IOException("ocr_models")
                    Files.move(
                        temp.toPath(),
                        target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } finally {
                    temp.delete()
                }
            }
            return root
        }
    }

    companion object {
        @JvmStatic
        fun check(cancelled: BooleanSupplier) {
            if (cancelled.asBoolean || Thread.currentThread().isInterrupted)
                throw CancellationException()
        }

        @JvmStatic
        fun sha(): MessageDigest =
            try {
                MessageDigest.getInstance("SHA-256")
            } catch (failure: NoSuchAlgorithmException) {
                throw AssertionError(failure)
            }

        @JvmStatic
        fun hex(bytes: ByteArray): String = buildString {
            for (byte in bytes) append(String.format(Locale.ROOT, "%02x", byte.toInt() and 255))
        }

        @JvmStatic fun digest(data: ByteArray): ByteArray = sha().digest(data)

        @JvmStatic
        @Throws(IOException::class)
        fun hash(file: File, cancelled: BooleanSupplier): String {
            val digest = sha()
            FileInputStream(file).use { input ->
                val buffer = ByteArray(32768)
                while (true) {
                    val count = input.read(buffer)
                    if (count == -1) break
                    check(cancelled)
                    digest.update(buffer, 0, count)
                }
            }
            return hex(digest.digest())
        }
    }
}
