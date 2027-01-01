package com.inknote.app.ui

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.inknote.app.Prefs
import com.inknote.app.R

internal object DocumentRotation {
    fun read(id: String?) = if (id == null) 0 else Prefs.getInt("viewTurn.$id", 0).mod(4)

    fun save(id: String?, turns: Int) {
        if (id != null) Prefs.putInt("viewTurn.$id", turns.mod(4))
    }
}

internal fun ActionPanel.rotationItem(host: Activity, id: String?, viewport: DocumentViewport,
                                      changed: (Int) -> Unit = {}) {
    val current = viewport.turns
    fun dp(n: Int) = UiKit.dp(host, n.toFloat())
    val brand = UiKit.color(host, R.color.brand)
    val ink = UiKit.color(host, R.color.icon)
    val muted = UiKit.color(host, R.color.icon_dim)
    val block = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        background = UiKit.roundBg(UiKit.color(host, R.color.desk), dp(14).toFloat())
        setPadding(dp(5), dp(6), dp(5), dp(4))
    }
    val header = LinearLayout(host).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(7), dp(2), dp(7), dp(3))
    }
    header.addView(TextView(host).apply {
        text = "旋转文件"
        textSize = 13f
        paint.isFakeBoldText = true
        setTextColor(ink)
    }, LinearLayout.LayoutParams(0, -2, 1f))
    header.addView(TextView(host).apply {
        text = host.getString(R.string.rotation_current, current * 90)
        textSize = 12f
        setTextColor(muted)
    })
    block.addView(header)
    val row = LinearLayout(host)
    fun option(label: String, description: String, icon: Int, delta: Int, mirror: Boolean = false) {
        val tile = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            contentDescription = description
            isFocusable = true
            background = UiKit.rippleRound(host, android.graphics.Color.TRANSPARENT, 10f)
            isEnabled = delta != 0 || current != 0
            if (!isEnabled) alpha = .4f
            addView(ImageView(host).apply {
                setImageResource(icon)
                if (mirror) scaleX = -1f
                imageTintList = ColorStateList.valueOf(brand)
            }, dp(22), dp(22))
            addView(TextView(host).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 12f
                setTextColor(ink)
                setPadding(0, dp(4), 0, 0)
            })
            setOnClickListener {
                dismiss()
                val turns = if (delta == 0) 0 else (current + delta).mod(4)
                DocumentRotation.save(id, turns)
                viewport.turns = turns
                changed(turns)
            }
        }
        row.addView(tile, LinearLayout.LayoutParams(0, dp(56), 1f))
    }
    option("左转", "向左旋转 90°", R.drawable.ic_rotate_file, -1, true)
    option("右转", "向右旋转 90°", R.drawable.ic_rotate_file, 1)
    option("180°", "旋转 180°", R.drawable.ic_turn_half, 2)
    option("还原", "恢复原方向", R.drawable.ic_note_file, 0)
    block.addView(row)
    content(block)
}

internal class DocumentViewport(context: Context) : FrameLayout(context) {
    var onTurn: ((Int) -> Unit)? = null
    var turns = 0
        set(value) {
            val angle = value.mod(4)
            if (field == angle) return
            field = angle
            onTurn?.invoke(angle)
            requestLayout()
            invalidate()
        }

    constructor(content: View, id: String?) : this(content.context) {
        turns = DocumentRotation.read(id)
        content.layoutParams?.let { layoutParams = it }
        addView(content, LayoutParams(-1, -1))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val swap = turns % 2 != 0
        getChildAt(0)?.measure(MeasureSpec.makeMeasureSpec(if (swap) h else w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(if (swap) w else h, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val content = getChildAt(0) ?: return
        content.pivotX = 0f
        content.pivotY = 0f
        content.rotation = turns * 90f
        content.translationX = if (turns == 1 || turns == 2) width.toFloat() else 0f
        content.translationY = if (turns >= 2) height.toFloat() else 0f
        content.layout(0, 0, content.measuredWidth, content.measuredHeight)
    }
}

internal fun View.matrixTo(other: View, matrix: Matrix = Matrix()): Matrix {
    matrix.reset()
    transformMatrixToGlobal(matrix)
    other.transformMatrixToLocal(matrix)
    return matrix
}

internal fun View.boundsIn(other: View, rect: RectF = RectF(0f,0f,width.toFloat(),height.toFloat())) =
    RectF().also { matrixTo(other).mapRect(it, rect) }

internal fun View.pointIn(other: View, x: Float, y: Float): PointF {
    val point = floatArrayOf(x, y)
    matrixTo(other).mapPoints(point)
    return PointF(point[0], point[1])
}
