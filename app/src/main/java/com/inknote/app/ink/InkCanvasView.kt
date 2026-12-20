package com.inknote.app.ink

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.os.Build
import android.os.SystemClock
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.widget.OverScroller
import androidx.input.motionprediction.MotionEventPredictor
import com.inknote.app.App
import com.inknote.app.Prefs
import com.inknote.app.model.*
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.math.*

enum class Tool { PEN, PENCIL, HIGHLIGHTER, TAPE, LASER, ERASER, LASSO, TEXT, HAND, BALLPOINT }

/**
 * The notebook canvas:
 * - Vertical scroll, Horizontal single-page flip, Horizontal two-page spread flip, and Infinite Canvas
 * - Low-latency pressure ink, study tape, continuous laser beam, eraser, lasso (move/scale/rotate)
 * - Shape snapping, scribble-to-erase, PDF margin expansion, palm rejection, and Zoom Window target box
 */
class InkCanvasView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    interface Listener {
        fun onPageInfo(current: Int, total: Int) {}
        fun onUndoChanged(canUndo: Boolean, canRedo: Boolean) {}
        fun onSelectionChanged(screenRect: RectF?) {}
        fun onTextRequest(pageIndex: Int, existing: TextItem?, x: Float, y: Float) {}
        fun onLassoTap(pageIndex: Int, x: Float, y: Float, sx: Float, sy: Float) {}
        fun onContentChanged() {}
        fun onToolChanged(tool: Tool) {}
        fun onScaleChanged(ratio: Float) {}
        fun onScribbleErased() {}
        fun onErased() {}
        fun onCanvasTouched() {}
        fun cropDestinationError(pageIndex: Int): String? = null
        fun onCropCaptured(pageIndex: Int, pageRect: RectF) {}
        fun onCropFrameChanged(screenRect: RectF) {}
        fun onSelectionDrag(s: Selection, x: Float, y: Float, grip: PointF, drop: Boolean): Boolean = false
        fun onDragEnd() {}
    }

    var listener: Listener? = null
    var overlay: OverlayView? = null
        set(v) { field = v; v?.canvasView = this }

    // ---------------------------------------------------------------- document
    var notebook: Notebook? = null
        private set
    var dir: File? = null
        private set
    var pdf: PdfPages? = null
        private set

    val isInfinite: Boolean get() = notebook?.isInfiniteCanvas == true
    val layoutMode: LayoutMode get() = notebook?.layoutMode ?: LayoutMode.VERTICAL

    val undo = UndoManager { c, isUndo -> applyChange(c, isUndo) }

    // ---------------------------------------------------------------- tools
    internal var stylusOnlyOverride: Boolean? = null
    internal var trialPen: PenFeel? = null
    var readOnly: Boolean = false
    var cropCaptureMode: Boolean = false
        set(v) {
            if (field != v) {
                field = v
                if (!v) {
                    if (action is CropAction || action is CropAdjustAction) cancelAction()
                    pendingCrop = null
                }
                overlay?.invalidate()
            }
        }
    var tool = Tool.PEN
        set(v) { if (field != v) { finishOrCancelAction(); field = v; if (v != Tool.LASSO) clearSelection(); overlay?.invalidate() } }
    val strokeColor = intArrayOf(0xFF1F2430.toInt(), 0xFF3A3F4A.toInt(), 0x78FFE14D.toInt(), 0xFF1F2430.toInt())
    val strokeWidth = floatArrayOf(2.2f, 2.0f, 14f, 1.5f)
    var tapeColor = 0xFFF59E0B.toInt()
    var tapeThickness = 18f
    var laserColor = 0xFFEF4444.toInt()
    var eraserPartial = true
    var eraserSizeDp = 20f
    var textSize = 18f
    var textColor = 0xFF1F2430.toInt()

    private val density = resources.displayMetrics.density

    // ---------------------------------------------------------------- layout / transform
    private var pageTop = FloatArray(0)
    private var pageLeft = FloatArray(0)
    private var spreadLeft = FloatArray(0)
    private var spreadWidth = FloatArray(0)
    private var docWidth = Page.A4_W
    private var docHeight = Page.A4_H
    private var maxSinglePageW = Page.A4_W
    private var maxSpreadW = Page.A4_W * 2f
    private val pageGap = 18f
    private val doubleGutter = 4f
    private val spreadGap = 32f
    var scale = 1f
        private set
    private var offX = 0f
    private var offY = 0f
    private var fitScale = 1f
    private var laidOut = false
    private var pendingScrollPage = -1
    private var currentPage = 0
    private var scrollTargetPage = -1

    private val imageReadyCallback: () -> Unit = { invalidate() }
    private val visibleRegion = RectF()
    private val overlayImageReadyCallback: () -> Unit = { overlay?.invalidate() }

    // ---------------------------------------------------------------- render cache
    private val minInkWidth: Float get() = PageRenderer.minimumScreenWidth(scale)

    private inner class NodeEntry {
        var minInkWidth = 0f
        val node = RenderNode("page")
        var version = -1
        var pdfPreview: PdfPages.Preview? = null
        var excl = 0
        var recorded = 0
        val region = RectF()
        val additions = ArrayList<RenderNode>()
        val onImageReady = { version = -1; invalidate() }

        fun clear() {
            node.discardDisplayList()
            additions.forEach { it.discardDisplayList() }
            additions.clear()
            recorded = 0
        }
    }
    private val nodes = HashMap<Page, NodeEntry>()
    internal var displayWhite = Color.WHITE
        set(value) {
            if (field == value) return
            field = value
            nodes.values.forEach { it.clear() }
            invalidate()
        }

    private fun paper(p: Page) = if (p.bgColor == Color.WHITE && p.pdfIndex < 0) displayWhite else p.bgColor
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x22000000 }
    private val gutterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1F000000 }

    // ---------------------------------------------------------------- laser trail
    private class LaserPt(val x: Float, val y: Float, val t: Long, val breakBefore: Boolean)
    private val laserPts = ArrayList<LaserPt>()
    private val laserLifeMs = 1000L

    // ---------------------------------------------------------------- input state
    private sealed class Action
    private inner class InkAction(val page: Int, val kind: StrokeKind, val color: Int, val width: Float, val finger: Boolean) : Action() {
        val feel = trialPen?.takeIf { it.kind == kind } ?: PenFeel.load(kind)
        val smoothing = feel.smoothing(finger)
        var tip = feel.tip
        var pts = FloatArray(512)
        var n = 0
        var snapped = false
        var lastSx = Float.NaN; var lastSy = Float.NaN
        var lastSampleTime = 0L
        var followX = 0f
        val follow = if (trialPen != null || kind == StrokeKind.HIGHLIGHTER) WritingFollow.OFF else Prefs.writingFollow
        var stillAnchorX = Float.NaN; var stillAnchorY = Float.NaN
        var screenTravel = 0f
        var stillSince = 0L
        val holdEnabled = trialPen == null && if (kind == StrokeKind.HIGHLIGHTER) Prefs.getInt("straightHL", 1) == 1 else Prefs.holdToShape
        var holdScheduled = false
        var constantWidth = !tip.tapered
        var predictNextFrame = false
        var repairTouch = false
        var bridge: TouchStrokeTail? = null

        fun disableRepair() {
            repairTouch = false
            bridge = null
        }
        private var prevX = 0f
        private var prevY = 0f

        fun reserve(count: Int) {
            if (count * 3 > pts.size) pts = pts.copyOf(max(count * 3, pts.size * 2))
        }

        fun add(x: Float, y: Float, p: Float) {
            reserve(n + 1)
            val i = n * 3
            if (smoothing > 0f && n > 0) {
                val lx = pts[i - 3]; val ly = pts[i - 2]
                // Correct only the middle sample, perpendicular to the local
                // direction. The tip and endpoints stay exactly under the finger.
                if (n >= 2) {
                    val dx = x - prevX; val dy = y - prevY
                    val len2 = dx * dx + dy * dy
                    if (len2 > 0f) {
                        val t = ((lx - prevX) * dx + (ly - prevY) * dy) / len2
                        if (t > 0f && t < 1f) {
                            val ex = prevX + t * dx - lx; val ey = prevY + t * dy - ly
                            val deviation = hypot(ex, ey) * scale / density
                            val weight = smoothing * (1f - deviation / 4f).coerceAtLeast(0f)
                            pts[i - 3] += weight * ex
                            pts[i - 2] += weight * ey
                        }
                    }
                }
                prevX = lx; prevY = ly
            }
            if (n > 0 && p != pts[2] && kind.pressureSensitive) constantWidth = false
            pts[i] = x; pts[i + 1] = y; pts[i + 2] = p
            n++
        }
    }
    private inner class TapeAction(val page: Int, val x1: Float, val y1: Float, var x2: Float, var y2: Float, val sx: Float, val sy: Float) : Action() {
        var moved = false
    }
    private inner class LaserAction : Action()
    // Chunk bounds remain conservative when an eraser splits or deletes a
    // stroke. Keep only the live counts so later samples can skip whole runs.
    private class EraseBlock(val bounds: RectF, var size: Int)
    private inner class EraseAction : Action() {
        val before = LinkedHashMap<Page, List<PageItem>>()
        val blocks = HashMap<Page, List<EraseBlock>>()

        fun index(page: Page): List<EraseBlock>? {
            if (page.items.size < 256 && page !in blocks) return null
            return blocks.getOrPut(page) {
                List((page.items.size + 63) / 64) { block ->
                    val first = block * 64
                    val end = min(first + 64, page.items.size)
                    val box = RectF()
                    for (i in first until end) {
                        val item = page.items[i]
                        if (item is Stroke || item is TapeItem) box.union(item.bounds)
                    }
                    EraseBlock(box, end - first)
                }
            }
        }

        var lastX = Float.NaN; var lastY = Float.NaN
    }
    private inner class LassoAction(val page: Int) : Action() {
        val pts = ArrayList<Float>()
    }
    private inner class SelDragAction(val mode: Int, val ax: Float, val ay: Float, val sx: Float, val sy: Float) : Action() {
        val m = Matrix()
        val grip = PointF(.5f, .5f)
        val startOffX = offX
        val startOffY = offY
        var pointerX = sx
        var pointerY = sy
        var lastAutoPanTime = SystemClock.uptimeMillis()
        var outsidePane = false
        var preview: PageItem? = null
    }
    private inner class TextTapAction(val sx: Float, val sy: Float) : Action() { var moved = false }
    private inner class CropAction(var sx: Float, var sy: Float, var ex: Float, var ey: Float) : Action()
    private inner class CropAdjustAction(
        val crop: CropAction,
        val mode: Int,
        val sx: Float,
        val sy: Float,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) : Action()
    private inner class HandAction(var lx: Float, var ly: Float, val sx: Float, val sy: Float, val startPage: Int) : Action() { var moved = false }

    private var action: Action? = null
    private var previousTouch: TouchStrokeTail? = null
    private var pendingCrop: CropAction? = null
    private var actionPointer = -1
    private var actionStart = 0L
    private val selectionAutoPanRunnable = object : Runnable {
        override fun run() {
            val drag = action as? SelDragAction ?: return
            if (drag.mode != 0 || drag.outsidePane) return
            val edge = 56f * density
            val maxSpeed = 192f * density
            fun velocity(position: Float, extent: Int): Float = when {
                position < edge -> maxSpeed * ((edge - position) / edge).coerceIn(0f, 1f)
                position > extent - edge -> -maxSpeed * ((position - (extent - edge)) / edge).coerceIn(0f, 1f)
                else -> 0f
            }
            val vx = velocity(drag.pointerX, width)
            val vy = velocity(drag.pointerY, height)
            if (vx == 0f && vy == 0f) return
            val now = SystemClock.uptimeMillis()
            val elapsed = (now - drag.lastAutoPanTime).coerceIn(0L, 32L)
            drag.lastAutoPanTime = now
            if (elapsed == 0L) {
                postOnAnimation(this)
                return
            }
            val oldX = offX
            val oldY = offY
            offX += vx * elapsed / 1000f
            offY += vy * elapsed / 1000f
            clampOffsets()
            if (abs(offX - oldX) < 0.01f && abs(offY - oldY) < 0.01f) return
            updateSelDrag(drag, drag.pointerX, drag.pointerY)
            updateCurrentPage(onlyIfChanged = true)
            invalidate()
            overlay?.invalidate()
            postOnAnimation(this)
        }
    }
    private val ignored = HashSet<Int>()
    private var lastStylusTime = 0L

    // finger gesture
    private var gesture = false
    private val centroid = FloatArray(4)
    private var pinchDetected = false
    private var gCx = 0f; private var gCy = 0f; private var gSpan = 0f; private var gStartSpan = 0f; private var gCount = 0
    private var gStart = 0L; private var gMaxFingers = 0; private var gMoved = 0f; private var gScaled = false
    private var gStartX = 0f; private var gStartY = 0f; private var gStartPage = 0; private var gSinglePointerId = -1
    private var gHasLargePalm = false; private var gMaxSpan = 0f
    private var velocity: VelocityTracker? = null
    private val scroller = OverScroller(ctx)

    private val predictor: MotionEventPredictor? = try { MotionEventPredictor.newInstance(this) } catch (_: Throwable) { null }
    private var predicting = false

    private var hoverX = Float.NaN; private var hoverY = Float.NaN
    private var hoverEraser = false

    // selection
    class Selection(val page: Int, val items: List<PageItem>) {
        val rotatable = items.none { it is ImageItem || it is TextItem }
        val bounds = RectF()
        fun recompute() {
            bounds.setEmpty()
            items.forEach { if (bounds.isEmpty) bounds.set(it.bounds) else bounds.union(it.bounds) }
        }
        init { recompute() }

        // The local overlay and split preview use the same display list.
        // Moving the grip across the divider only changes the canvas transform.
        private var recording: RenderNode? = null
        private var redraw: (() -> Unit)? = null
        private val ready = {
            recording?.discardDisplayList()
            redraw?.invoke()
            Unit
        }

        internal fun drawMoving(c: Canvas, dir: File?, dark: Boolean, scale: Float, invalidate: () -> Unit) {
            val floorWidth = PageRenderer.minimumScreenWidth(scale)
            if (!c.isHardwareAccelerated || items.size <= 8) {
                PageRenderer.drawItems(c,items,dir,darkPaper=dark,onImageReady=invalidate,minInkWidth=floorWidth)
                return
            }
            redraw = invalidate
            val node = recording ?: RenderNode("moving selection").also { recording = it }
            if (!node.hasDisplayList()) {
                node.setPosition(floor(bounds.left).toInt(),floor(bounds.top).toInt(),
                    ceil(bounds.right).toInt(),ceil(bounds.bottom).toInt())
                node.setClipToBounds(false)
                val rc = node.beginRecording()
                try {
                    rc.translate(-node.left.toFloat(),-node.top.toFloat())
                    PageRenderer.drawItems(rc,items,dir,darkPaper=dark,onImageReady=ready,minInkWidth=floorWidth)
                } finally { node.endRecording() }
            }
            c.drawRenderNode(node)
        }

        internal fun releasePreview() {
            redraw = null
            recording?.discardDisplayList()
            recording = null
        }
    }
    var selection: Selection? = null
        private set
    private var excluded: Set<PageItem>? = null
    private var excludedPage: Page? = null
    private var landing: Selection? = null

    companion object {
        private val portableImage = Regex("(crop|img|scan)_[a-zA-Z0-9]+[.]png")
        var clipboard: List<PageItem> = emptyList()
        var clipboardDir: File? = null

        fun clearClipboard() {
            clipboard = emptyList()
            clipboardDir = null
        }
    }

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        isFocusable = true
        undo.busy = { inputInProgress }
        undo.onChanged = { listener?.onUndoChanged(undo.canUndo, undo.canRedo) }
    }

    // ================================================================ public API

    private var tracksNotebookPage = true

    fun setDocument(nb: Notebook, dir: File, pdf: PdfPages?, splitPage: Int? = null) {
        finishOrCancelAction()
        scroller.forceFinished(true)
        scrollTargetPage = -1
        this.notebook = nb; this.dir = dir; this.pdf = pdf
        nodes.values.forEach { it.clear() }
        nodes.clear()
        clearSelection()
        undo.clear()
        relayout()
        tracksNotebookPage = splitPage == null
        pendingScrollPage = (splitPage ?: nb.lastPage).coerceIn(0, max(0, nb.pages.size - 1))
        currentPage = pendingScrollPage
        laidOut = false
        if (width > 0 && height > 0) {
            computeFit()
            scale = fitScale
            laidOut = true
            if (isInfinite) fitInfiniteContent()
            else scrollToPage(pendingScrollPage)
            pendingScrollPage = -1
        }
        requestLayout(); invalidate(); overlay?.invalidate()
    }

    fun setLayoutMode(mode: LayoutMode) {
        val nb = notebook ?: return
        if (isInfinite || nb.layoutMode == mode) return
        finishOrCancelAction()
        val anchor = currentPage
        nb.layoutMode = mode
        relayout()
        computeFit()
        scale = fitScale
        scrollToPage(anchor)
        listener?.onScaleChanged(1f)
        listener?.onContentChanged()
    }

    val pageCount get() = notebook?.pages?.size ?: 0
    fun currentPageIndex() = currentPage

    internal val inputInProgress get() = action != null || gesture || spacing
    internal val busyForRefresh get() = inputInProgress || selection != null || cropCaptureMode ||
        !scroller.isFinished || pendingCrop != null

    // Keep the same notebook instance for tab/split listeners. Anchor to the visible page ID.
    internal fun replaceSavedContent(fresh: Notebook, focus: Int? = null) {
        val book = notebook ?: return
        require(book.id == fresh.id && book.pdfFile == fresh.pdfFile && fresh.pages.isNotEmpty())
        val old = currentPage.coerceIn(book.pages.indices)
        val anchor = book.pages[old].id
        val x = docX(width / 2f) - pageLeft[old]
        val y = docY(height / 2f) - pageTop[old]
        val ratio = zoomRatio()
        finishOrCancelAction(); clearSelection(); undo.clear()
        scroller.forceFinished(true); scrollTargetPage = -1
        nodes.values.forEach { it.clear() }; nodes.clear()
        book.title = fresh.title; book.layoutMode = fresh.layoutMode
        book.pages.clear(); book.pages.addAll(fresh.pages)
        relayout(); computeFit()
        val found = book.pages.indexOfFirst { it.id == anchor }
        val at = (focus ?: found.takeIf { it >= 0 } ?: old).coerceIn(book.pages.indices)
        currentPage = at
        if (tracksNotebookPage) book.lastPage = at
        if (width == 0 || height == 0) { pendingScrollPage = at; return }
        scale = fitScale * ratio
        if (focus != null || found < 0) {
            if (isInfinite) fitInfiniteContent() else scrollToPage(at)
        } else {
            offX = width / 2f - (pageLeft[at] + x) * scale
            offY = height / 2f - (pageTop[at] + y) * scale
            clampOffsets(); listener?.onPageInfo(at, pageCount)
        }
        listener?.onScaleChanged(zoomRatio()); invalidate(); overlay?.invalidate()
    }

    internal var spacing = false
        private set
    private var gap: PageGap? = null
    private var gapPage = -1
    private var gapPreview: Page? = null
    private var gapOrigin = 0f
    internal var onGapReady: ((String, Boolean) -> Unit)? = null

    internal fun beginGap() {
        clearSelection(); finishOrCancelAction(); scroller.forceFinished(true); spacing = true
    }
    internal fun endGap(apply: Boolean) {
        val move = gap
        val p = notebook?.pages?.getOrNull(gapPage)
        spacing = false; gap = null; gapPreview = null
        if (apply && move != null && p != null && abs(move.shift) > 0.5f && p.items === move.original.items) {
            val after = move.preview(move.shift)
            p.items = ArrayList(after.items); p.height = after.height; p.touch()
            undo.push(Change.Margins(listOf(p), listOf(move.original), listOf(after)))
            relayout(); computeFit(); updateCurrentPage(); contentChanged()
        }
        invalidate(); overlay?.invalidate()
    }
    private fun moveGap(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gapPreview = null; gap = null; gapOrigin = e.y
                val x = docX(e.x); val y = docY(e.y)
                gapPage = pageAtDoc(x, y, strict = !isInfinite)
                val p = notebook?.pages?.getOrNull(gapPage)
                if (p == null) onGapReady?.invoke("请在纸张内拖动", false)
                else try {
                    gap = PageGap(p, x - pageLeft[gapPage], y - pageTop[gapPage])
                    onGapReady?.invoke("上下拖动预览，再点确认", false)
                } catch (ex: Exception) { onGapReady?.invoke(ex.message ?: "请换个位置", false) }
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> gap?.let { g ->
                val p = notebook!!.pages[gapPage]
                val after = g.preview((e.y - gapOrigin) / scale)
                gapPreview = p.snapshotCopy().apply { items = ArrayList(after.items); height = after.height }
                val valid = abs(g.shift) > 0.5f
                val label = if (!valid) "已到边界或未移动" else (if (g.shift > 0) "增加 " else "缩减 ") +
                    abs(g.shift).roundToInt() + " pt" + if (after.height > p.height) " · 将延长纸张" else ""
                onGapReady?.invoke(label, valid)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                gap = null; gapPreview = null; onGapReady?.invoke("请单指或用笔重新拖动", false)
            }
        }
        invalidate(); overlay?.invalidate(); return true
    }

    fun restoreSplitPage(page: Int) {
        val index = page.coerceIn(0, max(0, pageCount - 1))
        if (laidOut) scrollToPage(index) else {
            currentPage = index
            pendingScrollPage = index
        }
    }

    private fun navBasePage(): Int {
        val nb = notebook ?: return 0
        val raw = if (!scroller.isFinished && scrollTargetPage >= 0) scrollTargetPage else currentPage
        return raw.coerceIn(0, max(0, nb.pages.size - 1))
    }

    fun hasPrevPage(): Boolean {
        val nb = notebook ?: return false
        if (isInfinite || nb.pages.size <= 1) return false
        val base = navBasePage()
        return if (nb.layoutMode == LayoutMode.HORIZONTAL_DOUBLE) base / 2 > 0 else base > 0
    }

    fun hasNextPage(): Boolean {
        val nb = notebook ?: return false
        if (isInfinite || nb.pages.size <= 1) return false
        val base = navBasePage()
        return if (nb.layoutMode == LayoutMode.HORIZONTAL_DOUBLE) {
            base / 2 < (nb.pages.size - 1) / 2
        } else {
            base < nb.pages.size - 1
        }
    }

    fun prevPage(animated: Boolean = true): Boolean {
        val nb = notebook ?: return false
        if (!hasPrevPage()) return false
        val base = navBasePage()
        val target = if (nb.layoutMode == LayoutMode.HORIZONTAL_DOUBLE) {
            ((base / 2) - 1).coerceAtLeast(0) * 2
        } else {
            (base - 1).coerceAtLeast(0)
        }
        scrollToPage(target, animated)
        return true
    }

    fun nextPage(animated: Boolean = true): Boolean {
        val nb = notebook ?: return false
        if (!hasNextPage()) return false
        val base = navBasePage()
        val target = if (nb.layoutMode == LayoutMode.HORIZONTAL_DOUBLE) {
            (((base / 2) + 1) * 2).coerceAtMost(nb.pages.size - 1)
        } else {
            (base + 1).coerceAtMost(nb.pages.size - 1)
        }
        scrollToPage(target, animated)
        return true
    }

    fun relayout() {
        val nb = notebook ?: return
        val n = nb.pages.size
        pageTop = FloatArray(n); pageLeft = FloatArray(n)
        if (n == 0) { docWidth = Page.A4_W; docHeight = Page.A4_H; return }

        if (isInfinite) {
            pageTop[0] = 0f; pageLeft[0] = 0f
            docWidth = nb.pages[0].width; docHeight = nb.pages[0].height
            return
        }

        maxSinglePageW = nb.pages.maxOf { it.width }
        val maxH = nb.pages.maxOf { it.height }

        when (nb.layoutMode) {
            LayoutMode.VERTICAL -> {
                docWidth = maxSinglePageW
                var y = 0f
                for (i in 0 until n) {
                    val p = nb.pages[i]
                    pageTop[i] = y
                    pageLeft[i] = (docWidth - p.width) / 2f
                    y += p.height + pageGap
                }
                docHeight = max(1f, y - pageGap)
            }
            LayoutMode.HORIZONTAL_SINGLE -> {
                docHeight = maxH
                var x = 0f
                for (i in 0 until n) {
                    val p = nb.pages[i]
                    pageLeft[i] = x
                    pageTop[i] = (docHeight - p.height) / 2f
                    x += p.width + pageGap
                }
                docWidth = max(1f, x - pageGap)
            }
            LayoutMode.HORIZONTAL_DOUBLE -> {
                docHeight = maxH
                val nSpreads = (n + 1) / 2
                spreadLeft = FloatArray(nSpreads)
                spreadWidth = FloatArray(nSpreads)
                var x = 0f
                var maxSw = 0f
                for (s in 0 until nSpreads) {
                    val i0 = s * 2
                    val i1 = i0 + 1
                    val p0 = nb.pages[i0]
                    spreadLeft[s] = x
                    pageLeft[i0] = x
                    pageTop[i0] = (docHeight - p0.height) / 2f
                    val sw = if (i1 < n) {
                        val p1 = nb.pages[i1]
                        pageLeft[i1] = x + p0.width + doubleGutter
                        pageTop[i1] = (docHeight - p1.height) / 2f
                        p0.width + doubleGutter + p1.width
                    } else {
                        p0.width
                    }
                    spreadWidth[s] = sw
                    if (sw > maxSw) maxSw = sw
                    x += sw + spreadGap
                }
                maxSpreadW = maxSw.coerceAtLeast(maxSinglePageW)
                docWidth = max(1f, x - spreadGap)
            }
        }
        val alive = nb.pages.toHashSet()
        nodes.keys.filter { it !in alive }.forEach { nodes.remove(it)?.clear() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val nb = notebook ?: return
        val anchorPage = currentPage
        val anchorX = docX(oldw / 2f)
        val anchorY = docY(oldh / 2f)
        val oldScale = scale
        val oldTop = offY
        val cropDoc = pendingCrop?.let { RectF(docX(it.sx),docY(it.sy),docX(it.ex),docY(it.ey)) }
        val wasFit = !laidOut || abs(zoomRatio() - 1f) < 0.001f
        computeFit()
        val nextTw = min(2400, (w * 1.6f).toInt()).coerceAtLeast(400)
        pdf?.let { p ->
            if (abs(p.targetWidth - nextTw) > 220) p.targetWidth = nextTw
        }
        if (wasFit) scale = fitScale
        if (!laidOut) {
            laidOut = true
            if (isInfinite) fitInfiniteContent()
            else scrollToPage(if (pendingScrollPage >= 0) pendingScrollPage else 0)
            pendingScrollPage = -1
        } else if (w > 0 && h > 0 && oldw > 0 && oldh > 0) {
            val target = scrollTargetPage
            scroller.forceFinished(true)
            scrollTargetPage = -1
            previousTouch = null
            if (!wasFit) {
                val lower = if (isInfinite) 0.16f else 0.35f
                scale = scale.coerceIn(fitScale * lower, fitScale * 12f)
            }
            if (!isInfinite && (target >= 0 || (wasFit && layoutMode != LayoutMode.VERTICAL && w != oldw))) {
                scrollToPage(if (target >= 0) target else anchorPage)
            } else {
                // Keep the writing point in view when moving the split divider.
                // At fit width, follow the top line instead of drifting down the
                // document as more of the page becomes visible.
                offX = w / 2f - anchorX * scale
                offY = if (wasFit && !isInfinite && w != oldw && pendingCrop == null) {
                    val top = 12f * density
                    top + (oldTop - top) * (scale / oldScale)
                } else h / 2f - anchorY * scale
                clampOffsets()
                updateCurrentPage(onlyIfChanged = true)
                invalidate()
                overlay?.invalidate()
                selection?.let { listener?.onSelectionChanged(selectionScreenRect(it)) }
            }
        } else if (w > 0 && h > 0 && !isInfinite) {
            scrollToPage(anchorPage)
        }
        if (cropDoc != null) pendingCrop?.let { crop ->
            crop.sx=offX+cropDoc.left*scale; crop.ex=offX+cropDoc.right*scale
            crop.sy=offY+cropDoc.top*scale; crop.ey=offY+cropDoc.bottom*scale
            listener?.onCropFrameChanged(cropBounds(crop))
        }
        listener?.onScaleChanged(zoomRatio())
    }

    private fun computeFit() {
        if (width == 0 || height == 0) return
        val pad = 14 * density
        if (isInfinite) {
            fitScale = (width / 680f).coerceIn(0.8f, 3.0f)
            return
        }
        val availW = (width - pad * 2).coerceAtLeast(40f)
        val availH = (height - pad * 2).coerceAtLeast(40f)
        val dw = docWidth.coerceAtLeast(1f)
        val dh = docHeight.coerceAtLeast(1f)
        val msw = maxSinglePageW.coerceAtLeast(1f)
        val mspw = maxSpreadW.coerceAtLeast(1f)
        fitScale = when (layoutMode) {
            LayoutMode.VERTICAL -> {
                var s = availW / dw
                if (width > height) s = min(s, (width * 0.78f).coerceAtLeast(40f) / dw)
                s
            }
            LayoutMode.HORIZONTAL_SINGLE -> {
                min(availW / msw, availH / dh)
            }
            LayoutMode.HORIZONTAL_DOUBLE -> {
                min(availW / mspw, availH / dh)
            }
        }.coerceAtLeast(0.1f)
    }

    private var spotlight: Pair<Int,RectF>?=null
    fun focusPage(id:String,rect:RectF?) {
        val pi=notebook?.pages?.indexOfFirst { it.id==id } ?: return
        if(pi<0) { android.widget.Toast.makeText(context,"来源页面已移除",android.widget.Toast.LENGTH_SHORT).show(); return }
        scrollToPage(pi)
        if(rect!=null && !rect.isEmpty && pi<pageLeft.size) {
            offX=width/2f-(pageLeft[pi]+rect.centerX())*scale
            offY=height/2f-(pageTop[pi]+rect.centerY())*scale
            clampOffsets()
            val mark=pi to rect
            spotlight=mark; overlay?.invalidate();invalidate()
            postDelayed({ if(spotlight===mark) {spotlight=null;overlay?.invalidate()} },2000)
        }
    }

    fun setMeta(pi:Int,old:PageItem,metadata:String) {
        val p=notebook?.pages?.getOrNull(pi) ?: return
        val idx=p.items.indexOf(old)
        if(idx<0 || readOnly || !p.canEdit(old)) return
        val updated=old.transformed(Matrix()).inherit(old)
        updated.meta=metadata
        commitReplacement(p,idx,updated)
        val selected = selection?.takeIf { it.page == pi && old in it.items }?.items ?: listOf(old)
        setSelection(Selection(pi, selected.map { if (it === old) updated else it }))
    }

    fun highlightLines(pi:Int,lines:List<RectF>,color:Int) {
        val p=notebook?.pages?.getOrNull(pi) ?: return
        if(lines.isEmpty() || !canInsert(p) || inputInProgress) return
        val before=ArrayList(p.items)
        for(b in lines) p.items.add(Stroke(StrokeKind.HIGHLIGHTER,color,b.height().coerceAtLeast(2f),
            floatArrayOf(b.left,b.centerY(),.6f,b.right,b.centerY(),.6f)))
        commitItems(p,before)
    }

    fun scrollToPage(i: Int, animated: Boolean = false) {
        val nb = notebook ?: return
        if (nb.pages.isEmpty()) return
        if (isInfinite) { fitInfiniteContent(); return }
        val idx = i.coerceIn(0, nb.pages.size - 1)
        val targetX: Float
        val targetY: Float
        when (nb.layoutMode) {
            LayoutMode.VERTICAL -> {
                targetX = if (docWidth * scale <= width) (width - docWidth * scale) / 2f else offX
                targetY = -pageTop[idx] * scale + 12 * density
            }
            LayoutMode.HORIZONTAL_SINGLE -> {
                val p = nb.pages[idx]
                targetX = (width - p.width * scale) / 2f - pageLeft[idx] * scale
                targetY = (height - p.height * scale) / 2f - pageTop[idx] * scale
            }
            LayoutMode.HORIZONTAL_DOUBLE -> {
                val s = idx / 2
                val sw = spreadWidth.getOrElse(s) { maxSpreadW }
                val sl = spreadLeft.getOrElse(s) { 0f }
                targetX = (width - sw * scale) / 2f - sl * scale
                targetY = (height - docHeight * scale) / 2f
            }
        }
        val clamped = clampTarget(targetX, targetY)
        val cx = clamped.first
        val cy = clamped.second
        if (animated && (abs(cx - offX) > 1f || abs(cy - offY) > 1f)) {
            scroller.forceFinished(true)
            scrollTargetPage = idx
            scroller.startScroll(
                offX.roundToInt(), offY.roundToInt(),
                (cx - offX).roundToInt(), (cy - offY).roundToInt(),
                260,
            )
            currentPage = idx
            if (tracksNotebookPage) nb.lastPage = idx
            listener?.onPageInfo(idx, nb.pages.size)
            postInvalidateOnAnimation()
        } else {
            scroller.forceFinished(true)
            scrollTargetPage = -1
            offX = cx; offY = cy
            clampOffsets()
            if (isPageVisible(idx)) {
                currentPage = idx
                if (tracksNotebookPage) nb.lastPage = idx
                listener?.onPageInfo(idx, nb.pages.size)
            } else {
                updateCurrentPage()
            }
            invalidate(); overlay?.invalidate()
            selection?.let { listener?.onSelectionChanged(selectionScreenRect(it)) }
        }
    }

    fun fitInfiniteContent() {
        val p = notebook?.pages?.firstOrNull() ?: return
        if (width == 0 || height == 0) return
        scroller.forceFinished(true)
        if (p.items.isEmpty()) {
            scale = fitScale
            offX = width / 2f - (p.width / 2f) * scale
            offY = height / 2f - (p.height / 2f) * scale
        } else {
            val b = RectF()
            for (it in p.items) if (b.isEmpty) b.set(it.bounds) else b.union(it.bounds)
            b.inset(-48f, -48f)
            val s = min((width * 0.9f) / max(120f, b.width()), (height * 0.88f) / max(120f, b.height()))
            scale = s.coerceIn(fitScale * 0.18f, fitScale * 12f)
            offX = width / 2f - b.centerX() * scale
            offY = height / 2f - b.centerY() * scale
        }
        updateCurrentPage()
        listener?.onScaleChanged(zoomRatio())
        invalidate(); overlay?.invalidate()
    }

    fun zoomToFit() {
        if (isInfinite) { fitInfiniteContent(); return }
        val p = currentPage
        computeFit()
        scale = fitScale
        scrollToPage(p)
        listener?.onScaleChanged(1f)
    }

    fun zoomRatio(): Float = if (fitScale > 0f) scale / fitScale else 1f

    // In-progress erasing edits the page for immediate feedback. Saves and
    // exports must not capture edits that can still be cancelled by a pinch.
    private fun committedCopy(page: Page): Page {
        val original = (action as? EraseAction)?.before?.get(page)
        return page.snapshotCopy(content = original ?: page.items)
    }

    fun snapshotPages(): List<Page> = notebook?.pages?.map(::committedCopy) ?: emptyList()

    fun snapshotPage(index: Int, region: RectF? = null): Page? {
        val page = notebook?.pages?.getOrNull(index) ?: return null
        if (region == null || action is EraseAction) return committedCopy(page)
        // Do not build a cold index on the UI thread just to take a snapshot.
        return page.snapshotCopy(content = page.candidates(region, build = false))
    }

    // The pointer selects the page. Keep the original grip when fitting to paper.
    internal data class Placement(val page: Int, val transform: Matrix, val screen: RectF)
    private fun dropPage(x: Float, y: Float, exact: Boolean): Int {
        if (readOnly || scale <= 0f || width == 0 || height == 0) return -1
        val pi = if (exact) pageAtDoc(docX(x), docY(y), strict = true) else currentPage
        val p = notebook?.pages?.getOrNull(pi) ?: return -1
        if (!p.canInsert() || pi !in pageLeft.indices || pi !in pageTop.indices) return -1
        return pi
    }

    internal fun acceptsDrop(x: Float, y: Float) = !inputInProgress &&
        x >= 0f && y >= 0f && x < width && y < height && dropPage(x,y,true) >= 0

    internal fun placement(bounds: RectF, x: Float, y: Float, exact: Boolean, grip: PointF? = null): Placement? {
        if (bounds.isEmpty) return null
        val pi = dropPage(x, y, exact)
        val p = notebook?.pages?.getOrNull(pi) ?: return null
        val factor = if (isInfinite) 1f else minOf(1f, p.width / bounds.width(), p.height / bounds.height())
        val w = bounds.width() * factor
        val h = bounds.height() * factor
        var left = docX(x) - pageLeft[pi] - w * (grip?.x ?: .5f)
        var top = docY(y) - pageTop[pi] - h * (grip?.y ?: .5f)
        if (!isInfinite) {
            left = left.coerceIn(0f, (p.width-w).coerceAtLeast(0f))
            top = top.coerceIn(0f, (p.height-h).coerceAtLeast(0f))
        }
        val transform = Matrix().apply {
            setScale(factor, factor)
            postTranslate(left - bounds.left * factor, top - bounds.top * factor)
        }
        val sx = offX + (pageLeft[pi] + left) * scale
        val sy = offY + (pageTop[pi] + top) * scale
        return Placement(pi, transform, RectF(sx,sy,sx+w*scale,sy+h*scale))
    }

    internal fun moveSelectionTo(target: InkCanvasView, selection: Selection, drop: PointF, grip: PointF? = null,
                                 activate: () -> Unit): Boolean {
        if (this === target || readOnly || inputInProgress || target.inputInProgress ||
            this.selection !== selection || selection.items.isEmpty()) return false
        val source = notebook?.pages?.getOrNull(selection.page) ?: return false
        val place = target.placement(selection.bounds, drop.x, drop.y, true, grip) ?: return false
        val receiver = target.notebook?.pages?.getOrNull(place.page) ?: return false
        val moving = selection.items.toHashSet()
        val ordered = ArrayList<PageItem>(moving.size)
        val remaining = ArrayList<PageItem>((source.items.size - moving.size).coerceAtLeast(0))
        for (item in source.items) if (item in moving) ordered.add(item) else remaining.add(item)
        if (ordered.size != moving.size || ordered.any { !source.canEdit(it) }) return false
        val ids = ordered.mapTo(hashSetOf()) { it.uid }
        if (receiver.items.any { it.uid in ids }) return false
        // Finish all fallible file operations before modifying either document.
        val placed = target.prepareCopies(ordered, dir, place.transform, move = true) ?: return false
        placed.forEach { it.layer = receiver.currentLayer }
        // Both live lists are replaced below. Their old instances become undo snapshots.
        val from = Change.Items(source, source.items, remaining)
        val to = Change.Items(receiver, receiver.items, receiver.items + placed)
        source.items = ArrayList(from.after)
        receiver.items = ArrayList(to.after)
        source.touchItems(from.before)
        receiver.touchItems(to.before)
        clearSelection()
        undo.pushMove(from, target.undo, to)
        contentChanged()
        target.contentChanged()
        target.tool = Tool.LASSO
        target.listener?.onToolChanged(Tool.LASSO)
        activate()
        target.setSelection(Selection(place.page, placed))
        return true
    }

    fun insertTransferredItems(items: List<PageItem>, sourceDir: File?, drop: PointF? = null, onPrepared: () -> Unit): Boolean {
        if (items.isEmpty() || inputInProgress) return false
        val b = RectF()
        items.forEach { b.union(it.bounds) }
        val at = placement(b, drop?.x ?: width/2f, drop?.y ?: height/2f, drop != null) ?: return false
        val pi = at.page
        val p = notebook?.pages?.getOrNull(pi) ?: return false
        val m = at.transform
        val copies = prepareCopies(items, sourceDir, m) ?: return false
        onPrepared()
        val before = ArrayList(p.items)
        p.items.addAll(copies)
        commitItems(p, before)
        tool = Tool.LASSO; listener?.onToolChanged(Tool.LASSO)
        setSelection(Selection(pi, copies))
        return true
    }

    fun erasePageSegment(
        pageIndex: Int, ax: Float, ay: Float, bx: Float, by: Float, r: Float,
        beforeMap: LinkedHashMap<Page, List<PageItem>>,
    ): Boolean {
        val page = notebook?.pages?.getOrNull(pageIndex) ?: return false
        if (readOnly) return false
        val segBounds = RectF(min(ax, bx) - r, min(ay, by) - r, max(ax, bx) + r, max(ay, by) + r)
        var changed = false
        val blocks = (action as? EraseAction)?.takeIf { it.before === beforeMap }?.index(page)
        var i = 0
        for (b in 0 until (blocks?.size ?: 1)) {
            val block = blocks?.get(b)
            if (block != null && !RectF.intersects(block.bounds, segBounds)) {
                i += block.size
                continue
            }
            val start = i
            val count = block?.size ?: page.items.size
            for (index in 0 until count) {
                val item = page.items[i]
                if ((item !is Stroke && item !is TapeItem) ||
                    !RectF.intersects(item.bounds, segBounds) || !page.canEdit(item)) {
                    i++
                    continue
                }
                val pieces = when {
                    item is TapeItem -> if (Geo.segToSegDist(ax, ay, bx, by, item.x1, item.y1, item.x2, item.y2) <
                        r + item.thickness * 0.5f) emptyList() else null
                    item is Stroke && eraserPartial -> splitStroke(item, ax, ay, bx, by, r)
                    item is Stroke && strokeHit(item, ax, ay, bx, by, r) -> emptyList()
                    else -> null
                }
                if (pieces == null) { i++; continue }
                if (page !in beforeMap) beforeMap[page] = ArrayList(page.items)
                if (pieces.isEmpty()) page.items.removeAt(i)
                else {
                    page.items[i++] = pieces.first()
                    for (j in 1 until pieces.size) page.items.add(i++, pieces[j])
                }
                changed = true
            }
            if (block != null) block.size = i - start
        }
        if (changed) { page.touch(); invalidate() }
        return changed
    }

    fun commitExternalErase(beforeMap: LinkedHashMap<Page, List<PageItem>>) {
        val edits = beforeMap.mapNotNull { (page, before) ->
            if (before == page.items) null else Change.Items(page, before, ArrayList(page.items))
        }
        if (edits.isEmpty()) return
        undo.push(edits.singleOrNull() ?: Change.Erase(edits))
        listener?.onContentChanged()
    }

    // ================================================================ change application

    private fun applyChange(c: Change, isUndo: Boolean) {
        val nb = notebook ?: return
        clearSelection()
        when (c) {
            is Change.AddStroke -> {
                val page = c.page
                if (isUndo) page.items.removeAt(c.index) else page.items.add(c.index, c.stroke)
                touchStroke(page, c.index)
                val idx = nb.pages.indexOf(page)
                if (!isInfinite && idx >= 0 && !isPageVisible(idx)) scrollToPage(idx)
            }
            is Change.Replace -> {
                c.page.replaceAt(c.positions, if (isUndo) c.before else c.after)
                val idx = nb.pages.indexOf(c.page)
                if (!isInfinite && idx >= 0 && !isPageVisible(idx)) scrollToPage(idx)
            }
            is Change.Items -> {
                val before = c.page.items
                c.page.items = ArrayList(if (isUndo) c.before else c.after)
                c.page.touchItems(before)
                val idx = nb.pages.indexOf(c.page)
                if (!isInfinite && idx >= 0 && !isPageVisible(idx)) scrollToPage(idx)
            }
            is Change.Erase -> {
                for (edit in c.edits) {
                    edit.page.items = ArrayList(if (isUndo) edit.before else edit.after)
                    edit.page.touch()
                }
                val first = nb.pages.indexOf(c.edits.first().page)
                if (first >= 0 && c.edits.none { edit ->
                        val index = nb.pages.indexOf(edit.page)
                        index >= 0 && isPageVisible(index)
                    }) scrollToPage(first)
            }
            is Change.Pages -> {
                nb.pages.clear(); nb.pages.addAll(if (isUndo) c.before else c.after)
                relayout(); computeFit()
                val focus = c.focusIndex.coerceIn(0, max(0, nb.pages.size - 1))
                if (!isInfinite && layoutMode != LayoutMode.VERTICAL) {
                    scrollToPage(focus)
                } else {
                    clampOffsets(); updateCurrentPage()
                }
            }
            is Change.Props -> {
                c.pages.forEachIndexed { i, p ->
                    p.template = if (isUndo) c.beforeTpl[i] else c.afterTpl[i]
                    p.bgColor = if (isUndo) c.beforeBg[i] else c.afterBg[i]
                    p.touch()
                }
            }
            is Change.Margins -> {
                val anchor = currentPage
                val target = if (isUndo) c.before else c.after
                c.pages.forEachIndexed { i, p ->
                    val st = target[i]
                    p.width = st.width; p.height = st.height
                    p.marginLeft = st.ml; p.marginTop = st.mt
                    p.marginRight = st.mr; p.marginBottom = st.mb
                    p.template = st.template; p.bgColor = st.bg
                    p.items = ArrayList(st.items)
                    p.touch()
                }
                relayout(); computeFit(); scale = fitScale
                scrollToPage(anchor.coerceIn(0, max(0, nb.pages.size - 1)))
                listener?.onScaleChanged(1f)
            }
        }
        contentChanged()
    }

    private fun contentChanged() {
        invalidate(); overlay?.invalidate()
        listener?.onContentChanged()
    }

    private fun extendTouchStroke(page: Page, a: InkAction): Change.AddStroke? {
        val tail = a.bridge ?: return null
        if (!tail.confirmed || !tail.current(page)) return null
        val old = tail.change.stroke
        val points = old.points.copyOf(old.points.size + a.n * 3)
        a.pts.copyInto(points, old.points.size, 0, a.n * 3)
        val stroke = Stroke(a.kind, a.color, a.width, points).inherit(old)
        val next = Change.AddStroke(page, stroke, tail.change.index)
        if (!undo.replaceLastStroke(tail.change, next)) return null
        page.items[next.index] = stroke
        return next
    }

    private fun commitStroke(page: Page, a: InkAction, up: MotionEvent? = null) {
        page.refreshLayers()
        action = null
        actionPointer = -1
        val change = extendTouchStroke(page, a) ?: run {
            val stroke = Stroke(a.kind, a.color, a.width, a.pts.copyOf(a.n * 3))
            stroke.layer = page.currentLayer
            stroke.meta = a.tip.metadata
            val added = Change.AddStroke(page, stroke, page.items.size)
            page.items.add(stroke)
            undo.push(added)
            added
        }
        touchStroke(page, change.index)
        previousTouch = if (a.repairTouch && a.n >= 2 && up != null && up.actionMasked == MotionEvent.ACTION_UP &&
            up.eventTime - a.lastSampleTime in 0L..48L) {
            TouchStrokeTail(change, up.eventTime, up.deviceId, scale)
        } else null
        contentChanged()
    }

    // Only appended ink can reuse the recorded page. All other edits still
    // invalidate it through Page.touch(), including changes to layer visibility.
    private fun touchStroke(page: Page, index: Int) {
        val entry = nodes[page]
        val oldVersion = page.version
        page.touchStroke(index)
        if (entry != null && entry.version == oldVersion && index >= entry.recorded && entry.excl == 0) {
            entry.version = page.version
        }
    }

    private fun commitReplacement(page: Page, at: Int, item: PageItem) {
        commitReplacement(Change.Replace(page,intArrayOf(at),listOf(page.items[at]),listOf(item)))
    }

    private fun commitReplacement(change: Change.Replace) {
        change.page.replaceAt(change.positions,change.after)
        undo.push(change)
        contentChanged()
    }

    private fun commitItems(page: Page, before: List<PageItem>, preserveLayers: Boolean = false) {
        page.refreshLayers()
        if(!preserveLayers && page.layerState.isNotEmpty()) {
            val ids=before.mapTo(hashSetOf()) { it.uid }
            for(item in page.items) if(item.uid !in ids) item.layer=page.currentLayer
        }
        undo.push(Change.Items(page, before, ArrayList(page.items)))
        page.touchItems(before)
        contentChanged()
    }

    // Replace one protected attachment layer as an ordinary reversible page edit.
    internal fun replaceHiddenLayer(page: Page, layer: String, items: List<PageItem>): Boolean {
        if (readOnly || inputInProgress || notebook?.pages?.contains(page)!=true) return false
        val state = org.json.JSONObject(page.layerState)
        val layers = state.getJSONObject("layers")
        layers.put(layer,org.json.JSONObject().put("name","题目解析").put("hidden",true).put("locked",true))
        page.layerState=state.toString()
        val before=page.items
        page.items=ArrayList(before.filterNot { it.layer==layer })
        for (item in items) page.items.add(item.transformed(Matrix()).apply { this.layer=layer })
        commitItems(page,before,preserveLayers=true)
        return true
    }

    fun undoAction() { finishOrCancelAction(); undo.undo() }
    fun redoAction() { finishOrCancelAction(); undo.redo() }

    private fun finishOrCancelAction() {
        previousTouch = null
        if (action != null) cancelAction()
    }

    // ---- pages & margins
    fun addPageAfter(index: Int, template: Template? = null): Int {
        val nb = notebook ?: return 0
        if (isInfinite) return 0
        finishOrCancelAction()
        clearSelection()
        val before = ArrayList(nb.pages)
        val ref = nb.pages.getOrNull(index) ?: nb.pages.lastOrNull()
        val np = if (ref != null) {
            Page(
                template = template ?: (if (ref.pdfIndex >= 0) Template.LINED else ref.template),
                width = ref.contentWidth, height = ref.contentHeight, bgColor = ref.bgColor,
            )
        } else Page()
        val at = (index + 1).coerceIn(0, nb.pages.size)
        nb.pages.add(at, np)
        undo.push(Change.Pages(before, ArrayList(nb.pages), at))
        relayout(); computeFit(); scrollToPage(at); contentChanged()
        return at
    }

    fun duplicatePage(index: Int) {
        val nb = notebook ?: return
        if (isInfinite) return
        val src = nb.pages.getOrNull(index) ?: return
        finishOrCancelAction()
        clearSelection()
        val before = ArrayList(nb.pages)
        val np = src.snapshotCopy(pageId = newId())
        np.items = ArrayList(src.items.map { it.transformed(Matrix()).inherit(it, copy = true).also { c -> c.uid = newId() } })
        remapQuestionMembers(src.items, np.items)
        nb.pages.add(index + 1, np)
        undo.push(Change.Pages(before, ArrayList(nb.pages), index + 1))
        relayout(); computeFit(); scrollToPage(index + 1); contentChanged()
    }

    fun deletePage(index: Int) {
        val nb = notebook ?: return
        if (isInfinite || index !in nb.pages.indices) return
        finishOrCancelAction()
        clearSelection()
        val before = ArrayList(nb.pages)
        nb.pages.removeAt(index)
        if (nb.pages.isEmpty()) nb.pages.add(before[index].blankCopy())
        undo.push(Change.Pages(before, ArrayList(nb.pages), index))
        relayout(); computeFit(); clampOffsets(); updateCurrentPage(); contentChanged()
    }

    fun movePage(from: Int, to: Int) {
        val nb = notebook ?: return
        if (isInfinite || from !in nb.pages.indices || to !in nb.pages.indices || from == to) return
        finishOrCancelAction()
        clearSelection()
        val before = ArrayList(nb.pages)
        val p = nb.pages.removeAt(from)
        nb.pages.add(to, p)
        undo.push(Change.Pages(before, ArrayList(nb.pages), to))
        relayout(); clampOffsets(); updateCurrentPage(); contentChanged()
    }

    fun setPageStyle(indices: List<Int>, template: Template?, bg: Int?) {
        val nb = notebook ?: return
        val pages = indices.mapNotNull { nb.pages.getOrNull(it) }
        if (pages.isEmpty()) return
        val bt = pages.map { it.template }; val bb = pages.map { it.bgColor }
        pages.forEach { p -> template?.let { p.template = it }; bg?.let { p.bgColor = it }; p.touch() }
        undo.push(Change.Props(pages, bt, pages.map { it.template }, bb, pages.map { it.bgColor }))
        contentChanged()
    }

    fun setPageMargins(
        indices: List<Int>,
        leftFrac: Float, rightFrac: Float, topFrac: Float, bottomFrac: Float,
        template: Template? = null, bgColor: Int? = null,
    ) {
        val nb = notebook ?: return
        if (isInfinite) return
        val pages = indices.mapNotNull { nb.pages.getOrNull(it) }
        if (pages.isEmpty()) return
        finishOrCancelAction()
        clearSelection()
        val before = pages.map {
            PageGeometryState(it.width, it.height, it.marginLeft, it.marginTop, it.marginRight, it.marginBottom, it.template, it.bgColor, ArrayList(it.items))
        }
        val after = ArrayList<PageGeometryState>(pages.size)
        for (p in pages) {
            val origW = p.contentWidth; val origH = p.contentHeight
            val newL = origW * leftFrac.coerceIn(0f, 1.5f)
            val newR = origW * rightFrac.coerceIn(0f, 1.5f)
            val newT = origH * topFrac.coerceIn(0f, 1.5f)
            val newB = origH * bottomFrac.coerceIn(0f, 1.5f)
            val dx = newL - p.marginLeft; val dy = newT - p.marginTop
            if (abs(dx) > 0.01f || abs(dy) > 0.01f) {
                val m = Matrix().apply { setTranslate(dx, dy) }
                p.items = ArrayList(p.items.map {
                    val mapped = it.transformed(m)
                    if (mapped is TextItem) PageRenderer.layoutText(mapped)
                    mapped
                })
            }
            p.marginLeft = newL; p.marginRight = newR; p.marginTop = newT; p.marginBottom = newB
            p.width = origW + newL + newR; p.height = origH + newT + newB
            template?.let { p.template = it }; bgColor?.let { p.bgColor = it }
            p.touch()
            after.add(PageGeometryState(p.width, p.height, p.marginLeft, p.marginTop, p.marginRight, p.marginBottom, p.template, p.bgColor, ArrayList(p.items)))
        }
        undo.push(Change.Margins(pages, before, after))
        val anchor = currentPage
        relayout(); computeFit(); scale = fitScale; scrollToPage(anchor)
        listener?.onScaleChanged(1f); contentChanged()
    }

    fun toggleBookmark(index: Int, label: String? = null): Boolean {
        val p = notebook?.pages?.getOrNull(index) ?: return false
        if (label != null) { p.bookmarked = true; p.bookmarkLabel = label }
        else { p.bookmarked = !p.bookmarked; if (!p.bookmarked) p.bookmarkLabel = "" }
        listener?.onContentChanged()
        return p.bookmarked
    }

    fun setAllTapesRevealed(revealed: Boolean) {
        if (readOnly || inputInProgress) return
        val p = notebook?.pages?.getOrNull(currentPage) ?: return
        var any = false
        val before = ArrayList(p.items)
        for (i in p.items.indices) {
            val it = p.items[i]
            if (p.canEdit(it) && it is TapeItem && it.revealed != revealed) {
                p.items[i] = it.withRevealed(revealed); any = true
            }
        }
        if (any) commitItems(p, before)
    }

    fun clearPage(index: Int) {
        val p = notebook?.pages?.getOrNull(index) ?: return
        if (readOnly || p.items.none { p.canEdit(it) }) return
        finishOrCancelAction()
        if (selection?.page == index) clearSelection()
        val before = ArrayList(p.items)
        p.items = ArrayList(p.items.filterNot { p.canEdit(it) })
        commitItems(p, before)
    }

    // ---- text / image
    private var nextLayerNotice = 0L

    private fun canInsert(page: Page): Boolean {
        if (readOnly) return false
        if (page.canInsert()) return true
        val now = SystemClock.uptimeMillis()
        if (now >= nextLayerNotice) {
            android.widget.Toast.makeText(context, "请先切换到可编辑的图层", android.widget.Toast.LENGTH_SHORT).show()
            nextLayerNotice = now + 2500
        }
        return false
    }

    fun putText(pageIndex: Int, old: TextItem?, new: TextItem?): Boolean {
        val p = notebook?.pages?.getOrNull(pageIndex) ?: return false
        if (readOnly || inputInProgress) return false
        val idx = if (old != null) p.items.indexOf(old) else -1
        if (old == null) {
            if (new == null || !canInsert(p)) return false
        } else if (idx < 0 || !p.canEdit(old)) return false
        if (new != null) PageRenderer.layoutText(new)
        if (old != null && new != null) commitReplacement(p,idx,new.inherit(old))
        else {
            val before = ArrayList(p.items)
            if (old == null) p.items.add(requireNotNull(new)) else p.items.removeAt(idx)
            commitItems(p,before)
        }
        if (old != null && selection?.items?.contains(old) == true) {
            setSelection(new?.let { Selection(pageIndex, listOf(it)) })
        }
        return true
    }

    fun replaceItem(pi: Int, old: PageItem, replacement: PageItem): Boolean {
        val p = notebook?.pages?.getOrNull(pi) ?: return false
        val at = p.items.lastIndexOf(old)
        if (at < 0 || readOnly || inputInProgress || !p.canEdit(old)) return false
        commitReplacement(p,at,replacement.inherit(old))
        if (selection?.items?.contains(old) == true) setSelection(Selection(pi, listOf(replacement)))
        return true
    }

    fun pasteText(value: String, size: Float, color: Int) {
        val p = notebook?.pages?.getOrNull(currentPage) ?: return
        val w = if (isInfinite) 320f else (p.width * .7f).coerceAtMost(420f)
        val x = docX(width / 2f) - pageLeft[currentPage] - w / 2
        val y = docY(height / 2f) - pageTop[currentPage]
        val text = TextItem(value, if (isInfinite) x else x.coerceIn(0f,p.width-w),
            if (isInfinite) y else y.coerceIn(0f, p.height*.85f), w, size, color)
        if (!putText(currentPage, null, text)) return
        tool = Tool.LASSO
        listener?.onToolChanged(tool)
        setSelection(Selection(currentPage, listOf(text)))
    }

    fun insertImage(fileName: String, imgW: Int, imgH: Int, meta: String = "",
                    pi: Int = currentPage, select: Boolean = true): Boolean {
        if (imgW <= 0 || imgH <= 0 || scale <= 0f || inputInProgress) return false
        val p = notebook?.pages?.getOrNull(pi) ?: return false
        if (!canInsert(p)) return false
        val visible = isPageVisible(pi)
        val view = if (visible && width > 0 && height > 0) {
            val x = pageLeft[pi]; val y = pageTop[pi]
            RectF(docX(0f)-x, docY(0f)-y, docX(width.toFloat())-x, docY(height.toFloat())-y)
                .apply { if (!isInfinite) intersect(0f, 0f, p.width, p.height) }
        } else null
        var maxW = if (isInfinite) 340f else p.width * 0.6f
        var maxH = if (isInfinite) 280f else p.height * 0.45f
        if (view != null && select) {
            maxW = min(maxW, view.width() * .8f)
            maxH = min(maxH, view.height() * .8f)
        }
        val s = min(maxW / imgW, maxH / imgH)
        val w = imgW * s; val h = imgH * s
        var cx = view?.centerX() ?: p.width / 2
        var cy = view?.centerY() ?: p.height / 2
        if (!isInfinite) {
            cx = cx.coerceIn(w / 2, p.width - w / 2)
            cy = cy.coerceIn(h / 2, p.height - h / 2)
        }
        val item = ImageItem(fileName, RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2))
        item.meta = meta
        val before = ArrayList(p.items)
        p.items.add(item)
        commitItems(p, before)
        if (select && (visible || pi == currentPage)) {
            tool = Tool.LASSO
            listener?.onToolChanged(Tool.LASSO)
            setSelection(Selection(pi, listOf(item)))
        }
        return true
    }

    // ---- selection
    private fun setSelection(s: Selection?) {
        if (landing != null && landing !== s) {
            landing = null
            excluded = null
            excludedPage = null
            invalidate()
        }
        if (s == null) {
            if (action is SelDragAction) cancelAction()
            if (excluded != null || excludedPage != null) {
                excluded = null; excludedPage = null
                invalidate()
            }
        }
        selection = s
        overlay?.invalidate()
        listener?.onSelectionChanged(s?.let { selectionScreenRect(it) })
    }

    fun clearSelection() { if (selection != null) setSelection(null) }

    // Commit on release, but let the shared preview paint the item until it settles.
    internal fun setLanding(s: Selection, active: Boolean) {
        if (selection !== s || (!active && landing !== s)) return
        landing = if (active) s else null
        excluded = if (active) s.items.toHashSet() else null
        excludedPage = if (active) notebook?.pages?.getOrNull(s.page) else null
        listener?.onSelectionChanged(if (active) null else selectionScreenRect(s))
        invalidate()
        overlay?.invalidate()
    }

    fun selectionScreenRect(s: Selection): RectF {
        val r = RectF(s.bounds)
        r.offset(pageLeft.getOrElse(s.page) { 0f }, pageTop.getOrElse(s.page) { 0f })
        return RectF(r.left * scale + offX, r.top * scale + offY, r.right * scale + offX, r.bottom * scale + offY)
    }

    fun deleteSelection() {
        val s = selection ?: return
        val p = notebook?.pages?.getOrNull(s.page) ?: return
        if (readOnly || inputInProgress || s.items.any { !p.canEdit(it) }) return
        val before = ArrayList(p.items)
        val set = s.items.toHashSet()
        p.items.removeAll { it in set }
        setSelection(null)
        commitItems(p, before)
    }

    fun copySelection() {
        val s = selection ?: return
        clipboard = s.items.toList(); clipboardDir = dir
    }

    fun cutSelection() { copySelection(); deleteSelection() }

    fun duplicateSelection() {
        val s = selection ?: return
        val p = notebook?.pages?.getOrNull(s.page) ?: return
        if (readOnly || inputInProgress || s.items.any { !p.canEdit(it) }) return
        if (!canInsert(p)) return
        val m = Matrix().apply { setTranslate(16f, 16f) }
        val copies = s.items.map {
            val mapped = it.transformed(m).also { copy -> copy.uid = newId() }
            if (mapped is TextItem) PageRenderer.layoutText(mapped)
            mapped
        }
        remapQuestionMembers(s.items, copies)
        val before = ArrayList(p.items)
        p.items.addAll(copies)
        commitItems(p, before)
        setSelection(Selection(s.page, copies))
    }

    // Keep both the selection order and page z-order. Repeated indexOf calls
    // make dragging a large lasso quadratic in the number of selected strokes.
    private inline fun replaceSelection(page: Page, s: Selection, edit: (PageItem) -> PageItem) {
        if (s.items.isEmpty()) return
        // All selections are collected in painter order. Start with the top
        // item so a newly inserted clipping only takes one comparison.
        val positions = IntArray(s.items.size)
        var at = page.items.lastIndex
        for (i in s.items.indices.reversed()) {
            while (at >= 0 && page.items[at] !== s.items[i]) at--
            if (at < 0) return // A stale selection must not overwrite another item.
            positions[i] = at--
        }
        val updated = s.items.map(edit)
        commitReplacement(Change.Replace(page,positions,s.items,updated))
        setSelection(Selection(s.page, updated))
    }

    fun recolorSelection(color: Int) {
        val s = selection ?: return
        val p = notebook?.pages?.getOrNull(s.page) ?: return
        if (readOnly || inputInProgress || s.items.any { !p.canEdit(it) }) return
        replaceSelection(p, s) {
            when (it) {
                is Stroke -> if (it.kind == StrokeKind.HIGHLIGHTER) it.withColor((color and 0xFFFFFF) or (it.color and 0xFF000000.toInt())) else it.withColor(color)
                is TextItem -> it.with(color = color).also { PageRenderer.layoutText(it) }
                is TapeItem -> it.withColor(color)
                else -> it
            }
        }
    }

    fun paste(pageIndex: Int, x: Float, y: Float): Boolean {
        val p = notebook?.pages?.getOrNull(pageIndex) ?: return false
        if (clipboard.isEmpty() || inputInProgress || !canInsert(p)) return false
        val b = RectF(); clipboard.forEach { if (b.isEmpty) b.set(it.bounds) else b.union(it.bounds) }
        val m = Matrix().apply { setTranslate(x - b.centerX(), y - b.centerY()) }
        val items = prepareCopies(clipboard, clipboardDir, m) ?: return false
        val before = ArrayList(p.items)
        p.items.addAll(items)
        commitItems(p, before)
        tool = Tool.LASSO; listener?.onToolChanged(Tool.LASSO)
        setSelection(Selection(pageIndex, items))
        return true
    }

    // A duplicate question must refer to its own strokes, even on the same page.
    private fun remapQuestionMembers(originals: List<PageItem>, copies: List<PageItem>) {
        if (copies.none { it.meta.contains("members") }) return
        val ids = originals.indices.associate { originals[it].uid to copies[it].uid }
        for (item in copies) {
            if (!item.meta.contains("members")) continue
            val meta = runCatching { org.json.JSONObject(item.meta) }.getOrNull() ?: continue
            for (key in listOf("wrongQuestion", "reviewCard")) {
                val record = meta.optJSONObject(key) ?: continue
                val members = record.optJSONArray("members") ?: continue
                val next = org.json.JSONArray()
                for (i in 0 until members.length()) ids[members.optString(i)]?.let { next.put(it) }
                record.put("members", next)
            }
            item.meta = meta.toString()
        }
    }

    private fun sameImage(a: File, b: File): Boolean {
        if (Files.isSameFile(a.toPath(), b.toPath())) return true
        if (a.length() != b.length()) return false
        a.inputStream().buffered().use { left ->
            b.inputStream().buffered().use { right ->
                val x = ByteArray(16384)
                val y = ByteArray(x.size)
                while (true) {
                    val n = left.read(x)
                    if (n != right.read(y)) return false
                    if (n < 0) return true
                    if (!x.contentEquals(y)) return false
                }
            }
        }
    }

    private fun prepareCopies(items: List<PageItem>, sourceDir: File?, transform: Matrix, move: Boolean = false): List<PageItem>? {
        val destination = dir ?: return null
        val created = ArrayList<File>()
        val names = HashMap<String, String>()
        return try {
            items.map { item ->
                when (val mapped = item.transformed(transform).also { if (!move) it.uid = newId() }) {
                    is ImageItem -> {
                        val source = sourceDir?.let { File(it, mapped.fileName) }
                        if (source == null || !source.isFile) throw IOException("图片文件不存在")
                        if (sourceDir == destination) mapped else {
                            val name = names.getOrPut(mapped.fileName) {
                                // Reuse the same immutable image on a return trip. Keep the
                                // old file available for undo and other references.
                                val preferred = File(destination, source.name)
                                val portable = move && portableImage.matches(source.name)
                                if (portable && preferred.isFile && sameImage(source, preferred)) return@getOrPut source.name
                                // Immutable attachments can share file data with the
                                // old path retained by undo and version history.
                                if (portable && !preferred.exists()) {
                                    try {
                                        Files.createLink(preferred.toPath(), source.toPath())
                                        created.add(preferred)
                                        return@getOrPut preferred.name
                                    } catch (_: IOException) {
                                        // File systems without links use the copy path.
                                    } catch (_: UnsupportedOperationException) {}
                                }
                                val file = if (portable && preferred.createNewFile()) preferred
                                    else File.createTempFile("img_", ".png", destination)
                                created.add(file)
                                source.inputStream().use { input -> file.outputStream().use { input.copyTo(it) } }
                                file.name
                            }
                            ImageCache.reusePreview(source, File(destination,name))
                            ImageItem(name, mapped.rect).inherit(mapped)
                        }
                    }
                    is TextItem -> mapped.also { PageRenderer.layoutText(it) }
                    else -> mapped
                }
            }.also { if (!move) remapQuestionMembers(items, it) }
        } catch (error: Exception) {
            created.forEach { it.delete() }
            android.util.Log.w("InkNote", "无法复制选区图片", error)
            null
        }
    }

    // ================================================================ geometry helpers

    private fun docX(sx: Float) = (sx - offX) / scale
    private fun docY(sy: Float) = (sy - offY) / scale

    private fun pageAtDoc(dx: Float, dy: Float, strict: Boolean = false): Int {
        val nb = notebook ?: return -1
        val n = nb.pages.size
        if (n == 0) return -1
        if (isInfinite) return 0

        if (nb.layoutMode == LayoutMode.VERTICAL) {
            var lo = 0; var hi = n - 1
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (pageTop[mid] <= dy) lo = mid else hi = mid - 1
            }
            val p = nb.pages[lo]
            if (strict && (dx < pageLeft[lo] || dx > pageLeft[lo] + p.width || dy < pageTop[lo] || dy > pageTop[lo] + p.height)) return -1
            if (dy > pageTop[lo] + p.height && lo + 1 < n) {
                if (pageTop[lo + 1] - dy < dy - (pageTop[lo] + p.height)) return lo + 1
            }
            return lo
        } else {
            // Horizontal single or double
            var lo = 0; var hi = n - 1
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (pageLeft[mid] <= dx) lo = mid else hi = mid - 1
            }
            val p = nb.pages[lo]
            if (strict) {
                if (dx < pageLeft[lo] || dx > pageLeft[lo] + p.width || dy < pageTop[lo] || dy > pageTop[lo] + p.height) {
                    // also check next page if in tight gutter
                    if (lo + 1 < n) {
                        val p1 = nb.pages[lo + 1]
                        if (dx >= pageLeft[lo + 1] && dx <= pageLeft[lo + 1] + p1.width && dy >= pageTop[lo + 1] && dy <= pageTop[lo + 1] + p1.height) return lo + 1
                    }
                    return -1
                }
            }
            if (dx > pageLeft[lo] + p.width && lo + 1 < n) {
                if (pageLeft[lo + 1] - dx < dx - (pageLeft[lo] + p.width)) return lo + 1
            }
            return lo
        }
    }

    internal fun isPageVisible(i: Int): Boolean {
        val nb = notebook ?: return false
        if (i !in nb.pages.indices || i !in pageLeft.indices || i !in pageTop.indices) return false
        if (isInfinite) return true
        val l = pageLeft[i] * scale + offX
        val r = (pageLeft[i] + nb.pages[i].width) * scale + offX
        val t = pageTop[i] * scale + offY
        val b = (pageTop[i] + nb.pages[i].height) * scale + offY
        return r > 0 && l < width && b > 0 && t < height
    }

    private fun updateCurrentPage(onlyIfChanged: Boolean = false) {
        val nb = notebook ?: return
        if (nb.pages.isEmpty() || height == 0) return
        val idx = when {
            isInfinite -> 0
            nb.layoutMode == LayoutMode.VERTICAL -> {
                val topPad = 12 * density
                val refH = nb.pages.getOrElse(currentPage) { nb.pages[0] }.height * scale
                val probeY = min(height * 0.5f, (topPad + refH * 0.55f).coerceAtLeast(topPad + 24 * density))
                pageAtDoc(docX(width / 2f), docY(probeY)).coerceIn(0, nb.pages.size - 1)
            }
            else -> pageAtDoc(docX(width / 2f), docY(height / 2f)).coerceIn(0, nb.pages.size - 1)
        }
        if (onlyIfChanged && currentPage == idx) return
        currentPage = idx
        if (tracksNotebookPage) nb.lastPage = idx
        listener?.onPageInfo(idx, nb.pages.size)
    }

    private fun horizontalOffXBounds(): Pair<Float, Float> {
        val nb = notebook
        val cw = docWidth * scale
        val sidePad = width * 0.25f
        if (nb == null || nb.pages.isEmpty()) return 0f to 0f
        if (nb.layoutMode == LayoutMode.HORIZONTAL_SINGLE) {
            val n = nb.pages.size
            if (n <= 1) {
                return if (cw <= width) {
                    val c = (width - cw) / 2f; c to c
                } else {
                    (width - cw - sidePad) to sidePad
                }
            }
            val center0 = (width - nb.pages[0].width * scale) / 2f - pageLeft[0] * scale
            val centerLast = (width - nb.pages[n - 1].width * scale) / 2f - pageLeft[n - 1] * scale
            val maxX = max(sidePad, center0)
            val minX = min(width - cw - sidePad, centerLast)
            return minX to maxX
        } else {
            val nSpreads = spreadWidth.size
            if (nSpreads <= 1) {
                return if (cw <= width) {
                    val c = (width - cw) / 2f; c to c
                } else {
                    (width - cw - sidePad) to sidePad
                }
            }
            val center0 = (width - spreadWidth[0] * scale) / 2f - spreadLeft[0] * scale
            val centerLast = (width - spreadWidth[nSpreads - 1] * scale) / 2f - spreadLeft[nSpreads - 1] * scale
            val maxX = max(sidePad, center0)
            val minX = min(width - cw - sidePad, centerLast)
            return minX to maxX
        }
    }

    private fun clampTarget(tx: Float, ty: Float): Pair<Float, Float> {
        if (isInfinite) return tx to ty
        val cw = docWidth * scale
        val ch = docHeight * scale
        return when (layoutMode) {
            LayoutMode.VERTICAL -> {
                val x = if (cw <= width) (width - cw) / 2f else tx.coerceIn(width - cw - 12 * density, 12 * density)
                val topPad = 12 * density
                val minY = min(topPad, height - ch - height * 0.35f)
                val y = ty.coerceIn(minY, topPad)
                x to y
            }
            LayoutMode.HORIZONTAL_SINGLE, LayoutMode.HORIZONTAL_DOUBLE -> {
                val (minX, maxX) = horizontalOffXBounds()
                val x = tx.coerceIn(min(minX, maxX), max(minX, maxX))
                val y = if (ch <= height) (height - ch) / 2f else ty.coerceIn(height - ch - 16 * density, 16 * density)
                x to y
            }
        }
    }

    private fun clampOffsets() {
        if (isInfinite) return // Infinite canvas never clamps panning!
        val (nx, ny) = clampTarget(offX, offY)
        offX = nx; offY = ny
    }

    // ================================================================ drawing

    override fun onDraw(canvas: Canvas) {
        val nb = notebook ?: return
        if (pageTop.size != nb.pages.size) relayout()

        if (isInfinite) {
            val p = gapPreview ?: nb.pages.firstOrNull() ?: return
            visibleRegion.set(docX(0f) - 24f, docY(0f) - 24f, docX(width.toFloat()) + 24f, docY(height.toFloat()) + 24f)
            canvas.save()
            canvas.translate(offX, offY)
            canvas.scale(scale, scale)
            if (canvas.isHardwareAccelerated && gapPreview == null) {
                PageRenderer.drawInfiniteBackground(canvas, p, visibleRegion, paper(p))
                drawRecordedPage(canvas, p, null, visibleRegion)
            } else {
                PageRenderer.drawInfiniteRegion(canvas, p, visibleRegion, dir, if (p === excludedPage) excluded else null,
                    paper = paper(p), onImageReady = imageReadyCallback, minInkWidth = minInkWidth,
                    useIndex = action !is EraseAction && gapPreview == null)
            }
            canvas.restore()
            return
        }

        val hw = canvas.isHardwareAccelerated
        var firstVis = -1; var lastVis = -1
        val extend = if (layoutMode == LayoutMode.VERTICAL && gapPreview != null)
            (gapPreview!!.height - nb.pages[gapPage].height) * scale else 0f
        val vertical = layoutMode == LayoutMode.VERTICAL
        // Layout offsets are monotonic along the scrolling axis.
        val start = if (extend != 0f) 0 else pageAtDoc(docX(0f), docY(0f)).coerceAtLeast(0)
        for (i in start until nb.pages.size) {
            val p = nb.pages[i]
            val left = pageLeft[i] * scale + offX
            val right = (pageLeft[i] + p.width) * scale + offX
            val top = pageTop[i] * scale + offY + if (i > gapPage) extend else 0f
            val bot = top + p.height * scale + if (i == gapPage) extend else 0f
            if ((vertical && top > height) || (!vertical && left > width)) break
            if (right < 0 || left > width || bot < 0 || top > height) continue
            if (firstVis < 0) firstVis = i
            lastVis = i
            canvas.save()
            canvas.translate(left, top)
            canvas.drawRect(-1f, 1.5f * density, p.width * scale + 1f, p.height * scale + 2.5f * density, shadowPaint)
            canvas.scale(scale, scale)
            val preview = if (p.pdfIndex >= 0) pdf?.preview(p.pdfIndex, nodes[p]?.pdfPreview, imageReadyCallback) else null
            val pdfBmp = preview?.bitmap
            if (gapPreview != null && i == gapPage) {
                val safe = pdfBmp?.takeIf { hw || it.config != Bitmap.Config.HARDWARE }
                PageRenderer.drawPage(canvas, gapPreview!!, safe, dir,
                    paper = paper(p), onImageReady = imageReadyCallback, minInkWidth = minInkWidth)
            } else if (hw) drawRecordedPage(canvas, p, preview)
            else {
                val safeBmp = if (pdfBmp != null && pdfBmp.config == Bitmap.Config.HARDWARE) null else pdfBmp
                PageRenderer.drawPage(canvas, p, safeBmp, dir, if (p === excludedPage) excluded else null,
                    paper = paper(p), onImageReady = imageReadyCallback, minInkWidth = minInkWidth)
            }
            canvas.restore()

            // Subtle book spine crease between facing pages in double-page spread mode
            if (nb.layoutMode == LayoutMode.HORIZONTAL_DOUBLE && i % 2 == 0 && i + 1 < nb.pages.size) {
                canvas.drawRect(right, top, right + doubleGutter * scale, bot, gutterPaint)
            }
        }
        pdf?.finishFrame()
        if (firstVis >= 0 && nodes.size > (if (pdf == null) 16 else lastVis - firstVis + 3)) {
            // The display lists themselves keep bitmaps alive. Drop distant
            // lists too, without scanning a long book once for every node.
            val buffer = if (pdf == null) 3 else 1
            val startKeep = max(0, firstVis - buffer)
            val endKeep = min(nb.pages.size, lastVis + buffer + 1)
            val iterator = nodes.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if ((startKeep until endKeep).none { nb.pages[it] === entry.key }) {
                    entry.value.clear()
                    iterator.remove()
                }
            }
        }
    }

    private fun confirmHaptic() {
        performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS)
    }

    private fun drawRecordedPage(canvas: Canvas, p: Page, preview: PdfPages.Preview?, viewport: RectF? = null) {
        val e = nodes.getOrPut(p) { NodeEntry() }
        val exclHash = if (p === excludedPage) System.identityHashCode(excluded) else 0
        val reframe = viewport != null && (!e.region.contains(viewport) || e.region.width() > viewport.width() * 3f)
        // A pinch can produce a new scale every frame. Reuse the display
        // list while pinching and refresh once when the gesture ends.
        val resizeInk = !gesture && e.minInkWidth != minInkWidth
        if (reframe || resizeInk || e.version != p.version || e.pdfPreview !== preview || e.excl != exclHash ||
            !e.node.hasDisplayList() || e.additions.any { !it.hasDisplayList() }) {
            e.clear()
            e.minInkWidth = minInkWidth
            if (viewport != null) {
                // Leave room for edge following and short pans. Re-record once
                // the screen leaves this region or zoom makes it excessive.
                e.region.set(viewport)
                e.region.inset(-viewport.width() * 0.25f, -viewport.height() * 0.25f)
            } else e.region.set(0f, 0f, p.width, p.height)
            e.node.setPosition(floor(e.region.left).toInt(), floor(e.region.top).toInt(),
                ceil(e.region.right).toInt(), ceil(e.region.bottom).toInt())
            val rc = e.node.beginRecording()
            try {
                val omit = if (p === excludedPage) excluded else null
                // A completed image decode changes this display list only. It
                // must not invalidate an in-flight excerpt or a pen continuation.
                val ready = e.onImageReady
                if (viewport == null) PageRenderer.drawPage(rc, p, preview?.bitmap, dir, omit,
                    paper = paper(p), onImageReady = ready, minInkWidth = e.minInkWidth)
                else {
                    rc.translate(-e.node.left.toFloat(), -e.node.top.toFloat())
                    PageRenderer.drawInfiniteItems(rc, p, e.region, dir, omit, onImageReady = ready,
                        minInkWidth = e.minInkWidth, useIndex = action !is EraseAction)
                }
            } finally {
                e.node.endRecording()
            }
            e.recorded = p.items.size
            e.version = p.version; e.pdfPreview = preview; e.excl = exclHash
        }
        canvas.drawRenderNode(e.node)
        // Batch new strokes separately, so even a very full page never needs
        // to be re-recorded just because a new stroke was added.
        if (p.items.size - e.recorded >= 64) {
            val batch = RenderNode("ink")
            batch.setPosition(e.node.left, e.node.top, e.node.right, e.node.bottom)
            val rc = batch.beginRecording()
            try {
                if (viewport != null) rc.translate(-batch.left.toFloat(), -batch.top.toFloat())
                drawNewStrokes(rc, p, e.recorded, e.minInkWidth)
            } finally {
                batch.endRecording()
            }
            e.additions.add(batch)
            e.recorded = p.items.size
        }
        for (batch in e.additions) canvas.drawRenderNode(batch)
        if (e.recorded < p.items.size) {
            canvas.save()
            canvas.clipRect(e.region)
            drawNewStrokes(canvas, p, e.recorded, e.minInkWidth)
            canvas.restore()
        }
    }

    private fun drawNewStrokes(canvas: Canvas, page: Page, start: Int, minWidth: Float) {
        val dark = PageRenderer.isDark(page.bgColor)
        for (i in start until page.items.size) {
            val stroke = page.items[i] as Stroke
            if (page.isVisible(stroke)) PageRenderer.drawStroke(canvas, stroke, darkPaper = dark, minInkWidth = minWidth)
        }
    }

    private val livePath = Path()
    private val liveStroke = StrokeBuilder.LivePath()
    private val lassoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.8f * resources.displayMetrics.density
        color = 0xFF3B66F5.toInt(); pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
    }
    private val handleLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * resources.displayMetrics.density; color = 0xFF3B66F5.toInt()
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3B66F5.toInt() }
    private val handleInner = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * resources.displayMetrics.density; color = 0x99000000.toInt()
    }
    private val cursorFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    private val cropFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1F3B66F5 }
    private val cropStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.0f * resources.displayMetrics.density
        color = 0xFF3B66F5.toInt(); pathEffect = DashPathEffect(floatArrayOf(10f, 6f), 0f)
    }
    internal fun setFrameColor(color: Int) {
        lassoPaint.color = color
        handlePaint.color = color
        handleLine.color = color
        cropStroke.color = color
        cropFill.color = (color and 0x00ffffff) or 0x19000000
        overlay?.invalidate()
    }
    private val laserFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val laserPath = Path()
    private var laserRadii = FloatArray(128)
    private var laserLx = FloatArray(128)
    private var laserLy = FloatArray(128)
    private var laserRx = FloatArray(128)
    private var laserRy = FloatArray(128)
    private val laserCapRect = RectF()

    private fun canRotateSelection(s: Selection): Boolean = s.rotatable

    fun drawOverlay(canvas: Canvas) {
        gap?.let { g ->
            val x = pageLeft[gapPage] * scale + offX
            val left = if (isInfinite) 0f else x + g.column.left * scale
            val right = if (isInfinite) width.toFloat() else x + g.column.right * scale
            val end = gapOrigin + g.shift * scale
            val paint = Paint().apply { color = 0x302563EB; strokeWidth = 2f * density }
            canvas.drawRect(left, min(gapOrigin, end), right, max(gapOrigin, end), paint)
            paint.color = 0xFF2563EB.toInt()
            canvas.drawLine(left, end, right, end, paint)
        }
        spotlight?.let { (pi,b) ->
            if(pi in pageLeft.indices) {
                canvas.save()
                canvas.translate(pageLeft[pi]*scale+offX,pageTop[pi]*scale+offY)
                canvas.scale(scale,scale)
                canvas.drawRect(b,Paint().apply { color=0x60ffb600 })
                canvas.restore()
            }
        }
        val nb = notebook ?: return
        when (val a = action) {
            is InkAction -> {
                val p = nb.pages.getOrNull(a.page) ?: return
                canvas.save()
                canvas.translate(pageLeft[a.page] * scale + offX, pageTop[a.page] * scale + offY)
                canvas.scale(scale, scale)
                if (!isInfinite) canvas.clipRect(0f, 0f, p.width, p.height)
                if (a.n > 0) {
                    val count = a.n + predictedSamples(a)
                    val minimum = if (a.kind == StrokeKind.HIGHLIGHTER) 0f else minInkWidth
                    liveStroke.update(a.kind, a.pts, a.n, count, a.width, a.constantWidth, livePath, minimum, a.tip)
                    val center = StrokeBuilder.useCenterline(a.constantWidth, a.width, minimum) && count > 1
                    val dark = PageRenderer.isDark(p.bgColor)
                    val tail = a.bridge?.takeIf { it.confirmed && it.current(p) }
                    if (tail != null && center) {
                        livePath.moveTo(tail.x, tail.y)
                        livePath.lineTo(a.pts[0], a.pts[1])
                    }
                    PageRenderer.drawStrokePath(canvas, livePath, a.kind, a.color, a.width, a.pts[2],
                        center, dark, minInkWidth = minimum, dot = count == 1)
                    // A line appended to a filled outline has zero area. Draw
                    // the temporary touch bridge as a round line in that case.
                    if (tail != null && !center) {
                        livePath.rewind()
                        livePath.moveTo(tail.x, tail.y)
                        livePath.lineTo(a.pts[0], a.pts[1])
                        val pressure = (tail.change.stroke.points.last() + a.pts[2]) * .5f
                        PageRenderer.drawStrokePath(canvas, livePath, a.kind, a.color, a.width, pressure,
                            true, dark, minInkWidth = minimum)
                    }
                }
                canvas.restore()
            }
            is TapeAction -> {
                val p = nb.pages.getOrNull(a.page) ?: return
                canvas.save()
                canvas.translate(pageLeft[a.page] * scale + offX, pageTop[a.page] * scale + offY)
                canvas.scale(scale, scale)
                if (!isInfinite) canvas.clipRect(0f, 0f, p.width, p.height)
                PageRenderer.drawTape(canvas, a.x1, a.y1, a.x2, a.y2, tapeThickness, tapeColor, false)
                canvas.restore()
            }
            is LassoAction -> {
                if (a.pts.size >= 4) {
                    livePath.rewind()
                    livePath.moveTo(a.pts[0], a.pts[1])
                    var i = 2
                    while (i < a.pts.size) { livePath.lineTo(a.pts[i], a.pts[i + 1]); i += 2 }
                    canvas.drawPath(livePath, lassoPaint)
                }
            }
            is SelDragAction -> {
                val s = selection
                if (s != null && !a.outsidePane && s.page in nb.pages.indices) {
                    val p = nb.pages[s.page]
                    canvas.save()
                    canvas.translate(pageLeft[s.page] * scale + offX, pageTop[s.page] * scale + offY)
                    canvas.scale(scale, scale)
                    val single = s.items.singleOrNull()
                    val preview = if (a.mode >= FrameHandles.LEFT && (single is TextItem || single is TapeItem)) {
                        a.preview ?: stretch(single,a).also { a.preview=it }
                    } else null
                    val r: RectF
                    if (preview != null) {
                        PageRenderer.drawItem(canvas,preview,dir,darkPaper=PageRenderer.isDark(p.bgColor))
                        r=RectF(preview.bounds)
                    } else {
                        canvas.concat(a.m)
                        if (a.mode == 0) s.drawMoving(canvas,dir,PageRenderer.isDark(p.bgColor),scale,overlayImageReadyCallback)
                        else PageRenderer.drawItems(canvas, s.items, dir, darkPaper = PageRenderer.isDark(p.bgColor),
                            onImageReady = overlayImageReadyCallback,
                            minInkWidth = PageRenderer.minimumScreenWidth(scale * matrixScale(a.m)))
                        r=RectF(s.bounds)
                        a.m.mapRect(r)
                    }
                    canvas.restore()
                    r.offset(pageLeft[s.page], pageTop[s.page])
                    drawSelectionFrame(canvas, RectF(r.left * scale + offX, r.top * scale + offY, r.right * scale + offX, r.bottom * scale + offY), canRotateSelection(s))
                }
            }
            is CropAction -> drawCropFrame(canvas, cropBounds(a))
            is CropAdjustAction -> drawCropFrame(canvas, cropBounds(a.crop))
            else -> {}
        }
        if (action !is CropAction && action !is CropAdjustAction) pendingCrop?.let { drawCropFrame(canvas, cropBounds(it)) }
        if (action !is SelDragAction && landing == null) selection?.let { drawSelectionFrame(canvas, selectionScreenRect(it), canRotateSelection(it)) }

        // Smooth continuous fading laser beam
        if (laserPts.isNotEmpty()) {
            val now = SystemClock.uptimeMillis()
            while (laserPts.isNotEmpty() && now - laserPts[0].t > laserLifeMs) laserPts.removeAt(0)
            if (laserPts.isNotEmpty()) {
                drawLaserTrail(canvas, now)
                overlay?.postInvalidateOnAnimation()
            }
        }

        val showCursor = (tool == Tool.ERASER || hoverEraser || action is EraseAction) && !hoverX.isNaN()
        if (showCursor) {
            val r = eraserSizeDp * density
            canvas.drawCircle(hoverX, hoverY, r, cursorFill)
            canvas.drawCircle(hoverX, hoverY, r, cursorPaint)
        }
    }

    private fun drawLaserTrail(canvas: Canvas, now: Long) {
        val baseRgb = laserColor and 0x00FFFFFF
        var start = 0
        val total = laserPts.size
        while (start < total) {
            var end = start + 1
            while (end < total && !laserPts[end].breakBefore) end++
            val count = end - start
            val headPt = laserPts[end - 1]
            val headFrac = (1f - (now - headPt.t).toFloat() / laserLifeMs).coerceIn(0f, 1f)
            if (headFrac > 0.02f) {
                val maxR = 3.2f * density
                if (count == 1) {
                    val r = maxR * headFrac.pow(0.6f)
                    laserFill.color = baseRgb or ((60 * headFrac).toInt() shl 24)
                    canvas.drawCircle(headPt.x, headPt.y, r * 2.8f, laserFill)
                    laserFill.color = baseRgb or ((235 * headFrac).toInt() shl 24)
                    canvas.drawCircle(headPt.x, headPt.y, r * 1.25f, laserFill)
                    laserFill.color = Color.argb((250 * headFrac).toInt(), 255, 255, 255)
                    canvas.drawCircle(headPt.x, headPt.y, r * 0.55f, laserFill)
                } else {
                    if (laserRadii.size < count) {
                        val cap = max(count, laserRadii.size * 2)
                        laserRadii = FloatArray(cap)
                        laserLx = FloatArray(cap); laserLy = FloatArray(cap)
                        laserRx = FloatArray(cap); laserRy = FloatArray(cap)
                    }
                    for (i in 0 until count) {
                        val ageFrac = (1f - (now - laserPts[start + i].t).toFloat() / laserLifeMs).coerceIn(0f, 1f)
                        val posFrac = i.toFloat() / (count - 1).coerceAtLeast(1)
                        laserRadii[i] = maxR * ageFrac.pow(0.75f) * (0.15f + 0.85f * posFrac.pow(0.45f))
                    }
                    buildLaserRibbon(start, count, laserRadii, 2.55f, laserPath)
                    laserFill.color = baseRgb or ((64 * headFrac).toInt() shl 24)
                    canvas.drawPath(laserPath, laserFill)
                    buildLaserRibbon(start, count, laserRadii, 1.18f, laserPath)
                    laserFill.color = baseRgb or ((235 * headFrac).toInt() shl 24)
                    canvas.drawPath(laserPath, laserFill)
                    buildLaserRibbon(start, count, laserRadii, 0.46f, laserPath)
                    laserFill.color = Color.argb((248 * headFrac).toInt(), 255, 255, 255)
                    canvas.drawPath(laserPath, laserFill)
                }
            }
            start = end
        }
    }

    private fun buildLaserRibbon(start: Int, n: Int, radii: FloatArray, mult: Float, out: Path) {
        out.rewind()
        val lx = laserLx; val ly = laserLy
        val rx = laserRx; val ry = laserRy
        var pnx = 0f; var pny = -1f
        for (i in 0 until n) {
            val a = laserPts[start + max(0, i - 1)]
            val b = laserPts[start + min(n - 1, i + 1)]
            var tx = b.x - a.x; var ty = b.y - a.y
            val len = hypot(tx, ty)
            val nx: Float; val ny: Float
            if (len < 1e-4f) { nx = pnx; ny = pny } else { tx /= len; ty /= len; nx = -ty; ny = tx }
            pnx = nx; pny = ny
            val p = laserPts[start + i]
            val r = radii[i] * mult
            lx[i] = p.x + nx * r; ly[i] = p.y + ny * r
            rx[i] = p.x - nx * r; ry[i] = p.y - ny * r
        }
        out.moveTo(lx[0], ly[0])
        for (i in 1 until n - 1) out.quadTo(lx[i], ly[i], (lx[i] + lx[i + 1]) / 2f, (ly[i] + ly[i + 1]) / 2f)
        out.lineTo(lx[n - 1], ly[n - 1])
        val head = laserPts[start + n - 1]
        val hr = (radii[n - 1] * mult).coerceAtLeast(0.5f)
        val ea = Math.toDegrees(atan2((ly[n - 1] - head.y).toDouble(), (lx[n - 1] - head.x).toDouble())).toFloat()
        laserCapRect.set(head.x - hr, head.y - hr, head.x + hr, head.y + hr)
        out.arcTo(laserCapRect, ea, -180f, false)
        out.lineTo(rx[n - 1], ry[n - 1])
        for (i in n - 2 downTo 1) out.quadTo(rx[i], ry[i], (rx[i] + rx[i - 1]) / 2f, (ry[i] + ry[i - 1]) / 2f)
        out.lineTo(rx[0], ry[0])
        val tail = laserPts[start]
        val tr = (radii[0] * mult).coerceAtLeast(0.25f)
        val sa = Math.toDegrees(atan2((ry[0] - tail.y).toDouble(), (rx[0] - tail.x).toDouble())).toFloat()
        laserCapRect.set(tail.x - tr, tail.y - tr, tail.x + tr, tail.y + tr)
        out.arcTo(laserCapRect, sa, -180f, false)
        out.close()
        out.fillType = Path.FillType.WINDING
    }

    private fun drawCropFrame(canvas: Canvas, rect: RectF) {
        canvas.drawRect(rect, cropFill)
        canvas.drawRect(rect, cropStroke)
        drawFrameHandles(canvas, rect, false)
    }

    internal fun drawSelectionFrame(c: Canvas, r: RectF, showRotate: Boolean) {
        r.inset(-6 * density, -6 * density)
        c.drawRect(r, lassoPaint)
        drawFrameHandles(c, r, showRotate)
    }

    private fun drawFrameHandles(c: Canvas, r: RectF, rotate: Boolean) {
        val d = density
        val cx = r.centerX()
        val cy = r.centerY()
        fun corner(x: Float, y: Float) {
            c.drawCircle(x, y, 5.75f*d, handlePaint)
            c.drawCircle(x, y, 3.8f*d, handleInner)
        }
        fun grip(x:Float,y:Float,w:Float,h:Float) {
            c.drawRoundRect(x-w-d,y-h-d,x+w+d,y+h+d,5*d,5*d,handleInner)
            c.drawRoundRect(x-w,y-h,x+w,y+h,4*d,4*d,handlePaint)
        }
        if (rotate) {
            val ry = r.top - FrameHandles.ROTATE_OFFSET*d
            c.drawLine(cx,r.top,cx,ry,handleLine)
            corner(cx,ry)
        }
        corner(r.left,r.top); corner(r.right,r.top)
        corner(r.left,r.bottom); corner(r.right,r.bottom)
        val w = (r.width()/2-8*d).coerceIn(1.8f*d,10*d)
        val h = (r.height()/2-8*d).coerceIn(1.8f*d,10*d)
        grip(cx,r.top,w,3*d); grip(cx,r.bottom,w,3*d)
        grip(r.left,cy,3*d,h); grip(r.right,cy,3*d,h)
    }

    // ================================================================ input

    override fun onHoverEvent(e: MotionEvent): Boolean {
        val tt = e.getToolType(0)
        if (tt == MotionEvent.TOOL_TYPE_STYLUS || tt == MotionEvent.TOOL_TYPE_ERASER) {
            val wasShowing = tool == Tool.ERASER || hoverEraser
            lastStylusTime = e.eventTime
            hoverEraser = tt == MotionEvent.TOOL_TYPE_ERASER || (e.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
            if (e.actionMasked == MotionEvent.ACTION_HOVER_EXIT) { hoverX = Float.NaN; hoverEraser = false }
            else { hoverX = e.x; hoverY = e.y }
            if (wasShowing || tool == Tool.ERASER || hoverEraser) overlay?.invalidate()
            return true
        }
        return super.onHoverEvent(e)
    }

    private fun isPen(e: MotionEvent, idx: Int): Boolean {
        val t = e.getToolType(idx)
        return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (spacing) return moveGap(e)
        if (notebook == null) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                    listener?.onCanvasTouched()
                    ignored.clear(); scroller.forceFinished(true); scrollTargetPage = -1
                    velocity?.recycle(); velocity = VelocityTracker.obtain()
                }
                val idx = e.actionIndex
                val id = e.getPointerId(idx)
                val pen = isPen(e, idx)
                val previous = previousTouch
                previousTouch = null
                if (e.pointerCount > 1) {
                    predicting = false
                    (action as? InkAction)?.disableRepair()
                }

                // Flexcil-style rectangular crop capture mode (works with stylus OR finger, even on read-only reference pane!)
                if (cropCaptureMode) {
                    if (action == null && !gesture && e.pointerCount == 1) {
                        actionPointer = id; actionIsFinger = !pen; actionStart = e.eventTime
                        val sx = e.getX(idx); val sy = e.getY(idx)
                        val pending = pendingCrop
                        val hit = pending?.let { hitCrop(it, sx, sy) }
                        action = if (pending != null && hit != null) {
                            val bounds = cropBounds(pending)
                            CropAdjustAction(pending, hit, sx, sy, bounds.left, bounds.top, bounds.right, bounds.bottom)
                        } else {
                            pendingCrop = null
                            CropAction(sx, sy, sx, sy)
                        }
                        overlay?.invalidate()
                    } else {
                        if (action is CropAction || action is CropAdjustAction) cancelAction()
                        beginGesture(e)
                    }
                    velocity?.addMovement(e)
                    return true
                }

                if (readOnly) {
                    beginGesture(e)
                    velocity?.addMovement(e)
                    return true
                }

                if (pen) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    lastStylusTime = e.eventTime
                    val curAct = action
                    // If a resting palm briefly started a finger stroke right before stylus landed, yield to stylus
                    if (curAct != null && actionIsFinger && curAct !is SelDragAction) {
                        val old = e.findPointerIndex(actionPointer)
                        val resting = old >= 0 && (largeContact(e, old) ||
                            (curAct is InkAction && curAct.screenTravel < 3 * density))
                        if (resting || e.eventTime - actionStart < 350) cancelAction()
                    }
                    if (action == null) {
                        if (gesture) endGesture(e, cancelled = true)
                        requestUnbufferedDispatch(e)
                        val eraserEnd = e.getToolType(idx) == MotionEvent.TOOL_TYPE_ERASER ||
                            (e.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                        startAction(e, idx, id, eraserEnd, finger = false)
                    } else ignored.add(id)
                } else {
                    val stylusOnly = stylusOnlyOverride ?: Prefs.stylusOnly
                    val a = action
                    if (a != null) {
                        val young = e.eventTime - actionStart < 220
                        val barelyMoved = a !is InkAction || a.screenTravel < 18 * density
                        val active = e.findPointerIndex(actionPointer)
                        // A large palm arriving beside a writing tip is not the
                        // start of a pinch. Don't throw away a short character.
                        if (a is InkAction && active >= 0 && largeContact(e, idx) && !largeContact(e, active)) {
                            ignored.add(id)
                        } else if (actionIsFinger && a is SelDragAction) {
                            cancelAction(); beginGesture(e)
                        } else if (actionIsFinger && young && barelyMoved && a !is SelDragAction) {
                            cancelAction(); beginGesture(e)
                        } else if (actionIsFinger && a is HandAction) {
                            cancelAction(); beginGesture(e)
                        } else ignored.add(id)
                    } else if (stylusOnly && !gesture && e.pointerCount == 1 && tool == Tool.LASSO &&
                        selection?.let { hitSelection(it, e.getX(idx), e.getY(idx)) } != null) {
                        parent?.requestDisallowInterceptTouchEvent(true)
                        startAction(e, idx, id, eraserEnd = false, finger = true)
                    } else if (stylusOnly && selection == null && e.eventTime - lastStylusTime < 550 && !gesture) {
                        // Allow an intentional pinch immediately after a pen
                        // lift, but continue to ignore an isolated palm.
                        if (e.pointerCount == 2 && !isPen(e, 0) && !isPen(e, 1) &&
                            !largeContact(e, 0) && !largeContact(e, 1) &&
                            hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)) >= 32f * density) {
                            ignored.clear()
                            beginGesture(e)
                        } else ignored.add(id)
                    } else if (!gesture && fingerCount(e, -1) == 1 && !stylusOnly && tool != Tool.HAND) {
                        parent?.requestDisallowInterceptTouchEvent(true)
                        startAction(e, idx, id, eraserEnd = false, finger = true, previous = previous)
                    } else {
                        beginGesture(e)
                    }
                }
                if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) sampleActiveInk(e, id)
                velocity?.addMovement(e)
            }
            MotionEvent.ACTION_MOVE -> {
                if (action !is InkAction) velocity?.addMovement(e)
                if (action != null) {
                    val idx = e.findPointerIndex(actionPointer)
                    if (idx >= 0) {
                        if (!actionIsFinger) {
                            lastStylusTime = e.eventTime
                            recordPrediction(e)
                        }
                        moveAction(e, idx)
                    }
                }
                if (gesture) moveGesture(e)
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val idx = e.actionIndex
                val id = e.getPointerId(idx)
                val osCanceled = Build.VERSION.SDK_INT >= 33 && (e.flags and MotionEvent.FLAG_CANCELED) != 0
                if (isPen(e, idx)) lastStylusTime = e.eventTime
                if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) sampleActiveInk(e, id)
                if (id == actionPointer && action != null) {
                    if (!actionIsFinger) recordPrediction(e)
                    if (osCanceled && (actionIsFinger || action is SelDragAction || action is CropAdjustAction || action is CropAction)) cancelAction()
                    else endAction(e, idx)
                } else if (gesture) {
                    if (osCanceled) endGesture(e, cancelled = true)
                    else if (e.actionMasked == MotionEvent.ACTION_UP || gestureCentroid(e, id) == null) endGesture(e, cancelled = false)
                    else resetGestureBaseline(e, excludeId = id)
                }
                ignored.remove(id)
                if (e.actionMasked == MotionEvent.ACTION_UP) {
                    if (gesture) endGesture(e, cancelled = false)
                    ignored.clear()
                    releaseVelocity()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                previousTouch = null
                val a = action
                if (a != null && !actionIsFinger) recordPrediction(e)
                if (a is InkAction && !a.finger && a.n >= 5 && a.screenTravel >= 12 * density) {
                    commitCancelledStylusInk(a)
                } else {
                    cancelAction()
                }
                if (gesture) endGesture(e, cancelled = true)
                ignored.clear()
                releaseVelocity()
            }
        }
        return true
    }

    // Pointer changes also carry a position for the tip that is still down.
    // Never switch the stroke to another finger or join across a lift here.
    private fun sampleActiveInk(e: MotionEvent, changedId: Int) {
        if (action !is InkAction || changedId == actionPointer) return
        val active = e.findPointerIndex(actionPointer)
        if (active >= 0) moveAction(e, active)
    }

    private fun releaseVelocity() {
        velocity?.recycle()
        velocity = null
    }

    private var actionIsFinger = false

    private fun fingerCount(e: MotionEvent, excludeId: Int): Int {
        var c = 0
        for (i in 0 until e.pointerCount) {
            val id = e.getPointerId(i)
            if (id == excludeId || id == actionPointer || id in ignored || isPen(e, i)) continue
            if (e.actionMasked == MotionEvent.ACTION_POINTER_UP && i == e.actionIndex) continue
            c++
        }
        return c
    }

    // ---------------------------------------------------------------- finger gestures

    private fun beginGesture(e: MotionEvent) {
        if (!gesture) {
            gesture = true
            pinchDetected = false
            gStart = e.eventTime; gMaxFingers = 0; gMoved = 0f; gScaled = false
            gHasLargePalm = false; gMaxSpan = 0f
            gStartX = e.getX(e.actionIndex); gStartY = e.getY(e.actionIndex)
            gStartPage = currentPage
        }
        checkPalmTouch(e)
        resetGestureBaseline(e, -1)
    }

    private fun touchTip(e: MotionEvent, idx: Int) = when (e.getToolType(idx)) {
        MotionEvent.TOOL_TYPE_FINGER -> true
        MotionEvent.TOOL_TYPE_UNKNOWN -> e.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
        else -> false
    }

    private fun largeContact(e: MotionEvent, idx: Int) =
        e.getTouchMajor(idx) > 32f * density || e.getTouchMinor(idx) > 24f * density

    private fun checkPalmTouch(e: MotionEvent) {
        for (i in 0 until e.pointerCount) {
            if (!isPen(e, i)) {
                if (largeContact(e, i)) {
                    gHasLargePalm = true
                }
            }
        }
    }

    private fun gestureCentroid(e: MotionEvent, excludeId: Int): FloatArray? {
        var sx = 0f; var sy = 0f; var c = 0
        for (i in 0 until e.pointerCount) {
            val id = e.getPointerId(i)
            if (id == excludeId || id == actionPointer || id in ignored || (!readOnly && isPen(e, i))) continue
            if ((e.actionMasked == MotionEvent.ACTION_POINTER_UP || e.actionMasked == MotionEvent.ACTION_UP) && i == e.actionIndex) continue
            sx += e.getX(i); sy += e.getY(i); c++
        }
        if (c == 0) return null
        sx /= c; sy /= c
        var span = 0f
        for (i in 0 until e.pointerCount) {
            val id = e.getPointerId(i)
            if (id == excludeId || id == actionPointer || id in ignored || (!readOnly && isPen(e, i))) continue
            if ((e.actionMasked == MotionEvent.ACTION_POINTER_UP || e.actionMasked == MotionEvent.ACTION_UP) && i == e.actionIndex) continue
            span += hypot(e.getX(i) - sx, e.getY(i) - sy)
        }
        centroid[0] = sx; centroid[1] = sy
        centroid[2] = span / c; centroid[3] = c.toFloat()
        return centroid
    }

    private fun resetGestureBaseline(e: MotionEvent, excludeId: Int) {
        val g = gestureCentroid(e, excludeId) ?: return
        gCx = g[0]; gCy = g[1]; gSpan = g[2]; gCount = g[3].toInt()
        gMaxFingers = max(gMaxFingers, gCount)
        if (gCount >= 2) {
            gStartSpan = gSpan
            gMaxSpan = max(gMaxSpan, gSpan)
            gSinglePointerId = -1
        } else if (gCount == 1) {
            gSinglePointerId = -1
            for (i in 0 until e.pointerCount) {
                val id = e.getPointerId(i)
                if (id == excludeId || id == actionPointer || id in ignored || (!readOnly && isPen(e, i))) continue
                if ((e.actionMasked == MotionEvent.ACTION_POINTER_UP || e.actionMasked == MotionEvent.ACTION_UP) && i == e.actionIndex) continue
                gSinglePointerId = id
                break
            }
        }
    }

    private fun moveGesture(e: MotionEvent) {
        checkPalmTouch(e)
        val g = gestureCentroid(e, -1) ?: return
        val count = g[3].toInt()
        if (count != gCount) { resetGestureBaseline(e, -1); return }
        val dx = g[0] - gCx; val dy = g[1] - gCy
        gMoved += abs(dx) + abs(dy)
        offX += dx; offY += dy
        if (count >= 2 && g[2] > 8 * density) {
            if (gStartSpan <= 8 * density) gStartSpan = g[2]
            val start = !pinchDetected
            if (abs(g[2] - gStartSpan) > 8 * density || abs(g[2] / gStartSpan - 1f) > 0.045f) {
                pinchDetected = true
            }
            if (pinchDetected && gSpan > 8 * density) {
                // Include motion before crossing the threshold. A slow pinch
                // must end at the same scale as a single batched event.
                val f = g[2] / if (start) gStartSpan else gSpan
                val minS = if (isInfinite) fitScale * 0.16f else fitScale * 0.35f
                val maxS = fitScale * 12f
                val ns = (scale * f).coerceIn(minS, maxS)
                val rf = ns / scale
                if (abs(rf - 1f) > 0.0005f) {
                    offX = g[0] - (g[0] - offX) * rf
                    offY = g[1] - (g[1] - offY) * rf
                    scale = ns
                    gScaled = true
                    listener?.onScaleChanged(zoomRatio())
                }
            }
        }
        gCx = g[0]; gCy = g[1]; gSpan = g[2]
        clampOffsets()
        updateCurrentPage(onlyIfChanged = true)
        invalidate(); overlay?.invalidate()
        selection?.let { listener?.onSelectionChanged(selectionScreenRect(it)) }
    }

    private fun endGesture(e: MotionEvent, cancelled: Boolean) {
        if (!gesture) return
        gesture = false
        if (gScaled) invalidate()
        val dur = e.eventTime - gStart
        val tapSlop = if (selection != null && tool == Tool.LASSO) 6f * density else 22f * density
        val tap = !cancelled && dur < 280 && gMoved < tapSlop && !pinchDetected
        if (!readOnly && !cropCaptureMode) {
            val allowMultiTapUndo = Prefs.fingerTapUndo &&
                !gHasLargePalm &&
                gMaxSpan >= 8f * density &&
                (e.eventTime - lastStylusTime >= 800L)
            if (tap && allowMultiTapUndo && gMaxFingers == 2) { undoAction(); return }
            if (tap && allowMultiTapUndo && gMaxFingers == 3) { redoAction(); return }
            if (tap && gMaxFingers == 1) { fingerTap(gStartX, gStartY); return }
        }
        if (!cancelled && gMaxFingers == 1 && !gScaled) {
            velocity?.let { v ->
                v.computeCurrentVelocity(1000)
                val vx = if (gSinglePointerId >= 0) v.getXVelocity(gSinglePointerId) else v.xVelocity
                val vy = if (gSinglePointerId >= 0) v.getYVelocity(gSinglePointerId) else v.yVelocity
                // Crisp page/spread snap in horizontal flip modes when near fit zoom
                if (!isInfinite && layoutMode != LayoutMode.VERTICAL && scale <= fitScale * 1.18f) {
                    snapHorizontalFlip(vx, gStartPage)
                    return
                }
                if (hypot(vx, vy) > 400) startFling(vx, vy)
            }
        }
        if (gScaled && !isInfinite) {
            if (abs(scale - fitScale) / fitScale < 0.06f) {
                val c = docY(height / 2f); scale = fitScale
                if (layoutMode == LayoutMode.VERTICAL) {
                    offY = height / 2f - c * scale
                    clampOffsets(); updateCurrentPage(onlyIfChanged = true); invalidate(); overlay?.invalidate()
                    selection?.let { listener?.onSelectionChanged(selectionScreenRect(it)) }
                } else {
                    scrollToPage(currentPage, animated = true)
                }
                listener?.onScaleChanged(1f)
            }
        }
    }

    private fun snapHorizontalFlip(vx: Float, anchorPage: Int) {
        val nb = notebook ?: return
        val n = nb.pages.size
        if (n <= 1) { scrollToPage(0, animated = true); return }
        val step = if (layoutMode == LayoutMode.HORIZONTAL_DOUBLE) 2 else 1
        val safeAnchor = anchorPage.coerceIn(0, n - 1)
        val curBase = if (layoutMode == LayoutMode.HORIZONTAL_DOUBLE) (safeAnchor / 2) * 2 else safeAnchor
        val target = when {
            vx < -450f -> (curBase + step).coerceAtMost(n - 1)
            vx > 450f -> (curBase - step).coerceAtLeast(0)
            else -> currentPage
        }
        scrollToPage(target, animated = true)
    }

    private fun fingerTap(x: Float, y: Float) {
        val s = selection
        if (s != null) {
            val r = selectionScreenRect(s)
            if (!r.contains(x, y)) clearSelection()
            return
        }
        if (tryToggleTapeAt(x, y)) return
        if (tool == Tool.TEXT) handleTextTap(x, y)
        else if (tool == Tool.LASSO) handleLassoTap(x, y)
    }

    private fun tryToggleTapeAt(sx: Float, sy: Float): Boolean {
        val pi = pageAtDoc(docX(sx), docY(sy), strict = !isInfinite)
        if (pi < 0) return false
        val p = notebook!!.pages[pi]
        val x = docX(sx) - pageLeft[pi]; val y = docY(sy) - pageTop[pi]
        val nearby = p.candidates(RectF(x,y,x,y))
        for (i in nearby.lastIndex downTo 0) {
            val it = nearby[i]
            if (it is TapeItem && p.canEdit(it)) {
                if (Geo.distToSeg(x, y, it.x1, it.y1, it.x2, it.y2) <= it.thickness * 0.65f + 4f) {
                    val index = if (nearby === p.items) i else p.items.lastIndexOf(it)
                    if (index < 0) return false
                    commitReplacement(p,index,it.withRevealed(!it.revealed))
                    return true
                }
            }
        }
        return false
    }

    private fun startFling(vx: Float, vy: Float) {
        if (isInfinite) {
            scroller.fling(offX.toInt(), offY.toInt(), vx.toInt(), vy.toInt(), -500000, 500000, -500000, 500000)
            postInvalidateOnAnimation()
            return
        }
        val cw = docWidth * scale; val ch = docHeight * scale
        when (layoutMode) {
            LayoutMode.VERTICAL -> {
                val minX = if (cw <= width) offX.toInt() else (width - cw - 12 * density).toInt()
                val maxX = if (cw <= width) offX.toInt() else (12 * density).toInt()
                val topPad = 12 * density
                val minY = min(topPad, height - ch - height * 0.35f).toInt()
                scroller.fling(offX.toInt(), offY.toInt(), vx.toInt(), vy.toInt(), minX, maxX, minY, topPad.toInt())
            }
            else -> {
                val (loX, hiX) = horizontalOffXBounds()
                val minX = min(loX, hiX).toInt()
                val maxX = max(loX, hiX).toInt()
                val minY = if (ch <= height) offY.toInt() else (height - ch - 16 * density).toInt()
                val maxY = if (ch <= height) offY.toInt() else (16 * density).toInt()
                scroller.fling(offX.toInt(), offY.toInt(), vx.toInt(), vy.toInt(), minX, maxX, minY, maxY)
            }
        }
        postInvalidateOnAnimation()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            offX = scroller.currX.toFloat(); offY = scroller.currY.toFloat()
            clampOffsets()
            if (scrollTargetPage < 0) updateCurrentPage(onlyIfChanged = true)
            overlay?.invalidate()
            selection?.let { listener?.onSelectionChanged(selectionScreenRect(it)) }
            postInvalidateOnAnimation()
        } else if (scrollTargetPage >= 0) {
            val target = scrollTargetPage
            scrollTargetPage = -1
            val nb = notebook
            if (nb != null && target in nb.pages.indices && isPageVisible(target)) {
                currentPage = target
                if (tracksNotebookPage) nb.lastPage = target
                listener?.onPageInfo(target, nb.pages.size)
            } else {
                updateCurrentPage()
            }
            selection?.let { listener?.onSelectionChanged(selectionScreenRect(it)) }
        }
    }

    // ---------------------------------------------------------------- actions

    private fun startAction(e: MotionEvent, idx: Int, id: Int, eraserEnd: Boolean, finger: Boolean,
                            previous: TouchStrokeTail? = null) {
        val nb = notebook ?: return
        if (nb.pages.isEmpty()) return
        scroller.forceFinished(true)
        actionPointer = id
        actionIsFinger = finger
        actionStart = e.eventTime
        predicting = false
        val sx = e.getX(idx); val sy = e.getY(idx)
        val t = if(!eraserEnd) tool else if(e.getToolType(idx)==MotionEvent.TOOL_TYPE_ERASER) Tool.ERASER
            else when(Prefs.getInt("sideButton",0)) {1->Tool.LASSO;2->Tool.HIGHLIGHTER;3->tool;else->Tool.ERASER}
        action = when (t) {
            Tool.PEN, Tool.PENCIL, Tool.BALLPOINT, Tool.HIGHLIGHTER -> {
                clearSelection()
                val kind = when (t) { Tool.PEN -> StrokeKind.PEN; Tool.PENCIL -> StrokeKind.PENCIL; Tool.BALLPOINT -> StrokeKind.BALLPOINT; else -> StrokeKind.HIGHLIGHTER }
                val pi = pageAtDoc(docX(sx), docY(sy)).coerceIn(0, nb.pages.size - 1)
                if (!canInsert(nb.pages[pi])) {
                    actionPointer = -1
                    return
                }
                liveStroke.reset()
                if (finger) requestUnbufferedDispatch(e)
                predicting = !finger && e.actionMasked == MotionEvent.ACTION_DOWN && predictor != null
                recordPrediction(e)
                InkAction(pi, kind, strokeColor[kind.ordinal], strokeWidth[kind.ordinal], finger).also { a ->
                    addInk(a, sx, sy, pressureOf(e, idx, finger), e.eventTime)
                    a.repairTouch = finger && kind != StrokeKind.HIGHLIGHTER && a.n == 1 &&
                        e.actionMasked == MotionEvent.ACTION_DOWN && touchTip(e, idx) &&
                        !largeContact(e, idx) && Prefs.joinSeparateTouches
                    if (a.repairTouch && previous != null && previous.change.stroke.tip == a.tip &&
                        previous.startsNear(nb.pages[pi], kind,
                            a.color, a.width, e.eventTime, e.deviceId, scale, density, a.pts[0], a.pts[1])) {
                        a.bridge = previous
                    }
                }
            }
            Tool.TAPE -> {
                clearSelection()
                val pi = pageAtDoc(docX(sx), docY(sy)).coerceIn(0, nb.pages.size - 1)
                val x = docX(sx) - pageLeft[pi]; val y = docY(sy) - pageTop[pi]
                TapeAction(pi, x, y, x, y, sx, sy)
            }
            Tool.LASER -> {
                laserPts.add(LaserPt(sx, sy, SystemClock.uptimeMillis(), breakBefore = true))
                LaserAction()
            }
            Tool.ERASER -> {
                clearSelection()
                EraseAction().also { hoverX = sx; hoverY = sy; eraseTo(it, sx, sy) }
            }
            Tool.LASSO -> {
                val s = selection
                val hit = s?.let { hitSelection(it, sx, sy) }
                if (s != null && hit != null) {
                    beginSelDrag(s, hit, sx, sy)
                } else {
                    clearSelection()
                    val pi = pageAtDoc(docX(sx), docY(sy)).coerceIn(0, nb.pages.size - 1)
                    LassoAction(pi).also { it.pts.add(sx); it.pts.add(sy) }
                }
            }
            Tool.TEXT -> {
                if (selection != null) clearSelection()
                TextTapAction(sx, sy)
            }
            Tool.HAND -> HandAction(sx, sy, sx, sy, currentPage)
        }
        overlay?.invalidate()
    }

    private fun pressureOf(e: MotionEvent, idx: Int, finger: Boolean, h: Int = -1): Float {
        if (finger) return PenFeel.TOUCH_FORCE
        val p = if (h >= 0) e.getHistoricalPressure(idx, h) else e.getPressure(idx)
        return if (p.isFinite()) p.coerceIn(PenFeel.MIN_FORCE, 1f) else PenFeel.TOUCH_FORCE
    }

    private fun addInk(a: InkAction, sx: Float, sy: Float, p: Float, time: Long, final: Boolean = false) {
        if (a.snapped || a.page !in pageLeft.indices || !sx.isFinite() || !sy.isFinite()) return
        // UP reuses the last already-mapped sample. Never apply a curve twice.
        var force = if (a.finger || final) p else a.feel.penForce(p)
        if (a.lastSx.isNaN()) {
            a.followX = sx
        } else {
            val step = hypot(sx - a.lastSx, sy - a.lastSy)
            // At low zoom the same fraction of a screen pixel can cover a
            // whole corner on paper. Retain its samples even for a thick pen.
            val minStep = (scale * 0.35f).coerceIn(0.06f, 0.25f)
            if (step == 0f || (!final && step < minStep)) return
            if (a.finger && !final && a.feel.speed > 0) {
                force = a.feel.touchForce(a.pts[a.n * 3 - 1], step / density, time - a.lastSampleTime)
            }
            a.screenTravel += step
            if (a.follow != WritingFollow.OFF && !gesture && !readOnly && (isInfinite || scale > fitScale)) {
                val page = notebook?.pages?.getOrNull(a.page) ?: return
                val left = pageLeft[a.page] * scale + offX
                // Keep follow hysteresis independent of the ink curve.
                val tolerance = 1.5f * density
                val previous = a.followX
                a.followX = previous.coerceIn(sx - tolerance, sx + tolerance)
                val shift = a.follow.shift(
                    a.followX - previous, sx, time - a.lastSampleTime, a.screenTravel, width, density,
                    if (isInfinite) Float.NEGATIVE_INFINITY else left,
                    if (isInfinite) Float.POSITIVE_INFINITY else left + page.width * scale,
                )
                if (shift != 0f) {
                    // Map this sample with the updated offset so the tip stays under the pen.
                    offX += shift
                    invalidate()
                }
            }
        }
        a.lastSampleTime = time
        if (!final && a.holdEnabled && (a.stillAnchorX.isNaN() ||
                hypot(sx - a.stillAnchorX, sy - a.stillAnchorY) > 4.0f * density)) {
            a.stillAnchorX = sx
            a.stillAnchorY = sy
            a.stillSince = SystemClock.uptimeMillis()
            if (!a.holdScheduled) {
                a.holdScheduled = true
                postDelayed(holdRunnable, 650)
            }
        }
        a.lastSx = sx; a.lastSy = sy
        // Invert the exact transform used by drawOverlay. Subtracting two
        // document coordinates loses fine movements thousands of pages in.
        val x = (sx - (pageLeft[a.page] * scale + offX)) / scale
        val y = (sy - (pageTop[a.page] * scale + offY)) / scale
        a.add(x, y, force)
        a.bridge?.let { tail ->
            if (!tail.observe((x - a.pts[0]) * scale / density, (y - a.pts[1]) * scale / density,
                    time - actionStart)) a.bridge = null
        }
    }

    private val holdRunnable = Runnable { checkHold() }

    private fun checkHold() {
        val a = action as? InkAction ?: return
        if (a.snapped) return
        val remaining = 650L - (SystemClock.uptimeMillis() - a.stillSince)
        if (remaining > 0L) {
            postDelayed(holdRunnable, remaining)
            return
        }
        a.holdScheduled = false
        val shape = ShapeRecognizer.recognize(a.pts, a.n) ?: return
        a.disableRepair()
        a.pts = shape; a.n = shape.size / 3; a.snapped = true
        a.constantWidth = true
        a.tip = StrokeTip.AUTO
        liveStroke.reset()
        confirmHaptic()
        overlay?.invalidate()
    }

    private fun consumeInk(a: InkAction, e: MotionEvent, idx: Int, final: Boolean) {
        if (a.snapped) return
        if (a.repairTouch && (!touchTip(e, idx) || largeContact(e, idx))) a.disableRepair()
        for (h in 0 until e.historySize) {
            addInk(a, e.getHistoricalX(idx, h), e.getHistoricalY(idx, h),
                pressureOf(e, idx, a.finger, h), e.getHistoricalEventTime(h))
        }
        // UP frequently reports zero pressure, even at full contact.
        val pressure = if (final && a.n > 0) a.pts[a.n * 3 - 1] else pressureOf(e, idx, a.finger)
        addInk(a, e.getX(idx), e.getY(idx), pressure, e.eventTime, final)
    }

    private fun moveAction(e: MotionEvent, idx: Int) {
        when (val a = action) {
            is InkAction -> {
                val before = a.n
                consumeInk(a, e, idx, final = false)
                if (a.n != before) {
                    a.predictNextFrame = predicting
                    overlay?.invalidate()
                }
            }
            is TapeAction -> {
                if (a.page !in pageLeft.indices) return
                val sx = e.getX(idx); val sy = e.getY(idx)
                if (hypot(sx - a.sx, sy - a.sy) > 8 * density) a.moved = true
                var nx = docX(sx) - pageLeft[a.page]
                var ny = docY(sy) - pageTop[a.page]
                val dx = nx - a.x1; val dy = ny - a.y1
                if (abs(dx) > 15f && abs(dy) < abs(dx) * 0.14f) ny = a.y1
                a.x2 = nx; a.y2 = ny
                overlay?.invalidate()
            }
            is LaserAction -> {
                val now = SystemClock.uptimeMillis()
                val minStep = 2.5f * density
                fun pushLaser(x: Float, y: Float, t: Long) {
                    val prev = laserPts.lastOrNull()
                    if (prev == null || hypot(x - prev.x, y - prev.y) >= minStep) {
                        laserPts.add(LaserPt(x, y, t, false))
                    }
                }
                for (h in 0 until e.historySize) {
                    val dt = (e.eventTime - e.getHistoricalEventTime(h)).coerceAtLeast(0L)
                    pushLaser(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h), now - dt)
                }
                pushLaser(e.getX(idx), e.getY(idx), now)
                overlay?.invalidate()
            }
            is EraseAction -> {
                for (h in 0 until e.historySize) eraseTo(a, e.getHistoricalX(idx, h), e.getHistoricalY(idx, h))
                eraseTo(a, e.getX(idx), e.getY(idx))
                hoverX = e.getX(idx); hoverY = e.getY(idx)
                overlay?.invalidate()
            }
            is LassoAction -> {
                for (h in 0 until e.historySize) { a.pts.add(e.getHistoricalX(idx, h)); a.pts.add(e.getHistoricalY(idx, h)) }
                a.pts.add(e.getX(idx)); a.pts.add(e.getY(idx))
                overlay?.invalidate()
            }
            is SelDragAction -> {
                updateSelDrag(a, e.getX(idx), e.getY(idx))
                val wasShared = a.outsidePane
                if (a.mode == 0) {
                    a.outsidePane = selection?.let { listener?.onSelectionDrag(it, a.pointerX, a.pointerY, a.grip, false) } == true
                    if (!wasShared) removeCallbacks(selectionAutoPanRunnable)
                    val edge = 56f * density
                    if (!a.outsidePane && (a.pointerX < edge || a.pointerX > width-edge ||
                        a.pointerY < edge || a.pointerY > height-edge)) postOnAnimation(selectionAutoPanRunnable)
                }
                if (!wasShared || !a.outsidePane) overlay?.invalidate()
            }
            is CropAction -> {
                a.ex = e.getX(idx); a.ey = e.getY(idx)
                overlay?.invalidate()
            }
            is CropAdjustAction -> adjustCrop(a, e.getX(idx), e.getY(idx))
            is TextTapAction -> {
                if (hypot(e.getX(idx) - a.sx, e.getY(idx) - a.sy) > 12 * density) a.moved = true
            }
            is HandAction -> {
                val sx = e.getX(idx); val sy = e.getY(idx)
                if (hypot(sx - a.sx, sy - a.sy) > 10 * density) a.moved = true
                offX += sx - a.lx; offY += sy - a.ly
                a.lx = sx; a.ly = sy
                clampOffsets(); updateCurrentPage(onlyIfChanged = true); invalidate(); overlay?.invalidate()
            }
            null -> {}
        }
    }

    private fun recordPrediction(e: MotionEvent) {
        if (!predicting) return
        try {
            predictor?.record(e)
        } catch (_: RuntimeException) {
            predicting = false
        }
    }

    // Store temporary samples past the real count. They never enter undo,
    // recognition or saved data. A stationary tip clears them on the next frame.
    private fun predictedSamples(a: InkAction): Int {
        if (!predicting || !a.predictNextFrame || a.snapped || a.n < 2) return 0
        a.predictNextFrame = false
        val pe = try { predictor?.predict() } catch (_: RuntimeException) { null } ?: return 0
        try {
            val idx = pe.findPointerIndex(actionPointer)
            if (idx < 0) return 0
            val end = a.n * 3
            val dx = a.pts[end - 3] - a.pts[end - 6]
            val dy = a.pts[end - 2] - a.pts[end - 5]
            val limit = min(12f * density, hypot(dx, dy) * scale * 2.5f)
            var k = 0
            for (h in 0..pe.historySize) {
                val past = h < pe.historySize
                val time = if (past) pe.getHistoricalEventTime(h) else pe.eventTime
                if (time <= a.lastSampleTime) continue
                if (time - a.lastSampleTime > 24L || k >= 8) break
                val sx = if (past) pe.getHistoricalX(idx, h) else pe.getX(idx)
                val sy = if (past) pe.getHistoricalY(idx, h) else pe.getY(idx)
                val x = sx - a.lastSx; val y = sy - a.lastSy
                val distance = hypot(x, y)
                if (!distance.isFinite() || distance < 0.1f || dx * x + dy * y <= 0f) break
                val factor = min(1f, limit / distance)
                a.reserve(a.n + k + 1)
                val i = end + k * 3
                a.pts[i] = a.pts[end - 3] + x * factor / scale
                a.pts[i + 1] = a.pts[end - 2] + y * factor / scale
                a.pts[i + 2] = a.pts[end - 1]
                k++
                if (factor < 1f) break
            }
            if (k > 0) overlay?.postInvalidateOnAnimation()
            return k
        } finally {
            pe.recycle()
        }
    }

    private fun endAction(e: MotionEvent, idx: Int) {
        val nb = notebook ?: return
        val a = action
        removeCallbacks(selectionAutoPanRunnable)
        predicting = false
        when (a) {
            is InkAction -> {
                consumeInk(a, e, idx, final = true)
                removeCallbacks(holdRunnable)
                val page = nb.pages.getOrNull(a.page)
                if (a.n > 0 && page != null && canInsert(page)) {
                    if (trialPen == null && Prefs.scribbleErase && !a.snapped && a.kind != StrokeKind.HIGHLIGHTER && tryScribbleErase(page, a.pts, a.n)) {
                        action = null
                        confirmHaptic()
                        listener?.onScribbleErased()
                    } else {
                        commitStroke(page, a, e)
                    }
                }
            }
            is TapeAction -> {
                moveAction(e, idx)
                if (!a.moved) {
                    tryToggleTapeAt(a.sx, a.sy)
                } else {
                    val page = nb.pages.getOrNull(a.page)
                    if (page != null && canInsert(page)) {
                        val before = ArrayList(page.items)
                        page.items.add(TapeItem(a.x1, a.y1, a.x2, a.y2, tapeThickness, tapeColor, false))
                        action = null
                        commitItems(page, before)
                    }
                }
            }
            is LaserAction -> overlay?.postInvalidateOnAnimation()
            is EraseAction -> {
                for (h in 0 until e.historySize) eraseTo(a, e.getHistoricalX(idx, h), e.getHistoricalY(idx, h))
                eraseTo(a, e.getX(idx), e.getY(idx))
                // The listener can immediately switch tools, which cancels any
                // still-active erase and restores the before snapshot.
                action = null
                actionPointer = -1
                commitExternalErase(a.before)
                listener?.onErased()
                hoverX = Float.NaN
            }
            is LassoAction -> {
                if (a.pts[a.pts.size - 2] != e.getX(idx) || a.pts.last() != e.getY(idx)) moveAction(e, idx)
                finishLasso(a)
            }
            is SelDragAction -> {
                val s = selection
                val x = e.getX(idx); val y = e.getY(idx)
                updateSelDrag(a, x, y)
                action = null
                val sent = a.mode == 0 && s != null && listener?.onSelectionDrag(s, x, y, a.grip, true) == true
                listener?.onDragEnd()
                if (!sent) {
                    s?.releasePreview()
                    finishSelDrag(a)
                } else if (landing == null) {
                    excluded = null; excludedPage = null
                    invalidate()
                    selection?.let { listener?.onSelectionChanged(selectionScreenRect(it)) }
                }
            }
            is CropAction -> {
                a.ex = e.getX(idx); a.ey = e.getY(idx)
                pendingCrop = a
                listener?.onCropFrameChanged(cropBounds(a))
                overlay?.invalidate()
            }
            is CropAdjustAction -> {
                adjustCrop(a,e.getX(idx),e.getY(idx))
                listener?.onCropFrameChanged(cropBounds(a.crop))
            }
            is TextTapAction -> {
                moveAction(e, idx)
                if (!a.moved) handleTextTap(a.sx, a.sy)
            }
            is HandAction -> {
                if (a.lx != e.getX(idx) || a.ly != e.getY(idx)) moveAction(e, idx)
                if (!a.moved) {
                    tryToggleTapeAt(a.sx, a.sy)
                } else {
                    velocity?.let { v ->
                        v.computeCurrentVelocity(1000)
                        val vx = if (actionPointer >= 0) v.getXVelocity(actionPointer) else v.xVelocity
                        val vy = if (actionPointer >= 0) v.getYVelocity(actionPointer) else v.yVelocity
                        if (!isInfinite && layoutMode != LayoutMode.VERTICAL && scale <= fitScale * 1.18f) {
                            snapHorizontalFlip(vx, a.startPage)
                        } else if (hypot(vx, vy) > 400) {
                            startFling(vx, vy)
                        }
                    }
                }
            }
            else -> {}
        }
        action = null
        actionPointer = -1
        overlay?.invalidate()
    }

    private fun tryScribbleErase(page: Page, pts: FloatArray, n: Int): Boolean {
        if (!Geo.isScribble(pts, n)) return false
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (i in 0 until n) {
            val x = pts[i * 3]; val y = pts[i * 3 + 1]
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
        }
        val diag = hypot(maxX - minX, maxY - minY)
        // A tiny zigzag in a zoomed-out character can span many page units.
        if (diag * scale < 12f * density) return false
        val box = RectF(minX - 1.5f, minY - 1.5f, maxX + 1.5f, maxY + 1.5f)
        val nearTol = max(5.5f, diag * 0.14f)
        // Downsample scribble polyline for fast segment-proximity checks
        val scStep = max(1, n / 48)
        val toRemove = HashSet<PageItem>()
        for (it in page.candidates(box)) {
            if (it !is Stroke || it.count == 0 || !page.canEdit(it)) continue
            if (!RectF.intersects(it.bounds, box)) continue
            val sampleStep = max(1, it.count / 24)
            var sampled = 0
            var inBox = 0
            var nearPath = 0
            var k = 0
            while (k < it.count) {
                val px = it.points[k * 3]; val py = it.points[k * 3 + 1]
                sampled++
                if (box.contains(px, py)) {
                    inBox++
                    var close = false
                    var j = scStep
                    while (j < n) {
                        val p0 = (j - scStep) * 3; val p1 = j * 3
                        if (Geo.distToSeg(px, py, pts[p0], pts[p0 + 1], pts[p1], pts[p1 + 1]) <= nearTol + it.width * 0.5f) {
                            close = true; break
                        }
                        j += scStep
                    }
                    if (close) nearPath++
                }
                k += sampleStep
            }
            // Erase only strokes genuinely covered by the scribble (not a single grazing radical corner)
            val coveredWhole = inBox >= sampled * 0.45f && nearPath >= max(1, (sampled * 0.35f).toInt())
            val crossedHeavily = nearPath >= 4 && inBox >= 4
            if (coveredWhole || crossedHeavily) toRemove.add(it)
        }
        if (toRemove.isEmpty()) return false
        val before = ArrayList(page.items)
        page.items.removeAll(toRemove)
        commitItems(page, before)
        return true
    }

    private fun commitCancelledStylusInk(a: InkAction) {
        val nb = notebook ?: run { cancelAction(); return }
        val page = nb.pages.getOrNull(a.page) ?: run { cancelAction(); return }
        removeCallbacks(holdRunnable)
        predicting = false
        hoverX = Float.NaN
        commitStroke(page, a)
        overlay?.invalidate()
    }

    private fun cancelAction() {
        val a = action
        removeCallbacks(holdRunnable)
        removeCallbacks(selectionAutoPanRunnable)
        if (a is EraseAction) {
            for ((page, before) in a.before) { page.items = ArrayList(before); page.touch() }
            invalidate()
        }
        if (a is CropAdjustAction) adjustCrop(a,a.sx,a.sy)
        if (a is SelDragAction) {
            selection?.releasePreview()
            excluded = null; excludedPage = null; invalidate()
            listener?.onDragEnd()
            selection?.let { listener?.onSelectionChanged(selectionScreenRect(it)) }
        }
        action = null
        actionPointer = -1
        predicting = false
        hoverX = Float.NaN
        overlay?.invalidate()
    }

    // ---------------------------------------------------------------- eraser

    private fun eraseTo(a: EraseAction, sx: Float, sy: Float) {
        if (sx == a.lastX && sy == a.lastY) return
        val px = if (a.lastX.isNaN()) sx else a.lastX
        val py = if (a.lastY.isNaN()) sy else a.lastY
        a.lastX = sx; a.lastY = sy
        val r = eraserSizeDp * density / scale
        val pages = notebook?.pages ?: return
        val from = pageAtDoc(docX(px), docY(py))
        val to = pageAtDoc(docX(sx), docY(sy))
        if (from < 0 || to < 0) return
        for (pi in min(from, to)..max(from, to)) {
            val ox = pageLeft[pi] * scale + offX; val oy = pageTop[pi] * scale + offY
            if (!isInfinite && (max(px, sx) < ox || min(px, sx) > ox + pages[pi].width * scale ||
                    max(py, sy) < oy || min(py, sy) > oy + pages[pi].height * scale)) continue
            erasePageSegment(pi, (px - ox) / scale, (py - oy) / scale, (sx - ox) / scale, (sy - oy) / scale, r, a.before)
        }
    }

    private fun strokeHit(s: Stroke, ax: Float, ay: Float, bx: Float, by: Float, r: Float): Boolean {
        val pts = s.points; val tol = r + s.width * 0.5f; val n = s.count
        if (n <= 0) return false
        if (n == 1) return Geo.distToSeg(pts[0], pts[1], ax, ay, bx, by) < tol
        val left = min(ax, bx) - tol; val right = max(ax, bx) + tol
        val top = min(ay, by) - tol; val bottom = max(ay, by) + tol
        for (i in 1 until n) {
            val p0 = (i - 1) * 3; val p1 = i * 3
            if (max(pts[p0], pts[p1]) < left || min(pts[p0], pts[p1]) > right ||
                max(pts[p0+1], pts[p1+1]) < top || min(pts[p0+1], pts[p1+1]) > bottom) continue
            if (Geo.segToSegDist(pts[p0], pts[p0 + 1], pts[p1], pts[p1 + 1], ax, ay, bx, by) < tol) return true
        }
        return false
    }

    private fun splitStroke(s: Stroke, ax: Float, ay: Float, bx: Float, by: Float, r: Float): List<Stroke>? {
        if (!strokeHit(s, ax, ay, bx, by, r)) return null
        val raw = s.points
        val tol = r + s.width * 0.5f
        val pieces = ArrayList<Stroke>()
        // Each surviving piece can have at most two new boundary points.
        val buffer = FloatArray(raw.size + 6)
        var used = 0
        fun add(x: Float, y: Float, p: Float) {
            buffer[used++] = x; buffer[used++] = y; buffer[used++] = p
        }
        fun finish() {
            if (used >= 6) {
                pieces.add(Stroke(s.kind, s.color, s.width, buffer.copyOf(used)).inherit(s, copy = pieces.isNotEmpty()))
            }
            used = 0
        }

        var inside = Geo.distToSeg(raw[0], raw[1], ax, ay, bx, by) < tol
        if (!inside) add(raw[0], raw[1], raw[2])
        for (i in 1 until s.count) {
            val j = (i - 1) * 3
            val x = raw[j]; val y = raw[j + 1]; val p = raw[j + 2]
            val dx = raw[j + 3] - x; val dy = raw[j + 4] - y
            val nextInside = Geo.distToSeg(raw[j + 3], raw[j + 4], ax, ay, bx, by) < tol
            val len2 = dx * dx + dy * dy
            // Find a point inside the swept eraser. Even when both endpoints
            // are outside, a long segment can cross a very small eraser.
            val hit = when {
                inside -> 0f
                nextInside -> 1f
                len2 == 0f -> -1f
                else -> {
                    val a = (ax - x) * dy - (ay - y) * dx
                    val b = (bx - x) * dy - (by - y) * dx
                    val u = if (a == b) 0f else (a / (a - b)).coerceIn(0f, 1f)
                    val t = ((ax - x + u * (bx - ax)) * dx + (ay - y + u * (by - ay)) * dy) / len2
                    if (t > 0f && t < 1f && Geo.distToSeg(x + t * dx, y + t * dy, ax, ay, bx, by) < tol) t else -1f
                }
            }
            if (hit >= 0f && !(inside && nextInside)) {
                // The intersection with a capsule is one interval. Only the
                // cut points need interpolation, including their pressures.
                fun boundary(outside: Float) {
                    var lo = outside; var hi = hit
                    repeat(20) {
                        val mid = (lo + hi) * 0.5f
                        if (Geo.distToSeg(x + mid * dx, y + mid * dy, ax, ay, bx, by) < tol) hi = mid
                        else lo = mid
                    }
                    if (lo != outside) add(x + lo * dx, y + lo * dy, p + lo * (raw[j + 5] - p))
                }
                if (!inside) {
                    boundary(0f)
                    finish()
                }
                if (!nextInside) boundary(1f)
            }
            if (!nextInside) add(raw[j + 3], raw[j + 4], raw[j + 5])
            inside = nextInside
        }
        finish()
        return pieces
    }

    // ---------------------------------------------------------------- crop capture

    private fun cropBounds(crop: CropAction) = RectF(
        min(crop.sx, crop.ex), min(crop.sy, crop.ey), max(crop.sx, crop.ex), max(crop.sy, crop.ey),
    )

    private fun hitCrop(crop: CropAction, sx: Float, sy: Float) =
        FrameHandles.hit(cropBounds(crop), sx, sy, density, false, 12f)

    private fun adjustCrop(a: CropAdjustAction, x: Float, y: Float) {
        val dx = x-a.sx; val dy = y-a.sy
        val minW = min(14*density, a.right-a.left)
        val minH = min(14*density, a.bottom-a.top)
        val m = a.mode
        with(a.crop) {
            sx = when(m) {
                0 -> a.left + dx
                1,3,FrameHandles.LEFT -> min(a.left + dx,a.right-minW)
                else -> a.left
            }
            ex = when(m) {
                0 -> a.right + dx
                2,4,FrameHandles.RIGHT -> max(a.right + dx,a.left+minW)
                else -> a.right
            }
            sy = when(m) {
                0 -> a.top + dy
                1,2,FrameHandles.TOP -> min(a.top + dy,a.bottom-minH)
                else -> a.top
            }
            ey = when(m) {
                0 -> a.bottom + dy
                3,4,FrameHandles.BOTTOM -> max(a.bottom + dy,a.top+minH)
                else -> a.bottom
            }
        }
        overlay?.invalidate()
    }

    // Keep the frame adjustable until we actually have a region to deliver.
    fun confirmCropCapture(onInvalid: (String) -> Unit = {}): Boolean {
        fun reject(message: String): Boolean {
            onInvalid(message)
            return false
        }
        if (inputInProgress) return reject("请先松开选框再完成摘录")
        val sr = pendingCrop?.let(::cropBounds) ?: return reject("请先框选摘录区域")
        val target = listener ?: return reject("当前页面不可用，请重新打开笔记")
        val nb = notebook ?: return reject("当前笔记不可用")
        if (nb.pages.isEmpty() || pageLeft.size != nb.pages.size || pageTop.size != nb.pages.size ||
            scale <= 0f || !scale.isFinite()) return reject("页面正在调整，请稍后重试")
        if (sr.width() < 14 * density || sr.height() < 14 * density)
            return reject("选框太小，请拖动边角扩大范围")
        val pi = pageAtDoc(docX(sr.centerX()), docY(sr.centerY()))
        if (pi !in nb.pages.indices) return reject("请将选框移到页面内")
        val p = nb.pages[pi]
        val ox = pageLeft[pi]; val oy = pageTop[pi]
        val pr = RectF(
            docX(sr.left) - ox,
            docY(sr.top) - oy,
            docX(sr.right) - ox,
            docY(sr.bottom) - oy,
        )
        if (!isInfinite && !pr.intersect(0f, 0f, p.width, p.height))
            return reject("请将选框移到页面内")
        if (pr.width() < 6f || pr.height() < 6f || !pr.width().isFinite() || !pr.height().isFinite())
            return reject("页面内的摘录范围太小，请扩大选框")
        target.cropDestinationError(pi)?.let { return reject(it) }
        pendingCrop = null
        overlay?.invalidate()
        target.onCropCaptured(pi, pr)
        return true
    }

    // ---------------------------------------------------------------- lasso / selection

    private fun finishLasso(a: LassoAction) {
        val nb = notebook ?: return
        val page = nb.pages.getOrNull(a.page) ?: return
        if (a.page !in pageLeft.indices) return
        val n = a.pts.size / 2
        var len = 0f
        for (i in 1 until n) len += hypot(a.pts[i * 2] - a.pts[i * 2 - 2], a.pts[i * 2 + 1] - a.pts[i * 2 - 1])
        if (n < 3 || len < 16 * density) {
            handleLassoTap(a.pts[0], a.pts[1])
            return
        }
        val poly = FloatArray(n * 2)
        for (i in 0 until n) {
            poly[i * 2] = docX(a.pts[i * 2]) - pageLeft[a.page]
            poly[i * 2 + 1] = docY(a.pts[i * 2 + 1]) - pageTop[a.page]
        }
        val polyBounds = RectF(poly[0], poly[1], poly[0], poly[1])
        for (i in 0 until n) polyBounds.union(poly[i * 2], poly[i * 2 + 1])
        val sel = ArrayList<PageItem>()
        for (it in page.candidates(polyBounds)) {
            if (!page.canEdit(it) || !RectF.intersects(it.bounds, polyBounds)) continue
            val inside = when (it) {
                is Stroke -> {
                    var c = 0; val step = max(1, it.count / 40); var tot = 0; var i = 0
                    while (i < it.count) {
                        if (Geo.inPolygon(it.points[i * 3], it.points[i * 3 + 1], poly, n)) c++
                        tot++; i += step
                    }
                    c >= tot * 0.5f
                }
                else -> Geo.inPolygon(it.bounds.centerX(), it.bounds.centerY(), poly, n)
            }
            if (inside) sel.add(it)
        }
        action = null
        setSelection(if (sel.isEmpty()) null else Selection(a.page, sel))
    }

    private fun handleLassoTap(sx: Float, sy: Float) {
        val pi = pageAtDoc(docX(sx), docY(sy), strict = !isInfinite)
        if (pi < 0) return
        val p = notebook!!.pages[pi]
        val x = docX(sx) - pageLeft[pi]; val y = docY(sy) - pageTop[pi]
        val hit = p.candidates(RectF(x, y, x, y)).lastOrNull {
            it !is Stroke && p.canEdit(it) && it.bounds.contains(x, y)
        }
        if (hit != null) { setSelection(Selection(pi, listOf(hit))); return }
        listener?.onLassoTap(pi, x, y, sx, sy)
    }

    private fun handleTextTap(sx: Float, sy: Float) {
        val pi = pageAtDoc(docX(sx), docY(sy), strict = !isInfinite)
        if (pi < 0) return
        val p = notebook!!.pages[pi]
        val x = docX(sx) - pageLeft[pi]; val y = docY(sy) - pageTop[pi]
        val existing = p.candidates(RectF(x-6, y-6, x+6, y+6)).lastOrNull {
            it is TextItem && p.canEdit(it) && it.bounds.apply { inset(-6f, -6f) }.contains(x, y)
        } as TextItem?
        if (existing != null || canInsert(p)) listener?.onTextRequest(pi, existing, x, y)
    }

    private fun hitSelection(s: Selection, sx: Float, sy: Float): Int? {
        val r = selectionScreenRect(s); r.inset(-6 * density, -6 * density)
        return FrameHandles.hit(r,sx,sy,density,canRotateSelection(s),28f)
    }

    private fun beginSelDrag(s: Selection, hit: Int, sx: Float, sy: Float): Action {
        val b = s.bounds
        val (ax, ay) = when (hit) {
            1 -> b.right to b.bottom
            2 -> b.left to b.bottom
            3 -> b.right to b.top
            4 -> b.left to b.top
            FrameHandles.LEFT -> b.right to b.centerY()
            FrameHandles.RIGHT -> b.left to b.centerY()
            FrameHandles.TOP -> b.centerX() to b.bottom
            FrameHandles.BOTTOM -> b.centerX() to b.top
            else -> b.centerX() to b.centerY()
        }
        excludedPage = notebook!!.pages[s.page]
        excluded = s.items.toHashSet()
        invalidate()
        listener?.onSelectionChanged(null)
        return SelDragAction(hit, ax, ay, sx, sy).apply {
            if (hit == 0 && !b.isEmpty) {
                val screen = selectionScreenRect(s)
                grip.set((sx - screen.left) / screen.width(), (sy - screen.top) / screen.height())
            }
        }
    }

    private fun updateSelDrag(a: SelDragAction, sx: Float, sy: Float) {
        val s = selection ?: return
        if (a.pointerX != sx || a.pointerY != sy) a.preview=null
        a.pointerX = sx
        a.pointerY = sy
        when (a.mode) {
            0 -> a.m.setTranslate(
                (sx - a.sx - (offX - a.startOffX)) / scale,
                (sy - a.sy - (offY - a.startOffY)) / scale,
            )
            FrameHandles.LEFT, FrameHandles.RIGHT -> {
                val delta = (sx-a.sx) * (if (a.mode == FrameHandles.LEFT) -1f else 1f)
                val f = 1f + delta / (s.bounds.width()*scale).coerceAtLeast(1f)
                a.m.setScale(f.coerceIn(.08f,12f),1f,a.ax,a.ay)
            }
            FrameHandles.TOP, FrameHandles.BOTTOM -> {
                val delta = (sy-a.sy) * (if (a.mode == FrameHandles.TOP) -1f else 1f)
                val f = 1f + delta / (s.bounds.height()*scale).coerceAtLeast(1f)
                a.m.setScale(1f,f.coerceIn(.08f,12f),a.ax,a.ay)
            }
            FrameHandles.ROTATE -> {
                val cxScreen = (a.ax + pageLeft[s.page]) * scale + offX
                val cyScreen = (a.ay + pageTop[s.page]) * scale + offY
                val a0 = atan2((a.sy - cyScreen).toDouble(), (a.sx - cxScreen).toDouble())
                val a1 = atan2((sy - cyScreen).toDouble(), (sx - cxScreen).toDouble())
                var deg = Math.toDegrees(a1 - a0).toFloat()
                val snap = (deg / 45f).roundToInt() * 45f
                if (abs(deg - snap) < 3.5f) deg = snap
                a.m.setRotate(deg, a.ax, a.ay)
            }
            else -> {
                val ox = pageLeft[s.page]; val oy = pageTop[s.page]
                val ax = a.ax + ox; val ay = a.ay + oy
                val d0 = hypot(docX(a.sx) - ax, docY(a.sy) - ay)
                val d1 = hypot(docX(sx) - ax, docY(sy) - ay)
                val f = if (d0 < 1f) 1f else (d1 / d0).coerceIn(0.08f, 12f)
                a.m.setScale(f, f, a.ax, a.ay)
            }
        }
    }

    // Keep type editable: horizontal pulls wrap text, vertical pulls change the font
    // size. Scale the centre line of a stroke without changing its pen width.
    private fun stretch(item: PageItem, a: SelDragAction): PageItem {
        val matrix = a.m
        val r = RectF(item.bounds)
        matrix.mapRect(r)
        if (item is TextItem) {
            val factor = r.height()/item.bounds.height().coerceAtLeast(1f)
            val text = TextItem(item.text, r.left, r.top, r.width().coerceAtLeast(32f),
                (item.fontSize*factor).coerceIn(6f,120f),item.color).inherit(item)
            PageRenderer.layoutText(text)
            if (a.mode == FrameHandles.TOP) {
                return TextItem(text.text,text.x,r.bottom-text.measuredHeight,text.boxWidth,text.fontSize,text.color)
                    .inherit(text).also { PageRenderer.layoutText(it) }
            }
            return text
        }
        if (item is TapeItem) {
            // Preserve the opposite edge, including the rounded ends of horizontal or vertical tape.
            val thickness = min(item.thickness, min(r.width(),r.height())/1.2f)
            val across = if (item.x1 == item.x2 || item.y1 == item.y2) min(r.width(),r.height())/1.2f else thickness
            val pad=across*.6f
            val left=r.left+pad; val right=r.right-pad
            val top=r.top+pad; val bottom=r.bottom-pad
            return TapeItem(if(item.x1<=item.x2) left else right, if(item.y1<=item.y2) top else bottom,
                if(item.x1<=item.x2) right else left, if(item.y1<=item.y2) bottom else top,
                across,item.color,item.revealed).inherit(item)
        }
        if (item is Stroke) {
            val src = RectF(item.bounds)
            val pad = item.width
            if (src.width() > 2*pad+.001f && src.height() > 2*pad+.001f && r.width() > 2*pad && r.height() > 2*pad) {
                src.inset(pad,pad); r.inset(pad,pad)
                val fit = Matrix().apply { setRectToRect(src,r, Matrix.ScaleToFit.FILL) }
                return Stroke(item.kind,item.color,pad,(item.transformed(fit) as Stroke).points).inherit(item)
            }
            return Stroke(item.kind,item.color,pad,(item.transformed(matrix) as Stroke).points).inherit(item)
        }
        return item.transformed(matrix)
    }

    private fun finishSelDrag(a: SelDragAction) {
        removeCallbacks(selectionAutoPanRunnable)
        val hadExcl = excluded != null || excludedPage != null
        excluded = null; excludedPage = null
        val s = selection ?: run { if (hadExcl) invalidate(); return }
        val page = notebook?.pages?.getOrNull(s.page) ?: run { if (hadExcl) invalidate(); return }
        if (readOnly || s.items.any { !page.canEdit(it) } || a.m.isIdentity) {
            invalidate()
            listener?.onSelectionChanged(selectionScreenRect(s))
            return
        }
        action = null
        replaceSelection(page, s) {
            val t = if (a.mode >= FrameHandles.LEFT) a.preview ?: stretch(it,a) else it.transformed(a.m)
            if (t is TextItem) PageRenderer.layoutText(t)
            t
        }
    }

    override fun onDetachedFromWindow() {
        if (action is SelDragAction) cancelAction()
        super.onDetachedFromWindow()
        removeCallbacks(holdRunnable)
        removeCallbacks(selectionAutoPanRunnable)
        releaseVelocity()
        nodes.values.forEach { it.clear() }
        nodes.clear()
    }
}

/** Transparent view stacked on top of [InkCanvasView] that draws live strokes, laser & UI overlays. */
class OverlayView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var canvasView: InkCanvasView? = null
    init { isClickable = false; isFocusable = false }
    override fun onDraw(canvas: Canvas) { canvasView?.drawOverlay(canvas) }
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent?) = false
}
