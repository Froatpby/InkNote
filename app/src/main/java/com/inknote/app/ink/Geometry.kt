package com.inknote.app.ink

import kotlin.math.*

object Geo {
    fun distToSeg(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax; val dy = by - ay
        val l2 = dx * dx + dy * dy
        if (l2 < 1e-6f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    /** Shortest distance between segment AB and segment CD. */
    fun segToSegDist(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float, dx: Float, dy: Float): Float {
        fun orient(px: Float, py: Float, qx: Float, qy: Float, rx: Float, ry: Float) =
            (qx - px) * (ry - py) - (qy - py) * (rx - px)
        val o1 = orient(ax, ay, bx, by, cx, cy)
        val o2 = orient(ax, ay, bx, by, dx, dy)
        val o3 = orient(cx, cy, dx, dy, ax, ay)
        val o4 = orient(cx, cy, dx, dy, bx, by)
        if (((o1 > 0f && o2 < 0f) || (o1 < 0f && o2 > 0f)) &&
            ((o3 > 0f && o4 < 0f) || (o3 < 0f && o4 > 0f))
        ) return 0f
        return min(
            min(distToSeg(ax, ay, cx, cy, dx, dy), distToSeg(bx, by, cx, cy, dx, dy)),
            min(distToSeg(cx, cy, ax, ay, bx, by), distToSeg(dx, dy, ax, ay, bx, by)),
        )
    }

    /** Ray-casting point in polygon. poly = x,y pairs */
    fun inPolygon(x: Float, y: Float, poly: FloatArray, n: Int): Boolean {
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = poly[i * 2]; val yi = poly[i * 2 + 1]
            val xj = poly[j * 2]; val yj = poly[j * 2 + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi + 1e-12f) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /**
     * Detects a deliberate back-and-forth scribble gesture (GoodNotes 6 style scribble-to-erase).
     * Uses double-angle axis coherence + dominant-axis alternating sweeps so cursive handwriting
     * (连笔字) is never misclassified as a scribble.
     */
    fun isScribble(pts: FloatArray, n: Int): Boolean {
        if (n < 18) return false
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var totalLen = 0f
        for (i in 0 until n) {
            val x = pts[i * 3]; val y = pts[i * 3 + 1]
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
            if (i > 0) totalLen += hypot(x - pts[(i - 1) * 3], y - pts[(i - 1) * 3 + 1])
        }
        val diag = hypot(maxX - minX, maxY - minY)
        if (diag < 16f || totalLen < diag * 4.6f) return false

        // Subsample along path by adaptive step to ignore jitter and small character hooks
        val step = max(4.5f, diag * 0.11f)
        val sx = ArrayList<Float>(); val sy = ArrayList<Float>()
        sx.add(pts[0]); sy.add(pts[1])
        for (i in 1 until n) {
            val x = pts[i * 3]; val y = pts[i * 3 + 1]
            if (hypot(x - sx.last(), y - sy.last()) >= step) {
                sx.add(x); sy.add(y)
            }
        }
        if (sx.size < 7) return false

        // Count sharp reversals (> ~136 deg) and compute undirected dominant-axis coherence
        var c2 = 0.0; var s2 = 0.0; var segLenSum = 0.0
        var reversals = 0
        for (i in 0 until sx.size - 1) {
            val dx = (sx[i + 1] - sx[i]).toDouble()
            val dy = (sy[i + 1] - sy[i]).toDouble()
            val len = hypot(dx, dy)
            if (len < 1e-3) continue
            val ux = dx / len; val uy = dy / len
            c2 += len * (ux * ux - uy * uy)
            s2 += len * (2.0 * ux * uy)
            segLenSum += len
            if (i > 0) {
                val ax = sx[i] - sx[i - 1]; val ay = sy[i] - sy[i - 1]
                val la = hypot(ax, ay)
                if (la > 1e-3f) {
                    val cosA = (ax * dx.toFloat() + ay * dy.toFloat()) / (la * len.toFloat())
                    if (cosA < -0.76f) reversals++
                }
            }
        }
        if (reversals < 5 || segLenSum < 1e-3) return false

        // Real scribbles oscillate along one dominant axis; cursive handwriting spans all angles
        val coherence = hypot(c2, s2) / segLenSum
        if (coherence < 0.62) return false

        // Verify >= 5 full-amplitude alternating back-and-forth sweeps along dominant axis
        val domAngle = 0.5 * atan2(s2, c2)
        val axisX = cos(domAngle).toFloat()
        val axisY = sin(domAngle).toFloat()
        var minP = Float.MAX_VALUE; var maxP = -Float.MAX_VALUE
        val proj = FloatArray(sx.size)
        for (i in sx.indices) {
            val p = sx[i] * axisX + sy[i] * axisY
            proj[i] = p
            if (p < minP) minP = p
            if (p > maxP) maxP = p
        }
        val spanP = maxP - minP
        if (spanP < 12f) return false

        val minSweep = spanP * 0.38f
        var dir = 0
        var extreme = proj[0]
        var sweeps = 0
        for (i in 1 until proj.size) {
            val p = proj[i]
            when (dir) {
                0 -> {
                    if (p - extreme >= minSweep) { dir = 1; extreme = p; sweeps = 1 }
                    else if (extreme - p >= minSweep) { dir = -1; extreme = p; sweeps = 1 }
                }
                1 -> {
                    if (p > extreme) extreme = p
                    else if (extreme - p >= minSweep) { dir = -1; extreme = p; sweeps++ }
                }
                -1 -> {
                    if (p < extreme) extreme = p
                    else if (p - extreme >= minSweep) { dir = 1; extreme = p; sweeps++ }
                }
            }
        }
        return sweeps >= 6
    }
}

/** Simple shape recognition used by "draw and hold". Input / output are x,y,p triples. */
object ShapeRecognizer {

    fun recognize(pts: FloatArray, n: Int): FloatArray? {
        if (n < 4) return null
        var len = 0f
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var pSum = 0f
        for (i in 0 until n) {
            val x = pts[i * 3]; val y = pts[i * 3 + 1]
            pSum += pts[i * 3 + 2]
            minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y)
            if (i > 0) len += hypot(x - pts[(i - 1) * 3], y - pts[(i - 1) * 3 + 1])
        }
        val pressure = (pSum / n).coerceIn(0.35f, 0.8f)
        val diag = hypot(maxX - minX, maxY - minY)
        if (diag < 8f || len > diag * 3.8f) return null
        val sx = pts[0]; val sy = pts[1]
        val ex = pts[(n - 1) * 3]; val ey = pts[(n - 1) * 3 + 1]
        val closeDist = hypot(ex - sx, ey - sy)

        // --- open: straight line?
        if (closeDist > diag * 0.35f) {
            var maxDev = 0f
            for (i in 0 until n) maxDev = max(maxDev, Geo.distToSeg(pts[i * 3], pts[i * 3 + 1], sx, sy, ex, ey))
            if (maxDev < max(4f, closeDist * 0.07f)) return densify(floatArrayOf(sx, sy, ex, ey), false, pressure)
            val simp = rdp(xy(pts, n), diag * 0.06f)
            if (simp.size / 2 in 3..5) return densify(simp, false, pressure)
            return null
        }

        // --- closed shapes
        val poly = xy(pts, n)
        val simp = rdp(poly, diag * 0.08f)
        var corners = simp.size / 2
        // drop closing vertex if near start
        var simpClosed = simp
        if (corners >= 2 && hypot(simp[0] - simp[simp.size - 2], simp[1] - simp[simp.size - 1]) < diag * 0.2f) {
            simpClosed = simp.copyOf(simp.size - 2); corners--
        }

        // ellipse fit error
        val cx = (minX + maxX) / 2f; val cy = (minY + maxY) / 2f
        val a = max(1f, (maxX - minX) / 2f); val b = max(1f, (maxY - minY) / 2f)
        var err = 0f
        for (i in 0 until n) {
            val dx = (pts[i * 3] - cx) / a; val dy = (pts[i * 3 + 1] - cy) / b
            err += abs(sqrt(dx * dx + dy * dy) - 1f)
        }
        err /= n

        if (corners == 3 && err > 0.08f) return densify(simpClosed, true, pressure)
        if (corners == 4 && err > 0.07f) {
            // near axis-aligned? snap to bounding rect
            if (isAxisAligned(simpClosed)) {
                return densify(floatArrayOf(minX, minY, maxX, minY, maxX, maxY, minX, maxY), true, pressure)
            }
            return densify(simpClosed, true, pressure)
        }
        if (err < 0.16f) {
            // circle if nearly round
            var ra = a; var rb = b
            if (abs(a - b) / max(a, b) < 0.15f) { ra = (a + b) / 2f; rb = ra }
            val m = 96
            val out = FloatArray((m + 1) * 2)
            for (k in 0..m) {
                val t = (2 * PI * k / m).toFloat()
                out[k * 2] = cx + ra * cos(t); out[k * 2 + 1] = cy + rb * sin(t)
            }
            return densify(out, false, pressure)
        }
        if (corners in 3..6) return densify(simpClosed, true, pressure)
        return null
    }

    private fun isAxisAligned(poly: FloatArray): Boolean {
        val n = poly.size / 2
        for (i in 0 until n) {
            val j = (i + 1) % n
            val dx = abs(poly[j * 2] - poly[i * 2]); val dy = abs(poly[j * 2 + 1] - poly[i * 2 + 1])
            val ang = Math.toDegrees(atan2(min(dx, dy).toDouble(), max(dx, dy).toDouble()))
            if (ang > 14) return false
        }
        return true
    }

    private fun xy(pts: FloatArray, n: Int): FloatArray {
        val o = FloatArray(n * 2)
        for (i in 0 until n) { o[i * 2] = pts[i * 3]; o[i * 2 + 1] = pts[i * 3 + 1] }
        return o
    }

    fun rdp(p: FloatArray, eps: Float): FloatArray {
        val n = p.size / 2
        if (n < 3) return p
        val keep = BooleanArray(n)
        keep[0] = true; keep[n - 1] = true
        val stack = ArrayDeque<IntArray>()
        stack.addLast(intArrayOf(0, n - 1))
        while (stack.isNotEmpty()) {
            val (s, e) = stack.removeLast().let { it[0] to it[1] }
            var maxD = 0f; var idx = -1
            for (i in s + 1 until e) {
                val d = Geo.distToSeg(p[i * 2], p[i * 2 + 1], p[s * 2], p[s * 2 + 1], p[e * 2], p[e * 2 + 1])
                if (d > maxD) { maxD = d; idx = i }
            }
            if (idx >= 0 && maxD > eps) {
                keep[idx] = true
                stack.addLast(intArrayOf(s, idx)); stack.addLast(intArrayOf(idx, e))
            }
        }
        val out = ArrayList<Float>()
        for (i in 0 until n) if (keep[i]) { out.add(p[i * 2]); out.add(p[i * 2 + 1]) }
        return out.toFloatArray()
    }

    /** Resample a polyline (x,y pairs) to x,y,p triples with ~2 unit spacing. */
    fun densify(poly: FloatArray, closed: Boolean, pressure: Float): FloatArray {
        val n = poly.size / 2
        val out = ArrayList<Float>()
        val segs = if (closed) n else n - 1
        for (i in 0 until segs) {
            val j = (i + 1) % n
            val ax = poly[i * 2]; val ay = poly[i * 2 + 1]; val bx = poly[j * 2]; val by = poly[j * 2 + 1]
            val d = hypot(bx - ax, by - ay)
            val steps = max(1, (d / 2f).toInt())
            for (k in 0 until steps) {
                val t = k.toFloat() / steps
                out.add(ax + (bx - ax) * t); out.add(ay + (by - ay) * t); out.add(pressure)
            }
        }
        val last = if (closed) 0 else n - 1
        out.add(poly[last * 2]); out.add(poly[last * 2 + 1]); out.add(pressure)
        return out.toFloatArray()
    }
}
