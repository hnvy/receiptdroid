package app.receiptdroid.ocr.paddle

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** A point on the picture. */
data class Point(val x: Double, val y: Double)

/**
 * A rectangle at any angle: its [center], the lengths of its sides ([w] along [ux], [uy], [h] across it),
 * as OpenCV's minAreaRect gives one.
 */
data class RotatedRect(val center: Point, val w: Double, val h: Double, val ux: Double, val uy: Double) {
    /** Its corners, going round. */
    fun corners(): List<Point> {
        val vx = -uy; val vy = ux
        val hw = w / 2; val hh = h / 2
        return listOf(
            Point(center.x - ux * hw - vx * hh, center.y - uy * hw - vy * hh),
            Point(center.x + ux * hw - vx * hh, center.y + uy * hw - vy * hh),
            Point(center.x + ux * hw + vx * hh, center.y + uy * hw + vy * hh),
            Point(center.x - ux * hw + vx * hh, center.y - uy * hw + vy * hh),
        )
    }

    val shortSide: Double get() = min(w, h)

    /** Grown by [d] on every side: what PaddleOCR's "unclip" comes to for a rectangle (its round corners' bounds). */
    fun grown(d: Double) = copy(w = w + 2 * d, h = h + 2 * d)
}

object Geometry {
    /** The convex hull of [points], anticlockwise (Andrew's monotone chain); fewer than 3 points as they are. */
    fun hull(points: List<Point>): List<Point> {
        val p = points.distinct().sortedWith(compareBy({ it.x }, { it.y }))
        if (p.size < 3) return p
        fun cross(o: Point, a: Point, b: Point) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
        val lower = ArrayList<Point>()
        for (q in p) { while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), q) <= 0) lower.removeAt(lower.lastIndex); lower.add(q) }
        val upper = ArrayList<Point>()
        for (q in p.asReversed()) { while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), q) <= 0) upper.removeAt(upper.lastIndex); upper.add(q) }
        return lower.dropLast(1) + upper.dropLast(1)
    }

    /** The smallest rectangle around [points], at any angle: one of its sides lies along an edge of their hull. */
    fun minAreaRect(points: List<Point>): RotatedRect {
        val h = hull(points)
        if (h.isEmpty()) return RotatedRect(Point(0.0, 0.0), 0.0, 0.0, 1.0, 0.0)
        if (h.size == 1) return RotatedRect(h[0], 0.0, 0.0, 1.0, 0.0)
        var best: RotatedRect? = null
        var bestArea = Double.MAX_VALUE
        for (i in h.indices) {
            val a = h[i]; val b = h[(i + 1) % h.size]
            val len = hypot(b.x - a.x, b.y - a.y)
            if (len == 0.0) continue
            val ux = (b.x - a.x) / len; val uy = (b.y - a.y) / len
            var minU = Double.MAX_VALUE; var maxU = -Double.MAX_VALUE; var minV = Double.MAX_VALUE; var maxV = -Double.MAX_VALUE
            for (q in h) {
                val u = q.x * ux + q.y * uy; val v = -q.x * uy + q.y * ux
                minU = min(minU, u); maxU = max(maxU, u); minV = min(minV, v); maxV = max(maxV, v)
            }
            val area = (maxU - minU) * (maxV - minV)
            if (area < bestArea - 1e-9) {
                bestArea = area
                val cu = (minU + maxU) / 2; val cv = (minV + maxV) / 2
                best = RotatedRect(Point(cu * ux - cv * uy, cu * uy + cv * ux), maxU - minU, maxV - minV, ux, uy)
            }
        }
        return best!!
    }

    /**
     * [corners] in PaddleOCR's order (its get_mini_boxes): top left, top right, bottom right, bottom left,
     * taking the two leftmost as the left side.
     */
    fun ordered(corners: List<Point>): List<Point> {
        val p = corners.sortedBy { it.x }
        val (tl, bl) = if (p[1].y > p[0].y) p[0] to p[1] else p[1] to p[0]
        val (tr, br) = if (p[3].y > p[2].y) p[2] to p[3] else p[3] to p[2]
        return listOf(tl, tr, br, bl)
    }

    /** The area of a polygon (shoelace), and its perimeter. */
    fun area(p: List<Point>): Double = abs(p.indices.sumOf { i -> val a = p[i]; val b = p[(i + 1) % p.size]; a.x * b.y - b.x * a.y }) / 2
    fun perimeter(p: List<Point>): Double = p.indices.sumOf { i -> val a = p[i]; val b = p[(i + 1) % p.size]; hypot(b.x - a.x, b.y - a.y) }

    /** Whether ([x], [y]) is inside the convex polygon [p] or on its edge. */
    fun inside(p: List<Point>, x: Double, y: Double): Boolean {
        var sign = 0
        for (i in p.indices) {
            val a = p[i]; val b = p[(i + 1) % p.size]
            val c = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
            val s = if (c > 1e-9) 1 else if (c < -1e-9) -1 else 0
            if (s != 0) { if (sign == 0) sign = s else if (s != sign) return false }
        }
        return true
    }

    /**
     * The perspective transform taking [from]'s four points to [to]'s (OpenCV's getPerspectiveTransform),
     * as the 3 × 3 matrix's first eight entries, row by row (the ninth is 1).
     */
    fun perspective(from: List<Point>, to: List<Point>): DoubleArray {
        val a = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val (x, y) = from[i]; val (u, v) = to[i]
            a[i] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -x * u, -y * u, u)
            a[i + 4] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -x * v, -y * v, v)
        }
        // Gaussian elimination with partial pivoting.
        for (col in 0 until 8) {
            val pivot = (col until 8).maxBy { abs(a[it][col]) }
            val t = a[col]; a[col] = a[pivot]; a[pivot] = t
            require(abs(a[col][col]) > 1e-12) { "The four points don't make a quadrilateral" }
            for (r in 0 until 8) if (r != col) {
                val f = a[r][col] / a[col][col]
                for (c in col until 9) a[r][c] -= f * a[col][c]
            }
        }
        return DoubleArray(8) { a[it][8] / a[it][it] }
    }

    /** [m] (from [perspective]) applied to ([x], [y]). */
    fun apply(m: DoubleArray, x: Double, y: Double): Point {
        val d = m[6] * x + m[7] * y + 1
        return Point((m[0] * x + m[1] * y + m[2]) / d, (m[3] * x + m[4] * y + m[5]) / d)
    }

    fun floorInt(v: Double): Int = floor(v).toInt()
}
