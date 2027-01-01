package com.inknote.app.ink

import android.graphics.Path
import android.graphics.RectF
import com.inknote.app.model.Stroke
import com.inknote.app.model.StrokeKind
import com.inknote.app.model.StrokeTip
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.pow

object StrokeBuilder {

    fun useCenterline(constantWidth: Boolean, width: Float, minInkWidth: Float) =
        constantWidth || (minInkWidth > 0f && width <= minInkWidth)

    fun pathFor(s: Stroke, minInkWidth: Float = 0f): Path {
        val key = if (s.constantWidth) 0f else minOf(minInkWidth, s.width)
        s.cachedPath?.let {
            if (it.minimumWidth == key || maxOf(it.minimumWidth, key) <= it.naturalMinimum) return it.path
        }
        val path = Path()
        val naturalMinimum = if (s.count > 1 && !useCenterline(s.constantWidth, s.width, key)) {
            outline(s.kind, s.points, 0, s.count, s.count, s.width, path, key * 0.5f, s.tip) * 2f
        } else {
            build(s.kind, s.points, s.count, s.width, s.constantWidth, path, key)
            0f
        }
        s.cachedPath = Stroke.CachedPath(key, path, naturalMinimum)
        return path
    }

    fun build(kind: StrokeKind, pts: FloatArray, count: Int, width: Float, constantWidth: Boolean,
              out: Path = Path(), minInkWidth: Float = 0f, tip: StrokeTip = StrokeTip.AUTO): Path {
        out.rewind()
        if (count == 0) return out
        if (count == 1) out.addCircle(pts[0], pts[1], radius(kind, width, pts[2]), Path.Direction.CW)
        else if (useCenterline(constantWidth, width, minInkWidth)) centerline(pts, 0, count, count, out)
        else outline(kind, pts, 0, count, count, width, out, minInkWidth * 0.5f, tip)
        return out
    }

    internal class LivePath {
        private val prefix = Path()
        private var done = 0
        private var line = false
        private var minimumRadius = 0f

        fun reset() {
            prefix.rewind()
            done = 0
        }

        fun update(kind: StrokeKind, pts: FloatArray, realCount: Int, count: Int, width: Float,
                   constantWidth: Boolean, out: Path, minInkWidth: Float = 0f,
                   tip: StrokeTip = StrokeTip.AUTO) {
            val center = useCenterline(constantWidth, width, minInkWidth)
            val radius = if (center) 0f else minInkWidth * 0.5f
            if (line != center || minimumRadius != radius) {
                reset()
                line = center
                minimumRadius = radius
            }
            if (count <= 1) {
                build(kind, pts, count, width, line, out)
                return
            }
            val stable = realCount - 2 - if (line) 0 else taperSamples(kind)
            if (stable - done >= 64) {
                if (line) centerline(pts, done, stable, count, prefix)
                else outline(kind, pts, done, stable, count, width, prefix, minimumRadius, tip)
                done = stable
            }
            if (done == 0) out.rewind() else out.set(prefix)
            if (line) centerline(pts, done, count, count, out)
            else outline(kind, pts, done, count, count, width, out, minimumRadius, tip)
        }
    }

    private const val PEN_POWER = .72f
    private const val PENCIL_POWER = .9f
    private const val BRUSH_POWER = 1.1f

    private fun taperSamples(kind: StrokeKind) = if (kind == StrokeKind.BRUSH) 8 else 4

    fun radius(kind: StrokeKind, width: Float, pressure: Float): Float {
        val p = pressure.coerceIn(0f, 1f)
        return when (kind) {
            StrokeKind.PEN -> width * 0.5f * (0.16f + 0.84f * p.pow(PEN_POWER))
            StrokeKind.PENCIL -> width * 0.5f * (0.36f + 0.64f * p.pow(PENCIL_POWER))
            StrokeKind.BRUSH -> width * 0.5f * (0.06f + 0.94f * p.pow(BRUSH_POWER))
            StrokeKind.BALLPOINT, StrokeKind.HIGHLIGHTER,
            StrokeKind.CHISEL, StrokeKind.DASHED -> width * 0.5f
        }
    }

    internal fun pressureForWidth(kind: StrokeKind, ratio: Float): Float {
        val base = radius(kind, 2f, 0f)
        if (base >= 1f) return 1f
        val exponent = when (kind) {
            StrokeKind.PEN -> PEN_POWER
            StrokeKind.BRUSH -> BRUSH_POWER
            else -> PENCIL_POWER
        }
        return ((ratio - base) / (1f - base)).coerceIn(0f, 1f).pow(1f / exponent)
    }

    private fun isCorner(pts: FloatArray, k: Int): Boolean {
        val ax = pts[k] - pts[k - 3]; val ay = pts[k + 1] - pts[k - 2]
        val bx = pts[k + 3] - pts[k]; val by = pts[k + 4] - pts[k + 1]
        val dot = ax * bx + ay * by
        return dot < 0f || abs(ax * by - ay * bx) > 1.7320508f * dot
    }

    private fun centerline(pts: FloatArray, from: Int, to: Int, n: Int, path: Path) {
        if (from == 0) {
            path.moveTo(pts[0], pts[1])
            path.lineTo((pts[0] + pts[3]) * 0.5f, (pts[1] + pts[4]) * 0.5f)
        }
        for (i in maxOf(1, from) until minOf(to, n - 1)) {
            val x = pts[i * 3]; val y = pts[i * 3 + 1]
            val nx = pts[(i + 1) * 3]; val ny = pts[(i + 1) * 3 + 1]
            val mx = (x + nx) * .5f; val my = (y + ny) * .5f
            if (isCorner(pts, i * 3)) {
                path.lineTo(x, y)
                path.lineTo(mx, my)
            } else path.quadTo(x, y, mx, my)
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
        val shortFlick = FloatArray(9 * 3)
        fun edges(j: Int, x: Float, y: Float, tx: Float, ty: Float) {
            val len = hypot(tx, ty)
            val nx = if (len < 1e-5f) 0f else -ty / len * rad[j]
            val ny = if (len < 1e-5f) rad[j] else tx / len * rad[j]
            lx[j] = x + nx; ly[j] = y + ny
            rx[j] = x - nx; ry[j] = y - ny
        }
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

    private fun outline(kind: StrokeKind, pts: FloatArray, from: Int, to: Int, n: Int, width: Float,
                        path: Path, minimumRadius: Float, tip: StrokeTip): Float {
        if (n == 2 && kind == StrokeKind.BRUSH && tip.tapered &&
            hypot(pts[3] - pts[0], pts[4] - pts[1]) > width) {
            val samples = tlScratch.get()!!.shortFlick
            for (i in 0..8) {
                val t = i / 8f
                for (k in 0..2) samples[i * 3 + k] = (1f - t) * pts[k] + t * pts[3 + k]
            }
            return outline(kind, samples, 0, 9, 9, width, path, minimumRadius, tip)
        }
        var naturalMinimum = Float.POSITIVE_INFINITY
        val first = maxOf(0, from - 1)
        val last = minOf(n - 1, to)
        val sc = tlScratch.get()!!
        sc.ensure(last - first + 3)
        val rad = sc.rad; val tmp = sc.tmp
        var start = 0
        for (i in maxOf(0, first - 1)..minOf(n - 1, last + 1)) {
            tmp[i - first + 1] = radius(kind, width, pts[i * 3 + 2])
        }
        val taper = minOf(taperSamples(kind), n / 3)
        val endLowP = pts[(n - 1) * 3 + 2] < 0.25f
        for (i in first..last) {
            val j = i - first
            var r = if (i == 0 || i == n - 1) tmp[j + 1]
                else (tmp[j] + tmp[j + 1] * 2f + tmp[j + 2]) * 0.25f
            val edge = minOf(i, n - 1 - i)
            if (edge < taper) {
                val amount = if (i == edge) tip.start else tip.end
                if (amount < 0) {
                    val f = 0.55f + 0.45f * (edge + 1) / (taper + 1)
                    r *= if (i == edge) f else if (endLowP) f * 0.72f else maxOf(f, 0.75f)
                } else if (kind == StrokeKind.BRUSH) {
                    val t = (taper - edge).toFloat() / taper
                    r *= 1f - 0.0095f * amount * t * t * (2f - t)
                } else {
                    r *= 1f - 0.0095f * amount * (taper - edge) / taper
                }
            }
            naturalMinimum = minOf(naturalMinimum, r)
            r = maxOf(r, minimumRadius)
            rad[j] = r
            val k = i * 3
            val x = pts[k]; val y = pts[k + 1]
            if (i > 0 && i < n - 1 && isCorner(pts, k)) {
                if (i > first) sc.edges(j, x, y, x - pts[k - 3], y - pts[k - 2])
                if (i > first && i < last) {
                    section(path, pts, first, sc, start, j, from == 0 || start > 0, true)
                    start = j
                }
                if (i < last) sc.edges(j, x, y, pts[k + 3] - x, pts[k + 4] - y)
            } else {
                val a = maxOf(0, i - 1) * 3; val b = minOf(n - 1, i + 1) * 3
                sc.edges(j, x, y, pts[b] - pts[a], pts[b + 1] - pts[a + 1])
            }
        }
        section(path, pts, first, sc, start, last - first, from == 0 || start > 0, to == n)
        return naturalMinimum
    }

    private fun section(path: Path, pts: FloatArray, first: Int, sc: Scratch, start: Int, end: Int,
                        capStart: Boolean, capEnd: Boolean) {
        val lx = sc.lx; val ly = sc.ly; val rx = sc.rx; val ry = sc.ry
        if (capStart) path.moveTo(lx[start], ly[start])
        else path.moveTo((lx[start] + lx[start + 1]) * .5f, (ly[start] + ly[start + 1]) * .5f)
        for (j in start + 1 until end) {
            path.quadTo(lx[j], ly[j], (lx[j] + lx[j + 1]) * .5f, (ly[j] + ly[j + 1]) * .5f)
        }
        if (capEnd) {
            val k = (first + end) * 3
            path.lineTo(lx[end], ly[end])
            cap(path, sc.capRect, pts[k], pts[k + 1], sc.rad[end], lx[end], ly[end])
            path.lineTo(rx[end], ry[end])
        } else {
            if (end == start + 1) path.lineTo((lx[start] + lx[end]) * .5f, (ly[start] + ly[end]) * .5f)
            path.lineTo((rx[end - 1] + rx[end]) * .5f, (ry[end - 1] + ry[end]) * .5f)
        }
        for (j in end - 1 downTo start + 1) {
            path.quadTo(rx[j], ry[j], (rx[j] + rx[j - 1]) * .5f, (ry[j] + ry[j - 1]) * .5f)
        }
        if (capStart) {
            val k = (first + start) * 3
            path.lineTo(rx[start], ry[start])
            cap(path, sc.capRect, pts[k], pts[k + 1], sc.rad[start], rx[start], ry[start])
        } else if (end == start + 1) {
            path.lineTo((rx[start] + rx[end]) * .5f, (ry[start] + ry[end]) * .5f)
        }
        path.close()
    }

    private fun cap(path: Path, rect: RectF, x: Float, y: Float, r: Float, edgeX: Float, edgeY: Float) {
        val angle = Math.toDegrees(atan2((edgeY - y).toDouble(), (edgeX - x).toDouble())).toFloat()
        rect.set(x - r, y - r, x + r, y + r)
        path.arcTo(rect, angle, -180f, false)
    }
}
