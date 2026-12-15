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

enum class StrokeKind { PEN, PENCIL, HIGHLIGHTER, BALLPOINT }

enum class Template(val label: String) {
    BLANK("空白"), LINED("横线"), GRID("方格"), DOTTED("点阵"), CORNELL("康奈尔"), MUSIC("五线谱");
}

enum class LayoutMode(val label: String) {
    VERTICAL("竖向滚动"),
    HORIZONTAL_SINGLE("横向单页"),
    HORIZONTAL_DOUBLE("横向双页");
}

/** Immutable page item. Editing an item creates a new instance (simplifies undo). */
sealed class PageItem {
    // The ID survives edits, but a paste gets a new identity.
    var uid = newId()
    var layer = "base"
    var meta = ""

    abstract val bounds: RectF
    abstract fun transformed(m: Matrix): PageItem
}

class Stroke(
    val kind: StrokeKind,
    val color: Int,
    val width: Float,
    /** x, y, pressure triples */
    val points: FloatArray,
) : PageItem() {
    val count: Int get() = points.size / 3
    // A round, stroked centerline handles constant-width turns and reversals
    // without crossing the two sides of an outline.
    val constantWidth: Boolean by lazy {
        kind == StrokeKind.BALLPOINT || kind == StrokeKind.HIGHLIGHTER ||
            (1 until count).all { points[it * 3 + 2] == points[2] }
    }

    @Volatile
    @Transient
    var cachedPath: Path? = null

    override val bounds: RectF by lazy {
        if (points.size < 3) return@lazy RectF()
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        var i = 0
        while (i + 2 < points.size) {
            val x = points[i]; val y = points[i + 1]
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
            i += 3
        }
        val pad = width
        RectF(l - pad, t - pad, r + pad, b + pad)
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

    fun withColor(c: Int) = Stroke(kind, c, width, points).inherit(this)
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
        val out = TextItem(text, p[0], p[1], (boxWidth * s).coerceAtLeast(32f), (fontSize * s).coerceIn(6f, 120f), color)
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

/** Memorization occlusion tape (GoodNotes 6 / StarNote style). Tap to peek/hide. */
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
    /** Index of the page in the notebook's background PDF, or -1. */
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
    /** Incremented on any visual change; used to invalidate render caches. */
    @Transient
    var version: Int = 0

    val contentWidth: Float get() = (width - marginLeft - marginRight).coerceAtLeast(80f)
    val contentHeight: Float get() = (height - marginTop - marginBottom).coerceAtLeast(80f)
    val hasMargins: Boolean get() = marginLeft > 0.5f || marginTop > 0.5f || marginRight > 0.5f || marginBottom > 0.5f

    fun touch() { version++ }

    fun blankCopy() = Page(newId(), template, contentWidth, contentHeight, -1, bgColor, isInfinite = isInfinite)

    fun snapshotCopy(pageId: String = id) = Page(
        pageId, template, width, height, pdfIndex, bgColor, ArrayList(items),
        marginLeft, marginTop, marginRight, marginBottom, bookmarked, bookmarkLabel, isInfinite, notes, layerState,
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
    /** File name (inside notebook dir) of the background PDF, or null. */
    var pdfFile: String? = null,
    var lastPage: Int = 0,
    var layoutMode: LayoutMode = LayoutMode.VERTICAL,
) {
    val isInfiniteCanvas: Boolean get() = pages.firstOrNull()?.isInfinite == true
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
}
