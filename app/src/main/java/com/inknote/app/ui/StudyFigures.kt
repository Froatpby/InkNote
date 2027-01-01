package com.inknote.app.ui

import android.graphics.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.inknote.app.model.*
import org.json.JSONObject
import kotlin.math.*

internal object StudyFigures {
    const val KEY = "studyFigure"
    val colors = intArrayOf(0xff0c796e.toInt(),0xff375fb5.toInt(),0xffae4667.toInt(),0xff98601c.toInt())
    fun spec(image: ImageItem) = if (KEY in image.meta) Knowledge.meta(image.meta).optJSONObject(KEY) else null
    fun contents(o: JSONObject): String = runCatching {
        if (o.optString("kind") == "plot") PlotSpec.read(o).lines.joinToString(" ")
        else NoteTable.read(o).cells.joinToString("\n") { it.joinToString(" ") }
    }.getOrDefault("")
    fun render(o: JSONObject): Bitmap {
        if (o.getString("kind") == "plot") {
            val graph = FunctionPlot(PlotSpec.read(o))
            val image = Bitmap.createBitmap(2048,1320,Bitmap.Config.ARGB_8888)
            drawPlot(Canvas(image),graph,2048,1320,hits = if (graph.spec.showIntersections) graph.intersections() else emptyList())
            return image
        }
        return table(NoteTable.read(o))
    }
    private fun table(t: NoteTable): Bitmap {
        val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 17f; color = 0xff233749.toInt() }
        val title = TextPaint(text).apply { isFakeBoldText = true; color = colors[t.palette] }
        val layouts = t.cells.mapIndexed { r,row -> row.mapIndexed { c,v ->
            StaticLayout.Builder.obtain(v,0,v.length,if (r == 0 && t.header) title else text,t.widths[c]-20)
                .setIncludePad(false).setAlignment(Layout.Alignment.ALIGN_CENTER).build()
        } }
        val heights = layouts.map { max(t.rowHeight,it.maxOf { l -> l.height } + 16) }
        val width = t.widths.sum()
        val height = heights.sum()
        val s = min(3f,3072f / max(width,height))
        val image = Bitmap.createBitmap(ceil(width*s).toInt(),ceil(height*s).toInt(),Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.drawColor(Color.WHITE)
        canvas.scale(s,s)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.35f }
        var top = 0f
        for (r in 0 until t.rows) {
            val bottom = top + heights[r]
            if (r == 0 && t.header) {
                paint.color = colors[t.palette]
                paint.alpha = 29
                canvas.drawRect(0f,top,width.toFloat(),bottom,paint)
            }
            paint.color = 0xff84989e.toInt()
            var left = 0f
            for (c in 0 until t.cols) {
                val layout = layouts[r][c]
                canvas.save()
                canvas.translate(left + 10f,top + (heights[r]-layout.height)/2f)
                layout.draw(canvas)
                canvas.restore()
                if (c > 0) canvas.drawLine(left,top,left,bottom,paint)
                left += t.widths[c]
            }
            if (r > 0) canvas.drawLine(0f,top,left,top,paint)
            top = bottom
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.8f
        canvas.drawRect(1f,1f,width-1f,height-1f,paint)
        return image
    }

    fun plotBox(graph: FunctionPlot, width: Int, height: Int): RectF {
        val s = min(width / 370f, height / 230f)
        val extra = graph.usesParameter || graph.slope != null || graph.area != null
        val footer = (if (graph.spec.lines.size > 2) 57 else 40) + if (extra) 16 else 0
        return RectF(36*s,12*s,width-12*s,height-footer*s)
    }

    fun drawPlot(canvas: Canvas, graph: FunctionPlot, width: Int, height: Int,
                 probe: Double? = null, hits: List<Pair<Double,Double>> = emptyList(), spec: PlotSpec = graph.spec) {
        if (width < 10 || height < 10) return
        val s = min(width / 370f, height / 230f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10f*s }
        val xSpan = spec.xmax-spec.xmin
        val ySpan = spec.ymax-spec.ymin
        val notes = listOfNotNull(
            if (graph.usesParameter) "a = "+numberLabel(spec.a) else null,
            graph.slope?.let { "x = "+numberLabel(requireNotNull(spec.tangent))+"   k ≈ "+numberLabel(it) },
            graph.area?.let { "∫ ["+numberLabel(requireNotNull(spec.from))+", "+numberLabel(requireNotNull(spec.to))+"] ≈ "+numberLabel(it) }
        ).joinToString("      ")
        val box = plotBox(graph,width,height)
        fun px(x: Double) = box.left + ((x-spec.xmin)/xSpan*box.width()).toFloat()
        fun py(y: Double) = box.bottom - ((y-spec.ymin)/ySpan*box.height()).toFloat()
        fun color(i: Int) = colors[(spec.palette+i)%colors.size]
        fun ticks(lo: Double, hi: Double, count: Int, draw: (Double) -> Unit) {
            val unit = (hi-lo)/count
            val base = 10.0.pow(floor(log10(unit)))
            val step = base * when {
                unit/base <= 1 -> 1
                unit/base <= 2 -> 2
                unit/base <= 5 -> 5
                else -> 10
            }
            var n = ceil(lo/step).toLong()
            while (n*step <= hi) { draw(n*step); n++ }
        }
        canvas.drawColor(Color.WHITE)
        p.textAlign = Paint.Align.CENTER
        p.strokeWidth = .65f*s
        ticks(spec.xmin,spec.xmax,9) { x ->
            p.color = 0xffdce5eb.toInt()
            if (spec.grid) canvas.drawLine(px(x),box.top,px(x),box.bottom,p)
            p.color = 0xff465c70.toInt()
            val label = numberLabel(x)
            val half = p.measureText(label)/2
            canvas.drawText(label,px(x).coerceIn(half,width-half),box.bottom+13*s,p)
        }
        p.textAlign = Paint.Align.RIGHT
        ticks(spec.ymin,spec.ymax,6) { y ->
            p.color = 0xffdce5eb.toInt()
            if (spec.grid) canvas.drawLine(box.left,py(y),box.right,py(y),p)
            p.color = 0xff465c70.toInt()
            canvas.drawText(numberLabel(y),box.left-4*s,py(y)+3*s,p)
        }
        p.style = Paint.Style.STROKE
        p.strokeWidth = s
        p.color = 0xffb7c7d2.toInt()
        canvas.drawRect(box,p)
        canvas.save()
        canvas.clipRect(box)
        p.color = 0xff526578.toInt()
        if (0.0 in spec.xmin..spec.xmax) canvas.drawLine(px(0.0),box.top,px(0.0),box.bottom,p)
        if (0.0 in spec.ymin..spec.ymax) canvas.drawLine(box.left,py(0.0),box.right,py(0.0),p)
        if (spec.from != null && spec.to != null && spec.to > spec.xmin && spec.from < spec.xmax) {
            val start = max(spec.from,spec.xmin)
            val end = min(spec.to,spec.xmax)
            val fill = Path()
            val base = py(0.0.coerceIn(spec.ymin,spec.ymax))
            fill.moveTo(px(start),base)
            for (k in 0..320) {
                val x = start + (end-start)*k/320
                fill.lineTo(px(x),py(graph.at(0,x).coerceIn(spec.ymin-ySpan,spec.ymax+ySpan)))
            }
            fill.lineTo(px(end),base)
            fill.close()
            p.style = Paint.Style.FILL
            p.color = color(0)
            p.alpha = 42
            canvas.drawPath(fill,p)
        }
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.75f*s
        val steps = box.width().toInt().coerceIn(300,2000)
        for (i in spec.lines.indices) {
            p.color = color(i)
            val path = Path()
            var previous = Double.NaN
            for (k in 0..steps) {
                val x = spec.xmin+xSpan*k/steps
                val y = graph.at(i,x)
                if (y.isFinite()) {
                    val sy = py(y.coerceIn(spec.ymin-ySpan,spec.ymax+ySpan))
                    val gap = abs(y-previous)>ySpan*.12 &&
                        abs(graph.at(i,x-.5*xSpan/steps)-(y+previous)/2)>ySpan*.04
                    if (previous.isFinite() && !gap) path.lineTo(px(x),sy) else path.moveTo(px(x),sy)
                }
                previous = y
            }
            canvas.drawPath(path,p)
        }
        if (graph.slope != null && spec.tangent != null) {
            val y = graph.at(0,spec.tangent)
            fun tangent(x: Double) = py(y + graph.slope*(x-spec.tangent))
            p.color = 0xffc67013.toInt()
            p.strokeWidth = 1.25f*s
            canvas.drawLine(box.left,tangent(spec.xmin),box.right,tangent(spec.xmax),p)
            p.style = Paint.Style.FILL
            if (spec.tangent in spec.xmin..spec.xmax && y in spec.ymin..spec.ymax)
                canvas.drawCircle(px(spec.tangent),py(y),3*s,p)
        }
        p.style = Paint.Style.FILL
        if (probe != null) {
            p.color = 0x99566d81.toInt()
            p.strokeWidth = s
            canvas.drawLine(px(probe),box.top,px(probe),box.bottom,p)
            for (i in spec.lines.indices) {
                val y = graph.at(i,probe)
                p.color = color(i)
                if (y in spec.ymin..spec.ymax) canvas.drawCircle(px(probe),py(y),3.5f*s,p)
            }
        }
        for ((x,y) in hits) {
            if (x !in spec.xmin..spec.xmax || y !in spec.ymin..spec.ymax) continue
            p.color = 0xff263c50.toInt()
            canvas.drawCircle(px(x),py(y),3.5f*s,p)
            p.color = Color.WHITE
            canvas.drawCircle(px(x),py(y),1.75f*s,p)
        }
        canvas.restore()
        p.textAlign = Paint.Align.LEFT
        if (notes.isNotEmpty()) {
            p.color = 0xff465c70.toInt()
            val length = p.measureText(notes)
            if (length > box.width()) p.textSize *= box.width()/length
            canvas.drawText(notes,box.left,height-9*s,p)
        }
        p.textSize = 11*s
        val columns = if (spec.lines.size > 1) 2 else 1
        val slot = box.width()/columns
        for ((i,line) in spec.lines.withIndex()) {
            val x = box.left + slot*(i%columns)
            val y = box.bottom + (29+16*(i/columns))*s
            p.color = color(i)
            p.strokeWidth = 2.3f*s
            canvas.drawLine(x,y-3*s,x+12*s,y-3*s,p)
            val label = if ('=' in line) line else "y = $line"
            val length = p.breakText(label,true,slot-27*s,null)
            canvas.drawText(if (length>=label.length) label else label.take(length)+"…",x+16*s,y,p)
        }
    }
}
