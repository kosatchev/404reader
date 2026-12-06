package app.reader404.reader

import kotlin.math.*

/** Conservative, bounded image geometry. No OCR, model, document decoder or UI dependency. */
internal object SpreadDetector {
    const val VERSION = 1
    const val MAX_EDGE = 640
    data class Result(val cut: Float?, val confidence: Float)
    fun detect(pixels: IntArray, width: Int, height: Int): Result {
        require(width in 1..MAX_EDGE && height in 1..MAX_EDGE && pixels.size == width * height)
        fun whole() = Result(null, 0f)
        if (width < 100 || height < 100 || width.toFloat() / height !in 1.15f..2.25f) return whole()
        val ink = BooleanArray(pixels.size)
        val columns = IntArray(width)
        var total = 0
        var paper = 0
        for (y in 0 until height) for (x in 0 until width) {
            val c = pixels[y * width + x]
            val alpha = c ushr 24
            val r = (c ushr 16) and 255; val g = (c ushr 8) and 255; val b = c and 255
            val light = (r * 54 + g * 183 + b * 19) / 256
            val marked = alpha >= 128 && light < 175
            if (marked) { ink[y * width + x] = true; columns[x]++; total++ }
            if ((x < width / 32 || x >= width - width / 32) && (y < height / 32 || y >= height - height / 32)) {
                if (alpha < 128 || minOf(r, g, b) > 185 && maxOf(r, g, b) - minOf(r, g, b) < 55) paper++
            }
        }
        val cornerSamples = 4 * (width / 32) * (height / 32)
        if (paper < cornerSamples * .82f || total < width * height * .008f || total > width * height * .32f) return whole()
        var best = whole()
        val central = (width * .37f).toInt()..(width * .63f).toInt()
        // Candidate separators are empty corridors or a narrow persistent dark fold with clear sides.
        var examinedUntil = -1
        for (x in central) {
            if (x <= examinedUntil) continue
            var left = x
            var right = x
            val fold = columns[x] > height * .70f
            if (fold) {
                while (left > 0 && columns[left - 1] > height * .60f) left--
                while (right + 1 < width && columns[right + 1] > height * .60f) right++
                if (right - left + 1 > width * .025f) continue
                val gap = max(2, (width * .012f).toInt())
                if ((left - gap until left).any { it < 0 || columns[it] > height * .08f } ||
                    (right + 1..right + gap).any { it >= width || columns[it] > height * .08f }) continue
            } else {
                if (columns[x] > height * .025f) continue
                while (left > 0 && columns[left - 1] <= height * .025f) left--
                while (right + 1 < width && columns[right + 1] <= height * .025f) right++
                if (right - left + 1 < width * .045f || right - left + 1 > width * .24f) continue
            }
            examinedUntil = right
            val center = (left + right + 1) / 2f
            if (center / width !in .37f.. .63f) continue
            val outside = max(3, (width * .025f).toInt())
            var a = 0; var b = 0; var aRows = 0; var bRows = 0; var crossing = 0
            var aMin = width; var aMax = 0; var bMin = width; var bMax = 0
            for (y in 0 until height) {
                var aa = 0; var bb = 0; var middle = 0
                for (xx in outside until left) if (ink[y * width + xx]) { aa++; aMin = min(aMin, xx); aMax = max(aMax, xx) }
                for (xx in right + 1 until width - outside) if (ink[y * width + xx]) { bb++; bMin = min(bMin, xx); bMax = max(bMax, xx) }
                if (!fold) for (xx in left..right) if (ink[y * width + xx]) middle++
                if (aa > width * .025f) aRows++
                if (bb > width * .025f) bRows++
                if (aa > width * .025f && bb > width * .025f && middle > (right - left + 1) * .25f) crossing++
                a += aa; b += bb
            }
            if (min(a, b) < max(a, b) * .30f || min(aRows, bRows) < height * .12f || crossing > height * .025f) continue
            if (aMax - aMin < width * .18f || bMax - bMin < width * .18f) continue
            val outerMargins = aMin + width - 1 - bMax
            if (!fold && right - left + 1 < outerMargins * .65f) continue
            val score = (if (fold) .96f else .84f) - abs(center / width - .5f) * .5f
            if (score > best.confidence) best = Result(center / width, score)
        }
        return best
    }
}
