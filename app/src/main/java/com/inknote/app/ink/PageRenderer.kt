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
        val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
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
        var dotPts = FloatArray(1024)
        val pencilShader: BitmapShader by lazy {
            BitmapShader(pencilAlphaBitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
                setLocalMatrix(Matrix().apply { setScale(0.35f, 0.35f) })
            }
        }
    }

    private val tlPaints = ThreadLocal.withInitial { Paints() }
    private fun paints(): Paints = tlPaints.get()!!

    fun isDark(color: Int): Boolean {
        val l = 0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)
        return l < 110
    }

    fun drawPage(
        c: Canvas, page: Page, pdfBitmap: Bitmap?, dir: File?,
        exclude: Set<PageItem>? = null, forExport: Boolean = false,
        onImageReady: (() -> Unit)? = null,
    ) {
        drawBackground(c, page, pdfBitmap)
        drawItems(c, page.visibleItems(), dir, exclude, forExport, darkPaper = isDark(page.bgColor), onImageReady = onImageReady)
    }

    /** Draws tiled infinite background & visible items within [vis] (world coords). */
    fun drawInfiniteRegion(
        c: Canvas, page: Page, vis: RectF, dir: File?,
        exclude: Set<PageItem>? = null, forExport: Boolean = false,
        onImageReady: (() -> Unit)? = null,
    ) {
        drawInfiniteBackground(c, page, vis)
        drawInfiniteItems(c, page, vis, dir, exclude, forExport, onImageReady)
    }

    internal fun drawInfiniteItems(
        c: Canvas, page: Page, vis: RectF, dir: File?, exclude: Set<PageItem>?,
        forExport: Boolean = false, onImageReady: (() -> Unit)? = null,
    ) {
        val dark = isDark(page.bgColor)
        for (it in page.visibleItems()) {
            if (exclude != null && it in exclude) continue
            if (it is TextItem && it.cachedLayout == null) layoutText(it, useCache = !forExport)
            if (!RectF.intersects(it.bounds, vis)) continue
            drawItem(c, it, dir, forExport, dark, onImageReady)
        }
    }

    fun drawInfiniteBackground(c: Canvas, page: Page, vis: RectF) {
        val p = paints()
        p.fillPaint.shader = null
        p.fillPaint.colorFilter = null
        p.fillPaint.color = page.bgColor
        c.drawRect(vis, p.fillPaint)
        val dark = isDark(page.bgColor)
        val lineColor = if (dark) 0x35FFFFFF else 0xFFCFD8E6.toInt()
        p.linePaint.color = lineColor
        p.linePaint.strokeWidth = 0.65f
        val vw = vis.width().coerceAtLeast(1f)
        val vh = vis.height().coerceAtLeast(1f)
        when (page.template) {
            Template.BLANK -> {}
            Template.LINED, Template.CORNELL, Template.MUSIC -> {
                var sp = 26f
                while (vh / sp > 220f) sp *= 2f
                val y0 = kotlin.math.floor(vis.top / sp) * sp
                var y = y0
                while (y <= vis.bottom) { c.drawLine(vis.left, y, vis.right, y, p.linePaint); y += sp }
            }
            Template.GRID -> {
                var sp = 22f
                while (vw / sp > 180f || vh / sp > 180f) sp *= 2f
                val x0 = kotlin.math.floor(vis.left / sp) * sp
                val y0 = kotlin.math.floor(vis.top / sp) * sp
                var x = x0
                while (x <= vis.right) { c.drawLine(x, vis.top, x, vis.bottom, p.linePaint); x += sp }
                var y = y0
                while (y <= vis.bottom) { c.drawLine(vis.left, y, vis.right, y, p.linePaint); y += sp }
            }
            Template.DOTTED -> {
                var sp = 22f
                while ((vw / sp) * (vh / sp) > 2600f) sp *= 2f
                p.dotPaint.color = if (dark) 0x55FFFFFF else 0xFFAAB5C6.toInt()
                p.dotPaint.strokeWidth = 1.9f * (sp / 22f).coerceAtMost(2.2f)
                val x0 = kotlin.math.floor(vis.left / sp) * sp
                val y0 = kotlin.math.floor(vis.top / sp) * sp
                var count = 0
                var y = y0
                while (y <= vis.bottom) {
                    var x = x0
                    while (x <= vis.right) {
                        if (count + 2 > p.dotPts.size) p.dotPts = p.dotPts.copyOf(p.dotPts.size * 2)
                        p.dotPts[count++] = x
                        p.dotPts[count++] = y
                        x += sp
                    }
                    y += sp
                }
                if (count > 0) c.drawPoints(p.dotPts, 0, count, p.dotPaint)
            }
        }
    }

    fun drawBackground(c: Canvas, page: Page, pdfBitmap: Bitmap?) {
        val p = paints()
        p.fillPaint.shader = null
        p.fillPaint.colorFilter = null
        p.fillPaint.color = page.bgColor
        c.drawRect(0f, 0f, page.width, page.height, p.fillPaint)
        drawTemplate(c, page)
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
                c.drawBitmap(pdfBitmap, null, pdfRect, p.bmpPaint)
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
                p.fillPaint.shader = null
                p.fillPaint.colorFilter = null
                p.fillPaint.color = if (dark) 0x66FFFFFF else 0xFFAEB8C6.toInt()
                var y = (h % sp) / 2f
                while (y <= h) {
                    var x = (w % sp) / 2f
                    while (x <= w) { c.drawCircle(x, y, 0.9f, p.fillPaint); x += sp }
                    y += sp
                }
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
    ) {
        for (it in items) {
            if (exclude != null && it in exclude) continue
            drawItem(c, it, dir, forExport, darkPaper, onImageReady)
        }
    }

    fun drawItem(
        c: Canvas, it: PageItem, dir: File?, forExport: Boolean = false,
        darkPaper: Boolean = false, onImageReady: (() -> Unit)? = null,
    ) {
        when (it) {
            is Stroke -> drawStroke(c, it, forExport, darkPaper)
            is ImageItem -> drawImage(c, it, dir, forExport, onImageReady)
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

    fun drawStroke(c: Canvas, s: Stroke, forExport: Boolean = false, darkPaper: Boolean = false) {
        if (s.count == 0) return
        val path = if (forExport) StrokeBuilder.build(s.kind, s.points, s.count, s.width, s.constantWidth)
            else StrokeBuilder.pathFor(s)
        drawStrokePath(c, path, s.kind, s.color, s.width, s.points[2], s.constantWidth && s.count > 1, darkPaper, forExport)
    }

    fun drawStrokePath(c: Canvas, path: Path, kind: StrokeKind, color: Int, width: Float,
                       pressure: Float, centerline: Boolean, darkPaper: Boolean, forExport: Boolean = false) {
        val p = paints()
        val paint = p.inkPaint
        paint.style = if (centerline) Paint.Style.STROKE else Paint.Style.FILL
        if (centerline) paint.strokeWidth = StrokeBuilder.radius(kind, width, pressure) * 2f
        paint.blendMode = if (kind == StrokeKind.HIGHLIGHTER && !darkPaper) BlendMode.MULTIPLY else BlendMode.SRC_OVER
        paint.color = color
        if (kind == StrokeKind.PENCIL) {
            if (forExport) paint.alpha = (Color.alpha(color) * 0.85f).toInt()
            else paint.shader = p.pencilShader
        }
        c.drawPath(path, paint)
        paint.shader = null
    }

    fun drawImage(c: Canvas, img: ImageItem, dir: File?, forExport: Boolean = false, onImageReady: (() -> Unit)? = null) {
        val p = paints()
        val f = dir?.let { File(it, img.fileName) }
        val bmp = if (f == null) null else if (forExport || onImageReady == null) ImageCache.get(f) else ImageCache.getOrRequest(f, onImageReady)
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
        val l = layoutText(t, useCache = !forExport)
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

    fun getOrRequest(f: File, onReady: () -> Unit): Bitmap? {
        val key = f.absolutePath
        val gen = synchronized(pending) {
            cache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
            pending[key]?.let {
                it.add(onReady)
                return null
            }
            pending[key] = linkedSetOf(onReady)
            cacheGen
        }
        App.bg {
            val bmp = decodeBounded(f)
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
        return null
    }

    private fun decodeBounded(f: File): Bitmap? {
        val key = f.absolutePath
        if (!f.exists()) return null
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(key, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
            var sample = 1
            while (opts.outWidth / sample > 2048 || opts.outHeight / sample > 2048) sample *= 2
            BitmapFactory.decodeFile(key, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Exception) {
            null
        }
    }
}
