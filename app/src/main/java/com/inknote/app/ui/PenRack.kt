package com.inknote.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import com.inknote.app.R

/** Fixed cells. Changing the active tool never redistributes the strip. */
internal class PenRack(ctx: Context) : LinearLayout(ctx) {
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
    private lateinit var handle: View
    private lateinit var case: ToolButtonView
    private lateinit var palette: View
    private var dock = 0
    private var active: ToolGlyph? = null
    var compactColors = true
        private set

    fun setup(drag: View, undo: View, redo: View, extra: ToolButtonView, ink: View,
              select: (View) -> Unit, browse: (View) -> Unit) {
        this.undo = undo
        this.redo = redo
        handle = drag
        case = extra.apply { iconOnly = true }
        palette = ink
        modes.addView(UiKit.iconBtn(context,R.drawable.ic_lasso,"套索",42f,9f,select))
        modes.addView(UiKit.iconBtn(context,R.drawable.ic_hand,"浏览",42f,11f,browse))
        listOf(handle,undo,redo,gaps[0],pens,case,gaps[1],colors,palette,gaps[2],widths,modes)
            .forEach(strip::addView)
        addView(strip)
        configure(0)
    }

    fun configure(position: Int) {
        dock = position
        val axis = if (dock >= 3) VERTICAL else HORIZONTAL
        for (group in listOf(strip,pens,colors,widths,modes)) group.orientation = axis
        strip.removeView(modes)
        strip.addView(modes, when(dock) { 0,1 -> strip.childCount; 2 -> 1; else -> 0 })
        refreshStyle()
        requestLayout()
    }

    fun refreshStyle() {
        background = UiKit.roundBg(UiKit.color(context,R.color.bar), if (dock < 2) 0f else dp(18).toFloat())
        gaps.forEach { it.setBackgroundColor(UiKit.color(context,R.color.bar_line)) }
        modes.background = UiKit.roundBg(UiKit.color(context,R.color.sidebar), dp(15).toFloat(),
            UiKit.color(context,R.color.bar_line),dp(1))
        highlight()
    }
    fun inkOptions(tool: ToolGlyph?, color: Int, width: Int) {
        if (tool == active && color == colorSlot && width == widthSlot) return
        if (tool != active) {
            active = tool
            highlight()
        }
        colorSlot = color
        widthSlot = width
        requestLayout()
    }
    private var colorSlot = -1
    private var widthSlot = -1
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

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val side = dock >= 3
        val floating = dock == 2
        val max = MeasureSpec.getSize(if(side) heightMeasureSpec else widthMeasureSpec)
        val length = minOf(max, when { side -> dp(764); floating -> dp(650); else -> max })
        val history = dock < 2 && length >= dp(560)
        val grip = if(floating) dp(24) else 0
        val div = if(length >= dp(620)) dp(13) else 0
        val edge = if(length >= dp(440)) dp(6) else dp(2)
        val available = length - 2*edge - 3*div - grip
        val pinned = 4 + if(history) 2 else 0 // case, palette, lasso and browse
        // At phone widths keep a color and width shortcut beside the palette.
        val reservePair = length>=dp(320) && length<dp(440) && !floating
        val cell = minOf(available / (pinned+if(reservePair) 5 else 3), dp(when {
            length >= dp(1050) -> 48
            length >= dp(800) -> 44
            length >= dp(520) -> 40
            else -> 36
        })).coerceAtLeast(1)
        val dot = minOf(cell,dp(if(length >= dp(1020)) 36 else 32))
        val extra = available - pinned*cell
        val reserve = when {
            extra >= 6*cell + 8*dot -> 8
            extra >= 4*cell + 5*dot -> 5
            extra >= 3*cell + 2*dot -> 2
            else -> 0
        }
        val count = ((extra-reserve*dot)/cell).coerceIn(minOf(3,pens.childCount),pens.childCount)
        val presets = ((extra-count*cell)/dot).coerceIn(0,13)
        val wide = when { presets>=12 -> 5; presets>=8 -> 3; presets>=4 -> 2; presets>=2 -> 1; else -> 0 }
        val hues = presets-wide
        compactColors = presets < 13
        val gap = available - (pinned+count)*cell - presets*dot
        val cross = minOf(dp(44),cell)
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
        var hidden: ToolButtonView? = null
        for(i in 0 until pens.childCount) {
            val v = pens.getChildAt(i) as ToolButtonView
            v.fit(if(i<count) cell else 0)
            if(i>=count && v.isPicked) hidden=v
        }
        case.isPicked = hidden!=null
        case.contentDescription = hidden?.let { "笔盒 · 当前为${it.glyph.label}" } ?: "笔盒"
        case.tooltipText = case.contentDescription
        case.fit(cell)
        pens.fit(count*cell)
        fun slots(group: LinearLayout,n: Int,pick: Int) {
            val fixed = if(pick>=n && pick<group.childCount) n-1 else n
            for(i in 0 until group.childCount) group.getChildAt(i).fit(if(n>0 && (i<fixed || i==pick)) dot else 0)
            group.fit(dot*n)
        }
        slots(colors,hues,colorSlot)
        slots(widths,wide,widthSlot)
        palette.fit(cell, start=if(dock>=2) gap.coerceAtLeast(0) else 0)
        for(i in 0..1) modes.getChildAt(i).fit(cell)
        modes.fit(2*cell,start=if(dock<2) gap.coerceAtLeast(0) else 0)
        val thickness = cross+dp(8)
        val w = if(side) thickness else length
        val h = if(side) length else thickness
        strip.measure(MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(h,MeasureSpec.EXACTLY))
        setMeasuredDimension(w,h)
    }
}
