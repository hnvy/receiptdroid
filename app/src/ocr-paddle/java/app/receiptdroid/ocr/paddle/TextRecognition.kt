package app.receiptdroid.ocr.paddle

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * PaddleOCR's text recognition (CTC) before and after its model, as PaddleX does it for PP-OCRv5: each line
 * cut out of the picture and straightened, sized to the model's height, and its output read back into text.
 *
 * @param characters the model's dictionary, in order (its inference.yml's character_dict)
 */
class TextRecognition(characters: List<String>) {
    /** What each of the model's outputs means: "blank" first, then the dictionary, then a space. */
    private val classes: List<String> = listOf("") + characters + " "

    val classCount: Int get() = classes.size

    /**
     * The line inside [quad]'s corners on [image], straightened (PaddleOCR's get_rotate_crop_image): as wide
     * and high as its longer sides, sampled bicubically, edges repeated; a line half again as tall as it's
     * wide (text running down) turned to run across. Null if it has no width or height.
     */
    fun crop(image: Rgb, quad: List<Point>): Rgb? {
        val w = max(hypot(quad[0].x - quad[1].x, quad[0].y - quad[1].y), hypot(quad[2].x - quad[3].x, quad[2].y - quad[3].y)).toInt()
        val h = max(hypot(quad[0].x - quad[3].x, quad[0].y - quad[3].y), hypot(quad[1].x - quad[2].x, quad[1].y - quad[2].y)).toInt()
        if (w <= 0 || h <= 0) return null
        // Each pixel of the crop, back to where it is on the picture.
        val back = Geometry.perspective(
            listOf(Point(0.0, 0.0), Point(w.toDouble(), 0.0), Point(w.toDouble(), h.toDouble()), Point(0.0, h.toDouble())), quad,
        )
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val p = Geometry.apply(back, x.toDouble(), y.toDouble())
            out[y * w + x] = bicubic(image, p.x, p.y)
        }
        val crop = Rgb(w, h, out)
        return if (h.toDouble() / w >= 1.5) crop.rotatedAnticlockwise() else crop
    }

    /**
     * [line] as the model's input, 1 × 3 × 48 × width: 48 high, as wide as its shape makes it but at least
     * 320 (zeros after it) and at most 3200; BGR, each value from −1 to 1. Returns the values and the width.
     */
    fun input(line: Rgb): Pair<FloatArray, Int> {
        val ratio = line.width / line.height.toDouble()
        var width = (HEIGHT * max(MIN_WIDTH / HEIGHT.toDouble(), ratio)).toInt()
        val resizedW: Int
        if (width > MAX_WIDTH) {
            width = MAX_WIDTH
            resizedW = MAX_WIDTH
        } else {
            resizedW = min(width, ceil(HEIGHT * ratio).toInt())
        }
        val channels = line.resized(resizedW, HEIGHT)
        val out = FloatArray(3 * HEIGHT * width)
        for (c in 0 until 3) for (y in 0 until HEIGHT) for (x in 0 until resizedW) {
            out[c * HEIGHT * width + y * width + x] = (channels[c][y * resizedW + x] / 255f - 0.5f) / 0.5f
        }
        return out to width
    }

    /**
     * The text in the model's output, [steps] × [classCount] likelihoods: the likeliest at each step, a
     * repeat or "blank" dropped, and how sure (the mean of the likelihoods kept; 0 with none).
     */
    fun decode(output: FloatArray, steps: Int): Pair<String, Double> {
        val n = classes.size
        require(output.size >= steps * n) { "The model gave ${output.size} values for $steps steps of $n" }
        val text = StringBuilder()
        var sum = 0.0
        var kept = 0
        var last = -1
        for (t in 0 until steps) {
            var best = 0
            var p = output[t * n]
            for (k in 1 until n) if (output[t * n + k] > p) { p = output[t * n + k]; best = k }
            if (best != 0 && best != last) { text.append(classes[best]); sum += p; kept++ }
            last = best
        }
        return text.toString() to (if (kept == 0) 0.0 else sum / kept)
    }

    /** The pixel at ([x], [y]) by OpenCV's bicubic sampling (a = −0.75), the picture's edge pixels repeated beyond it. */
    private fun bicubic(image: Rgb, x: Double, y: Double): Int {
        val x0 = floor(x).toInt(); val y0 = floor(y).toInt()
        val wx = weights(x - x0); val wy = weights(y - y0)
        var r = 0.0; var g = 0.0; var b = 0.0
        for (j in 0 until 4) {
            val yy = (y0 - 1 + j).coerceIn(0, image.height - 1)
            for (i in 0 until 4) {
                val xx = (x0 - 1 + i).coerceIn(0, image.width - 1)
                val p = image.pixels[yy * image.width + xx]
                val k = wx[i] * wy[j]
                b += (p and 0xFF) * k; g += ((p shr 8) and 0xFF) * k; r += ((p shr 16) and 0xFF) * k
            }
        }
        fun clamp(v: Double) = (v + 0.5).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (clamp(r) shl 16) or (clamp(g) shl 8) or clamp(b)
    }

    private fun weights(t: Double): DoubleArray {
        val a = -0.75
        fun near(d: Double) = ((a + 2) * d - (a + 3)) * d * d + 1
        fun far(d: Double) = ((a * d - 5 * a) * d + 8 * a) * d - 4 * a
        return doubleArrayOf(far(1 + t), near(t), near(1 - t), far(2 - t))
    }

    companion object {
        const val HEIGHT = 48
        private const val MIN_WIDTH = 320
        private const val MAX_WIDTH = 3200
    }
}
