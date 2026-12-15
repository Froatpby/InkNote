package com.inknote.app.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import com.inknote.app.R

/** Reserve positions for the current ink controls even when switching to an eraser. */
internal class PenRack(ctx: Context) : HorizontalScrollView(ctx) {
    private val strip = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        val x = UiKit.dp(ctx, 6f)
        setPadding(x, x / 2, x, x / 2)
    }
    val pens = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    val colors = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    val widths = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    private val undoLine = UiKit.dividerV(ctx)
    private val colorLine = UiKit.dividerV(ctx)
    private val widthLine = UiKit.dividerV(ctx)
    private val palmLine = UiKit.dividerV(ctx)
    private var showColors = true
    private var showWidths = true
    private lateinit var undo: View
    private lateinit var redo: View
    private lateinit var handle: View
    private lateinit var case: ToolButtonView
    private lateinit var palm: View
    private lateinit var palette: View
    private lateinit var image: View
    var compactColors = false
        private set

    fun setup(drag: View, undo: View, redo: View, extra: ToolButtonView, picture: View, ink: View, touch: View) {
        this.undo = undo
        this.redo = redo
        handle = drag
        case = extra
        palm = touch
        image = picture
        palette = ink
        isFillViewport = true
        isHorizontalScrollBarEnabled = false
        setBackgroundColor(UiKit.color(context, R.color.bar))
        listOf(drag, undo, redo, undoLine, pens, case, image, colorLine, colors,
            palette, widthLine, widths, palmLine, palm).forEach(strip::addView)
        addView(strip)
    }

    fun inkOptions(color: Boolean, width: Boolean) {
        showColors = color
        showWidths = width
        requestLayout()
    }

    fun floating(on: Boolean) {
        handle.visibility = if (on) VISIBLE else GONE
        scrollTo(0, 0)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Calculate in pixels. Font scale, density rounding, and the floating grip
        // change the space left after the pinned tools, especially in split view.
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        fun View.cost(): Int {
            val lp = layoutParams as MarginLayoutParams
            val body = if (lp.width > 0) lp.width else {
                measure(free, free)
                measuredWidth
            }
            return body + lp.marginStart + lp.marginEnd
        }
        fun dp(size: Int) = UiKit.dp(context, size.toFloat())
        fun View.widthDp(size: Int) {
            val px = dp(size)
            if (layoutParams.width != px) {
                layoutParams.width = px
                forceLayout()
            }
        }
        fun View.display(visible: Boolean) { visibility = if (visible) VISIBLE else GONE }
        val pixels = MeasureSpec.getSize(widthMeasureSpec) - if (handle.visibility == VISIBLE) handle.cost() else 0
        val tight = pixels < dp(440)
        undo.widthDp(if (tight) 30 else 38)
        redo.widthDp(if (tight) 30 else 38)
        palette.widthDp(if (tight) 32 else 38)
        case.widthDp(if (tight) 36 else 44)
        for (i in 0 until pens.childCount) pens.getChildAt(i).widthDp(if (tight) 36 else 44)
        val edge = if (tight) dp(3) else maxOf(dp(6), (pixels - dp(1160)) / 2)
        strip.setPadding(edge, dp(3), edge, dp(3))
        val imageShortcut = pixels >= dp(1190)
        image.display(imageShortcut)
        val room = pixels - 2 * edge - undo.cost() - redo.cost() - undoLine.cost() -
            case.cost() - palette.cost() - (if (tight) 0 else colorLine.cost()) -
            (if (imageShortcut) image.cost() else 0)
        val preferred = when {
            pixels >= dp(950) -> 7
            pixels >= dp(780) -> 6
            pixels >= dp(650) -> 5
            else -> 4
        }
        val penWidth = pens.getChildAt(0).cost()
        val visiblePens = (room / penWidth).coerceIn(1, preferred)
        for (i in 0 until pens.childCount) pens.getChildAt(i).display(i < visiblePens)
        val hiddenPick = (visiblePens until pens.childCount).map { pens.getChildAt(it) as ToolButtonView }
            .firstOrNull { it.isPicked }
        case.isPicked = hiddenPick != null
        case.tooltipText = hiddenPick?.let { "笔盒 · 当前为${it.glyph.label}" } ?: "笔盒"
        case.contentDescription = case.tooltipText
        case.caseTool = hiddenPick?.glyph?.label
        // Preserve the order of the writing tools. An abbreviated set always
        // leaves access to all presets through the palette.
        val remaining = room - visiblePens * penWidth
        val colorWidth = colors.getChildAt(0).cost()
        val widthWidth = widths.getChildAt(0).cost()
        fun cost(c: Int, w: Int) = c * colorWidth + w * widthWidth + if (w > 0) widthLine.cost() else 0
        val (colorCount, widthCount) = when {
            cost(8, 5) <= remaining -> 8 to 5
            cost(4, 3) <= remaining -> 4 to 3
            cost(3, 3) <= remaining -> 3 to 3
            cost(3, 0) <= remaining -> 3 to 0
            else -> 0 to 0
        }
        val touch = cost(colorCount, widthCount) + palmLine.cost() + palm.cost() <= remaining
        compactColors = if (showWidths) colorCount < 8 else colorCount < 4
        val shownColors = minOf(colorCount, if (showWidths) 8 else 4)
        // Include the actual chosen slot when there are fewer shortcuts than presets.
        fun reveal(group: LinearLayout, count: Int, picked: (View) -> Boolean) {
            val selected = (count until group.childCount).firstOrNull { picked(group.getChildAt(it)) }
            val fixed = if (selected == null) count else count - 1
            for (i in 0 until group.childCount) group.getChildAt(i).display(count > 0 && (i < fixed || i == selected))
        }
        reveal(colors, shownColors) { showWidths && (it as ColorDotView).isPicked }
        reveal(widths, widthCount) { (it as WidthDotView).isPicked }
        colors.display(showColors)
        colorLine.display(showColors && !tight)
        palette.display(showColors)
        if (tight) {
            palette.setPadding(UiKit.dp(context, 5f), 0, UiKit.dp(context, 5f), 0)
        } else {
            val inset = UiKit.dp(context, 9f)
            palette.setPadding(inset, inset, inset, inset)
        }
        widths.display(showWidths && widthCount > 0)
        widthLine.display(widths.visibility == VISIBLE)
        palmLine.display(touch)
        palm.display(touch)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
