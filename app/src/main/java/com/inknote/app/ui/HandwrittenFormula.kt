package com.inknote.app.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.*
import android.graphics.drawable.ColorDrawable
import android.text.InputFilter
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.*
import android.widget.LinearLayout.LayoutParams as Box
import androidx.core.widget.doAfterTextChanged
import com.inknote.app.App
import com.inknote.app.R
import com.inknote.app.model.FormulaInk
import com.inknote.app.model.FormulaParser
import com.inknote.app.model.Stroke
import kotlin.math.*

internal class HandwrittenFormula(
    private val host: Activity,
    private val strokes: List<Stroke> = emptyList(),
    private val turns: Int = 0,
    private val applyLine: (String) -> Unit
) : Dialog(host) {
    private fun dp(v: Int) = UiKit.dp(context,v.toFloat())
    private val brand = UiKit.color(host,R.color.brand)
    private val ink = UiKit.color(host,R.color.icon)
    private val surface = UiKit.color(host,R.color.bar)
    private val rule = UiKit.color(host,R.color.bar_line)
    private val sheet = WritingArea()
    private val choices = host.row()
    private val undo = UiKit.iconBtn(host,R.drawable.ic_undo,"撤销一笔",42f,10f) { sheet.undo() }
    private val clear = host.command("重写") { sheet.clear() }
    private val result = EditText(host).apply {
        setSingleLine()
        setTextColor(ink)
        textSize = 18f
        hint = "识别结果可修改"
        contentDescription = "手写公式识别结果"
        imeOptions = EditorInfo.IME_ACTION_DONE
        filters = arrayOf(InputFilter.LengthFilter(160))
        background = UiKit.roundBg(surface,dp(10).toFloat(),rule,dp(1))
        setPadding(dp(12),0,dp(12),0)
    }
    private val accept = host.command(if (strokes.isEmpty()) "采用" else "绘图") { submit() }.apply {
        setTextColor(surface)
        background = UiKit.rippleRound(host,brand,18f)
    }
    private var version = 0
    private var updating = false
    private val scan = Runnable {
        val revision = version
        val snapshot = sheet.lines.toList()
        App.bg {
            val values = runCatching { FormulaInk.candidates(snapshot) }.getOrDefault(emptyList())
            App.ui {
                if (version != revision || !isShowing || host.isDestroyed) return@ui
                choices.removeAllViews()
                for (s in values) {
                    choices.addView(host.pill(s) { choose(s) }.apply {
                        setTextColor(brand)
                        maxWidth = dp(200)
                        isSingleLine = true
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        background = UiKit.rippleRound(context,UiKit.color(host,R.color.tool_sel),16f)
                    },Box(-2,dp(34)).apply { marginEnd = dp(6) })
                }
                choose(values.firstOrNull().orEmpty())
                if (values.isEmpty()) result.error = "未识别出函数，请重写或输入"
            }
        }
    }

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.setDimAmount(.28f)
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        val box = host.column().apply {
            background = UiKit.roundBg(surface,dp(20).toFloat())
            setPadding(dp(16),dp(6),dp(16),dp(12))
        }
        val top = host.row()
        top.addView(TextView(host).apply {
            text = "手写函数"
            textSize = 18f
            setTextColor(ink)
            paint.isFakeBoldText = true
        },Box(0,-2,1f))
        top.addView(undo)
        top.addView(clear)
        top.addView(host.command("取消") { dismiss() })
        box.addView(top,-1,dp(48))
        box.addView(TextView(host).apply {
            text = "每次写一个函数，字符间稍留空隙，指数写在右上角。"
            textSize = 13f
            setTextColor(UiKit.color(host,R.color.icon_dim))
            setPadding(0,0,0,dp(8))
        })
        box.addView(sheet,Box(-1,0,1f))
        box.addView(HorizontalScrollView(host).apply {
            isHorizontalScrollBarEnabled = false
            addView(choices,FrameLayout.LayoutParams(-2,-1))
        },-1,dp(45))
        val bottom = host.row()
        bottom.addView(result,Box(0,dp(44),1f))
        bottom.addView(accept,Box(dp(70),dp(40)).apply { marginStart = dp(8) })
        box.addView(bottom)
        setContentView(box)
        result.doAfterTextChanged {
            if (!updating) {
                version++
                sheet.removeCallbacks(scan)
            }
            accept.isEnabled = !it.isNullOrBlank()
            accept.alpha = if (accept.isEnabled) 1f else .4f
        }
        result.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) { submit(); true } else false
        }
        result.setOnFocusChangeListener { _, focused ->
            if (focused && result.length() != 0) result.setSelection(result.length())
        }
        setOnDismissListener {
            version++
            sheet.removeCallbacks(scan)
        }
        changed()
    }

    override fun onStart() {
        super.onStart()
        val frame = Rect()
        host.window.decorView.getWindowVisibleDisplayFrame(frame)
        window?.setLayout(min(dp(760),frame.width()-dp(20)),min(dp(420),frame.height()-dp(18)))
    }

    private fun choose(value: String) {
        updating = true
        result.error = null
        result.setText(value)
        result.setSelection(result.length())
        updating = false
    }
    private fun submit() {
        val value = result.text.toString().trim()
        if (value.startsWith("x=")) {
            result.error = "目前支持 y=f(x)，请改写成关于 x 的函数"
            return
        }
        try {
            FormulaParser(value).parse()
        } catch (ex: Exception) {
            result.error = ex.message ?: "请核对公式"
            return
        }
        dismiss()
        applyLine(value)
    }

    private fun changed() {
        version++
        sheet.removeCallbacks(scan)
        clear.isEnabled = sheet.lines.isNotEmpty()
        undo.isEnabled = clear.isEnabled
        undo.alpha = if (undo.isEnabled) 1f else .35f
        clear.alpha = undo.alpha
        choices.removeAllViews()
        choose("")
        if (sheet.lines.isNotEmpty()) sheet.postDelayed(scan,180)
    }

    private inner class WritingArea : View(host) {
        val lines = mutableListOf<FloatArray>()
        private val active = arrayListOf<Float>()
        private var pointer = -1
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = dp(3).toFloat()
        }
        private val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = rule
            strokeWidth = resources.displayMetrics.density
            pathEffect = DashPathEffect(floatArrayOf(dp(6).toFloat(),dp(4).toFloat()),0f)
        }
        private val path = Path()
        private var initialized = false

        init {
            background = UiKit.roundBg(UiKit.color(host,R.color.sidebar),dp(12).toFloat(),rule,dp(1))
            clipToOutline = true
            contentDescription = "手写函数区域"
        }

        override fun onSizeChanged(w: Int,h: Int,oldw: Int,oldh: Int) {
            if (w <= 0 || h <= 0) return
            if (!initialized && strokes.isNotEmpty()) {
                val bounds = RectF()
                for (s in strokes) bounds.union(s.bounds)
                val rotation = Matrix().apply { setRotate(turns*90f) }
                rotation.mapRect(bounds)
                val scale = min(w*.84f/max(bounds.width(),.01f),h*.74f/max(bounds.height(),.01f))
                rotation.postTranslate(-bounds.centerX(),-bounds.centerY())
                rotation.postScale(scale,scale)
                rotation.postTranslate(w*.5f,h*.5f)
                for (s in strokes) {
                    if (s.count == 0) continue
                    val n = min(4096,s.count)
                    lines.add(FloatArray(n*2) { k ->
                        val i = (k/2L*(s.count-1)/max(1,n-1)).toInt()*3
                        s.points[i+k%2]
                    }.also { rotation.mapPoints(it) })
                }
                changed()
            } else if (initialized && oldw > 0 && oldh > 0) {
                val scale = min(w.toFloat()/oldw,h.toFloat()/oldh)
                for (i in lines.indices) {
                    val old = lines[i]
                    lines[i] = FloatArray(old.size) { j ->
                        if (j%2 == 0) (old[j]-oldw*.5f)*scale+w*.5f else (old[j]-oldh*.5f)*scale+h*.5f
                    }
                }
            }
            initialized = true
            redrawPath()
        }

        private fun redrawPath() {
            path.rewind()
            for (line in lines) {
                path.moveTo(line[0],line[1])
                if (line.size == 2) path.lineTo(line[0]+.1f,line[1])
                for (i in 2 until line.size step 2) path.lineTo(line[i],line[i+1])
            }
            invalidate()
        }

        fun clear() {
            lines.clear()
            redrawPath()
            changed()
        }

        fun undo() {
            if (lines.isNotEmpty()) lines.removeAt(lines.lastIndex)
            redrawPath()
            changed()
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawLine(dp(12).toFloat(),height*.72f,width-dp(12).toFloat(),height*.72f,guide)
            canvas.drawPath(path,pen)
            if (lines.isEmpty() && active.isEmpty()) {
                guide.textAlign = Paint.Align.CENTER
                guide.textSize = dp(28).toFloat()
                guide.color = UiKit.color(host,R.color.icon_dim)
                guide.alpha = 112
                canvas.drawText("y = x² + 1",width*.5f,height*.54f,guide)
                guide.color = rule
            }
        }

        private fun add(x: Float,y: Float) {
            if (active.size >= 8192) return
            if (active.isEmpty()) path.moveTo(x,y) else {
                if (hypot(x-active[active.size-2],y-active.last()) < 1f) return
                path.lineTo(x,y)
            }
            active.add(x)
            active.add(y)
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                if (lines.size >= 96) {
                    host.notice("每次最多识别 96 笔")
                    return false
                }
                result.clearFocus()
                version++
                removeCallbacks(scan)
                accept.isEnabled = false
                pointer = e.getPointerId(0)
                active.clear()
                add(e.x,e.y)
            } else if (e.actionMasked == MotionEvent.ACTION_CANCEL) {
                pointer = -1
                active.clear()
                redrawPath()
                changed()
            } else {
                val index = e.findPointerIndex(pointer)
                if (index < 0) return true
                when (e.actionMasked) {
                    MotionEvent.ACTION_MOVE -> {
                        for (k in 0 until e.historySize) add(e.getHistoricalX(index,k),e.getHistoricalY(index,k))
                        add(e.getX(index),e.getY(index))
                    }
                    MotionEvent.ACTION_POINTER_UP,MotionEvent.ACTION_UP -> {
                        if (e.actionIndex != index) return true
                        add(e.getX(index),e.getY(index))
                        lines.add(active.toFloatArray())
                        if (active.size == 2) performClick()
                        active.clear()
                        pointer = -1
                        redrawPath()
                        changed()
                    }
                }
            }
            invalidate()
            return true
        }
    }
}
