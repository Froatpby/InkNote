package com.inknote.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import com.inknote.app.R

@SuppressLint("ViewConstructor")
internal class PenRack(ctx: Context, moved: () -> Unit) : LinearLayout(ctx) {
    private fun dp(n: Int) = UiKit.dp(context, n.toFloat())
    private fun group() = LinearLayout(context).apply { gravity = Gravity.CENTER }
    private val strip = group()
    private val modes = group()
    val pens = group()
    val colors = group()
    val widths = group()
    private val gaps = List(3) { View(ctx) }
    private lateinit var undo: View
    private lateinit var redo: View
    private val handle = FloatingRackGrip(this, moved)
    private lateinit var palette: View
    private var dock = 0
    private var active: ToolGlyph? = null
    private var hiddenPens = false
    private var fixedCount = 0
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    fun setup(undo: View, redo: View, ink: View,
              select: (View) -> Unit, browse: (View) -> Unit) {
        this.undo = undo
        this.redo = redo
        palette = ink
        modes.addView(UiKit.iconBtn(context,R.drawable.ic_lasso,"套索",42f,9f,select))
        modes.addView(UiKit.iconBtn(context,R.drawable.ic_hand,"浏览",42f,11f,browse))
        listOf(handle,undo,redo,gaps[0],pens,gaps[1],colors,palette,gaps[2],widths,modes)
            .forEach(strip::addView)
        addView(strip)
        configure(0)
    }

    fun arrange(buttons: List<ToolButtonView>, fixed: Int) {
        fixedCount = fixed
        pens.removeAllViews()
        for (button in buttons) {
            button.iconOnly = true
            pens.addView(button)
        }
        requestLayout()
    }

    fun configure(position: Int) {
        dock = position
        updateAxis()
        strip.removeView(modes)
        strip.addView(modes, when(dock) { 0,1 -> strip.childCount; 2 -> 1; else -> 0 })
        refreshStyle()
        requestLayout()
    }

    private val sideDock get() = if (dock != 2) dock else when (handle.edge) {
        RackEdge.LEFT -> 3
        RackEdge.RIGHT -> 4
        else -> 2
    }

    fun updateAxis() {
        val axis = if (sideDock >= 3) VERTICAL else HORIZONTAL
        if (strip.orientation == axis) return
        for (group in listOf(strip, pens, colors, widths, modes)) group.orientation = axis
        requestLayout()
    }

    fun placeFloating() {
        if (dock == 2) handle.position()
    }

    fun refreshStyle() {
        val scene = Themes.current
        val surface = UiKit.color(context,R.color.bar)
        background = UiKit.roundBg(if (dock < 2) surface else scene?.panel(surface) ?: surface,
            if (dock < 2) 0f else dp(scene?.radius ?: 18).toFloat())
        gaps.forEach { it.setBackgroundColor(UiKit.color(context,R.color.bar_line)) }
        modes.background = UiKit.roundBg(UiKit.color(context,R.color.sidebar), dp(15).toFloat(),
            UiKit.color(context,R.color.bar_line),dp(1))
        highlight()
    }
    fun inkOptions(tool: ToolGlyph?, color: Int) {
        if (tool == active && color == colorSlot) return
        if (tool != active) {
            active = tool
            highlight()
        }
        colorSlot = color
        requestLayout()
    }
    private var colorSlot = -1
    private fun highlight() {
        val selected = when {
            active == ToolGlyph.LASSO -> 0
            active == ToolGlyph.HAND -> 1
            else -> -1
        }
        for (i in 0 until modes.childCount) {
            val v = modes.getChildAt(i) as ImageButton
            v.isSelected = selected == i
            v.imageTintList = ColorStateList.valueOf(UiKit.color(context, if(v.isSelected) R.color.bar else R.color.icon))
            val fill = if(v.isSelected) UiKit.color(context,R.color.brand) else Color.TRANSPARENT
            v.background = UiKit.rippleRound(context,fill,12f).apply { setLayerInset(0,dp(2),dp(2),dp(2),dp(2)) }
        }
    }

    fun showOptions(anchor: View, content: View, finishInput: (() -> Unit)? = null): PopupWindow {
        val gap = dp(8)
        val frame = Rect().also { getWindowVisibleDisplayFrame(it) }
        val screen = IntArray(2).also { getLocationOnScreen(it) }
        val rack = IntArray(2).also { getLocationInWindow(it) }
        val button = IntArray(2).also { anchor.getLocationInWindow(it) }
        frame.offset(rack[0] - screen[0], rack[1] - screen[1])
        frame.inset(gap, gap)
        val wrap = ScrollView(context).apply {
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = UiKit.roundBg(UiKit.color(context,R.color.bar),dp(14).toFloat(),
                UiKit.color(context,R.color.bar_line),dp(1))
            clipToOutline = true
            addView(content)
        }
        fun atMost(size: Int) = MeasureSpec.makeMeasureSpec(size.coerceAtLeast(1), MeasureSpec.AT_MOST)
        wrap.measure(atMost(frame.width()), atMost(frame.height()))
        val w = wrap.measuredWidth
        val h = wrap.measuredHeight
        val x = when (sideDock) {
            3 -> rack[0] + width + gap
            4 -> rack[0] - w - gap
            else -> button[0] + (anchor.width - w) / 2
        }
        val below = rack[1] + height + gap
        val y = when {
            sideDock >= 3 -> button[1] + (anchor.height - h) / 2
            below + h <= frame.bottom -> below
            else -> rack[1] - h - gap
        }
        val left = x.coerceIn(frame.left, maxOf(frame.left, frame.right - w))
        val start = if (layoutDirection == LAYOUT_DIRECTION_RTL) rootView.width - left - w else left
        return PopupWindow(wrap,w,h,true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            elevation = gap.toFloat()
            val top = y.coerceIn(frame.top, maxOf(frame.top, frame.bottom - h))
            inputMethodMode = if (finishInput != null) PopupWindow.INPUT_METHOD_NEEDED else PopupWindow.INPUT_METHOD_NOT_NEEDED
            if (finishInput != null) {
                softInputMode = android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                setOnDismissListener {
                    ViewCompat.setOnApplyWindowInsetsListener(anchor, null)
                    finishInput()
                }
            }
            showAtLocation(anchor, Gravity.TOP or Gravity.START, start, top)
            if (finishInput != null) avoidKeyboard(anchor, start, top, frame.top)
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!hiddenPens) return
        val d = resources.displayMetrics.density
        val x = strip.left + palette.right - 7 * d
        val y = strip.top + palette.top + 7 * d
        badge.color = UiKit.color(context, R.color.brand)
        canvas.drawCircle(x, y, 5.5f * d, badge)
        badge.color = UiKit.color(context, R.color.bar)
        badge.strokeWidth = 1.4f * d
        canvas.drawLine(x - 2.5f*d, y, x + 2.5f*d, y, badge)
        canvas.drawLine(x, y - 2.5f*d, x, y + 2.5f*d, badge)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val side = sideDock >= 3
        val floating = dock == 2
        val max = MeasureSpec.getSize(if(side) heightMeasureSpec else widthMeasureSpec)
        val activePen = (0 until pens.childCount).indexOfFirst { pens.getChildAt(it).isSelected }
        val requested = fixedCount + if (activePen >= fixedCount) 1 else 0
        val capacity = minOf(pens.childCount, fixedCount + 1)
        val length = minOf(max, when {
            side -> dp(386 + capacity * 40)
            floating -> dp(398 + capacity * 36)
            else -> max
        })
        val history = dock < 2 && length >= dp(560)
        val grip = if(floating) dp(30) else 0
        val div = if(length >= dp(620)) dp(if (history) 13 else 10) else 0
        val edge = if(length >= dp(440)) dp(6) else dp(2)
        val available = length - 2*edge - 3*div - grip
        val pinned = 3 + if(history) 2 else 0
        val reservePair = length>=dp(320) && length<dp(440) && !floating
        val preferredCell = minOf(available / (pinned+if(reservePair) 5 else 3), dp(when {
            length >= dp(1050) -> 48
            length >= dp(800) -> 44
            length >= dp(520) -> 40
            else -> 36
        })).coerceAtLeast(1)
        val target = 4 + widths.childCount
        val tools = pinned + requested
        val preferredDot = minOf(preferredCell,dp(if(length >= dp(1020)) 36 else 32))
        val cell = if (side && !floating) preferredCell else minOf(preferredCell, maxOf(dp(36), (available-target*preferredDot)/tools))
        val dot = if (side && !floating) preferredDot else minOf(preferredDot, maxOf(dp(30), (available-tools*cell)/target))
        val extra = available - pinned*cell
        val reserve = when {
            extra >= 6*cell + target*dot -> target
            extra >= 4*cell + 5*dot -> 5
            extra >= 3*cell + 4*dot -> 4
            extra >= 3*cell + 2*dot -> 2
            else -> 0
        }
        val count = ((extra-reserve*dot)/cell).coerceIn(minOf(3,requested),requested)
        val total = if (side || floating) target else widths.childCount + colors.childCount
        val presets = ((extra-count*cell)/dot).coerceIn(0,total)
        val wide = minOf(widths.childCount, (presets-1).coerceAtLeast(0))
        val hues = presets-wide
        hiddenPens = count < pens.childCount
        val label = if (hiddenPens) "更多笔具、颜色与粗细" else "颜色与粗细"
        if (palette.contentDescription != label) {
            palette.contentDescription = label
            palette.tooltipText = label
        }
        val room = available - (pinned+count)*cell
        val step = minOf(cell, room / maxOf(1, presets)).coerceAtLeast(dot)
        val gap = (room - presets*step).coerceAtLeast(0)
        val cross = minOf(dp(44),preferredCell)
        strip.forceLayout()
        fun View.fit(main: Int, breadth: Int = cross, start: Int = 0, end: Int = 0) {
            visibility = if(main>0) VISIBLE else GONE
            if(main<=0) return
            val lp = layoutParams as LayoutParams
            lp.width = if(side) breadth else main
            lp.height = if(side) main else breadth
            lp.gravity = Gravity.CENTER
            lp.setMargins(if(side) 0 else start,if(side) start else 0,if(side) 0 else end,if(side) end else 0)
            lp.marginStart = lp.leftMargin
            lp.marginEnd = lp.rightMargin
            forceLayout()
        }
        strip.setPadding(if(side) dp(4) else edge,if(side) edge else dp(4),
            if(side) dp(4) else edge,if(side) edge else dp(4))
        handle.fit(grip)
        undo.fit(if(history) cell else 0)
        redo.fit(if(history) cell else 0)
        gaps.forEachIndexed { i, v ->
            val inset = (div-dp(1))/2
            v.fit(if(div>0) dp(1) else 0,dp(22),inset,div-inset-dp(1))
            if(i==0 && !history && div>0) v.alpha = 0f else v.alpha = 1f
        }
        fun slots(group: LinearLayout,n: Int,pick: Int, size: Int) {
            val fixed = if(pick>=n && pick<group.childCount) n-1 else n
            for(i in 0 until group.childCount) group.getChildAt(i).fit(if(n>0 && (i<fixed || i==pick)) size else 0)
            group.fit(size*n)
        }
        slots(pens,count,activePen,cell)
        slots(colors,hues,colorSlot,step)
        slots(widths,wide,-1,step)
        palette.fit(cell, start=if(dock>=2) gap else 0)
        for(i in 0..1) modes.getChildAt(i).fit(cell)
        modes.fit(2*cell,start=if(dock<2) gap else 0)
        val thickness = cross+dp(8)
        val w = if(side) thickness else length
        val h = if(side) length else thickness
        strip.measure(MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(h,MeasureSpec.EXACTLY))
        setMeasuredDimension(w,h)
    }
}
