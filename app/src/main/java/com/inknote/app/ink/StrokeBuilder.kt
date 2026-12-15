package com.inknote.app.ink

import android.graphics.Path
import android.graphics.RectF
import com.inknote.app.model.Stroke
import com.inknote.app.model.StrokeKind
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.pow

/** Constant widths use round centerlines. Varying pressure uses a filled outline. */
object StrokeBuilder {

    fun pathFor(s: Stroke): Path {
        s.cachedPath?.let { return it }
        val p = build(s.kind, s.points, s.count, s.width, s.constantWidth)
        s.cachedPath = p
        return p
    }

    fun build(kind: StrokeKind, pts: FloatArray, count: Int, width: Float, constantWidth: Boolean, out: Path = Path()): Path {
        out.rewind()
        if (count == 0) return out
        if (count == 1) out.addCircle(pts[0], pts[1], radius(kind, width, pts[2]), Path.Direction.CW)
        else if (constantWidth) centerline(pts, 0, count, count, out)
        else outline(kind, pts, 0, count, count, width, out)
        return out
    }

    /** Keep completed curves in a native path. Only the tip can still change
     * from pressure taper, smoothing or prediction. Draw once so overlapping
     * sections of translucent ink have the same opacity as the final stroke. */
    internal class LivePath {
        private val prefix = Path()
        private var done = 0
        private var line = false

        fun reset() {
            prefix.rewind()
            done = 0
        }

        fun update(kind: StrokeKind, pts: FloatArray, realCount: Int, count: Int, width: Float,
                   constantWidth: Boolean, out: Path) {
            if (line != constantWidth) {
                reset()
                line = constantWidth
            }
            if (count <= 1) {
                build(kind, pts, count, width, line, out)
                return
            }
            // Keep the last unfixed point, its neighbour and the four taper points.
            val stable = realCount - if (line) 2 else 6
            if (stable - done >= 64) {
                if (line) centerline(pts, done, stable, count, prefix)
                else outline(kind, pts, done, stable, count, width, prefix)
                done = stable
            }
            if (done == 0) out.rewind() else out.set(prefix)
            if (line) centerline(pts, done, count, count, out)
            else outline(kind, pts, done, count, count, width, out)
        }
    }

    fun radius(kind: StrokeKind, width: Float, pressure: Float): Float {
        val p = pressure.coerceIn(0f, 1f)
        return when (kind) {
            StrokeKind.PEN -> width * 0.5f * (0.16f + 0.84f * p.pow(0.72f))
            StrokeKind.PENCIL -> width * 0.5f * (0.36f + 0.64f * p.pow(0.9f))
            StrokeKind.BALLPOINT, StrokeKind.HIGHLIGHTER -> width * 0.5f
        }
    }

    private fun centerline(pts: FloatArray, from: Int, to: Int, n: Int, path: Path) {
        if (from == 0) {
            path.moveTo(pts[0], pts[1])
            path.lineTo((pts[0] + pts[3]) * 0.5f, (pts[1] + pts[4]) * 0.5f)
        }
        for (i in maxOf(1, from) until minOf(to, n - 1)) {
            val x = pts[i * 3]; val y = pts[i * 3 + 1]
            val nx = pts[(i + 1) * 3]; val ny = pts[(i + 1) * 3 + 1]
            path.quadTo(x, y, (x + nx) / 2f, (y + ny) / 2f)
        }
        if (to == n) path.lineTo(pts[(n - 1) * 3], pts[(n - 1) * 3 + 1])
    }

    private class Scratch {
        var rad = FloatArray(256)
        var tmp = FloatArray(256)
        var lx = FloatArray(256)
        var ly = FloatArray(256)
        var rx = FloatArray(256)
        var ry = FloatArray(256)
        val capRect = RectF()
        fun ensure(n: Int) {
            if (rad.size < n) {
                val cap = maxOf(n, rad.size * 2)
                rad = FloatArray(cap)
                tmp = FloatArray(cap)
                lx = FloatArray(cap)
                ly = FloatArray(cap)
                rx = FloatArray(cap)
                ry = FloatArray(cap)
            }
        }
    }

    private val tlScratch = ThreadLocal.withInitial { Scratch() }

    // Adjacent sections meet at the same two midpoints. Their shared edge
    // cancels under non-zero winding, including on a tight loop.
    private fun outline(kind: StrokeKind, pts: FloatArray, from: Int, to: Int, n: Int, width: Float, path: Path) {
        val first = maxOf(0, from - 1)
        val last = minOf(n - 1, to)
        val sc = tlScratch.get()!!
        sc.ensure(last - first + 3)
        val rad = sc.rad; val tmp = sc.tmp
        val lx = sc.lx; val ly = sc.ly; val rx = sc.rx; val ry = sc.ry
        for (i in maxOf(0, first - 1)..minOf(n - 1, last + 1)) {
            tmp[i - first + 1] = radius(kind, width, pts[i * 3 + 2])
        }
        val taper = minOf(4, n / 3)
        val endLowP = pts[(n - 1) * 3 + 2] < 0.25f
        for (i in first..last) {
            val j = i - first
            var r = if (i == 0 || i == n - 1) tmp[j + 1]
                else (tmp[j] + tmp[j + 1] * 2f + tmp[j + 2]) * 0.25f
            val edge = minOf(i, n - 1 - i)
            if (edge < taper) {
                val f = 0.55f + 0.45f * (edge + 1) / (taper + 1)
                r *= if (i == edge) f else if (endLowP) f * 0.72f else maxOf(f, 0.75f)
            }
            rad[j] = r
            val a = maxOf(0, i - 1) * 3; val b = minOf(n - 1, i + 1) * 3
            val x = pts[i * 3]; val y = pts[i * 3 + 1]
            var tx = pts[b] - pts[a]; var ty = pts[b + 1] - pts[a + 1]
            var len = hypot(tx, ty)
            if (len < 1e-5f) {
                tx = x - pts[a]; ty = y - pts[a + 1]
                len = hypot(tx, ty)
                if (len < 1e-5f) { tx = 1f; ty = 0f; len = 1f }
            }
            val nx = -ty / len * r; val ny = tx / len * r
            lx[j] = x + nx; ly[j] = y + ny
            rx[j] = x - nx; ry[j] = y - ny
        }
        val end = last - first
        if (from == 0) path.moveTo(lx[0], ly[0])
        else path.moveTo((lx[0] + lx[1]) / 2f, (ly[0] + ly[1]) / 2f)
        for (j in 1 until end) {
            path.quadTo(lx[j], ly[j], (lx[j] + lx[j + 1]) / 2f, (ly[j] + ly[j + 1]) / 2f)
        }
        if (to == n) {
            path.lineTo(lx[end], ly[end])
            cap(path, sc.capRect, pts[last * 3], pts[last * 3 + 1], rad[end], lx[end], ly[end])
            path.lineTo(rx[end], ry[end])
        } else {
            path.lineTo((rx[end - 1] + rx[end]) / 2f, (ry[end - 1] + ry[end]) / 2f)
        }
        for (j in end - 1 downTo 1) {
            path.quadTo(rx[j], ry[j], (rx[j] + rx[j - 1]) / 2f, (ry[j] + ry[j - 1]) / 2f)
        }
        if (from == 0) {
            path.lineTo(rx[0], ry[0])
            cap(path, sc.capRect, pts[0], pts[1], rad[0], rx[0], ry[0])
        }
        path.close()
    }

    private fun cap(path: Path, rect: RectF, x: Float, y: Float, r: Float, edgeX: Float, edgeY: Float) {
        val angle = Math.toDegrees(atan2((edgeY - y).toDouble(), (edgeX - x).toDouble())).toFloat()
        rect.set(x - r, y - r, x + r, y + r)
        path.arcTo(rect, angle, -180f, false)
    }
}
