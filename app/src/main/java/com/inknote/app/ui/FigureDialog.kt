package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipboardManager
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.ColorDrawable
import android.text.InputFilter
import android.view.*
import android.widget.*
import android.widget.LinearLayout.LayoutParams as Box
import androidx.core.widget.doAfterTextChanged
import com.inknote.app.R
import com.inknote.app.model.*
import org.json.JSONObject
import kotlin.math.min
import kotlin.math.roundToInt

internal class FigureDialog(
    private val host: Activity, private val kind: String, private val original: JSONObject?,
    private val formula: String? = null,
    private val save: (JSONObject) -> Unit
) : Dialog(host) {
    private val theme = Palette.current
    private val brand = theme[R.color.brand]
    private val bar = theme[R.color.bar]
    private val tone = theme[R.color.icon]
    private val dim = theme[R.color.icon_dim]
    private val line = theme[R.color.bar_line]
    private val soft = theme[R.color.tool_sel]
    private fun dp(n: Int) = UiKit.dp(context,n.toFloat())
    private val wide = context.resources.configuration.screenWidthDp >= 820
    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun label(value: String, sp: Int = 13, color: Int = dim) = TextView(context).apply {
        text = value
        textSize = sp.toFloat()
        setTextColor(color)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0,dp(4),0,dp(4))
    }
    private fun field(value: String, desc: String) = EditText(context).apply {
        textSize = 15f
        setTextColor(tone)
        setHintTextColor(dim)
        setSingleLine()
        setText(value)
        contentDescription = desc
        background = UiKit.roundBg(bar,dp(10).toFloat(),line,dp(1))
        setPadding(dp(10),dp(7),dp(10),dp(7))
        minHeight = dp(41)
    }
    private fun chip(value: String, click: () -> Unit) = host.pill(value, click).apply {
        isSingleLine = true
        background = UiKit.rippleRound(context,soft,12f)
        setTextColor(brand)
        setPadding(dp(12),0,dp(12),0)
        layoutParams = Box(-2,dp(36)).apply { marginEnd = dp(6) }
    }
    private fun strip(row: View) = HorizontalScrollView(context).apply {
        addView(row)
        isHorizontalScrollBarEnabled = false
        setPadding(0,dp(5),0,dp(5))
    }
    private fun colors(current: Int, change: (Int) -> Unit) = host.row().apply {
        fun update(index: Int) {
            for (i in 0 until childCount) (getChildAt(i) as TextView).text = if (i == index) "✓" else ""
        }
        repeat(3) { i ->
            val name = listOf("青绿","靛蓝","玫红")[i]
            addView(host.pill("") { update(i); change(i) }.apply {
                setPadding(0,0,0,0)
                setTextColor(Color.WHITE)
                contentDescription = name
                background = UiKit.rippleRound(context,StudyFigures.colors[i],16f)
            },Box(dp(29),dp(29)).apply { marginStart = dp(8) })
        }
        update(current)
    }
    private val root = column()
    private val action = host.command(if (original == null) "插入" else "保存") {}
    private val plot = kind == "plot"

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.setDimAmount(.32f)
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        root.background = UiKit.roundBg(bar,dp(22).toFloat())
        root.setPadding(dp(18),dp(8),dp(18),dp(16))
        val top = host.row()
        top.addView(label(if (plot) "函数绘图" else "表格",19,tone).apply { paint.isFakeBoldText = true }, Box(0,-1,1f))
        top.addView(host.command("取消") { dismiss() })
        action.background = UiKit.rippleRound(context,brand,18f)
        action.setTextColor(bar)
        top.addView(action,Box(dp(68),dp(37)))
        root.addView(top,-1,dp(54))
        setContentView(root)
        if (plot) buildPlot(original?.let(PlotSpec::read) ?: formula?.let { PlotSpec(lines=listOf(it)) } ?: PlotSpec())
        else buildTable(original?.let(NoteTable::read) ?: NoteTable())
    }
    override fun onStart() {
        super.onStart()
        val frame = Rect()
        host.window.decorView.getWindowVisibleDisplayFrame(frame)
        window?.setLayout(min(dp(if (plot) 984 else 870),frame.width()-dp(22)),
            min(dp(if (plot && !wide) 780 else 564), frame.height()-dp(26)))
    }
    private fun finish(value: JSONObject) {
        dismiss()
        save(value)
    }

    private fun insertPlotKey(expr: EditText, key: String, limit: Int) {
        val start = minOf(expr.selectionStart,expr.selectionEnd).coerceAtLeast(0)
        val end = maxOf(expr.selectionStart,expr.selectionEnd).coerceAtLeast(start)
        expr.requestFocus()
        if (key == ")" && start == end && expr.text.getOrNull(start) == ')') {
            expr.setSelection(start+1)
            return
        }
        val token = if (key == "(") "()" else key
        val paired = token.endsWith("()")
        val replacement = if (paired && start != end) {
            val prefix = token.dropLast(1)
            expr.text.substring(start,end).lines().joinToString("\n") {
                if (it.isBlank()) it else "$prefix$it)"
            }
        } else token
        if (expr.length() - (end-start) + replacement.length > limit) {
            Toast.makeText(context,"表达式过长，请先缩短内容",Toast.LENGTH_SHORT).show()
            return
        }
        expr.text.replace(start,end,replacement)
        val cursor = start + replacement.length
        expr.setSelection(if (paired && start == end) cursor-1 else cursor)
    }

    private fun buildPlot(initial: PlotSpec) {
        val options = column()
        val preview = column()
        val board = PlotBoard(context,initial)
        val readout = label("",13,tone)
        val details = label("",12)
        val guide = "三角函数用弧度，ln 为自然对数，log 为常用对数。积分和交点为数值估算。"
        val message = label(guide,12).apply { minLines = 2 }
        val crossings = CheckBox(context).apply {
            text = "交点"
            setTextColor(tone)
            isChecked = initial.showIntersections
            buttonTintList = ColorStateList.valueOf(brand)
        }
        val lengthFilter = InputFilter.LengthFilter(660)
        val expr = field(initial.lines.joinToString("\n"),"函数表达式").apply {
            setSingleLine(false)
            minLines = 2
            maxLines = 4
            setText(initial.lines.joinToString("\n"))
            hint = "每行一个函数，如 x^2 或 ln(x)"
            filters = arrayOf(lengthFilter)
        }
        var palette = initial.palette
        val grid = CheckBox(context).apply {
            text = "网格"
            setTextColor(tone)
            isChecked = initial.grid
            buttonTintList = ColorStateList.valueOf(brand)
        }
        val fields = listOf(initial.xmin, initial.xmax,initial.ymin,initial.ymax).mapIndexed { i,v ->
            field(v.toString().removeSuffix(".0"),listOf("x 最小值","x 最大值","y 最小值","y 最大值")[i])
        }
        val tangent = field(initial.tangent?.toString().orEmpty(),"切点横坐标").apply { hint = "切点 x" }
        val from = field(initial.from?.toString().orEmpty(),"积分下限").apply { hint = "下限" }
        val to = field(initial.to?.toString().orEmpty(),"积分上限").apply { hint = "上限" }
        val parameter = SeekBar(context).apply {
            max = 200
            progress = ((initial.a+5)*20).roundToInt()
            progressTintList = ColorStateList.valueOf(brand)
            thumbTintList = ColorStateList.valueOf(brand)
            contentDescription = "参数 a"
        }
        val aValue = label("",14,brand)
        fun inspect(x: Double?) {
            board.probe = x
            readout.text = if (x == null) when {
                !crossings.isChecked -> "单指读数 · 双指缩放和平移"
                board.chart.spec.lines.size < 2 -> "请再输入一条函数"
                board.hits.isEmpty() -> "当前范围内未检测到交点"
                else -> board.hits.take(6).joinToString("   ") { (u,v) -> "("+numberLabel(u)+", "+numberLabel(v)+")" }
            } else
                "x = "+numberLabel(x)+"     "+board.chart.spec.lines.indices.joinToString("    ") {
                    "y"+(it+1)+" = "+numberLabel(board.chart.at(it,x))
                }
            board.invalidate()
        }
        var updatingRange = false
        fun redraw() {
            if (updatingRange) return
            val a = (parameter.progress-100)/20.0
            aValue.text = context.getString(R.string.plot_parameter,numberLabel(a))
            try {
                val lines = expr.text.lines().map { it.trim() }.filter { it.isNotEmpty() }
                fun EditText.number(): Double = text.toString().trim().replace('−','-').toDoubleOrNull()
                    ?: throw IllegalArgumentException("请输入完整数值")
                fun EditText.optional(): Double? = if (text.isBlank()) null else number()
                val spec = PlotSpec(lines,fields[0].number(),fields[1].number(),fields[2].number(),fields[3].number(),
                    a,grid.isChecked,palette,tangent.optional(),from.optional(),to.optional(),crossings.isChecked)
                val chart = FunctionPlot(spec)
                board.chart = chart
                board.hits = if (crossings.isChecked) chart.intersections() else emptyList()
                inspect(board.probe?.takeIf { it in spec.xmin..spec.xmax })
                details.text = listOfNotNull(chart.slope?.let { "切线斜率 ≈ "+ numberLabel(it) },
                    chart.area?.let { "定积分 ≈ "+ numberLabel(it) }).joinToString("    ")
                message.text = guide
                message.setTextColor(dim)
                action.isEnabled = true
                action.alpha = 1f
                board.alpha = 1f
                board.isEnabled = true
            } catch (e: Exception) {
                val emptyPair = expr.text.contains("()")
                message.text = if (emptyPair) "在括号内输入表达式，例如 sin(x)" else e.message ?: "请检查函数表达式"
                message.setTextColor(if (emptyPair) dim else UiKit.color(host,R.color.danger))
                action.isEnabled = false
                action.alpha = .45f
                board.alpha = .38f
                board.isEnabled = false
            }
        }
        val heading = host.row()
        heading.addView(chip("手写公式") {
            val text = expr.text.toString()
            val cursor = expr.selectionStart.coerceIn(0,text.length)
            val demo = original == null && formula == null && text == PlotSpec().lines.joinToString("\n")
            val start = if (demo) 0 else text.lastIndexOf('\n',cursor-1)+1
            val end = if (demo) text.length else text.indexOf('\n',cursor).takeIf { it >= 0 } ?: text.length
            HandwrittenFormula(host) { expression ->
                expr.text.replace(start,end,expression)
                expr.setSelection((start+expression.length).coerceAtMost(expr.length()))
            }.show()
        })
        heading.addView(label("每行一条，最多 4 条",12),Box(0,-2,1f))
        heading.addView(colors(palette) { palette=it; redraw() })
        options.addView(heading,-1,dp(42))
        options.addView(expr)
        val keyRows = listOf(
            listOf("x","^2","π","a","(",")","e^()"),
            listOf("sin()","cos()","tan()","ln()","log()","sqrt()","abs()")
        )
        for (symbols in keyRows) {
            val keys = host.row()
            symbols.forEachIndexed { i, symbol ->
                val key = chip(symbol) { insertPlotKey(expr,symbol,lengthFilter.max) }.apply {
                    setHorizontallyScrolling(false)
                    setPadding(dp(2),0,dp(2),0)
                    setAutoSizeTextTypeUniformWithConfiguration(dp(9),textSize.roundToInt().coerceAtLeast(dp(10)),1,android.util.TypedValue.COMPLEX_UNIT_PX)
                    if (symbol == "(") tooltipText = "插入一对括号"
                    if (symbol == ")") tooltipText = "跳过或补上右括号"
                }
                keys.addView(key,Box(0,dp(36),1f).apply { if (i > 0) marginStart = dp(5) })
            }
            options.addView(keys,Box(-1,-2).apply { topMargin = dp(5) })
        }
        val slider = host.row()
        slider.addView(aValue,dp(73),-2)
        slider.addView(parameter,Box(0,dp(42),1f))
        options.addView(slider)
        for (i in 0..1) {
            val row = host.row()
            row.addView(label(if (i==0) "横轴" else "纵轴"),dp(43),-2)
            row.addView(fields[i*2],Box(0,-2,1f))
            row.addView(label("至").apply { gravity = Gravity.CENTER },dp(30),-2)
            row.addView(fields[i*2+1],Box(0,-2,1f))
            options.addView(row,-1,dp(47))
        }
        options.addView(label("第一条曲线  ·  切线和积分可留空"))
        val controls = host.row()
        for (input in listOf(tangent,from,to)) controls.addView(input,Box(0,-2,1f).apply { marginEnd=dp(4) })
        options.addView(controls)
        options.addView(message)
        val indicators = host.row()
        indicators.addView(grid)
        indicators.addView(crossings)
        crossings.setOnCheckedChangeListener { _,_ -> board.probe = null; redraw() }
        board.onRange = { range ->
            updatingRange = true
            board.probe = null
            listOf(range.xmin,range.xmax,range.ymin,range.ymax).forEachIndexed { i,v ->
                val value = java.math.BigDecimal.valueOf(v).setScale(8,java.math.RoundingMode.HALF_UP)
                fields[i].setText(value.stripTrailingZeros().toPlainString())
            }
            updatingRange = false
            redraw()
        }
        indicators.addView(chip("−") { board.zoom(1/1.5) }.apply { contentDescription = "缩小图像"; minWidth = dp(40) })
        indicators.addView(chip("＋") { board.zoom(1.5) }.apply { contentDescription = "放大图像"; minWidth = dp(40) })
        indicators.addView(chip("重置范围") { board.onRange(PlotSpec()) })
        preview.addView(strip(indicators))
        preview.addView(board, if (wide) Box(-1,0,1f) else Box(-1,dp(219)))
        preview.addView(readout.apply { maxLines = 3 })
        preview.addView(details)
        if (wide) {
            val body = host.row()
            body.addView(preview,Box(0,-1,1f))
            body.addView(host.scrolling(options),Box(dp(332),-1).apply { marginStart = dp(22) })
            root.addView(body,Box(-1,0,1f))
        } else {
            val stack = column()
            stack.addView(preview)
            stack.addView(options)
            root.addView(host.scrolling(stack),Box(-1,0,1f))
        }
        board.onProbe = ::inspect
        (fields+listOf(expr,tangent,from,to)).forEach { it.doAfterTextChanged { redraw() } }
        parameter.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, user: Boolean) = redraw()
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
        grid.setOnCheckedChangeListener { _,_ -> redraw() }
        action.setOnClickListener { finish(board.chart.spec.json()) }
        redraw()
    }

    private fun buildTable(t: NoteTable) {
        var r = 0
        var c = 0
        val position = label("",14,brand).apply { gravity = Gravity.CENTER }
        val sizes = label("")
        val input = field("","单元格内容").apply {
            hint = "输入内容，或留空供手写"
            filters = arrayOf(InputFilter.LengthFilter(NoteTable.MAX_CHARS))
        }
        val table = column().apply {
            setBackgroundColor(line)
            setPadding(0,0,dp(1),dp(1))
        }
        val surface = FrameLayout(context).apply {
            addView(table,FrameLayout.LayoutParams(-2,-2,Gravity.CENTER))
        }
        val vertical = host.scrolling(surface).apply { isFillViewport = true }
        val scroll = HorizontalScrollView(context).apply {
            isFillViewport = true
            background = UiKit.roundBg(theme[R.color.sidebar],dp(9).toFloat())
            clipToOutline = true
            addView(vertical, ViewGroup.LayoutParams(-2,-1))
        }
        val editor = host.row()
        editor.addView(position,dp(50),-2)
        editor.addView(input,Box(0,-2,1f))
        fun cell(i: Int, j: Int) = (table.getChildAt(i) as LinearLayout).getChildAt(j) as TextView
        fun style(i: Int, j: Int, selected: Boolean) {
            val title = t.header && i == 0
            val accent = StudyFigures.colors[t.palette]
            cell(i,j).apply {
                setTextColor(if (title) accent else tone)
                paint.isFakeBoldText = title
                background = UiKit.roundBg(if (selected) soft else if (title) theme[R.color.sidebar] else bar,
                    dp(2).toFloat(), if (selected) accent else Color.TRANSPARENT, if (selected) dp(2) else 0)
            }
        }
        fun choose(i: Int, j: Int) {
            style(r,c,false)
            r = i; c = j
            style(r,c,true)
            position.text = context.getString(R.string.table_position,'A'+c,r+1)
            input.setText(t.cells[r][c])
            input.setSelection(input.length())
            val target = cell(r,c)
            target.post { target.requestRectangleOnScreen(Rect(0,0,target.width,target.height),true) }
        }
        fun rebuild() {
            table.removeAllViews()
            sizes.text = context.getString(R.string.table_size,t.rows,t.cols)
            for (i in 0 until t.rows) {
                val row = host.row()
                table.addView(row)
                for (j in 0 until t.cols) {
                    val name = ('A'+j).toString()+(i+1)
                    val item = label(t.cells[i][j],14).apply {
                        contentDescription = name
                        gravity = Gravity.CENTER
                        setPadding(dp(6),dp(3),dp(6),dp(3))
                        setOnClickListener { choose(i,j); input.requestFocus() }
                    }
                    row.addView(item,Box(dp(t.widths[j]),dp(t.rowHeight)).apply {
                        setMargins(dp(1),dp(1),0,0)
                    })
                    style(i,j,false)
                }
            }
            r = min(r,t.rows-1)
            c = min(c,t.cols-1)
            choose(r,c)
        }
        editor.addView(host.command("下一格") {
            val index = (r*t.cols+c+1)%(t.rows*t.cols)
            choose(index/t.cols,index%t.cols)
        })
        input.doAfterTextChanged { s ->
            if (table.childCount != 0) {
                t.cells[r][c] = s.toString()
                cell(r,c).text = s
            }
        }
        fun change(job: () -> Unit) {
            try { job(); rebuild() } catch (e: IllegalArgumentException) { host.notice(e.message ?: "无法调整表格") }
        }
        fun remove(row: Boolean) {
            val data = if (row) t.cells[r] else t.cells.map { it[c] }
            fun delete() = change { t.remove(row,if (row) r else c) }
            if (data.all { it.isEmpty() }) delete()
            else AlertDialog.Builder(host).setMessage(if (row) "删除当前行及内容？" else "删除当前列及内容？")
                .setPositiveButton("删除") { _,_ -> delete() }.setNegativeButton("取消",null).show()
        }
        val tools = host.row()
        tools.addView(chip("＋ 行") { change { t.insert(true,r); r++ } })
        tools.addView(chip("＋ 列") { change { t.insert(false,c); c++ } })
        tools.addView(chip("删行") { remove(true) })
        tools.addView(chip("删列") { remove(false) })
        tools.addView(chip("粘贴表格") {
            val text = host.getSystemService(ClipboardManager::class.java)?.primaryClip?.getItemAt(0)?.text?.toString()
            if (text.isNullOrBlank()) host.notice("请先复制表格或文字")
            else if (text.length > 45000) host.notice("一次最多粘贴 30 行、12 列")
            else {
                fun paste() = change { t.paste(r,c,text) }
                if (t.cells.all { row -> row.all { it.isBlank() } }) paste()
                else AlertDialog.Builder(host).setMessage("从选中的单元格开始覆盖粘贴？")
                    .setPositiveButton("粘贴") { _,_ -> paste() }.setNegativeButton("取消",null).show()
            }
        })
        tools.addView(CheckBox(context).apply {
            text = "首行表头"
            setTextColor(tone)
            buttonTintList = ColorStateList.valueOf(brand)
            isChecked = t.header
            setOnCheckedChangeListener { _,v -> t.header = v; rebuild() }
        })
        tools.addView(colors(t.palette) { t.palette = it; rebuild() })
        val bottom = host.row()
        bottom.addView(sizes,dp(95),-2)
        bottom.addView(chip("列宽 −") { change { t.widths[c] = maxOf(82,t.widths[c]-18) } })
        bottom.addView(chip("列宽 ＋") { change { t.widths[c] = min(334,t.widths[c]+18) } })
        bottom.addView(chip("行高 −") { change { t.rowHeight = maxOf(36,t.rowHeight-9) } })
        bottom.addView(chip("行高 ＋") { change { t.rowHeight = min(126,t.rowHeight+9) } })
        root.addView(strip(tools))
        root.addView(editor,-1,dp(54))
        root.addView(scroll,Box(-1,0,1f))
        root.addView(strip(bottom))
        rebuild()
        action.setOnClickListener { finish(t.json()) }
    }
}
