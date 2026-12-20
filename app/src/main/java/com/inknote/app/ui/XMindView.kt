package com.inknote.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.widget.OverScroller
import com.inknote.app.R
import com.inknote.app.data.XMindNode
import com.inknote.app.data.XMindSheet
import java.io.File
import java.io.FileOutputStream
import kotlin.math.*

/**
 * Interactive GPU-accelerated vector Mind Map renderer & editor canvas for `.xmind` sheets.
 * Supports Balanced Mind Map and Right Logic Tree layouts, node selection, double-tap editing,
 * long-press context menus, fold/unfold subtrees, notes badges, labels, search highlights,
 * pinch-zoom, pan & fling, and high-res PDF/PNG export.
 */
class XMindView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    class NodeBox(
        val node: XMindNode,
        val depth: Int,
        val branchColor: Int,
        val dir: Int, // +1 right, -1 left, 0 root
        val textLayout: StaticLayout,
        val w: Float,
        val h: Float,
        var x: Float = 0f,
        var y: Float = 0f,
    ) {
        val children = ArrayList<NodeBox>()
        val rect get() = RectF(x, y, x + w, y + h)
        var branchHeight = h
        val branchBounds = RectF()
        val foldedCount = if (node.folded) node.descendantCount() else 0
    }

    var editable: Boolean = false
    var balancedLayout: Boolean = true
        set(v) { if (field != v) { field = v; rebuildLayout(fit = true) } }

    var selectedNode: XMindNode? = null
        private set

    var onNodeNoteTap: ((XMindNode) -> Unit)? = null
    var onNodeSelected: ((XMindNode?) -> Unit)? = null
    var onNodeDoubleTap: ((XMindNode) -> Unit)? = null
    var onNodeLongPress: ((XMindNode, Float, Float) -> Unit)? = null
    var onNodeFoldChanged: ((XMindNode) -> Unit)? = null
    var onLayoutChanged: (() -> Unit)? = null

    private var sheet: XMindSheet? = null
    private var rootBox: NodeBox? = null
    private val allBoxes = ArrayList<NodeBox>()
    private val mapBounds = RectF()
    private val viewport = RectF()

    private var searchQuery = ""
    private val searchHits = ArrayList<NodeBox>()
    private val searchHitSet = HashSet<NodeBox>()
    private var searchIndex = -1
    private val drawScratch = DrawScratch()

    private val density = resources.displayMetrics.density
    private var scale = 1f
    private var offX = 0f
    private var offY = 0f
    private var fitDone = false

    // Gesture state
    private var gCx = 0f; private var gCy = 0f; private var gSpan = 0f; private var gCount = 0
    private var gStart = 0L; private var gMoved = 0f; private var gScaled = false; private var gPanStarted = false
    private var gStartX = 0f; private var gStartY = 0f
    private var lastTapTime = 0L
    private var lastTappedNode: XMindNode? = null
    private var lastNodeTapTime = 0L
    private var lpNode: XMindNode? = null
    private var lpX = 0f
    private var lpY = 0f
    private var lpFired = false
    private var velocity: VelocityTracker? = null
    private val scroller = OverScroller(ctx)

    private val longPressRunnable = Runnable {
        val node = lpNode ?: return@Runnable
        if (!editable) return@Runnable
        lpFired = true
        selectedNode = node
        onNodeSelected?.invoke(node)
        invalidate()
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        onNodeLongPress?.invoke(node, lpX, lpY)
    }

    companion object {
        private class DrawScratch {
            val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
            val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true }
            val path = Path()
            val tmpRect = RectF()
        }

        val BRANCH_COLORS = intArrayOf(
            0xFF3B66F5.toInt(), 0xFF10B981.toInt(), 0xFFF97316.toInt(), 0xFF8B5CF6.toInt(),
            0xFFEC4899.toInt(), 0xFF0EA5E9.toInt(), 0xFFD97706.toInt(), 0xFF6366F1.toInt(),
        )

        /** Renders a complete XMindSheet into a standalone vector PDF page or Bitmap. */
        fun layoutSheet(sheet: XMindSheet, balanced: Boolean): Pair<NodeBox, RectF> {
            val all = ArrayList<NodeBox>()
            val root = computeTree(sheet.root, balanced, all)
            val b = RectF()
            for (n in all) { if (b.isEmpty) b.set(n.rect) else b.union(n.rect) }
            b.inset(-48f, -48f)
            return root to b
        }

        fun exportSheetsToPdf(sheets: List<XMindSheet>, balanced: Boolean, outFile: File) {
            val doc = PdfDocument()
            val scratch = DrawScratch()
            try {
                sheets.forEachIndexed { idx, s ->
                    val (root, bounds) = layoutSheet(s, balanced)
                    val bw = bounds.width().coerceAtLeast(1f)
                    val bh = bounds.height().coerceAtLeast(1f)
                    val sc = min(1f, min(4200f / bw, 4200f / bh))
                    val pw = ceil(bw * sc).toInt().coerceIn(400, 4200)
                    val ph = ceil(bh * sc).toInt().coerceIn(300, 4200)
                    val info = PdfDocument.PageInfo.Builder(pw, ph, idx + 1).create()
                    val page = doc.startPage(info)
                    val c = page.canvas
                    c.drawColor(Color.WHITE)
                    c.save()
                    c.scale(sc, sc)
                    c.translate(-bounds.left, -bounds.top)
                    drawTree(c, root, dark = false, highlightSet = emptySet(), activeHit = null, selectedNode = null, editable = false, s = scratch)
                    c.restore()
                    doc.finishPage(page)
                }
                outFile.parentFile?.mkdirs()
                FileOutputStream(outFile).use { doc.writeTo(it) }
            } finally { doc.close() }
        }

        fun exportSheetToPng(sheet: XMindSheet, balanced: Boolean, outFile: File) {
            val (root, bounds) = layoutSheet(sheet, balanced)
            val bw = bounds.width().coerceAtLeast(1f)
            val bh = bounds.height().coerceAtLeast(1f)
            val maxSc = min(3200f / bw, 3600f / bh)
            var sc = min(2.0f, maxSc)
            if (bw * sc < 1200f) sc = min(1200f / bw, maxSc)
            val targetW = (bw * sc).roundToInt().coerceIn(200, 3200)
            val targetH = (bh * sc).roundToInt().coerceIn(200, 3600)
            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            val scratch = DrawScratch()
            try {
                val c = Canvas(bmp)
                c.drawColor(Color.WHITE)
                c.save()
                c.scale(sc, sc)
                c.translate(-bounds.left, -bounds.top)
                drawTree(c, root, dark = false, highlightSet = emptySet(), activeHit = null, selectedNode = null, editable = false, s = scratch)
                c.restore()
                outFile.parentFile?.mkdirs()
                FileOutputStream(outFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
            } finally { bmp.recycle() }
        }

        private fun measureNode(node: XMindNode, depth: Int, color: Int, dir: Int): NodeBox {
            val fontPt = when (depth) { 0 -> 17f; 1 -> 13.5f; 2 -> 11.8f; else -> 11f }
            val maxW = when (depth) { 0 -> 240; 1 -> 210; else -> 200 }
            val padX = when (depth) { 0 -> 20f; 1 -> 14f; else -> 11f }
            val padY = when (depth) { 0 -> 12f; 1 -> 8.5f; else -> 6.5f }
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = fontPt
                isFakeBoldText = depth <= 1
            }
            val displayTitle = node.title.ifEmpty { " " }
            val longestLineW = displayTitle.split('\n').maxOfOrNull { tp.measureText(it) } ?: 28f
            val naturalW = ceil(longestLineW).toInt().coerceIn(28, maxW)
            val layout = StaticLayout.Builder.obtain(displayTitle, 0, displayTitle.length, tp, naturalW)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(1.5f, 1.18f)
                .build()
            var maxLineW = 0f
            for (i in 0 until layout.lineCount) maxLineW = max(maxLineW, layout.getLineWidth(i))
            val extraNoteW = if (node.note.isNotEmpty()) 18f else 0f
            var labelsW = 0f
            if (node.labels.isNotEmpty()) {
                val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 8.5f; isFakeBoldText = true }
                val shown = node.labels.take(3)
                shown.forEachIndexed { idx, lbl ->
                    labelsW += lp.measureText(lbl) + 8f + (if (idx > 0) 4f else 0f)
                }
                if (node.labels.size > 3) {
                    labelsW += lp.measureText("+${node.labels.size - 3}") + 8f + 4f
                }
            }
            val labelH = if (node.labels.isNotEmpty()) 15f else 0f
            val w = max(maxLineW + extraNoteW, labelsW) + padX * 2f
            val h = layout.height + padY * 2f + labelH
            return NodeBox(node, depth, color, dir, layout, w, h)
        }

        private fun computeTree(root: XMindNode, balanced: Boolean, allOut: MutableList<NodeBox>): NodeBox {
            allOut.clear()
            val rootColor = 0xFF284DD0.toInt()
            val rb = measureNode(root, 0, rootColor, 0)
            allOut.add(rb)
            if (root.folded || root.children.isEmpty()) {
                rb.x = -rb.w / 2f; rb.y = -rb.h / 2f
                return rb
            }

            val rightKids = ArrayList<NodeBox>()
            val leftKids = ArrayList<NodeBox>()
            val n = root.children.size
            val rightCount = if (balanced && n >= 2) (n + 1) / 2 else n

            root.children.forEachIndexed { idx, ch ->
                val col = BRANCH_COLORS[idx % BRANCH_COLORS.size]
                val dir = if (idx < rightCount) 1 else -1
                val nb = buildSubtree(ch, 1, col, dir, allOut)
                rb.children.add(nb)
                if (dir > 0) rightKids.add(nb) else leftKids.add(nb)
            }

            rb.x = -rb.w / 2f; rb.y = -rb.h / 2f
            val hGapRoot = 46f
            val vGapL1 = 20f

            fun placeSide(side: List<NodeBox>, dir: Int) {
                if (side.isEmpty()) return
                val heights = side.map { it.branchHeight }
                val totalH = heights.sum() + vGapL1 * (side.size - 1)
                var curY = -totalH / 2f
                for (i in side.indices) {
                    val b = side[i]
                    val sh = heights[i]
                    val cx = if (dir > 0) rb.x + rb.w + hGapRoot else rb.x - hGapRoot - b.w
                    positionSubtree(b, cx, curY, sh, dir)
                    curY += sh + vGapL1
                }
            }
            placeSide(rightKids, 1)
            placeSide(leftKids, -1)
            return rb
        }

        private fun buildSubtree(node: XMindNode, depth: Int, color: Int, dir: Int, allOut: MutableList<NodeBox>): NodeBox {
            val box = measureNode(node, depth, color, dir)
            allOut.add(box)
            if (!node.folded) {
                for (ch in node.children) box.children.add(buildSubtree(ch, depth + 1, color, dir, allOut))
            }
            if (box.children.isNotEmpty()) {
                val gap = if (depth == 1) 12f else 9f
                var sum = 0f
                for (child in box.children) sum += child.branchHeight
                box.branchHeight = max(box.h, sum + gap * (box.children.size - 1))
            }
            return box
        }

        private fun positionSubtree(box: NodeBox, x: Float, topY: Float, allocH: Float, dir: Int) {
            box.x = x
            box.y = topY + (allocH - box.h) / 2f
            box.branchBounds.set(box.rect)
            if (box.children.isEmpty()) return
            val hGap = if (box.depth == 1) 34f else 26f
            val vGap = if (box.depth == 1) 12f else 9f
            val childHeights = box.children.map { it.branchHeight }
            val totalChildH = childHeights.sum() + vGap * (box.children.size - 1)
            var curY = topY + (allocH - totalChildH) / 2f
            for (i in box.children.indices) {
                val ch = box.children[i]
                val chH = childHeights[i]
                val cx = if (dir > 0) box.x + box.w + hGap else box.x - hGap - ch.w
                positionSubtree(ch, cx, curY, chH, dir)
                box.branchBounds.union(ch.branchBounds)
                curY += chH + vGap
            }
        }

        private fun drawTree(
            c: Canvas,
            root: NodeBox,
            dark: Boolean,
            highlightSet: Set<NodeBox>,
            activeHit: NodeBox?,
            selectedNode: XMindNode?,
            editable: Boolean,
            s: DrawScratch,
            viewport: RectF? = null,
        ) {
            val curvePaint = s.curvePaint
            val fillPaint = s.fillPaint
            val strokePaint = s.strokePaint
            val badgeText = s.badgeText
            val path = s.path
            val tmpRect = s.tmpRect

            // Pass 1: Smooth cubic Bezier connectors
            fun drawEdges(parent: NodeBox) {
                val px = when {
                    parent.depth == 0 -> parent.x + parent.w / 2f
                    parent.dir > 0 -> parent.x + parent.w
                    else -> parent.x
                }
                val py = parent.y + parent.h / 2f
                for (ch in parent.children) {
                    val cx = if (ch.dir > 0) ch.x else ch.x + ch.w
                    val cy = ch.y + ch.h / 2f
                    val startX = if (parent.depth == 0) (if (ch.dir > 0) parent.x + parent.w else parent.x) else px
                    // A connector may cross the viewport with both nodes outside.
                    if (viewport != null && !RectF.intersects(ch.branchBounds, viewport) &&
                        (min(startX,cx) > viewport.right || max(startX,cx) < viewport.left ||
                            min(py,cy) > viewport.bottom || max(py,cy) < viewport.top)) continue
                    val dx = (cx - startX) * 0.48f
                    path.rewind()
                    path.moveTo(startX, py)
                    path.cubicTo(startX + dx, py, cx - dx, cy, cx, cy)
                    curvePaint.color = ch.branchColor
                    curvePaint.strokeWidth = when (parent.depth) { 0 -> 2.8f; 1 -> 1.8f; else -> 1.3f }
                    c.drawPath(path, curvePaint)
                    if (viewport == null || RectF.intersects(ch.branchBounds, viewport)) drawEdges(ch)
                }
            }
            drawEdges(root)

            // Pass 2: Nodes
            val cardBg = if (dark) 0xFF232730.toInt() else Color.WHITE
            val textNormal = if (dark) 0xFFEAEDF3.toInt() else 0xFF1F2430.toInt()
            val borderNormal = if (dark) 0xFF343A46.toInt() else 0xFFDCE2EC.toInt()

            fun drawNodes(box: NodeBox) {
                if (viewport != null && box.depth > 0 && !RectF.intersects(box.branchBounds, viewport)) return
                val r = box.rect
                if (viewport != null && !RectF.intersects(r, viewport)) {
                    for (ch in box.children) drawNodes(ch)
                    return
                }
                val rad = when (box.depth) { 0 -> 14f; 1 -> 10f; else -> 7f }
                val isHit = box in highlightSet
                val isActive = box === activeHit
                val isSel = selectedNode != null && box.node === selectedNode

                when (box.depth) {
                    0 -> {
                        fillPaint.color = if (isActive) 0xFFF59E0B.toInt() else box.branchColor
                        c.drawRoundRect(r, rad, rad, fillPaint)
                    }
                    1 -> {
                        fillPaint.color = if (isActive) 0xFFF59E0B.toInt() else box.branchColor
                        c.drawRoundRect(r, rad, rad, fillPaint)
                    }
                    else -> {
                        fillPaint.color = when {
                            isActive -> 0xFFFDE047.toInt()
                            isHit -> 0xFFFEF9C3.toInt()
                            else -> cardBg
                        }
                        c.drawRoundRect(r, rad, rad, fillPaint)
                        // Subtle colored accent bar on inner side
                        strokePaint.color = if (isHit) 0xFFF59E0B.toInt() else borderNormal
                        strokePaint.strokeWidth = if (isHit) 1.6f else 0.9f
                        c.drawRoundRect(r, rad, rad, strokePaint)
                        fillPaint.color = box.branchColor
                        if (box.dir >= 0) tmpRect.set(r.left, r.top + 3f, r.left + 3.2f, r.bottom - 3f)
                        else tmpRect.set(r.right - 3.2f, r.top + 3f, r.right, r.bottom - 3f)
                        c.drawRoundRect(tmpRect, 1.6f, 1.6f, fillPaint)
                    }
                }

                // Crisp selection halo when selected in edit mode
                if (isSel) {
                    tmpRect.set(r)
                    tmpRect.inset(-3.2f, -3.2f)
                    strokePaint.color = 0x3A3B66F5
                    strokePaint.strokeWidth = 5.5f
                    c.drawRoundRect(tmpRect, rad + 3f, rad + 3f, strokePaint)

                    tmpRect.set(r)
                    tmpRect.inset(-1.8f, -1.8f)
                    strokePaint.color = if (dark) 0xFF60A5FA.toInt() else 0xFF2563EB.toInt()
                    strokePaint.strokeWidth = 2.2f
                    c.drawRoundRect(tmpRect, rad + 1.8f, rad + 1.8f, strokePaint)
                }

                // Text
                val padX = when (box.depth) { 0 -> 20f; 1 -> 14f; else -> 11f }
                val padY = when (box.depth) { 0 -> 12f; 1 -> 8.5f; else -> 6.5f }
                val tp = box.textLayout.paint
                tp.color = when {
                    box.depth <= 1 -> Color.WHITE
                    isHit -> 0xFF1F2430.toInt()
                    else -> textNormal
                }
                c.save()
                c.translate(r.left + padX, r.top + padY)
                box.textLayout.draw(c)
                c.restore()

                // Labels
                if (box.node.labels.isNotEmpty()) {
                    var lx = r.left + padX
                    val ly = r.bottom - 14f
                    badgeText.textSize = 8.5f
                    val shown = box.node.labels.take(3)
                    for (lbl in shown) {
                        val lw = badgeText.measureText(lbl) + 8f
                        fillPaint.color = if (box.depth <= 1) 0x33FFFFFF else ((box.branchColor and 0xFFFFFF) or 0x22000000)
                        tmpRect.set(lx, ly, lx + lw, ly + 11.5f)
                        c.drawRoundRect(tmpRect, 4f, 4f, fillPaint)
                        badgeText.color = if (box.depth <= 1) Color.WHITE else box.branchColor
                        c.drawText(lbl, lx + lw / 2f, ly + 8.8f, badgeText)
                        lx += lw + 4f
                    }
                    if (box.node.labels.size > 3) {
                        val extraLbl = "+${box.node.labels.size - 3}"
                        val lw = badgeText.measureText(extraLbl) + 8f
                        fillPaint.color = if (box.depth <= 1) 0x33FFFFFF else ((box.branchColor and 0xFFFFFF) or 0x22000000)
                        tmpRect.set(lx, ly, lx + lw, ly + 11.5f)
                        c.drawRoundRect(tmpRect, 4f, 4f, fillPaint)
                        badgeText.color = if (box.depth <= 1) Color.WHITE else box.branchColor
                        c.drawText(extraLbl, lx + lw / 2f, ly + 8.8f, badgeText)
                    }
                }

                // Note indicator badge
                if (box.node.note.isNotEmpty()) {
                    val nx = r.right - 11f
                    val ny = r.top + padY + 6.5f
                    fillPaint.color = 0xFFF59E0B.toInt()
                    c.drawCircle(nx, ny, 6.5f, fillPaint)
                    badgeText.textSize = 8f
                    badgeText.color = Color.WHITE
                    c.drawText("注", nx, ny + 3f, badgeText)
                }

                // Folded child count pill OR quick-collapse handle on selected expanded node
                if (box.node.children.isNotEmpty() && box.depth >= 1) {
                    val cx = if (box.dir < 0) r.left - 11f else r.right + 11f
                    val cy = r.centerY()
                    if (box.node.folded) {
                        val cnt = box.foldedCount
                        fillPaint.color = box.branchColor
                        c.drawCircle(cx, cy, 8.5f, fillPaint)
                        badgeText.textSize = 8.5f
                        badgeText.color = Color.WHITE
                        c.drawText("+$cnt", cx, cy + 3f, badgeText)
                    } else if (editable && isSel) {
                        fillPaint.color = cardBg
                        c.drawCircle(cx, cy, 7.5f, fillPaint)
                        strokePaint.color = box.branchColor
                        strokePaint.strokeWidth = 1.4f
                        c.drawCircle(cx, cy, 7.5f, strokePaint)
                        badgeText.textSize = 10f
                        badgeText.color = box.branchColor
                        c.drawText("−", cx, cy + 3.4f, badgeText)
                    }
                }

                for (ch in box.children) drawNodes(ch)
            }
            drawNodes(root)
        }
    }

    // ---------------------------------------------------------------- public API

    fun setSheet(s: XMindSheet, fit: Boolean = true) {
        sheet = s
        searchQuery = ""
        searchHits.clear(); searchHitSet.clear(); searchIndex = -1
        if (selectedNode != null && !s.root.contains(selectedNode!!)) {
            selectedNode = null
        }
        rebuildLayout(fit = fit)
    }

    fun selectNode(node: XMindNode?, focus: Boolean = false) {
        selectedNode = node
        if (focus && node != null) focusNode(node)
        invalidate()
    }

    fun refreshLayout(fit: Boolean = false, focusNode: XMindNode? = null) {
        rebuildLayout(fit = fit)
        if (focusNode != null) focusNode(focusNode)
    }

    fun focusNode(node: XMindNode) {
        val box = allBoxes.firstOrNull { it.node === node || it.node.id == node.id } ?: return
        focusBox(box)
    }

    fun isNodeVisible(node: XMindNode): Boolean = allBoxes.any { it.node === node }

    fun searchStatus(): Pair<Int, Int> = (if (searchHits.isEmpty()) 0 else searchIndex + 1) to searchHits.size

    fun setAllFolded(folded: Boolean) {
        val r = sheet?.root ?: return
        fun walk(n: XMindNode, depth: Int) {
            if (depth >= 1 && n.children.isNotEmpty()) n.folded = folded
            for (c in n.children) walk(c, depth + 1)
        }
        walk(r, 0)
        rebuildLayout(fit = true)
    }

    fun fitToScreen() {
        if (width == 0 || height == 0 || mapBounds.isEmpty) return
        scroller.forceFinished(true)
        val pad = 20 * density
        val sx = (width - pad * 2) / mapBounds.width().coerceAtLeast(100f)
        val sy = (height - pad * 2) / mapBounds.height().coerceAtLeast(100f)
        scale = min(sx, sy).coerceIn(0.2f, 3.5f)
        offX = width / 2f - mapBounds.centerX() * scale
        offY = height / 2f - mapBounds.centerY() * scale
        fitDone = true
        invalidate()
    }

    fun search(q: String): Pair<Int, Int> {
        searchQuery = q.trim()
        searchHits.clear(); searchHitSet.clear(); searchIndex = -1
        if (searchQuery.isNotEmpty()) {
            val lq = searchQuery.lowercase()
            for (b in allBoxes) {
                if (b.node.title.lowercase().contains(lq) ||
                    b.node.note.lowercase().contains(lq) ||
                    b.node.labels.any { it.lowercase().contains(lq) }
                ) {
                    searchHits.add(b)
                    searchHitSet.add(b)
                }
            }
            if (searchHits.isNotEmpty()) {
                searchIndex = 0
                focusBox(searchHits[0])
            }
        }
        invalidate()
        return (if (searchHits.isEmpty()) 0 else searchIndex + 1) to searchHits.size
    }

    fun nextSearch(delta: Int): Pair<Int, Int> {
        if (searchHits.isEmpty()) return 0 to 0
        searchIndex = (searchIndex + delta + searchHits.size) % searchHits.size
        focusBox(searchHits[searchIndex])
        invalidate()
        return (searchIndex + 1) to searchHits.size
    }

    private fun focusBox(b: NodeBox) {
        if (width == 0 || height == 0) return
        val targetScale = max(scale, 1.15f).coerceAtMost(5f)
        scale = targetScale
        val tx = width / 2f - b.rect.centerX() * scale
        val ty = height / 2f - b.rect.centerY() * scale
        scroller.forceFinished(true)
        scroller.startScroll(offX.roundToInt(), offY.roundToInt(), (tx - offX).roundToInt(), (ty - offY).roundToInt(), 240)
        postInvalidateOnAnimation()
    }

    private fun rebuildLayout(fit: Boolean) {
        val s = sheet ?: return
        rootBox = computeTree(s.root, balancedLayout, allBoxes)
        mapBounds.setEmpty()
        for (b in allBoxes) { if (mapBounds.isEmpty) mapBounds.set(b.rect) else mapBounds.union(b.rect) }
        mapBounds.inset(-44f, -44f)
        if (selectedNode != null && allBoxes.none { it.node === selectedNode }) {
            selectedNode = null
        }
        if (searchQuery.isNotEmpty()) search(searchQuery)
        if (fit && width > 0 && height > 0) fitToScreen() else invalidate()
        onLayoutChanged?.invoke()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!fitDone && rootBox != null) fitToScreen()
    }

    override fun onDraw(canvas: Canvas) {
        val bg = UiKit.color(context, R.color.desk)
        canvas.drawColor(bg)
        val root = rootBox ?: return
        val lum = 0.299 * Color.red(bg) + 0.587 * Color.green(bg) + 0.114 * Color.blue(bg)
        val dark = lum < 110
        canvas.save()
        canvas.translate(offX, offY)
        canvas.scale(scale, scale)
        viewport.set(-offX/scale, -offY/scale, (width-offX)/scale, (height-offY)/scale)
        viewport.inset(-36f,-36f) // badges, selection halo and connection widths
        drawTree(canvas, root, dark, searchHitSet, searchHits.getOrNull(searchIndex), selectedNode, editable, drawScratch, viewport)
        canvas.restore()
    }

    // ---------------------------------------------------------------- touch & zoom

    private fun hitNodeBoxAt(sx: Float, sy: Float, padX: Float = 8f, padY: Float = 6f): NodeBox? {
        val wx = (sx - offX) / scale
        val wy = (sy - offY) / scale
        for (i in allBoxes.lastIndex downTo 0) {
            val b = allBoxes[i]
            if (wx >= b.x-padX && wx < b.x+b.w+padX && wy >= b.y-padY && wy < b.y+b.h+padY) return b
        }
        return null
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scroller.forceFinished(true)
                velocity?.recycle(); velocity = VelocityTracker.obtain()
                gStart = e.eventTime; gMoved = 0f; gScaled = false; gPanStarted = false
                gStartX = e.x; gStartY = e.y
                lpFired = false
                removeCallbacks(longPressRunnable)
                if (editable) {
                    val hit = hitNodeBoxAt(e.x, e.y)
                    lpNode = hit?.node
                    if (lpNode != null) {
                        lpX = e.x; lpY = e.y
                        postDelayed(longPressRunnable, 420L)
                    }
                }
                resetBaseline(e, -1)
                velocity?.addMovement(e)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(longPressRunnable)
                lpNode = null
                gPanStarted = true
                resetBaseline(e, -1)
                velocity?.addMovement(e)
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                val g = centroid(e, -1) ?: return true
                val cnt = g[3].toInt()
                if (cnt != gCount) { resetBaseline(e, -1); return true }
                val dx = g[0] - gCx; val dy = g[1] - gCy
                gMoved += abs(dx) + abs(dy)
                if (gMoved > 10 * density) {
                    removeCallbacks(longPressRunnable)
                    lpNode = null
                }
                if (!lpFired) {
                    if (!gPanStarted && (cnt >= 2 || gMoved > 6 * density)) {
                        gPanStarted = true
                        gCx = g[0]; gCy = g[1]; gSpan = g[2]
                        return true
                    }
                    if (!gPanStarted) return true
                    offX += dx; offY += dy
                    if (cnt >= 2 && gSpan > 8 * density && g[2] > 8 * density) {
                        val f = g[2] / gSpan
                        val ns = (scale * f).coerceIn(0.15f, 8f)
                        val rf = ns / scale
                        offX = g[0] - (g[0] - offX) * rf
                        offY = g[1] - (g[1] - offY) * rf
                        scale = ns; gScaled = true
                    }
                    gCx = g[0]; gCy = g[1]; gSpan = g[2]
                    invalidate()
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                removeCallbacks(longPressRunnable)
                resetBaseline(e, e.getPointerId(e.actionIndex))
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                lpNode = null
                if (!lpFired) {
                    val dur = e.eventTime - gStart
                    if (!gScaled && dur < 280 && gMoved < 18 * density) {
                        handleTap(gStartX, gStartY, e.eventTime)
                    } else if (gPanStarted && !gScaled) {
                        velocity?.let { v ->
                            v.computeCurrentVelocity(1000)
                            val vx = v.xVelocity; val vy = v.yVelocity
                            if (hypot(vx, vy) > 350) {
                                scroller.fling(offX.toInt(), offY.toInt(), vx.toInt(), vy.toInt(), -400000, 400000, -400000, 400000)
                                postInvalidateOnAnimation()
                            }
                        }
                    }
                }
                lpFired = false
                gPanStarted = false
                releaseVelocity()
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                lpNode = null
                lpFired = false
                releaseVelocity()
            }
        }
        return true
    }

    private fun releaseVelocity() {
        velocity?.recycle()
        velocity = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(longPressRunnable)
        releaseVelocity()
    }

    private fun handleTap(sx: Float, sy: Float, now: Long) {
        val wx = (sx - offX) / scale
        val wy = (sy - offY) / scale

        // 1. Check fold / unfold badge hit first (for collapsed pills or selected node's collapse handle)
        for (b in allBoxes.asReversed()) {
            if (b.depth >= 1 && b.node.children.isNotEmpty() && (b.node.folded || (editable && b.node === selectedNode))) {
                val r = b.rect
                val cx = if (b.dir < 0) r.left - 11f else r.right + 11f
                val cy = r.centerY()
                if (hypot(wx - cx, wy - cy) <= 15f) {
                    if (editable && onNodeFoldChanged != null) {
                        onNodeFoldChanged?.invoke(b.node)
                    } else {
                        b.node.folded = !b.node.folded
                        rebuildLayout(fit = false)
                        onNodeFoldChanged?.invoke(b.node)
                    }
                    return
                }
            }
        }

        // 2. Check node body hit
        val padX = if (editable) 8f else 20f
        for (b in allBoxes.asReversed()) {
            val r = b.rect
            val hitRect = RectF(r).apply { inset(-padX, -8f) }
            if (hitRect.contains(wx, wy)) {
                val nearNote = b.node.note.isNotEmpty() && wx >= r.right - 22f
                if (editable) {
                    if (nearNote) {
                        selectedNode = b.node
                        onNodeSelected?.invoke(b.node)
                        invalidate()
                        onNodeNoteTap?.invoke(b.node)
                        return
                    }
                    if (b.node === selectedNode && b.node === lastTappedNode && now - lastNodeTapTime < 380L) {
                        lastNodeTapTime = 0L
                        onNodeDoubleTap?.invoke(b.node)
                        return
                    }
                    selectedNode = b.node
                    lastTappedNode = b.node
                    lastNodeTapTime = now
                    onNodeSelected?.invoke(b.node)
                    invalidate()
                    return
                } else {
                    if (nearNote || (b.node.children.isEmpty() && b.node.note.isNotEmpty())) {
                        onNodeNoteTap?.invoke(b.node)
                        return
                    }
                    if (b.node.children.isNotEmpty() && b.depth >= 1) {
                        b.node.folded = !b.node.folded
                        rebuildLayout(fit = false)
                        return
                    }
                    if (b.node.note.isNotEmpty()) { onNodeNoteTap?.invoke(b.node); return }
                    return
                }
            }
        }

        // 3. Tap on empty background -> clear selection (if editable) or double-tap to fit whole map
        if (editable && selectedNode != null) {
            selectedNode = null
            lastTappedNode = null
            onNodeSelected?.invoke(null)
            invalidate()
        }
        if (now - lastTapTime < 300) {
            fitToScreen()
            lastTapTime = 0L
        } else {
            lastTapTime = now
        }
    }

    private fun centroid(e: MotionEvent, excludeId: Int): FloatArray? {
        var sx = 0f; var sy = 0f; var c = 0
        for (i in 0 until e.pointerCount) {
            val id = e.getPointerId(i)
            if (id == excludeId || (e.actionMasked == MotionEvent.ACTION_POINTER_UP && i == e.actionIndex)) continue
            sx += e.getX(i); sy += e.getY(i); c++
        }
        if (c == 0) return null
        sx /= c; sy /= c
        var span = 0f
        for (i in 0 until e.pointerCount) {
            val id = e.getPointerId(i)
            if (id == excludeId || (e.actionMasked == MotionEvent.ACTION_POINTER_UP && i == e.actionIndex)) continue
            span += hypot(e.getX(i) - sx, e.getY(i) - sy)
        }
        return floatArrayOf(sx, sy, span / c, c.toFloat())
    }

    private fun resetBaseline(e: MotionEvent, excludeId: Int) {
        val g = centroid(e, excludeId) ?: return
        gCx = g[0]; gCy = g[1]; gSpan = g[2]; gCount = g[3].toInt()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            offX = scroller.currX.toFloat(); offY = scroller.currY.toFloat()
            postInvalidateOnAnimation()
        }
    }
}
