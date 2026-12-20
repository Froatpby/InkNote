package com.inknote.app.ink

import android.graphics.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import com.inknote.app.App
import com.inknote.app.model.*
import java.io.File
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.random.Random

object PageRenderer {

    private val pencilAlphaBitmap: Bitmap by lazy {
        val size = 96
        val rnd = Random(7)
        val px = IntArray(size * size)
        for (i in px.indices) {
            val a = 120 + rnd.nextInt(136)
            px[i] = Color.argb(a, 0, 0, 0)
        }
        val argb = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        argb.setPixels(px, 0, size, 0, 0, size, size)
        val alpha = argb.extractAlpha()
        argb.recycle()
        alpha
    }

    private class Paints {
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        // Paint setters cross into native code. Consecutive strokes often
        // share every attribute, especially on a page of handwritten notes.
        private var inkStyle: Paint.Style? = null
        private var inkWidth = Float.NaN
        private var inkColor = Color.BLACK
        private var inkBlend = BlendMode.SRC_OVER
        private var textured = false

        fun ink(style: Paint.Style, width: Float, color: Int, blend: BlendMode, pencil: Boolean): Paint {
            if (inkStyle != style) { inkPaint.style = style; inkStyle = style }
            if (style != Paint.Style.FILL && inkWidth != width) {
                inkPaint.strokeWidth = width
                inkWidth = width
            }
            if (inkColor != color) { inkPaint.color = color; inkColor = color }
            if (inkBlend != blend) { inkPaint.blendMode = blend; inkBlend = blend }
            if (textured != pencil) {
                inkPaint.shader = if (pencil) pencilShader else null
                textured = pencil
            }
            return inkPaint
        }
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            pathEffect = DashPathEffect(floatArrayOf(4f, 3f), 0f)
        }
        val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        val clip = Rect()
        var dotPts = FloatArray(1536)
        val pencilShader: BitmapShader by lazy {
            BitmapShader(pencilAlphaBitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
                setLocalMatrix(Matrix().apply { setScale(0.35f, 0.35f) })
            }
        }
    }

    private val tlPaints = ThreadLocal.withInitial { Paints() }
    private fun paints(): Paints = tlPaints.get()!!

    // Leave coverage on both pixel rows even when a horizontal line falls
    // exactly on their boundary. This is a screen-only minimum in page units.
    private const val MIN_SCREEN_PX = 1.4f
    internal fun minimumScreenWidth(scale: Float) = if (scale > 0f) MIN_SCREEN_PX / scale else 0f

    fun isDark(color: Int): Boolean {
        val l = 0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)
        return l < 110
    }

    fun drawPage(
        c: Canvas, page: Page, pdfBitmap: Bitmap?, dir: File?,
        exclude: Set<PageItem>? = null, forExport: Boolean = false,
        paper: Int = page.bgColor,
        onImageReady: (() -> Unit)? = null,
        minInkWidth: Float = 0f,
    ) {
        drawBackground(c, page, pdfBitmap, if (forExport) page.bgColor else paper)
        drawItems(c, page.visibleItems(), dir, exclude, forExport, darkPaper = isDark(page.bgColor),
            onImageReady = onImageReady, minInkWidth = minInkWidth)
    }

    /** Draws tiled infinite background & visible items within [vis] (world coords). */
    fun drawInfiniteRegion(
        c: Canvas, page: Page, vis: RectF, dir: File?,
        exclude: Set<PageItem>? = null, forExport: Boolean = false,
        paper: Int = page.bgColor,
        onImageReady: (() -> Unit)? = null,
        minInkWidth: Float = 0f,
        useIndex: Boolean = true,
    ) {
        drawInfiniteBackground(c, page, vis, if (forExport) page.bgColor else paper)
        drawInfiniteItems(c, page, vis, dir, exclude, forExport, onImageReady, minInkWidth, useIndex)
    }

    internal fun drawInfiniteItems(
        c: Canvas, page: Page, vis: RectF, dir: File?, exclude: Set<PageItem>?,
        forExport: Boolean = false, onImageReady: (() -> Unit)? = null,
        minInkWidth: Float = 0f,
        useIndex: Boolean = true,
    ) {
        val dark = isDark(page.bgColor)
        val items = if (useIndex && !forExport) page.candidates(vis) else page.items
        for (it in items) {
            if (exclude != null && it in exclude || !page.isVisible(it)) continue
            if (it is TextItem && it.cachedLayout == null) {
                // The bottom is unknown until text wraps, but the other three
                // edges already exclude most off-screen paragraphs.
                if (it.y >= vis.bottom || it.x >= vis.right || it.x + it.boxWidth <= vis.left) continue
                val layout = layoutText(it, useCache = !forExport)
                if (it.y + layout.height > vis.top) drawLayout(c, it, layout)
                continue
            }
            if (!RectF.intersects(it.bounds, vis)) continue
            drawItem(c, it, dir, forExport, dark, onImageReady, minInkWidth)
        }
    }

    fun drawInfiniteBackground(c: Canvas, page: Page, vis: RectF, paper: Int = page.bgColor) {
        val p = paints()
        p.fillPaint.shader = null
        p.fillPaint.colorFilter = null
        p.fillPaint.color = paper
        c.drawRect(vis, p.fillPaint)
        val dark = isDark(page.bgColor)
        val lineColor = if (dark) 0x35FFFFFF else 0xFFCFD8E6.toInt()
        p.linePaint.color = lineColor
        p.linePaint.strokeWidth = 0.65f
        val vw = vis.width().coerceAtLeast(1f)
        val vh = vis.height().coerceAtLeast(1f)
        if (!vw.isFinite() || !vh.isFinite()) return
        // Limit the number of iterations even where a world coordinate is
        // so large that adding one grid spacing to a Float no longer moves it.
        fun count(start: Float, end: Float, step: Float) =
            ((end - start) / step).toInt().coerceIn(0, 256) + 1
        when (page.template) {
            Template.BLANK -> {}
            Template.LINED, Template.CORNELL, Template.MUSIC, Template.GRID -> {
                val grid = page.template == Template.GRID
                var sp = if (grid) 22f else 26f
                if (grid) while (maxOf(vw,vh) / sp > 180f) sp *= 2f
                else while (vh / sp > 220f) sp *= 2f
                val x0 = kotlin.math.floor(vis.left / sp) * sp
                val y0 = kotlin.math.floor(vis.top / sp) * sp
                val cols = if (grid) count(x0, vis.right, sp) else 0
                val rows = count(y0, vis.bottom, sp)
                val size = (cols + rows) * 4
                if (p.dotPts.size < size) p.dotPts = FloatArray(size)
                val lines = p.dotPts
                var i = 0
                repeat(cols) {
                    val x = x0 + it * sp
                    lines[i++] = x; lines[i++] = vis.top
                    lines[i++] = x; lines[i++] = vis.bottom
                }
                repeat(rows) {
                    val y = y0 + it * sp
                    lines[i++] = vis.left; lines[i++] = y
                    lines[i++] = vis.right; lines[i++] = y
                }
                c.drawLines(lines, 0, size, p.linePaint)
            }
            Template.DOTTED -> {
                var sp = 22f
                while ((vw / sp) * (vh / sp) > 2600f || maxOf(vw,vh) / sp > 250f) sp *= 2f
                p.dotPaint.color = if (dark) 0x55FFFFFF else 0xFFAAB5C6.toInt()
                p.dotPaint.strokeWidth = 1.9f * (sp / 22f).coerceAtMost(2.2f)
                val x0 = kotlin.math.floor(vis.left / sp) * sp
                val y0 = kotlin.math.floor(vis.top / sp) * sp
                val cols = count(x0, vis.right, sp)
                val rows = count(y0, vis.bottom, sp)
                val size = cols * rows * 2
                if (p.dotPts.size < size) p.dotPts = FloatArray(size)
                var i = 0
                repeat(rows) { row ->
                    val y = y0 + row * sp
                    repeat(cols) { col ->
                        p.dotPts[i++] = x0 + col * sp
                        p.dotPts[i++] = y
                    }
                }
                c.drawPoints(p.dotPts, 0, size, p.dotPaint)
            }
        }
    }

    fun drawBackground(c: Canvas, page: Page, pdfBitmap: Bitmap?, paper: Int = page.bgColor, pdfArea: RectF? = null) {
        val p = paints()
        p.fillPaint.shader = null
        p.fillPaint.colorFilter = null
        p.fillPaint.color = paper
        c.drawRect(0f, 0f, page.width, page.height, p.fillPaint)
        if (page.pdfIndex < 0 || page.hasMargins) drawTemplate(c, page)
        if (page.pdfIndex >= 0) {
            val pdfRect = RectF(
                page.marginLeft,
                page.marginTop,
                page.width - page.marginRight,
                page.height - page.marginBottom,
            )
            // White backing underneath PDF content so PDF stays bright even if margin paper is cream/dark
            p.fillPaint.color = Color.WHITE
            c.drawRect(pdfRect, p.fillPaint)
            if (pdfBitmap != null && !pdfBitmap.isRecycled) {
                c.drawBitmap(pdfBitmap, null, pdfArea ?: pdfRect, p.bmpPaint)
            }
            if (page.hasMargins) {
                p.linePaint.color = if (isDark(page.bgColor)) 0x55FFFFFF else 0xFFD0D7E2.toInt()
                p.linePaint.strokeWidth = 0.9f
                c.drawRect(pdfRect, p.linePaint)
            }
        }
    }

    fun drawTemplate(c: Canvas, page: Page) {
        val p = paints()
        val w = page.width; val h = page.height
        val dark = isDark(page.bgColor)
        val lineColor = if (dark) 0x40FFFFFF else 0xFFCBD5E1.toInt()
        val accent = if (dark) 0x55FF8A80 else 0x88E57373.toInt()
        p.linePaint.color = lineColor
        p.linePaint.strokeWidth = 0.6f
        when (page.template) {
            Template.BLANK -> {}
            Template.LINED -> {
                val sp = 26f
                var y = 72f
                while (y < h - 20f) { c.drawLine(0f, y, w, y, p.linePaint); y += sp }
                if (page.pdfIndex < 0) {
                    p.linePaint.color = accent
                    c.drawLine(56f, 0f, 56f, h, p.linePaint)
                }
            }
            Template.GRID -> {
                val sp = 20f
                var x = (w % sp) / 2f
                while (x <= w) { c.drawLine(x, 0f, x, h, p.linePaint); x += sp }
                var y = (h % sp) / 2f
                while (y <= h) { c.drawLine(0f, y, w, y, p.linePaint); y += sp }
            }
            Template.DOTTED -> {
                val sp = 20f
                if (!c.getClipBounds(p.clip)) return
                val x0 = (w % sp) / 2f
                val y0 = (h % sp) / 2f
                val left = kotlin.math.ceil((p.clip.left - 1f - x0)/sp).toInt().coerceAtLeast(0)
                val right = kotlin.math.floor((minOf(w,p.clip.right + 1f) - x0)/sp).toInt()
                val top = kotlin.math.ceil((p.clip.top - 1f - y0)/sp).toInt().coerceAtLeast(0)
                val bottom = kotlin.math.floor((minOf(h,p.clip.bottom + 1f) - y0)/sp).toInt()
                p.dotPaint.color = if (dark) 0x66FFFFFF else 0xFFAEB8C6.toInt()
                p.dotPaint.strokeWidth = 1.8f
                var n = 0
                for (row in top..bottom) for (col in left..right) {
                    if (n == p.dotPts.size) {
                        c.drawPoints(p.dotPts,0,n,p.dotPaint)
                        n = 0
                    }
                    p.dotPts[n++] = x0 + col*sp
                    p.dotPts[n++] = y0 + row*sp
                }
                if (n > 0) c.drawPoints(p.dotPts,0,n,p.dotPaint)
            }
            Template.CORNELL -> {
                val header = 80f; val cue = w * 0.28f; val summary = h * 0.2f
                val sp = 26f
                var y = header + sp
                while (y < h - summary) { c.drawLine(cue, y, w, y, p.linePaint); y += sp }
                p.linePaint.strokeWidth = 1.2f
                p.linePaint.color = if (dark) 0x66FFFFFF else 0xFF94A3B8.toInt()
                c.drawLine(0f, header, w, header, p.linePaint)
                c.drawLine(cue, header, cue, h - summary, p.linePaint)
                c.drawLine(0f, h - summary, w, h - summary, p.linePaint)
            }
            Template.MUSIC -> {
                val gap = 7f; val staffGap = 44f
                var top = 60f
                p.linePaint.strokeWidth = 0.7f
                while (top + gap * 4 < h - 40f) {
                    for (k in 0 until 5) { val y = top + k * gap; c.drawLine(36f, y, w - 36f, y, p.linePaint) }
                    top += gap * 4 + staffGap
                }
            }
        }
    }

    fun drawItems(
        c: Canvas, items: List<PageItem>, dir: File?, exclude: Set<PageItem>? = null,
        forExport: Boolean = false, darkPaper: Boolean = false, onImageReady: (() -> Unit)? = null,
        minInkWidth: Float = 0f,
    ) {
        for (it in items) {
            if (exclude != null && it in exclude) continue
            drawItem(c, it, dir, forExport, darkPaper, onImageReady, minInkWidth)
        }
    }

    fun drawItem(
        c: Canvas, it: PageItem, dir: File?, forExport: Boolean = false,
        darkPaper: Boolean = false, onImageReady: (() -> Unit)? = null,
        minInkWidth: Float = 0f,
    ) {
        when (it) {
            is Stroke -> drawStroke(c, it, forExport, darkPaper, minInkWidth)
            is ImageItem -> {
                val scale = if (minInkWidth > 0f) MIN_SCREEN_PX / minInkWidth else 0f
                drawImage(c, it, dir, forExport, onImageReady, scale)
            }
            is TextItem -> drawText(c, it, forExport)
            is TapeItem -> drawTape(c, it.x1, it.y1, it.x2, it.y2, it.thickness, it.color, it.revealed)
        }
    }

    fun drawTape(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, thickness: Float, color: Int, revealed: Boolean) {
        val p = paints()
        val len = hypot(x2 - x1, y2 - y1).coerceAtLeast(thickness * 0.6f)
        val angle = Math.toDegrees(atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())).toFloat()
        val halfH = thickness * 0.5f
        val rect = RectF(-halfH * 0.2f, -halfH, len + halfH * 0.2f, halfH)
        val radius = (thickness * 0.16f).coerceIn(2f, 6f)

        c.save()
        c.translate(x1, y1)
        c.rotate(angle)
        p.fillPaint.shader = null
        p.fillPaint.colorFilter = null
        if (!revealed) {
            p.fillPaint.color = (color or 0xFF000000.toInt())
            c.drawRoundRect(rect, radius, radius, p.fillPaint)
            // Subtle diagonal study-tape pattern
            c.save()
            c.clipRect(rect)
            p.linePaint.color = 0x33FFFFFF
            p.linePaint.strokeWidth = (thickness * 0.14f).coerceIn(1.5f, 4f)
            var sx = -thickness
            val step = (thickness * 0.55f).coerceAtLeast(6f)
            while (sx < len + thickness) {
                c.drawLine(sx, halfH + 2f, sx + thickness * 0.7f, -halfH - 2f, p.linePaint)
                sx += step
            }
            c.restore()
            p.linePaint.color = 0x33000000
            p.linePaint.strokeWidth = 0.7f
            c.drawRoundRect(rect, radius, radius, p.linePaint)
        } else {
            p.fillPaint.color = (color and 0x00FFFFFF) or 0x26000000
            c.drawRoundRect(rect, radius, radius, p.fillPaint)
            p.dashPaint.color = (color and 0x00FFFFFF) or 0xAA000000.toInt()
            p.dashPaint.strokeWidth = 1.0f
            c.drawRoundRect(rect, radius, radius, p.dashPaint)
        }
        c.restore()
    }

    fun drawStroke(c: Canvas, s: Stroke, forExport: Boolean = false, darkPaper: Boolean = false,
                   minInkWidth: Float = 0f) {
        if (s.count == 0) return
        val minimum = if (forExport || s.kind == StrokeKind.HIGHLIGHTER) 0f else minInkWidth
        val path = if (forExport) StrokeBuilder.build(s.kind, s.points, s.count, s.width, s.constantWidth, tip = s.tip)
            else StrokeBuilder.pathFor(s, minimum)
        val line = StrokeBuilder.useCenterline(s.constantWidth, s.width, minimum)
        drawStrokePath(c, path, s.kind, s.color, s.width, s.points[2], line && s.count > 1,
            darkPaper, forExport, minimum, dot = s.count == 1)
    }

    fun drawStrokePath(c: Canvas, path: Path, kind: StrokeKind, color: Int, width: Float,
                       pressure: Float, centerline: Boolean, darkPaper: Boolean, forExport: Boolean = false,
                       minInkWidth: Float = 0f, dot: Boolean = false) {
        var style = if (centerline) Paint.Style.STROKE else Paint.Style.FILL
        var strokeWidth = 0f
        // Outlines incorporate the screen minimum in their geometry. For
        // centerlines and single dots it belongs only to the paint.
        if (centerline || dot) {
            val diameter = StrokeBuilder.radius(kind, width, pressure) * 2f
            val floor = if (forExport || kind == StrokeKind.HIGHLIGHTER) 0f else minInkWidth
            if (centerline) strokeWidth = maxOf(diameter, floor)
            else if (diameter < floor) {
                style = Paint.Style.FILL_AND_STROKE
                strokeWidth = floor - diameter
            }
        }
        val blend = if (kind == StrokeKind.HIGHLIGHTER && !darkPaper) BlendMode.MULTIPLY else BlendMode.SRC_OVER
        // Preserve pencil grain at larger sizes. Subpixel lines and exports
        // use the same uniform alpha even after a switch from textured ink.
        val pencil = kind == StrokeKind.PENCIL
        val texture = pencil && !forExport && width >= minInkWidth * 1.5f
        val tint = if (pencil && !texture)
            (color and 0x00ffffff) or ((Color.alpha(color) * 0.85f).toInt() shl 24) else color
        c.drawPath(path, paints().ink(style, strokeWidth, tint, blend, texture))
    }

    private fun drawImage(c: Canvas, img: ImageItem, dir: File?, forExport: Boolean, onImageReady: (() -> Unit)?, scale: Float) {
        val p = paints()
        val f = dir?.let { File(it, img.fileName) }
        val bmp = when {
            f == null -> null
            forExport || onImageReady == null -> ImageCache.get(f)
            else -> ImageCache.getOrRequest(f, maxOf(img.rect.width(), img.rect.height()) * scale, onImageReady)
        }
        if (bmp != null && !bmp.isRecycled) {
            c.drawBitmap(bmp, null, img.rect, p.bmpPaint)
        } else {
            p.linePaint.color = Color.GRAY; p.linePaint.strokeWidth = 1f
            c.drawRect(img.rect, p.linePaint)
        }
    }

    fun layoutText(t: TextItem, useCache: Boolean = true): StaticLayout {
        if (useCache) t.cachedLayout?.let { return it }
        val p = paints()
        p.textPaint.textSize = t.fontSize
        p.textPaint.color = t.color
        val w = t.boxWidth.coerceAtLeast(20f).toInt()
        val l = StaticLayout.Builder.obtain(t.text, 0, t.text.length, TextPaint(p.textPaint), w)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.15f)
            .build()
        t.measuredHeight = l.height.toFloat()
        if (useCache) t.cachedLayout = l
        return l
    }

    fun drawText(c: Canvas, t: TextItem, forExport: Boolean = false) {
        drawLayout(c, t, layoutText(t, useCache = !forExport))
    }

    private fun drawLayout(c: Canvas, t: TextItem, l: StaticLayout) {
        c.save()
        c.translate(t.x, t.y)
        l.draw(c)
        c.restore()
    }
}

object ImageCache {
    private val cache = object : LruCache<String, Bitmap>(64 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val pending = HashMap<String, LinkedHashSet<() -> Unit>>()
    private var cacheGen = 0

    // Paint a moved image immediately under its new path without decoding it
    // again. Retain the size key to keep thumbnails out of exports.
    internal fun reusePreview(source: File, destination: File) = synchronized(pending) {
        for (prefix in arrayOf("", "1024:", "512:", "256:")) {
            val bitmap = cache.get(prefix + source.absolutePath) ?: continue
            if (!bitmap.isRecycled) {
                cache.put(prefix + destination.absolutePath, bitmap)
                break
            }
        }
    }

    fun clear() = synchronized(pending) {
        cacheGen++
        cache.evictAll()
        pending.clear()
    }

    fun get(f: File): Bitmap? {
        val key = f.absolutePath
        val gen = synchronized(pending) {
            cache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
            cacheGen
        }
        val bmp = decodeBounded(f) ?: return null
        synchronized(pending) { if (gen == cacheGen) cache.put(key, bmp) }
        return bmp
    }

    // Quantize screen sizes to avoid a new decoder job on every zoom step.
    // Full-size exports always use the unqualified file key.
    internal fun getOrRequest(f: File, edge: Float, onReady: () -> Unit): Bitmap? {
        val target = when {
            edge <= 0f -> 2048
            edge <= 256f -> 256
            edge <= 512f -> 512
            edge <= 1024f -> 1024
            else -> 2048
        }
        fun keyFor(size: Int) = if (size == 2048) f.absolutePath else "$size:${f.absolutePath}"
        val key = keyFor(target)
        var previous: Bitmap? = null
        val gen = synchronized(pending) {
            cache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
            // Keep a cached image on screen while the higher resolution loads.
            var size = 2048
            while (size >= 256) {
                if (size != target) {
                    previous = cache.get(keyFor(size))?.takeUnless { it.isRecycled }
                    if (previous != null) break
                }
                size /= 2
            }
            pending[key]?.let {
                it.add(onReady)
                return previous
            }
            pending[key] = linkedSetOf(onReady)
            cacheGen
        }
        App.bg {
            val bmp = try {
                decodeBounded(f, target)
            } catch (_: OutOfMemoryError) {
                cache.evictAll()
                null
            }
            App.ui {
                val callbacks = synchronized(pending) {
                    if (gen != cacheGen) {
                        bmp?.recycle()
                        return@ui
                    }
                    if (bmp != null) cache.put(key, bmp)
                    pending.remove(key)
                }
                if (bmp != null) callbacks?.forEach { it() }
            }
        }
        return previous
    }

    private fun decodeBounded(f: File, target: Int = 2048): Bitmap? {
        val key = f.absolutePath
        if (!f.exists()) return null
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(key, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
            var sample = 1
            val longest = maxOf(opts.outWidth, opts.outHeight)
            while (longest / sample > 2048 || longest / sample >= target * 2) sample *= 2
            BitmapFactory.decodeFile(key, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Exception) {
            null
        }
    }
}
