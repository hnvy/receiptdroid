package app.receiptdroid.ocr.paddle

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/** A line of text found: its corners on the picture (top left, top right, bottom right, bottom left), and how sure. */
data class Quad(val corners: List<Point>, val score: Double)

/**
 * PaddleOCR's text detection (DB) before and after its model, as PaddleX does it for PP-OCRv5: the picture
 * sized for the model and normalised, and the model's map of how likely each pixel is text turned into
 * boxes round lines. The defaults are the model's own (its inference.yml).
 */
class TextDetection(
    private val longestSide: Int = 960,
    private val threshold: Float = 0.3f,
    private val boxThreshold: Double = 0.6,
    private val unclipRatio: Double = 1.5,
    private val maxCandidates: Int = 1000,
) {
    /**
     * The size the model reads [width] × [height] at: the longest side at most [longestSide], then each a
     * multiple of 32 (rounded as Python rounds, halves to even), at least 32.
     */
    fun inputSize(width: Int, height: Int): Pair<Int, Int> {
        val ratio = if (max(width, height) > longestSide) longestSide.toDouble() / max(width, height) else 1.0
        fun fit(side: Int) = max((round((side * ratio).toInt() / 32.0) * 32).toInt(), 32)
        return fit(width) to fit(height)
    }

    /** [image] as the model's input: 1 × 3 × h × w, BGR, each channel normalised with ImageNet's mean and spread. */
    fun input(image: Rgb, w: Int, h: Int): FloatArray {
        val channels = image.resized(w, h)
        val out = FloatArray(3 * w * h)
        for (c in 0 until 3) {
            val alpha = (1.0 / 255.0 / STD[c]).toFloat()
            val beta = (-MEAN[c] / STD[c]).toFloat()
            val src = channels[c]
            val base = c * w * h
            for (i in 0 until w * h) out[base + i] = src[i] * alpha + beta
        }
        return out
    }

    /**
     * The lines in [prob], the model's map ([mapW] × [mapH]) of how likely each pixel is text, as boxes on
     * the picture it was made from ([imageW] × [imageH]). As PaddleOCR: the pixels over [threshold] in
     * groups, each group's smallest rectangle, kept if the map's average inside it is at least
     * [boxThreshold], grown by area × [unclipRatio] ÷ perimeter, and scaled back to the picture.
     */
    fun boxes(prob: FloatArray, mapW: Int, mapH: Int, imageW: Int, imageH: Int): List<Quad> {
        val scaleX = imageW.toDouble() / mapW
        val scaleY = imageH.toDouble() / mapH
        val out = ArrayList<Quad>()
        for (group in groups(prob, mapW, mapH).take(maxCandidates)) {
            val rect = Geometry.minAreaRect(group)
            if (rect.shortSide < MIN_SIZE) continue
            val corners = Geometry.ordered(rect.corners())
            val score = meanInside(prob, mapW, mapH, corners)
            if (score < boxThreshold) continue
            val grown = unclip(corners, Geometry.area(corners) * unclipRatio / Geometry.perimeter(corners))
            if (grown.shortSide < MIN_SIZE + 2) continue
            val onImage = Geometry.ordered(grown.corners()).map { p ->
                Point(round(p.x * scaleX).coerceIn(0.0, imageW.toDouble()), round(p.y * scaleY).coerceIn(0.0, imageH.toDouble()))
            }
            out.add(Quad(onImage, score))
        }
        return out
    }

    /**
     * [corners] grown by [d] on every side, as PaddleOCR does it with the Clipper library, which works in
     * whole numbers: the corners cut to whole numbers going in, the grown outline's rounded coming out,
     * and the smallest rectangle round that.
     */
    private fun unclip(corners: List<Point>, d: Double): RotatedRect {
        val grown = Geometry.minAreaRect(corners.map { Point(it.x.toLong().toDouble(), it.y.toLong().toDouble()) }).grown(d)
        return Geometry.minAreaRect(grown.corners().map { Point(clipperRound(it.x), clipperRound(it.y)) })
    }

    /** Clipper's rounding: halves away from zero. */
    private fun clipperRound(v: Double): Double = if (v < 0) Math.ceil(v - 0.5) else floor(v + 0.5)

    /**
     * The groups of touching pixels (diagonals too) over [threshold], each given by the first and last pixel
     * of each of its rows: enough for the hull, and so the rectangle, around the whole group.
     */
    private fun groups(prob: FloatArray, w: Int, h: Int): List<List<Point>> {
        val label = IntArray(w * h)
        val result = ArrayList<List<Point>>()
        val stack = IntArray(w * h)
        var next = 0
        for (start in 0 until w * h) {
            if (label[start] != 0 || prob[start] <= threshold) continue
            next++
            var top = 0
            stack[top++] = start
            label[start] = next
            val minX = HashMap<Int, Int>(); val maxX = HashMap<Int, Int>()
            while (top > 0) {
                val i = stack[--top]
                val x = i % w; val y = i / w
                minX[y] = min(minX[y] ?: x, x); maxX[y] = max(maxX[y] ?: x, x)
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx; val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val j = ny * w + nx
                    if (label[j] == 0 && prob[j] > threshold) { label[j] = next; stack[top++] = j }
                }
            }
            result.add(minX.keys.flatMap { y -> listOf(Point(minX.getValue(y).toDouble(), y.toDouble()), Point(maxX.getValue(y).toDouble(), y.toDouble())) })
        }
        return result
    }

    /** The map's average inside [corners] (PaddleOCR's box_score_fast: whole pixels, the corners cut to whole numbers). */
    private fun meanInside(prob: FloatArray, w: Int, h: Int, corners: List<Point>): Double {
        val xmin = floor(corners.minOf { it.x }).toInt().coerceIn(0, w - 1)
        val xmax = ceil(corners.maxOf { it.x }).toInt().coerceIn(0, w - 1)
        val ymin = floor(corners.minOf { it.y }).toInt().coerceIn(0, h - 1)
        val ymax = ceil(corners.maxOf { it.y }).toInt().coerceIn(0, h - 1)
        val poly = corners.map { Point((it.x - xmin).toInt().toDouble(), (it.y - ymin).toInt().toDouble()) }
        var sum = 0.0
        var n = 0
        for (y in ymin..ymax) for (x in xmin..xmax) {
            if (Geometry.inside(poly, (x - xmin).toDouble(), (y - ymin).toDouble())) { sum += prob[y * w + x]; n++ }
        }
        return if (n == 0) 0.0 else sum / n
    }

    companion object {
        private val MEAN = doubleArrayOf(0.485, 0.456, 0.406)
        private val STD = doubleArrayOf(0.229, 0.224, 0.225)
        private const val MIN_SIZE = 3.0
    }
}
