package com.inknote.app.model

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.text.StaticLayout
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

fun newId(): String = UUID.randomUUID().toString().replace("-", "").substring(0, 16)

enum class StrokeKind(val label: String, val minWidth: Float = .5f, val maxWidth: Float = 10f) {
    PEN("钢笔"), PENCIL("铅笔"), HIGHLIGHTER("荧光笔", 6f, 38f), BALLPOINT("圆珠笔"),
    BRUSH("毛笔", maxWidth = 24f), CHISEL("斜头笔", maxWidth = 20f), DASHED("虚线笔");

    val pressureSensitive get() = this == PEN || this == PENCIL || this == BRUSH

    val defaultWidths get() = when (this) {
        PEN, PENCIL -> floatArrayOf(.8f, 1.5f, 2.4f, 4f, 6.5f)
        HIGHLIGHTER -> floatArrayOf(8f, 13f, 19f, 27f, 36f)
        BALLPOINT -> floatArrayOf(.55f, .9f, 1.4f, 2f, 3f)
        BRUSH -> floatArrayOf(1.5f, 3f, 5.5f, 9f, 16f)
        CHISEL -> floatArrayOf(1.2f, 2.5f, 4.5f, 7f, 12f)
        DASHED -> floatArrayOf(.7f, 1f, 1.5f, 2.5f, 4f)
    }
}

enum class Template(val label: String) {
    BLANK("空白"), LINED("横线"), GRID("方格"), DOTTED("点阵"), CORNELL("康奈尔"), MUSIC("五线谱"),
    TIAN("田字格"), MI("米字格"), ENGLISH("英语四线格");

    val repeatable get() = this != CORNELL && this != MUSIC
}

enum class LayoutMode(val label: String) {
    VERTICAL("竖向滚动"),
    HORIZONTAL_SINGLE("横向单页"),
    HORIZONTAL_DOUBLE("横向双页");
}

sealed class PageItem {
    @Volatile private var identity: String? = null
    var uid: String
        get() = identity ?: synchronized(this) { identity ?: newId().also { identity = it } }
        set(value) { identity = value }
    var layer = "base"
    var meta = ""

    abstract val bounds: RectF
    abstract fun transformed(m: Matrix): PageItem
}

class Stroke(
    val kind: StrokeKind,
    val color: Int,
    val width: Float,
    val points: FloatArray,
) : PageItem() {
    val count: Int get() = points.size / 3
    @Volatile private var savedTip: StrokeTip? = null
    val tip: StrokeTip get() = if (meta.isEmpty() || !kind.pressureSensitive) StrokeTip.AUTO
        else savedTip ?: StrokeTip.read(meta).also { savedTip = it }

    @Volatile private var uniform: Boolean? = null
    val constantWidth: Boolean
        get() = uniform ?: (!kind.pressureSensitive ||
            (!tip.tapered && (1 until count).all { points[it * 3 + 2] == points[2] })).also { uniform = it }

    internal class CachedPath(val minimumWidth: Float, val path: Path, val naturalMinimum: Float)
    @Volatile
    @Transient
    internal var cachedPath: CachedPath? = null

    @Volatile private var box: RectF? = null
    override val bounds: RectF get() = box ?: measureBounds().also { box = it }

    private fun measureBounds(): RectF {
        if (points.size < 3) return RectF()
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        var i = 0
        while (i + 2 < points.size) {
            val x = points[i]; val y = points[i + 1]
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
            i += 3
        }
        val pad = width
        return RectF(l - pad, t - pad, r + pad, b + pad)
    }

    override fun transformed(m: Matrix): PageItem {
        val n = count
        val src = FloatArray(n * 2)
        for (i in 0 until n) { src[i * 2] = points[i * 3]; src[i * 2 + 1] = points[i * 3 + 1] }
        m.mapPoints(src)
        val out = FloatArray(points.size)
        for (i in 0 until n) { out[i * 3] = src[i * 2]; out[i * 3 + 1] = src[i * 2 + 1]; out[i * 3 + 2] = points[i * 3 + 2] }
        return Stroke(kind, color, width * matrixScale(m), out).inherit(this)
    }

    fun withWidth(pt: Float) = Stroke(kind, color, pt, points).inherit(this)

    fun withColor(c: Int) = Stroke(kind, c, width, points).inherit(this).also {
        it.cachedPath = cachedPath
        it.uniform = uniform
        it.box = box
    }
}

class ImageItem(val fileName: String, val rect: RectF) : PageItem() {
    override val bounds: RectF get() = RectF(rect)
    override fun transformed(m: Matrix): PageItem {
        val r = RectF(rect); m.mapRect(r); return ImageItem(fileName, r).inherit(this)
    }
}

class TextItem(
    val text: String,
    val x: Float,
    val y: Float,
    val boxWidth: Float,
    val fontSize: Float,
    val color: Int,
) : PageItem() {
    companion object {
        const val MIN_SIZE = 6
        const val MAX_SIZE = 120
    }

    @Volatile
    @Transient
    var measuredHeight: Float = fontSize * 1.4f * max(1, text.count { it == '\n' } + 1)

    @Volatile
    @Transient
    var cachedLayout: StaticLayout? = null

    override val bounds: RectF get() = RectF(x, y, x + boxWidth, y + measuredHeight)
    override fun transformed(m: Matrix): PageItem {
        val p = floatArrayOf(x, y); m.mapPoints(p)
        val s = matrixScale(m)
        val out = TextItem(text, p[0], p[1], (boxWidth * s).coerceAtLeast(32f),
            (fontSize * s).coerceIn(MIN_SIZE.toFloat(), MAX_SIZE.toFloat()), color)
        if (abs(s - 1f) < 0.001f) out.measuredHeight = measuredHeight
        else out.measuredHeight = (measuredHeight * s).coerceAtLeast(fontSize * s)
        return out.inherit(this)
    }

    fun with(
        text: String = this.text,
        fontSize: Float = this.fontSize,
        color: Int = this.color,
    ): TextItem {
        val out = TextItem(text, x, y, boxWidth, fontSize, color)
        if (text == this.text && fontSize == this.fontSize) out.measuredHeight = measuredHeight
        return out.inherit(this)
    }
}

class TapeItem(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val thickness: Float,
    val color: Int,
    val revealed: Boolean = false,
) : PageItem() {
    override val bounds: RectF
        get() {
            val pad = thickness * 0.6f
            return RectF(min(x1, x2) - pad, min(y1, y2) - pad, max(x1, x2) + pad, max(y1, y2) + pad)
        }

    override fun transformed(m: Matrix): PageItem {
        val pts = floatArrayOf(x1, y1, x2, y2)
        m.mapPoints(pts)
        return TapeItem(pts[0], pts[1], pts[2], pts[3], thickness * matrixScale(m), color, revealed).inherit(this)
    }

    fun withRevealed(rev: Boolean) = TapeItem(x1, y1, x2, y2, thickness, color, rev).inherit(this)
    fun withColor(c: Int) = TapeItem(x1, y1, x2, y2, thickness, c, revealed).inherit(this)
}

fun <T : PageItem> T.inherit(from: PageItem, copy: Boolean = false): T = apply {
    if (!copy) uid = from.uid
    meta = from.meta
    layer = from.layer
}

fun matrixScale(m: Matrix): Float {
    val v = FloatArray(9); m.getValues(v)
    val sx = sqrt(v[Matrix.MSCALE_X] * v[Matrix.MSCALE_X] + v[Matrix.MSKEW_Y] * v[Matrix.MSKEW_Y])
    val sy = sqrt(v[Matrix.MSKEW_X] * v[Matrix.MSKEW_X] + v[Matrix.MSCALE_Y] * v[Matrix.MSCALE_Y])
    return sqrt(abs(sx * sy))
}

class Page(
    val id: String = newId(),
    var template: Template = Template.LINED,
    var width: Float = A4_W,
    var height: Float = A4_H,
    var pdfIndex: Int = -1,
    var bgColor: Int = PAPER_WHITE,
    var items: ArrayList<PageItem> = ArrayList(),
    var marginLeft: Float = 0f,
    var marginTop: Float = 0f,
    var marginRight: Float = 0f,
    var marginBottom: Float = 0f,
    var bookmarked: Boolean = false,
    var bookmarkLabel: String = "",
    var isInfinite: Boolean = false,
    var notes: String = "",
    var layerState: String = "",
    var paperStyle: PaperStyle = PaperStyle.DEFAULT,
) {
    private var loadedLayers: String? = null
    private var hidden: Set<String> = emptySet()
    private var locked: Set<String> = emptySet()
    var currentLayer = "base"
        private set
    fun refreshLayers() {
        if(loadedLayers==layerState) return
        val cfg=runCatching { org.json.JSONObject(layerState) }.getOrNull()
        val layers=cfg?.optJSONObject("layers")
        val ids=layers?.keys()?.asSequence()?.toList().orEmpty()
        hidden=ids.filter { layers?.optJSONObject(it)?.optBoolean("hidden")==true }.toSet()
        locked=ids.filter { layers?.optJSONObject(it)?.optBoolean("locked")==true }.toSet()
        currentLayer=cfg?.optString("current","base") ?: "base"
        loadedLayers=layerState
    }
    fun canInsert(): Boolean {
        refreshLayers()
        return currentLayer !in hidden && currentLayer !in locked
    }
    fun canEdit(item:PageItem):Boolean {
        refreshLayers()
        return item.layer !in hidden && item.layer !in locked
    }
    fun isVisible(item: PageItem): Boolean {
        refreshLayers()
        return item.layer !in hidden
    }
    fun visibleItems():List<PageItem> {
        refreshLayers()
        return if(hidden.isEmpty()) items else items.filterNot { it.layer in hidden }
    }
    @Transient
    var version: Int = 0

    val contentWidth: Float get() = (width - marginLeft - marginRight).coerceAtLeast(80f)
    val contentHeight: Float get() = (height - marginTop - marginBottom).coerceAtLeast(80f)
    val hasMargins: Boolean get() = marginLeft > 0.5f || marginTop > 0.5f || marginRight > 0.5f || marginBottom > 0.5f

    @Transient private var spatialIndex: PageIndex? = null

    fun touch() {
        version++
        spatialIndex = null
    }

    internal fun touchItems(before: List<PageItem>) {
        version++
        val index = spatialIndex ?: return
        if (items.size < 512 || !index.reconcile(before,items)) spatialIndex = null
    }

    internal fun replaceAt(positions: IntArray, replacements: List<PageItem>) {
        version++
        for (i in positions.indices) {
            val at = positions[i]
            val item = replacements[i]
            val old = items.set(at,item)
            val index = spatialIndex ?: continue
            if ((positions.size > 64 && !(old is Stroke && item is Stroke && old.points === item.points)) ||
                !index.replace(at,old,item)) spatialIndex = null
        }
    }

    internal fun touchStroke(index: Int, previous: Stroke? = null) {
        version++
        val spatial = spatialIndex ?: return
        if (index >= spatial.size) return
        if (previous == null || !spatial.updateLast(index, previous, items)) spatialIndex = null
    }

    internal fun candidates(region: RectF, build: Boolean = true): List<PageItem> {
        if (items.size < 512) return items
        val index = spatialIndex ?: if (build) PageIndex(isInfinite).also { spatialIndex = it } else return items
        return index.query(items, region)
    }

    fun blankCopy() = Page(newId(), template, contentWidth, contentHeight, -1, bgColor, isInfinite = isInfinite, paperStyle = paperStyle)

    fun snapshotCopy(pageId: String = id, content: List<PageItem> = items) = Page(
        pageId, template, width, height, pdfIndex, bgColor, ArrayList(content),
        marginLeft, marginTop, marginRight, marginBottom, bookmarked, bookmarkLabel, isInfinite, notes, layerState, paperStyle,
    )

    companion object {
        const val A4_W = 595f
        const val A4_H = 842f
        const val PAPER_WHITE = 0xFFFFFFFF.toInt()
        const val PAPER_CREAM = 0xFFFBF6E9.toInt()
        const val PAPER_GRAY = 0xFFF2F3F5.toInt()
        const val PAPER_DARK = 0xFF2A2C30.toInt()
        const val PAPER_GREEN = 0xFF2F4A3A.toInt()
    }
}

class Notebook(
    val id: String,
    var title: String,
    val pages: ArrayList<Page> = ArrayList(),
    var pdfFile: String? = null,
    var lastPage: Int = 0,
    var layoutMode: LayoutMode = LayoutMode.VERTICAL,
) {
    val isInfiniteCanvas: Boolean get() = pages.firstOrNull()?.isInfinite == true
}

internal fun wrongBookSource(id: String, pages: List<Page>): String? =
    pages.firstNotNullOfOrNull { page ->
        if (!page.layerState.contains("wrongSource")) null
        else runCatching { org.json.JSONObject(page.layerState) }.getOrNull()
            ?.takeIf { it.optString("wrongOwner") == id }
            ?.optString("wrongSource")?.takeIf { it.isNotBlank() }
    }

enum class EntryType { FOLDER, NOTEBOOK, MARKDOWN, XMIND }

class LibEntry(
    val id: String,
    var type: EntryType,
    var name: String,
    var parentId: String?,
    var color: Int,
    var created: Long,
    var modified: Long,
    var starred: Boolean = false,
    var deletedAt: Long = 0L,
) {
    val isTrashed: Boolean get() = deletedAt > 0L
    @Volatile internal var wrongBook: Boolean? = false
    internal val onShelf: Boolean get() = !isTrashed && wrongBook == false
}
