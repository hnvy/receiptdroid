package app.receiptdroid.ocr.paddle

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * A picture as PaddleOCR takes it: [width] × [height] pixels as 0xAARRGGBB ints (Android's Bitmap.getPixels,
 * or Java's BufferedImage.getRGB). The models read colours in BGR order, as OpenCV loads them.
 */
class Rgb(val width: Int, val height: Int, val pixels: IntArray) {
    init {
        require(width > 0 && height > 0 && pixels.size == width * height) { "A $width × $height picture needs ${width * height} pixels" }
    }

    /** Channel [c] (0 blue, 1 green, 2 red) of the pixel at ([x], [y]), 0–255. */
    fun channel(x: Int, y: Int, c: Int): Int = (pixels[y * width + x] shr (8 * c)) and 0xFF

    /**
     * Resized to [w] × [h] as OpenCV's cv2.resize does with INTER_LINEAR: each pixel's centre mapped back,
     * (x + 0.5) × scale − 0.5, and the four around it blended. Returned as BGR channels, each [h] × [w], 0–255.
     */
    fun resized(w: Int, h: Int): Array<FloatArray> {
        val out = Array(3) { FloatArray(w * h) }
        val sx = width.toDouble() / w
        val sy = height.toDouble() / h
        val x0 = IntArray(w); val x1 = IntArray(w); val fx = FloatArray(w)
        for (x in 0 until w) {
            val src = max((x + 0.5) * sx - 0.5, 0.0)
            val i = min(floor(src).toInt(), width - 1)
            x0[x] = i; x1[x] = min(i + 1, width - 1); fx[x] = (src - i).toFloat().coerceIn(0f, 1f)
        }
        for (y in 0 until h) {
            val src = max((y + 0.5) * sy - 0.5, 0.0)
            val j0 = min(floor(src).toInt(), height - 1)
            val j1 = min(j0 + 1, height - 1)
            val fy = (src - j0).toFloat().coerceIn(0f, 1f)
            for (x in 0 until w) {
                val a = pixels[j0 * width + x0[x]]; val b = pixels[j0 * width + x1[x]]
                val c = pixels[j1 * width + x0[x]]; val d = pixels[j1 * width + x1[x]]
                for (ch in 0 until 3) {
                    val s = 8 * ch
                    val top = ((a shr s) and 0xFF) * (1 - fx[x]) + ((b shr s) and 0xFF) * fx[x]
                    val bottom = ((c shr s) and 0xFF) * (1 - fx[x]) + ((d shr s) and 0xFF) * fx[x]
                    out[ch][y * w + x] = top * (1 - fy) + bottom * fy
                }
            }
        }
        return out
    }

    /** Turned a quarter anticlockwise, as numpy's rot90: the right-hand column becomes the top row. */
    fun rotatedAnticlockwise(): Rgb {
        val out = IntArray(width * height)
        for (y in 0 until height) for (x in 0 until width) out[(width - 1 - x) * height + y] = pixels[y * width + x]
        return Rgb(height, width, out)
    }
}
