package app.reader404.media

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class ImageMotionTest {
    private fun be(value: Int) = ByteArrayOutputStream().also { DataOutputStream(it).writeInt(value) }.toByteArray()
    private fun chunk(type: String, bytes: ByteArray) = be(bytes.size) + type.toByteArray() + bytes + be(0)
    private val png = byteArrayOf(-119,80,78,71,13,10,26,10) + chunk("IHDR", ByteArray(13))
    private fun detect(bytes: ByteArray) = ImageMotion.probe(ByteArrayInputStream(bytes)).kind
    private fun fixture(name: String) = File("../testdata/images/$name").inputStream().use { ImageMotion.probe(it).kind }

    @Test fun realContainersDistinguishStaticImagesAndAnimations() {
        assertEquals(ImageMotion.Kind.STATIC, fixture("1.png"))
        assertEquals(ImageMotion.Kind.STATIC, fixture("12.webp"))
        assertEquals(ImageMotion.Kind.STATIC, fixture("13.avif"))
        assertEquals(ImageMotion.Kind.ANIMATED, fixture("15.gif"))
        assertEquals(ImageMotion.Kind.ANIMATED, fixture("16-animated.webp"))
        assertEquals(ImageMotion.Kind.ANIMATED, fixture("17.apng"))
    }
    @Test fun chunkPayloadCannotImpersonateAnAnimationHeader() {
        assertEquals(ImageMotion.Kind.STATIC, detect(png + chunk("tEXt", "acTL".toByteArray()) + chunk("IDAT", byteArrayOf())))
        assertEquals(ImageMotion.Kind.ANIMATED, detect(png + chunk("acTL", be(2) + be(0))))
        val simple = "RIFF".toByteArray() + byteArrayOf(20,0,0,0) + "WEBPVP8 ".toByteArray() + byteArrayOf(8,0,0,0) + "ANIMabcd".toByteArray()
        assertEquals(ImageMotion.Kind.STATIC, detect(simple))
    }
    @Test fun avifChecksCompatibleBrandsAndExtendedBoxSize() {
        fun ftyp(major: String, brands: String) = be(16 + brands.length) + "ftyp$major".toByteArray() + be(0) + brands.toByteArray()
        assertEquals(ImageMotion.Kind.STATIC, detect(ftyp("avif", "mif1") + "avis".toByteArray()))
        assertEquals(ImageMotion.Kind.ANIMATED, detect(ftyp("avif", "mif1avis")))
        assertEquals(ImageMotion.Kind.ANIMATED, detect(ftyp("avis", "mif1")))
        assertEquals(ImageMotion.Kind.STATIC, detect(be(1) + "ftyp".toByteArray() + be(0) + be(24) + "avif".toByteArray() + be(0)))
    }
    @Test fun singleFrameGifDoesNotKeepTheReaderAwake() {
        val header = "GIF89a".toByteArray() + byteArrayOf(1,0,1,0,0,0,0)
        val frame = byteArrayOf(0x2c,0,0,0,0,1,0,1,0,0,2,2,0x44,1,0)
        assertEquals(ImageMotion.Kind.STATIC, detect(header + frame + byteArrayOf(0x3b)))
        assertEquals(ImageMotion.Kind.ANIMATED, detect(header + frame + frame + byteArrayOf(0x3b)))
    }
    @Test fun inspectionIsBoundedAndReplaysEveryByteForTheDecoder() {
        val bytes = png + chunk("iCCP", ByteArray(ImageMotion.LIMIT * 2)) + chunk("IDAT", byteArrayOf())
        var read = 0
        val source = object : ByteArrayInputStream(bytes) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b,off,len).also { if (it > 0) read += it }
        }
        val result = ImageMotion.probe(source)
        assertEquals(ImageMotion.Kind.UNKNOWN, result.kind)
        assertTrue(read <= ImageMotion.LIMIT)
        assertArrayEquals(bytes, result.stream.readBytes())
        for (size in 0..11) assertEquals(ImageMotion.Kind.UNKNOWN, detect(ByteArray(size)))
        assertEquals(ImageMotion.Kind.UNKNOWN, detect(png + be(-1) + "tEXt".toByteArray()))
    }
    @Test fun inlineImagesUseTheSameBoundedDetector() {
        val bytes = png + chunk("IDAT", byteArrayOf())
        assertEquals(ImageMotion.Kind.STATIC, ImageMotion.dataUri("data:image/png;base64," + Base64.getEncoder().encodeToString(bytes)))
        assertEquals(ImageMotion.Kind.UNKNOWN, ImageMotion.dataUri("data:image/png;base64,invalid!"))
    }
}
