package com.inknote.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Spannable
import android.text.method.ArrowKeyMovementMethod
import android.text.method.MovementMethod
import android.text.style.ClickableSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.inknote.app.R
import com.inknote.app.Prefs
import com.inknote.app.ink.WritingFollow
import com.inknote.app.model.Page

object UiKit {

    val INK_COLORS = intArrayOf(
        0xFF1F2430.toInt(), 0xFF5C6470.toInt(), 0xFF2563EB.toInt(), 0xFF1E3A8A.toInt(),
        0xFFDC2626.toInt(), 0xFFEA580C.toInt(), 0xFF16A34A.toInt(), 0xFF0D9488.toInt(),
        0xFF7C3AED.toInt(), 0xFFDB2777.toInt(), 0xFFCA8A04.toInt(), 0xFFFFFFFF.toInt(),
    )

    val HL_COLORS = intArrayOf(
        0x78FFE14D.toInt(), 0x786EE7B7.toInt(), 0x787DD3FC.toInt(), 0x78FDA4AF.toInt(),
        0x78C4B5FD.toInt(), 0x78FDBA74.toInt(), 0x78CBD5E1.toInt(), 0x78FCA5A5.toInt(),
    )

    val TAPE_COLORS = intArrayOf(
        0xFFF59E0B.toInt(), 0xFF3B82F6.toInt(), 0xFF10B981.toInt(),
        0xFFEC4899.toInt(), 0xFF8B5CF6.toInt(), 0xFF64748B.toInt(),
        0xFFFFE39B.toInt(), 0xFF9BDAD6.toInt(),
    )

    val PAPER_COLORS = listOf(
        Page.PAPER_WHITE to "纯白",
        Page.PAPER_CREAM to "米黄",
        Page.PAPER_GRAY to "浅灰",
        Page.PAPER_DARK to "深色",
        Page.PAPER_GREEN to "黑板",
    )

    fun dp(ctx: Context, v: Float): Int = (v * ctx.resources.displayMetrics.density).toInt()
    fun dpF(ctx: Context, v: Float): Float = v * ctx.resources.displayMetrics.density

    fun writingFollowControl(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(ctx).apply {
            text="自动跟随书写"
            textSize=15f
            paint.isFakeBoldText=true
            setTextColor(color(ctx,R.color.icon))
        })
        addView(TextView(ctx).apply {
            text="靠近左右边缘继续向外写时，画布缓慢平移。停笔即停。"
            textSize=12f
            setTextColor(color(ctx,R.color.icon_dim))
            setPadding(0,dp(ctx,4f),0,dp(ctx,10f))
        })
        addView(ctx.settingChoices(WritingFollow.entries.map { it.label },Prefs.writingFollow.ordinal) {
            Prefs.writingFollow=WritingFollow.entries[it]
        })
    }

    fun color(ctx: Context, id: Int): Int = Palette.current.colors[id] ?: ContextCompat.getColor(ctx, id)

    fun roundBg(fill: Int, radiusPx: Float, strokeColor: Int = 0, strokePx: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radiusPx
            if (strokePx > 0) setStroke(strokePx, strokeColor)
        }

    fun rippleRound(ctx: Context, fill: Int, radiusDp: Float, strokeColor: Int = 0, strokeDp: Float = 0f): RippleDrawable {
        val bg = roundBg(fill, dpF(ctx, radiusDp), strokeColor, dp(ctx, strokeDp))
        return RippleDrawable(ColorStateList.valueOf((color(ctx,R.color.brand) and 0xffffff) or 0x22000000), bg, roundBg(Color.WHITE, dpF(ctx, radiusDp)))
    }

    fun iconBtn(
        ctx: Context,
        @DrawableRes icon: Int,
        desc: String,
        sizeDp: Float = 38f,
        padDp: Float = 7f,
        onClick: (View) -> Unit,
    ): ImageButton = ImageButton(ctx).apply {
        val sz = dp(ctx, sizeDp)
        val pad = dp(ctx, padDp)
        layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginStart = dp(ctx, 2f); marginEnd = dp(ctx, 2f)
        }
        setPadding(pad, pad, pad, pad)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(color(ctx, R.color.icon))
        contentDescription = desc
        tooltipText = desc
        background = rippleRound(ctx, Color.TRANSPARENT, 10f)
        setOnClickListener(onClick)
    }

    fun dividerV(ctx: Context, heightDp: Float = 26f): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(dp(ctx, 1f), dp(ctx, heightDp)).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginStart = dp(ctx, 6f); marginEnd = dp(ctx, 6f)
        }
        setBackgroundColor(color(ctx, R.color.bar_line))
    }

    fun pillText(ctx: Context, text: String, onClick: ((View) -> Unit)? = null): TextView = TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTextColor(color(ctx, R.color.icon))
        gravity = Gravity.CENTER
        setPadding(dp(ctx, 12f), dp(ctx, 6f), dp(ctx, 12f), dp(ctx, 6f))
        background = rippleRound(ctx, color(ctx, R.color.bar), 20f)
        minHeight = dp(ctx, 36f)
        if (onClick != null) setOnClickListener(onClick)
    }

    fun isNightMode(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    /** Preserves full text selection handles while still dispatching link clicks on quick tap. */
    fun selectableLinkMovementMethod(ctx: Context): MovementMethod = object : ArrowKeyMovementMethod() {
        private val slop = dpF(ctx, 10f)
        private var downX = 0f
        private var downY = 0f
        override fun onTouchEvent(widget: TextView, buffer: Spannable, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = event.x; downY = event.y }
                MotionEvent.ACTION_UP -> {
                    if (kotlin.math.abs(event.x - downX) < slop && kotlin.math.abs(event.y - downY) < slop) {
                        val layout = widget.layout
                        if (layout != null) {
                            val x = event.x - widget.totalPaddingLeft + widget.scrollX
                            val y = (event.y - widget.totalPaddingTop + widget.scrollY).toInt()
                            if (y >= 0 && y < layout.height) {
                                val line = layout.getLineForVertical(y)
                                if (x >= layout.getLineLeft(line) && x <= layout.getLineRight(line)) {
                                    val off = layout.getOffsetForHorizontal(line, x)
                                    val links = buffer.getSpans(off, off, ClickableSpan::class.java)
                                    if (links.isNotEmpty()) {
                                        super.onTouchEvent(widget, buffer, event)
                                        links[0].onClick(widget)
                                        return true
                                    }
                                }
                            }
                        }
                    }
                }
            }
            return super.onTouchEvent(widget, buffer, event)
        }
    }

    fun applySystemBarInsets(root: View, includeIme: Boolean = false) {
        val types = if (includeIme) {
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime()
        } else {
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(types)
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }
}

enum class ToolGlyph(val label: String) {
    PEN("钢笔"), BALLPOINT("圆珠笔"),
    PENCIL("铅笔"),
    HIGHLIGHTER("荧光"),
    TAPE("胶带"),
    LASER("激光"),
    ERASER("橡皮"),
    LASSO("套索"),
    IMAGE("图片"),
    TEXT("文字"),
    HAND("浏览"), CASE("笔盒"),
}

/**
 * Custom-drawn distinctive upright tool button (GoodNotes / Notein / Apple PencilKit inspired).
 * Shows an unmistakable realistic tip/glyph colored with the tool's live ink color + micro label.
 */
class ToolButtonView(
    ctx: Context,
    val glyph: ToolGlyph,
    onClick: (View) -> Unit,
) : View(ctx) {

    var iconOnly = false
    var caseTool: String? = null
        set(value) { if (field != value) { field = value; invalidate() } }
    var accentColor: Int = 0xFF1F2430.toInt()
        set(v) { if (field != v) { field = v; invalidate() } }
    var isPicked: Boolean = false
        set(v) { if (field != v) { field = v; isSelected = v; invalidate() } }

    private val d = ctx.resources.displayMetrics.density
    private val pFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val pDash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(3.2f * d, 2.6f * d), 0f)
    }
    private val pText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 9.5f * d
    }
    private val path = Path()
    private val rect = RectF()

    init {
        layoutParams = LinearLayout.LayoutParams((44 * d).toInt(), (48 * d).toInt()).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginStart = (2 * d).toInt(); marginEnd = (2 * d).toInt()
        }
        isClickable = true
        isFocusable = true
        contentDescription = glyph.label
        tooltipText = glyph.label
        background = UiKit.rippleRound(ctx, Color.TRANSPARENT, 10f)
        setOnClickListener(onClick)
    }

    private fun solidAccent(): Int {
        val c = if (Color.alpha(accentColor) < 255) (accentColor or 0xFF000000.toInt()) else accentColor
        // If pure white ink is picked on light bar, darken outline slightly when drawing body
        return c
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2f
        val iconColor = UiKit.color(context, R.color.icon)
        val dimColor = UiKit.color(context, R.color.icon_dim)
        val brand = UiKit.color(context, R.color.brand)

        if (isPicked) {
            pFill.color = UiKit.color(context, R.color.tool_sel)
            rect.set(d, d, w - d, h - d)
            c.drawRoundRect(rect, 12*d, 12*d, pFill)
            pStroke.color = (brand and 0xffffff) or 0x40000000
            pStroke.strokeWidth = d
            c.drawRoundRect(rect, 12*d, 12*d, pStroke)
        }

        val lift = if (isPicked) -1.5f * d else 0f
        c.save()
        c.translate(0f, if (iconOnly) h / 2f - 18.5f * d else lift)
        val topY = 5f * d
        val botY = 32f * d
        val midY = (topY + botY) / 2f

        when (glyph) {
            ToolGlyph.BALLPOINT -> {
                pFill.color = iconColor
                c.drawRoundRect(cx-4*d,topY+3*d,cx+4*d,botY-6*d,2*d,2*d,pFill)
                pFill.color = solidAccent()
                c.drawRect(cx-3*d,topY+5*d,cx+3*d,botY-9*d,pFill)
                c.drawCircle(cx,botY-d,1.5f*d,pFill)
                c.drawRect(cx-1.4f*d,botY-6*d,cx+1.4f*d,botY-2*d,pFill)
                c.drawRect(cx-2*d,topY,cx+2*d,topY+3*d,pFill)
            }
            ToolGlyph.PEN -> drawFountainPen(c, cx, topY, botY, iconColor)
            ToolGlyph.PENCIL -> drawPencil(c, cx, topY, botY, iconColor)
            ToolGlyph.HIGHLIGHTER -> drawHighlighter(c, cx, topY, botY, iconColor)
            ToolGlyph.TAPE -> drawTape(c, cx, midY, iconColor)
            ToolGlyph.LASER -> drawLaser(c, cx, topY, botY, iconColor)
            ToolGlyph.ERASER -> drawEraser(c, cx, midY, iconColor)
            ToolGlyph.LASSO -> drawLasso(c, cx, midY, if (isPicked) brand else iconColor)
            ToolGlyph.IMAGE -> drawImage(c, cx, midY, if (isPicked) brand else iconColor)
            ToolGlyph.TEXT -> drawTextTool(c, cx, midY, if (isPicked) brand else iconColor)
            ToolGlyph.HAND -> drawHand(c, cx, midY, if (isPicked) brand else iconColor)
            ToolGlyph.CASE -> {
                pStroke.color = if (isPicked) brand else iconColor
                pStroke.strokeWidth = 1.5f * d
                rect.set(cx - 10*d, midY - 7*d, cx + 10*d, midY + 7*d)
                c.drawRoundRect(rect, 3*d, 3*d, pStroke)
                for (j in -1..1) c.drawLine(cx + j*5*d, midY - 3*d, cx + j*5*d, midY + 3*d, pStroke)
            }
        }
        c.restore()

        if (iconOnly) return
        pText.color = if (isPicked) brand else dimColor
        pText.isFakeBoldText = isPicked
        c.drawText(caseTool ?: glyph.label, cx, h - 5.5f * d, pText)
    }

    private fun drawFountainPen(c: Canvas, cx: Float, top: Float, bot: Float, outline: Int) {
        val ink = solidAccent()
        val nibBot = top + 14.5f * d
        // Fountain pen metallic nib (pointed diamond silhouette)
        path.rewind()
        path.moveTo(cx, top)
        path.lineTo(cx + 5.2f * d, top + 8.5f * d)
        path.lineTo(cx + 3.4f * d, nibBot)
        path.lineTo(cx - 3.4f * d, nibBot)
        path.lineTo(cx - 5.2f * d, top + 8.5f * d)
        path.close()
        pFill.color = 0xFFD9DEE8.toInt()
        c.drawPath(path, pFill)
        pStroke.color = outline; pStroke.strokeWidth = 1.15f * d
        c.drawPath(path, pStroke)

        // Ink slit + breather hole (signature fountain pen detail!)
        pStroke.color = outline; pStroke.strokeWidth = 1.0f * d
        c.drawLine(cx, top + 0.8f * d, cx, top + 7.5f * d, pStroke)
        pFill.color = ink
        c.drawCircle(cx, top + 8.2f * d, 1.5f * d, pFill)

        // Metallic gold/silver ring collar
        rect.set(cx - 4.4f * d, nibBot, cx + 4.4f * d, nibBot + 2.6f * d)
        pFill.color = 0xFF94A3B8.toInt()
        c.drawRoundRect(rect, 1f * d, 1f * d, pFill)

        // Colored barrel below collar
        path.rewind()
        path.moveTo(cx - 4.4f * d, nibBot + 2.6f * d)
        path.lineTo(cx + 4.4f * d, nibBot + 2.6f * d)
        path.lineTo(cx + 5.6f * d, bot)
        path.lineTo(cx - 5.6f * d, bot)
        path.close()
        pFill.color = ink
        c.drawPath(path, pFill)
        pStroke.color = if (ink == Color.WHITE) outline else 0x33000000
        pStroke.strokeWidth = 1f * d
        c.drawPath(path, pStroke)
    }

    private fun drawPencil(c: Canvas, cx: Float, top: Float, bot: Float, outline: Int) {
        val bodyColor = solidAccent()
        val woodBot = top + 11.5f * d
        // Sharpened beige wood cone
        path.rewind()
        path.moveTo(cx, top)
        path.lineTo(cx + 5.4f * d, woodBot)
        path.lineTo(cx - 5.4f * d, woodBot)
        path.close()
        pFill.color = 0xFFF2CFA0.toInt()
        c.drawPath(path, pFill)

        // Graphite point tip
        path.rewind()
        path.moveTo(cx, top)
        path.lineTo(cx + 2.2f * d, top + 4.8f * d)
        path.lineTo(cx - 2.2f * d, top + 4.8f * d)
        path.close()
        pFill.color = 0xFF2B2F36.toInt()
        c.drawPath(path, pFill)

        // Hexagonal barrel with 3 facets
        rect.set(cx - 5.4f * d, woodBot, cx + 5.4f * d, bot)
        pFill.color = bodyColor
        c.drawRect(rect, pFill)
        // Center lighter facet sheen
        pFill.color = 0x30FFFFFF
        c.drawRect(cx - 1.8f * d, woodBot, cx + 1.8f * d, bot, pFill)
        // Outer outline + wood scallops
        pStroke.color = outline; pStroke.strokeWidth = 1.15f * d
        path.rewind()
        path.moveTo(cx, top)
        path.lineTo(cx + 5.4f * d, woodBot)
        path.lineTo(cx + 5.4f * d, bot)
        path.lineTo(cx - 5.4f * d, bot)
        path.lineTo(cx - 5.4f * d, woodBot)
        path.close()
        c.drawPath(path, pStroke)
        // Facet lines
        pStroke.strokeWidth = 0.85f * d
        c.drawLine(cx - 1.8f * d, woodBot, cx - 1.8f * d, bot, pStroke)
        c.drawLine(cx + 1.8f * d, woodBot, cx + 1.8f * d, bot, pStroke)
        c.drawLine(cx - 5.4f * d, woodBot, cx + 5.4f * d, woodBot, pStroke)
    }

    private fun drawHighlighter(c: Canvas, cx: Float, top: Float, bot: Float, outline: Int) {
        val neon = solidAccent()
        // Broad slanted chisel nib!
        val nibBot = top + 9.5f * d
        path.rewind()
        path.moveTo(cx - 4.2f * d, top + 3.2f * d)
        path.lineTo(cx + 4.2f * d, top)
        path.lineTo(cx + 4.6f * d, nibBot)
        path.lineTo(cx - 4.6f * d, nibBot)
        path.close()
        pFill.color = neon
        c.drawPath(path, pFill)
        pStroke.color = outline; pStroke.strokeWidth = 1.1f * d
        c.drawPath(path, pStroke)

        // Beveled gray/white plastic collar
        val colBot = nibBot + 5.5f * d
        path.rewind()
        path.moveTo(cx - 5.2f * d, nibBot)
        path.lineTo(cx + 5.2f * d, nibBot)
        path.lineTo(cx + 7.4f * d, colBot)
        path.lineTo(cx - 7.4f * d, colBot)
        path.close()
        pFill.color = 0xFFE5E9F0.toInt()
        c.drawPath(path, pFill)
        c.drawPath(path, pStroke)

        // Chunky highlighter body
        rect.set(cx - 7.4f * d, colBot, cx + 7.4f * d, bot)
        pFill.color = neon
        c.drawRect(rect, pFill)
        c.drawRect(rect, pStroke)
        // Bright center stripe
        pFill.color = 0x55FFFFFF
        c.drawRect(cx - 2.4f * d, colBot + 1f * d, cx + 2.4f * d, bot - 1f * d, pFill)
    }

    private fun drawTape(c: Canvas, cx: Float, cy: Float, outline: Int) {
        val col = solidAccent()
        c.save()
        c.rotate(-18f, cx, cy)
        rect.set(cx - 10.5f * d, cy - 5.2f * d, cx + 10.5f * d, cy + 5.2f * d)
        pFill.color = col
        c.drawRoundRect(rect, 2.5f * d, 2.5f * d, pFill)
        // Diagonal white stripes
        pStroke.color = 0xAAFFFFFF.toInt(); pStroke.strokeWidth = 2.0f * d
        var x = cx - 8f * d
        while (x <= cx + 8f * d) {
            c.drawLine(x - 1.5f * d, cy + 4f * d, x + 2.5f * d, cy - 4f * d, pStroke)
            x += 5.2f * d
        }
        pStroke.color = outline; pStroke.strokeWidth = 1.1f * d
        c.drawRoundRect(rect, 2.5f * d, 2.5f * d, pStroke)
        c.restore()
    }

    private fun drawLaser(c: Canvas, cx: Float, top: Float, bot: Float, outline: Int) {
        val dotY = top + 5.5f * d
        // Glowing red halo
        pFill.color = 0x33EF4444
        c.drawCircle(cx, dotY, 6.2f * d, pFill)
        pFill.color = 0x66EF4444
        c.drawCircle(cx, dotY, 3.8f * d, pFill)
        pFill.color = 0xFFEF4444.toInt()
        c.drawCircle(cx, dotY, 2.1f * d, pFill)
        // Sleek pointer barrel below
        pStroke.color = 0x88EF4444.toInt(); pStroke.strokeWidth = 1.2f * d
        c.drawLine(cx, dotY + 3.5f * d, cx, top + 14.5f * d, pStroke)
        path.rewind()
        path.moveTo(cx - 2.6f * d, top + 14.5f * d)
        path.lineTo(cx + 2.6f * d, top + 14.5f * d)
        path.lineTo(cx + 4.2f * d, bot)
        path.lineTo(cx - 4.2f * d, bot)
        path.close()
        pFill.color = 0xFF334155.toInt()
        c.drawPath(path, pFill)
        pStroke.color = outline; pStroke.strokeWidth = 1.0f * d
        c.drawPath(path, pStroke)
    }

    private fun drawEraser(c: Canvas, cx: Float, cy: Float, outline: Int) {
        c.save()
        c.rotate(-35f, cx, cy)
        // Top pink rubber tip
        rect.set(cx - 8.5f * d, cy - 5.8f * d, cx - 0.5f * d, cy + 5.8f * d)
        pFill.color = 0xFFFDA4AF.toInt()
        c.drawRoundRect(rect, 2.2f * d, 2.2f * d, pFill)
        // Bottom white/blue sleeve
        rect.set(cx - 1.5f * d, cy - 5.8f * d, cx + 8.5f * d, cy + 5.8f * d)
        pFill.color = 0xFFE2E8F0.toInt()
        c.drawRoundRect(rect, 2.2f * d, 2.2f * d, pFill)
        // Outline
        rect.set(cx - 8.5f * d, cy - 5.8f * d, cx + 8.5f * d, cy + 5.8f * d)
        pStroke.color = outline; pStroke.strokeWidth = 1.25f * d
        c.drawRoundRect(rect, 2.2f * d, 2.2f * d, pStroke)
        c.drawLine(cx - 1.5f * d, cy - 5.8f * d, cx - 1.5f * d, cy + 5.8f * d, pStroke)
        c.restore()
    }

    private fun drawLasso(c: Canvas, cx: Float, cy: Float, color: Int) {
        pDash.color = color; pDash.strokeWidth = 1.7f * d
        rect.set(cx - 9.5f * d, cy - 8f * d, cx + 9.5f * d, cy + 3.5f * d)
        c.drawOval(rect, pDash)
        pStroke.color = color; pStroke.strokeWidth = 1.7f * d
        path.rewind()
        path.moveTo(cx - 3.5f * d, cy + 3.2f * d)
        path.cubicTo(cx - 5f * d, cy + 7.5f * d, cx - 1.5f * d, cy + 8.5f * d, cx - 3.5f * d, cy + 11.5f * d)
        c.drawPath(path, pStroke)
    }

    private fun drawImage(c: Canvas, cx: Float, cy: Float, color: Int) {
        pStroke.color = color; pStroke.strokeWidth = 1.5f * d
        rect.set(cx - 9f * d, cy - 7.5f * d, cx + 9f * d, cy + 7.5f * d)
        c.drawRoundRect(rect, 2.2f * d, 2.2f * d, pStroke)
        pFill.color = color
        c.drawCircle(cx - 4.2f * d, cy - 2.8f * d, 1.6f * d, pFill)
        path.rewind()
        path.moveTo(cx - 7.2f * d, cy + 6f * d)
        path.lineTo(cx - 2.2f * d, cy + 0.5f * d)
        path.lineTo(cx + 1.5f * d, cy + 3.8f * d)
        path.lineTo(cx + 4.8f * d, cy - 0.5f * d)
        path.lineTo(cx + 7.5f * d, cy + 6f * d)
        path.close()
        c.drawPath(path, pFill)
    }

    private fun drawTextTool(c: Canvas, cx: Float, cy: Float, color: Int) {
        pDash.color = color; pDash.strokeWidth = 1.1f * d
        rect.set(cx - 9.5f * d, cy - 8f * d, cx + 9.5f * d, cy + 8f * d)
        c.drawRoundRect(rect, 2.5f * d, 2.5f * d, pDash)
        pStroke.color = color; pStroke.strokeWidth = 1.8f * d
        c.drawLine(cx - 4.8f * d, cy - 4.2f * d, cx + 4.8f * d, cy - 4.2f * d, pStroke)
        c.drawLine(cx, cy - 4.2f * d, cx, cy + 4.8f * d, pStroke)
        c.drawLine(cx - 2.4f * d, cy + 4.8f * d, cx + 2.4f * d, cy + 4.8f * d, pStroke)
    }

    private fun drawHand(c: Canvas, cx: Float, cy: Float, color: Int) {
        pStroke.color = color; pStroke.strokeWidth = 1.5f * d
        // Simple clean palm & fingers
        val yB = cy + 7.5f * d
        c.drawLine(cx - 4.5f * d, cy - 4f * d, cx - 4.5f * d, cy + 2f * d, pStroke)
        c.drawLine(cx - 1.5f * d, cy - 7.5f * d, cx - 1.5f * d, cy + 1.5f * d, pStroke)
        c.drawLine(cx + 1.8f * d, cy - 6.5f * d, cx + 1.8f * d, cy + 1.5f * d, pStroke)
        c.drawLine(cx + 5f * d, cy - 3.5f * d, cx + 5f * d, cy + 2.5f * d, pStroke)
        rect.set(cx - 5.5f * d, cy - 0.5f * d, cx + 5.5f * d, yB)
        c.drawRoundRect(rect, 4f * d, 4f * d, pStroke)
    }
}

/** Circular color swatch button with a selection ring. */
class ColorDotView(ctx: Context, sizeDp: Float = 28f) : View(ctx) {
    var dotColor: Int = Color.BLACK
        set(v) { if (field != v) { field = v; invalidate() } }
    var isPicked: Boolean = false
        set(v) { if (field != v) { field = v; isSelected = v; invalidate() } }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val mark = Path()
    private val d = ctx.resources.displayMetrics.density

    init {
        val sz = (sizeDp * d).toInt()
        layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginStart = (3 * d).toInt(); marginEnd = (3 * d).toInt()
        }
        isClickable = true
        isFocusable = true
        background = UiKit.rippleRound(context, Color.TRANSPARENT, sizeDp / 2f)
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val maxR = minOf(cx, cy) - 2 * d
        val display = if (Color.alpha(dotColor) < 255) (dotColor or 0xFF000000.toInt()) else dotColor
        val r = if (isPicked) maxR - 3 * d else maxR - 1.5f * d
        fill.color = display
        c.drawCircle(cx, cy, r, fill)
        ring.strokeWidth = 1f * d
        ring.color = 0x33000000
        c.drawCircle(cx, cy, r, ring)
        if (isPicked) {
            ring.strokeWidth = 2.2f * d
            ring.color = UiKit.color(context, R.color.brand)
            c.drawCircle(cx, cy, maxR, ring)
            tick.strokeWidth = 1.9f * d
            tick.color = if (Color.luminance(display) > 0.35f) 0xff17232a.toInt() else Color.WHITE
            mark.rewind()
            mark.moveTo(cx - r * .46f, cy)
            mark.lineTo(cx - r * .12f, cy + r * .33f)
            mark.lineTo(cx + r * .46f, cy - r * .34f)
            c.drawPath(mark, tick)
        }
    }
}

/** Circular stroke-width indicator dot (like GoodNotes' 3 width slots). */
class WidthDotView(ctx: Context, sizeDp: Float = 30f) : View(ctx) {
    var radiusFraction: Float = 0.35f
        set(v) {
            val value = v.coerceIn(0.15f, 0.72f)
            if (field != value) { field = value; invalidate() }
        }
    var dotColor: Int = 0xFF2B2F36.toInt()
        set(v) { if (field != v) { field = v; invalidate() } }
    var isPicked: Boolean = false
        set(v) { if (field != v) { field = v; isSelected = v; invalidate() } }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val d = ctx.resources.displayMetrics.density

    init {
        val sz = (sizeDp * d).toInt()
        layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginStart = (2 * d).toInt(); marginEnd = (2 * d).toInt()
        }
        isClickable = true
        isFocusable = true
        background = UiKit.rippleRound(context, Color.TRANSPARENT, sizeDp / 2f)
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val maxR = minOf(cx, cy) - 1.5f * d
        val radius = maxR * radiusFraction
        if (isPicked) {
            fill.color = UiKit.color(context, R.color.brand)
            c.drawCircle(cx, cy, maxR, fill)
            fill.color = UiKit.color(context, R.color.tool_sel)
            c.drawCircle(cx, cy, maxR - 1.4f*d, fill)
        }
        // A white or translucent pen must still have visible width choices.
        val ink = dotColor or 0xff000000.toInt()
        if (Color.luminance(ink) > 0.7f) {
            fill.color = UiKit.color(context, R.color.icon_dim)
            c.drawCircle(cx, cy, radius + 0.8f*d, fill)
        }
        fill.color = ink
        c.drawCircle(cx, cy, radius, fill)
    }
}

internal fun Context.settingChoices(labels:List<String>,selected:Int,change:(Int)->Unit): RadioGroup {
    val ctx=this
    val brand=UiKit.color(ctx,R.color.brand)
    val dim=UiKit.color(ctx,R.color.icon_dim)
    val pad=UiKit.dp(ctx,3f)
    return RadioGroup(ctx).apply {
        orientation=RadioGroup.HORIZONTAL
        setPadding(pad,pad,pad,pad)
        background=UiKit.roundBg(UiKit.color(ctx,R.color.desk),UiKit.dpF(ctx,13f))
        fun highlight(index:Int) {
            for (i in 0 until childCount) {
                val b=getChildAt(i) as RadioButton
                b.setTextColor(if(index==i) brand else dim)
                b.paint.isFakeBoldText=index==i
                b.background=UiKit.rippleRound(ctx,if(index==i) UiKit.color(ctx,R.color.bar) else Color.TRANSPARENT,10f)
            }
        }
        labels.forEachIndexed { i,label ->
            addView(RadioButton(ctx).apply {
                id=View.generateViewId()
                buttonDrawable=null
                gravity=Gravity.CENTER
                setPadding(0,0,0,0)
                minWidth=0
                minimumWidth=0
                minHeight=UiKit.dp(ctx,39f)
                textSize=13f
                text=label
                isChecked=i==selected
                setOnClickListener { highlight(i);change(i) }
            },RadioGroup.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f))
        }
        highlight(selected)
    }
}
