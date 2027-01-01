package com.inknote.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import com.inknote.app.App
import com.inknote.app.Prefs
import com.inknote.app.R
import com.inknote.app.ink.ImageCache
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.ink.PageRenderer
import com.inknote.app.model.ImageItem
import com.inknote.app.model.Page
import com.inknote.app.model.Stroke
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal class CanvasMiniMap(ctx: Context) :
    LinearLayout(ctx), ViewTreeObserver.OnPreDrawListener {
    private fun dp(n: Int) = UiKit.dp(context, n.toFloat())
    private var expanded = Prefs.getInt("boardMiniMap", 1) == 1
    private var board: InkCanvasView? = null
    private val brand get() = UiKit.color(context, R.color.brand)
    private val map = MapSurface(ctx)
    private val mapFrame = DocumentViewport(ctx).apply { addView(map) }
    private val fit = UiKit.iconBtn(ctx, R.drawable.ic_focus, "显示全部内容", 36f, 8f) {
        board?.takeUnless { it.inputInProgress }?.fitInfiniteContent()
    }.apply { imageTintList = ColorStateList.valueOf(brand) }
    private val zoom = UiKit.pillText(ctx, "") {
        val cv = board ?: return@pillText
        cv.viewPosition()?.let { pos -> cv.centerInfiniteAt(pos.x, pos.y, resetZoom = true) }
    }.apply {
        tooltipText = "恢复 100% 缩放"
        setTextColor(brand)
        isSingleLine = true
        fontFeatureSettings = "tnum"
        textSize = 12f
        paint.isFakeBoldText = true
        minHeight = 0
        setPadding(dp(2), 0, dp(2), 0)
        background = UiKit.rippleRound(ctx, UiKit.color(ctx, R.color.tool_sel), 14f)
    }
    private val toggle = UiKit.iconBtn(ctx, R.drawable.ic_mini_map, "展开小地图", 36f, 8f) {
        expanded = !expanded
        Prefs.putInt("boardMiniMap", if (expanded) 1 else 0)
        updateControls()
    }
    private var percent = -1

    init {
        orientation = VERTICAL
        visibility = GONE
        isClickable = true
        setPadding(dp(3), dp(3), dp(3), dp(3))
        elevation = dp(4).toFloat()
        addView(mapFrame, LayoutParams(dp(172), dp(100)))
        val controls = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER
            addView(fit, LayoutParams(dp(36), dp(36)))
            addView(zoom, LayoutParams(dp(56), dp(28)))
            addView(toggle, LayoutParams(dp(36), dp(36)))
        }
        addView(controls, LayoutParams(-1, dp(36)))
        toggle.imageTintList = ColorStateList.valueOf(brand)
        updateControls()
    }

    private fun updateControls() {
        mapFrame.visibility = if (expanded) VISIBLE else GONE
        if (!expanded) map.reset()
        toggle.setImageResource(if (expanded) R.drawable.ic_map_fold else R.drawable.ic_mini_map)
        toggle.contentDescription = if (expanded) "收起小地图" else "展开小地图"
        toggle.tooltipText = toggle.contentDescription
        zoom.layoutParams = LayoutParams(dp(56), dp(28)).apply {
            val gap = if (expanded) dp(11) else 0
            marginStart = gap
            marginEnd = gap
        }
        background = UiKit.roundBg(UiKit.color(context, R.color.bar), dp(if (expanded) 16 else 22).toFloat(),
            UiKit.color(context, R.color.bar_line), dp(1))
    }

    fun bind(canvas: InkCanvasView?, turns: Int = 0) {
        mapFrame.turns = turns
        if (board === canvas) return
        board = canvas
        map.reset()
        visibility = if (canvas == null) GONE else VISIBLE
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        viewTreeObserver.removeOnPreDrawListener(this)
        if (isVisible) viewTreeObserver.addOnPreDrawListener(this) else map.reset()
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(this)
        map.reset()
        super.onDetachedFromWindow()
    }

    override fun onPreDraw(): Boolean {
        val cv = board ?: return true
        val pct = (cv.zoomRatio() * 100).roundToInt()
        if (pct != percent) {
            percent = pct
            zoom.text = context.getString(R.string.board_map_zoom, pct)
            zoom.contentDescription = "缩放 $pct%，点击恢复 100%"
        }
        if (expanded) map.sync(cv)
        return true
    }

    private inner class MapSurface(ctx: Context) : View(ctx) {
        private val d = resources.displayMetrics.density
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val dots get() = UiKit.color(context, R.color.icon_dim)
        private val viewport = RectF()
        private val visible = RectF()
        private val world = RectF()
        private val box = RectF()
        private val target = RectF()
        private var page: Page? = null
        private var version = -1
        private var preview: MapPreview? = null
        private var pending = false
        private var generation = 0
        private var ratio = 0f
        private var pointer = -1
        private var downX = 0f
        private var downY = 0f
        private var grabX = 0f
        private var grabY = 0f
        private var dragging = false

        init {
            background = UiKit.roundBg(UiKit.color(ctx, R.color.desk), dp(13).toFloat())
            clipToOutline = true
            isClickable = true
            contentDescription = "小地图，点击定位或拖动视野框"
        }

        private val refresh = Runnable {
            val cv = board ?: return@Runnable
            val source = page ?: return@Runnable
            pending = false
            if (!isShown || cv.inputInProgress) return@Runnable
            val snapshot = try { cv.snapshotPage(0) } catch (_: OutOfMemoryError) { null } ?: return@Runnable
            val token = generation
            val dir = cv.dir
            version = source.version
            pending = true
            App.bg {
                val image = try {
                    MapPreview.render(snapshot, dir)
                } catch (_: OutOfMemoryError) {
                    null
                } catch (_: Exception) {
                    null
                }
                App.ui {
                    if (generation != token) return@ui
                    pending = false
                    if (source.version == version) preview = image
                    invalidate()
                }
            }
        }

        fun reset() {
            removeCallbacks(refresh)
            generation++
            pending = false
            preview = null
            version = -1
            page = null
            viewport.setEmpty()
            ratio = 0f
            finishDrag()
        }

        fun sync(cv: InkCanvasView) {
            if (!cv.infiniteViewport(visible)) return
            val current = cv.notebook?.pages?.firstOrNull() ?: return
            if (page !== current) {
                reset()
                page = current
            }
            if (viewport != visible) {
                viewport.set(visible)
                invalidate()
            }
            if (version == current.version || pending || cv.inputInProgress) return
            if (current.items.isEmpty()) {
                preview = null
                version = current.version
                invalidate()
            } else {
                pending = true
                postDelayed(refresh, if (version == -1) 0L else 120L)
            }
        }

        private fun project(rect: RectF, result: RectF) {
            result.set((rect.left - world.left) * ratio, (rect.top - world.top) * ratio,
                (rect.right - world.left) * ratio, (rect.bottom - world.top) * ratio)
        }

        private fun position() {
            val p = page ?: return
            val image = preview
            if (image != null) world.set(image.bounds)
            else world.set(0f, 0f, p.width, p.height)
            val extra = if (image == null) 1.55f else 1.12f
            val w = max(world.width(), viewport.width() * extra)
            val h = max(world.height(), viewport.height() * extra)
            world.inset((world.width() - w) / 2, (world.height() - h) / 2)
            world.union(viewport)
            ratio = min(width * .87f / world.width(), height * .82f / world.height())
            if (ratio > 0f) world.inset((world.width() - width / ratio) / 2, (world.height() - height / ratio) / 2)
        }

        override fun onDraw(canvas: Canvas) {
            if (viewport.isEmpty) return
            if (pointer < 0) position()
            if (ratio <= 0f) return
            ink.style = Paint.Style.FILL
            ink.color = dots
            ink.alpha = 63
            var y = height / 2f % (10 * d)
            while (y < height) {
                var x = width / 2f % (10 * d)
                while (x < width) {
                    canvas.drawCircle(x, y, .65f * d, ink)
                    x += 10 * d
                }
                y += 10 * d
            }
            preview?.let {
                project(it.bounds, target)
                ink.color = Color.WHITE
                canvas.drawBitmap(it.bitmap, null, target, ink)
            }
            project(viewport, box)
            val r = min(4f * d, min(box.width(), box.height()) / 4)
            ink.color = brand
            ink.alpha = if (pointer < 0) 28 else 50
            canvas.drawRoundRect(box, r, r, ink)
            ink.style = Paint.Style.STROKE
            ink.strokeWidth = 3.5f * d
            ink.color = UiKit.color(context, R.color.bar)
            canvas.drawRoundRect(box, r, r, ink)
            ink.strokeWidth = 1.7f * d
            ink.color = brand
            canvas.drawRoundRect(box, r, r, ink)
            if (min(box.width(), box.height()) < 5 * d) {
                ink.style = Paint.Style.FILL
                canvas.drawCircle(box.centerX(), box.centerY(), 2.5f * d, ink)
            }
        }

        private fun finishDrag() {
            if (pointer < 0) return
            pointer = -1
            parent?.requestDisallowInterceptTouchEvent(false)
            invalidate()
        }

        private fun center(x: Float, y: Float) {
            board?.centerInfiniteAt(world.left + x.coerceIn(0f, width.toFloat()) / ratio,
                world.top + y.coerceIn(0f, height.toFloat()) / ratio)
        }

        override fun performClick(): Boolean {
            super.performClick()
            if (ratio > 0f && pointer >= 0) center(downX, downY) else fit.performClick()
            return true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (ratio <= 0f || board?.inputInProgress != false) return true
                    pointer = event.getPointerId(0)
                    downX = event.x
                    downY = event.y
                    dragging = false
                    val inside = box.contains(downX, downY)
                    grabX = if (inside) downX - box.centerX() else 0f
                    grabY = if (inside) downY - box.centerY() else 0f
                    parent?.requestDisallowInterceptTouchEvent(true)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> { finishDrag(); return true }
                MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(event.actionIndex) != pointer) return true
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> Unit
                else -> return true
            }
            val i = event.findPointerIndex(pointer)
            if (i < 0) return true
            val x = event.getX(i)
            val y = event.getY(i)
            if (abs(x - downX) + abs(y - downY) > slop) dragging = true
            if (dragging) center(x - grabX, y - grabY)
            if (event.actionMasked != MotionEvent.ACTION_MOVE) {
                if (!dragging) performClick()
                finishDrag()
            }
            return true
        }
    }
}

internal class MapPreview(val bitmap: Bitmap, val bounds: RectF) {
    companion object {
        fun render(page: Page, dir: File? = null): MapPreview? {
            val area = PageRenderer.visibleContentBounds(page, cacheText = false)
            if (area.isEmpty) return null
            val scale = 480f / max(area.width(), area.height())
            if (scale <= 0f || !scale.isFinite()) return null
            val w = (area.width() * scale).roundToInt().coerceIn(1, 480)
            val h = (area.height() * scale).roundToInt().coerceIn(1, 480)
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            if (PageRenderer.isDark(page.bgColor)) canvas.drawColor(page.bgColor)
            canvas.scale(w / area.width(), h / area.height())
            canvas.translate(-area.left, -area.top)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val path = Path()
            for (item in page.items) {
                if (!page.isVisible(item)) continue
                when (item) {
                    is Stroke -> {
                        if (item.count == 0) continue
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = max(item.width, 1.8f / scale)
                        paint.color = item.color
                        val pts = item.points
                        if (item.count == 1) {
                            canvas.drawPoint(pts[0], pts[1], paint)
                            continue
                        }
                        path.rewind()
                        path.moveTo(pts[0], pts[1])
                        val step = (item.count / 128).coerceAtLeast(1)
                        for (i in 1 until item.count - 1 step step) path.lineTo(pts[3*i], pts[3*i+1])
                        path.lineTo(pts[pts.size-3], pts[pts.size-2])
                        canvas.drawPath(path, paint)
                    }
                    is ImageItem -> {
                        paint.style = Paint.Style.FILL
                        val size = max(item.rect.width(), item.rect.height()) * scale
                        val thumb = if (dir != null && size >= 12f) ImageCache.thumbnail(File(dir, item.fileName)) else null
                        if (thumb != null) {
                            paint.color = Color.WHITE
                            canvas.drawBitmap(thumb, null, item.rect, paint)
                        } else {
                            paint.color = 0xffa1bfce.toInt()
                            canvas.drawRect(item.rect, paint)
                        }
                    }
                    else -> PageRenderer.drawItem(canvas, item, null, forExport = true)
                }
            }
            bitmap.setHasMipMap(true)
            return MapPreview(bitmap, area)
        }
    }
}
