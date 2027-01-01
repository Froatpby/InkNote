package com.inknote.app.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderNode
import com.inknote.app.model.Page
import com.inknote.app.model.PageItem
import com.inknote.app.model.Stroke
import com.inknote.app.model.TextItem
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor

internal class OverviewTiles(private val invalidate: () -> Unit) {
    companion object {
        private const val SIDE = 512
        private const val BLEED = 2
        private const val EDGE = SIDE + BLEED * 2
        private val bitmapLimit = (Runtime.getRuntime().maxMemory() / 8 / (EDGE * EDGE * 4))
            .coerceIn(1L,32L).toInt()
        fun limit(hardware: Boolean) = if (hardware) 80 else bitmapLimit
    }

    private class Tile(val area: RectF, hardware: Boolean) {
        val node = if (hardware) RenderNode("board tile").apply {
            setPosition(-BLEED,-BLEED,SIDE+BLEED,SIDE+BLEED)
            setUseCompositingLayer(true,null)
        } else null
        val pixels = if (hardware) null else try {
            Bitmap.createBitmap(EDGE,EDGE,Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            null
        }
        var dirty = true
        val pending = ArrayList<Stroke>()
        val damage = RectF()
        fun invalidate(bounds: RectF) {
            if (dirty || !RectF.intersects(area, bounds)) return
            if (node == null) damage.union(bounds) else dirty = true
        }
        var redraw: (() -> Unit)? = null
        val ready = {
            if (!dirty) {
                dirty = true
                redraw?.invoke()
            }
            Unit
        }

        fun release() {
            redraw = null
            node?.discardDisplayList()
            pixels?.recycle()
        }
    }

    private val tiles = LinkedHashMap<Long,Tile>(24,.75f,true)
    private val filter = Paint(Paint.FILTER_BITMAP_FLAG)
    private var page: Page? = null
    private var version = -1
    private var paper = 0
    private var hardware = false
    private var omitted: Set<PageItem>? = null
    private var resolution = 0f
    private var width = 0
    private var height = 0
    private var itemCount = 0
    var pdfPreview: PdfPages.Preview? = null
        private set
    internal val size get() = tiles.size

    fun clear() {
        if (page == null) return
        tiles.values.forEach { it.release() }
        tiles.clear()
        page = null
        pdfPreview = null
        omitted = null
    }

    fun strokeChanged(p: Page, oldVersion: Int, index: Int, previous: Stroke? = null) {
        if (page !== p || version != oldVersion) return
        val stroke = p.items.getOrNull(index) as? Stroke
        if (itemCount != index + (if (previous == null) 0 else 1)) return
        if (p.items.size != index + (if (stroke == null) 0 else 1)) return
        version = p.version
        itemCount = p.items.size
        for (tile in tiles.values) {
            if (tile.dirty) continue
            if (previous != null && RectF.intersects(tile.area,previous.bounds)) {
                if (tile.pending.lastOrNull() === previous) tile.pending.removeAt(tile.pending.lastIndex)
                else tile.invalidate(previous.bounds)
            }
            if (stroke != null && RectF.intersects(tile.area,stroke.bounds)) tile.pending.add(stroke)
        }
    }

    fun erased(p: Page, oldVersion: Int, previousSize: Int, area: RectF) {
        if (page !== p || version != oldVersion || previousSize != itemCount) return
        version = p.version
        itemCount = p.items.size
        for (tile in tiles.values) tile.invalidate(area)
    }

    private fun invalidateItems(items: Collection<PageItem>?) {
        if (items.isNullOrEmpty()) return
        val area = RectF()
        for (item in items) {
            if (item is TextItem && item.cachedLayout == null) PageRenderer.layoutText(item)
            area.union(item.bounds)
        }
        for (tile in tiles.values) if (RectF.intersects(tile.area,area)) tile.dirty = true
    }

    fun replaced(change: Change.Replace, oldVersion: Int) {
        if (page !== change.page || version != oldVersion) return
        version = change.page.version
        invalidateItems(change.before)
        invalidateItems(change.after)
    }

    private fun reserve(left: Int, top: Int, right: Int, bottom: Int, spare: Int) {
        if (tiles.size <= spare) return
        fun outside(key: Long): Boolean = (key shr 32).toInt() !in left until right ||
            key.toInt() !in top until bottom
        var excess = tiles.keys.count { outside(it) } - spare
        if (excess <= 0) return
        val it = tiles.entries.iterator()
        while (it.hasNext() && excess > 0) {
            val entry = it.next()
            if (outside(entry.key)) {
                entry.value.release()
                it.remove()
                excess--
            }
        }
    }

    fun draw(canvas: Canvas, p: Page, dir: File?, exclude: Set<PageItem>?, color: Int,
             w: Int, h: Int, x: Float, y: Float, scale: Float, previewing: Boolean,
             useIndex: Boolean = true, preview: PdfPages.Preview? = null,
             capacity: Int = limit(canvas.isHardwareAccelerated)): Boolean {
        if (w <= 0 || h <= 0 || scale <= 0f || !scale.isFinite()) return false
        val resize = resolution != scale && (!previewing || scale < resolution*.75f || scale > resolution*1.5f)
        val patternChanged = p.isInfinite && !previewing && (width != w || height != h)
        if (page !== p || version != p.version || color != paper || pdfPreview !== preview || itemCount != p.items.size ||
            hardware != canvas.isHardwareAccelerated || resize || patternChanged) {
            clear()
            page = p
            version = p.version
            itemCount = p.items.size
            pdfPreview = preview
            omitted = exclude
            paper = color
            hardware = canvas.isHardwareAccelerated
            resolution = scale
            width = w
            height = h
        }
        if (omitted !== exclude) {
            invalidateItems(omitted)
            invalidateItems(exclude)
            omitted = exclude
        }
        val factor = scale / resolution
        val span = SIDE * factor
        val infinite = p.isInfinite
        val left = floor(-x / span).toInt().coerceAtLeast(if (infinite) Int.MIN_VALUE else 0)
        val top = floor(-y / span).toInt().coerceAtLeast(if (infinite) Int.MIN_VALUE else 0)
        val right = ceil((w-x) / span).toInt().coerceAtMost(if (infinite) Int.MAX_VALUE else ceil(p.width*resolution/SIDE).toInt())
        val bottom = ceil((h-y) / span).toInt().coerceAtMost(if (infinite) Int.MAX_VALUE else ceil(p.height*resolution/SIDE).toInt())
        val count = (right.toLong()-left) * (bottom.toLong()-top)
        val limit = minOf(capacity,limit(hardware))
        if (right <= left || bottom <= top || count !in 1L..limit.toLong()) return false
        val visible = count.toInt()
        val budget = (visible * 2).coerceIn(12,48).coerceIn(visible,limit)
        reserve(left,top,right,bottom,budget - visible)
        for (tile in tiles.values) tile.redraw = null

        val minWidth = PageRenderer.minimumScreenWidth(resolution)
        val save = canvas.save()
        canvas.translate(x,y)
        if (!infinite) canvas.clipRect(0f,0f,p.width*scale,p.height*scale)
        canvas.scale(factor,factor)
        for (row in top until bottom) for (col in left until right) {
            val key = (col.toLong() shl 32) or (row.toLong() and 0xffffffffL)
            val tx = col * SIDE.toFloat()
            val ty = row * SIDE.toFloat()
            val tile = tiles.getOrPut(key) {
                val area = RectF((tx-BLEED)/resolution,(ty-BLEED)/resolution,
                    (tx+SIDE+BLEED)/resolution,(ty+SIDE+BLEED)/resolution)
                Tile(area,hardware)
            }
            tile.redraw = invalidate
            val node = tile.node
            if (node == null && tile.pixels == null) {
                canvas.restoreToCount(save)
                return false
            }
            val partial = !tile.dirty && !tile.damage.isEmpty
            if (tile.dirty || partial || (node != null && !node.hasDisplayList()) || tile.pending.size >= 64) {
                val target = node?.beginRecording() ?: Canvas(tile.pixels!!)
                try {
                    target.translate(BLEED-tx,BLEED-ty)
                    target.scale(resolution,resolution)
                    val region = if (partial) {
                        val box = tile.damage
                        for (s in tile.pending) box.union(s.bounds)
                        box.inset(-3f/resolution,-3f/resolution)
                        box.intersect(tile.area)
                        target.clipRect(box)
                        box.inset(-2f/resolution,-2f/resolution)
                        box
                    } else tile.area
                    if (infinite) {
                        PageRenderer.drawInfiniteBackground(target,p,tile.area,paper,
                            width/resolution + 48f,height/resolution + 48f,resolution)
                    } else {
                        target.drawColor(paper)
                        PageRenderer.drawBackground(target,p,preview?.bitmap,paper)
                    }
                    PageRenderer.drawInfiniteItems(target,p,region,dir,exclude,
                        onImageReady=tile.ready,minInkWidth=minWidth,useIndex=useIndex)
                } finally {
                    node?.endRecording()
                }
                tile.pending.clear()
                tile.damage.setEmpty()
                tile.dirty = false
            }
            canvas.save()
            canvas.translate(tx,ty)
            canvas.clipRect(0f,0f,SIDE.toFloat(),SIDE.toFloat())
            if (node != null) canvas.drawRenderNode(node)
            else canvas.drawBitmap(tile.pixels!!,-BLEED.toFloat(),-BLEED.toFloat(),filter)
            if (tile.pending.isNotEmpty()) {
                canvas.translate(-tx,-ty)
                canvas.scale(resolution,resolution)
                for (s in tile.pending) {
                    if (p.isVisible(s) && exclude?.contains(s) != true)
                        PageRenderer.drawStroke(canvas,s,darkPaper=PageRenderer.isDark(p.bgColor),minInkWidth=minWidth)
                }
            }
            canvas.restore()
        }
        canvas.restoreToCount(save)
        if (hardware && tiles.size > visible) {
            canvas.save()
            canvas.clipRect(0,0,w,h)
            canvas.translate(w+SIDE.toFloat(),0f)
            for (tile in tiles.values) {
                if (tile.redraw == null && !tile.dirty && tile.node?.hasDisplayList() == true)
                    canvas.drawRenderNode(tile.node)
            }
            canvas.restore()
        }
        return true
    }
}
