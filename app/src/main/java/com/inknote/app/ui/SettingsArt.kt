package com.inknote.app.ui

import android.content.Context
import android.graphics.*
import android.view.View
import com.inknote.app.R

/** The same scene uses the actual paper, desk, ink and accent of each palette. */
internal class PaletteScene(ctx: Context, private val theme: Palette) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val ink = theme[R.color.brand]
    private val deep = theme[R.color.brand_dark]
    private fun fill(color: Int, opacity: Int = 255) {
        paint.style = Paint.Style.FILL
        paint.color = color
        paint.alpha = opacity
    }
    override fun onDraw(canvas: Canvas) = with(canvas) {
        val w=this@PaletteScene.width.toFloat()
        val h=this@PaletteScene.height.toFloat()
        if (w<=0 || h<=0) return@with
        val r=UiKit.dpF(context,10f)
        path.reset()
        path.addRoundRect(0f,0f,w,h,r,r,Path.Direction.CW)
        clipPath(path)
        drawColor(theme[R.color.desk])
        fill(theme[R.color.tool_sel])
        drawCircle(w*.74f,h*.37f,h*.63f,paint)
        fill(ink,185)
        drawCircle(w*.74f,h*.37f,h*.145f,paint)
        fun hill(top:Float,high:Float,phase:Float,color:Int,alpha:Int) {
            fill(color,alpha)
            path.reset()
            path.moveTo(0f,top*h)
            path.cubicTo(w*.19f,(top+phase)*h,w*.32f,(high-.1f)*h,w*.52f,high*h)
            path.cubicTo(w*.7f,(high+.12f)*h,w*.79f,(top-phase)*h,w, (top-.09f)*h)
            path.lineTo(w,h);path.lineTo(0f,h);path.close()
            drawPath(path,paint)
        }
        hill(.52f,.38f,.25f,ink,49)
        hill(.62f,.67f,-.31f,ink,106)
        hill(.74f,.84f,.22f,deep,224)
        paint.strokeWidth=h*.016f
        paint.strokeCap=Paint.Cap.ROUND
        paint.style=Paint.Style.STROKE
        paint.color=theme.paper
        path.reset()
        path.moveTo(w*.04f,h*.86f)
        path.cubicTo(w*.31f,h*1.04f,w*.69f,h*.96f,w*1.05f,h*.59f)
        drawPath(path,paint)
    }
}

/** Position and split previews use the very same chrome colours as the document. */
internal class DeskScene(ctx: Context, private val dock: Int) : View(ctx) {
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val p=Palette.current
        val w=width.toFloat()
        val h=height.toFloat()
        fun box(l:Float,t:Float,r:Float,b:Float,round:Float,col:Int) {
            pen.color=col
            c.drawRoundRect(w*l,h*t,w*r,h*b,h*round,h*round,pen)
        }
        val accent=p[R.color.brand]
        val faint=p[R.color.bar_line]
        box(0f,0f,1f,1f,.102f,p[R.color.desk])
        box(.015f,.02f,.985f,.18f,.046f,p[R.color.bar])
        box(.065f,.086f,.28f,.115f,.016f,accent)
        for(i in 0..2) box(.75f+.07f*i,.08f,.78f+.07f*i,.125f,.021f,p[R.color.icon_dim])
        fun page(x:Float,y:Float,width:Float) {
            box(x,y,x+width,.96f,.035f,p.paper)
            for(i in 0..3) {
                val b=y+.1f+i*.13f
                if(b<.94f) box(x+.12f*width,b,x+width*(if(i==0) .56f else .86f),b+.024f,.01f,
                    if(i==0) accent else faint)
            }
        }
        if(dock<0) {
            page(.052f,.24f,.42f)
            page(.528f,.24f,.42f)
            box(.495f,.45f,.505f,.73f,.02f,p[R.color.icon_dim])
            box(.57f,.575f,.78f,.65f,.02f,p[R.color.tool_sel])
        } else {
            if(dock>=3) {
                page(.14f,.23f,.72f)
                val x=if(dock==3) .04f else .84f
                box(x,.27f,x+.12f,.91f,.05f,accent)
                for(i in 0..4) {
                    pen.color=p[R.color.bar]
                    c.drawCircle(w*(x+.06f),h*(.35f+i*.12f),minOf(h*.031f,w*.02f),pen)
                }
                return
            }
            page(.12f,if(dock==0) .39f else .23f,.76f)
            val y=when(dock){0->.21f;1->.78f;else->.49f}
            val x=if(dock==2) .23f else .025f
            box(x,y,1f-x,y+.145f,.05f,accent)
            for(i in -2..2) {
                pen.color=p[R.color.bar]
                c.drawCircle(w*(.5f+i*(if(dock==2) .082f else .104f)),h*(y+.0725f),minOf(h*.031f,w*.02f),pen)
            }
        }
    }
}
