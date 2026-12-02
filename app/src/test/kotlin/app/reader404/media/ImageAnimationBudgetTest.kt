package app.reader404.media

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class ImageAnimationBudgetTest {
    private fun declaredGif(frames: Int, edge: Int): File {
        val file = File.createTempFile("animation-budget-", ".gif")
        FileOutputStream(file).use { out ->
            out.write("GIF89a".toByteArray(Charsets.US_ASCII))
            fun word(value: Int) {
                out.write(value and 255)
                out.write(value ushr 8)
            }
            word(edge)
            word(edge)
            out.write(byteArrayOf(0, 0, 0))
            repeat(frames) {
                out.write(0x2c)
                word(0)
                word(0)
                word(edge)
                word(edge)
                out.write(byteArrayOf(0, 2, 2, 0x44, 1, 0))
            }
            out.write(0x3b)
        }
        return file
    }

    private fun checkBudget(frames: Int, edge: Int, allowed: Boolean) {
        val file = declaredGif(frames, edge)
        try {
            val metadata = ImageCodec.Metadata(edge, edge, 1, true, "gif")
            if (allowed) ImageCodec.animationBudget(file, metadata)
            else
                assertEquals(
                    "image_animation_limit",
                    assertThrows(IOException::class.java) {
                            ImageCodec.animationBudget(file, metadata)
                        }
                        .message,
                )
        } finally {
            file.delete()
        }
    }

    @Test
    fun cumulativeFrameAreaIsLimitedBeforeDecoding() {
        checkBudget(8, 2000, true)
        checkBudget(9, 2000, false)
    }

    @Test
    fun TinyFramesCannotBypassTheFrameCountLimit() {
        checkBudget(5000, 1, true)
        checkBudget(5001, 1, false)
    }
}
