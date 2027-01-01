package com.inknote.app.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.*
import android.view.*
import android.widget.*
import com.inknote.app.App
import java.io.File
import kotlin.math.*
import org.json.JSONArray
import org.json.JSONObject

internal class PhotoCrop private constructor(private val points:FloatArray,val turns:Int,val perspective:Boolean) {
    fun pixels(source:Bitmap)=FloatArray(8) { points[it]*if(it%2==0) source.width else source.height }
    fun json()=JSONObject().put("points",JSONArray(points.toList())).put("turns",turns).put("perspective",perspective)

    fun render(source:Bitmap):Bitmap {
        val p=pixels(source)
        fun length(i:Int,j:Int)=hypot(p[2*i]-p[2*j],p[2*i+1]-p[2*j+1])
        val w=max(length(0,1),length(2,3)).roundToInt().coerceIn(1,3600)
        val h=max(length(0,3),length(1,2)).roundToInt().coerceIn(1,3600)
        val m=Matrix()
        check(m.setPolyToPoly(p,0,floatArrayOf(0f,0f,w.toFloat(),0f,w.toFloat(),h.toFloat(),0f,h.toFloat()),0,4))
        val ow=if(turns%2==0) w else h
        val oh=if(turns%2==0) h else w
        m.postRotate(turns*90f,w/2f,h/2f)
        m.postTranslate((ow-w)/2f,(oh-h)/2f)
        return Bitmap.createBitmap(ow,oh,Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawBitmap(source,m,Paint(Paint.FILTER_BITMAP_FLAG))
        }
    }
    companion object {
        fun of(source:Bitmap,p:FloatArray,turns:Int,perspective:Boolean)=PhotoCrop(
            FloatArray(8) { p[it]/if(it%2==0) source.width else source.height },turns,perspective)
        fun read(data:JSONObject):PhotoCrop? {
            val crop=data.optJSONObject("questionCrop") ?: return null
            val p=crop.optJSONArray("points") ?: return null
            val values=FloatArray(8) { p.optDouble(it).toFloat() }
            if(p.length()!=8 || !values.all { it in 0f..1f }) return null
            return PhotoCrop(values,crop.optInt("turns") and 3,crop.optBoolean("perspective"))
        }
    }
}

internal class ScanSheet(private val host:Activity, private val source:Bitmap, private val auto:Boolean):View(host) {
    private val d=resources.displayMetrics.density
    private val viewport=PhotoViewport(this)
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private fun transform()=viewport.transform(source.width,source.height,turns,26*d)
    private val inverse=Matrix()
    private val outline=Path()
    private val mapped=FloatArray(8)
    private val next=FloatArray(8)
    private val xy=FloatArray(2)
    private val corners=full()
    private val before=FloatArray(8)
    private var perspective=auto
    private var downX=0f
    private var downY=0f
    private var revision=0
    private val bg=0xff142025.toInt()
    private val highlight=0xff83ebd5.toInt()
    private val imagePaint=Paint(Paint.FILTER_BITMAP_FLAG)
    private val move=8
    private var drag=-1
    private var turns=0
    private fun full()=floatArrayOf(0f,0f,source.width.toFloat(),0f,source.width.toFloat(),source.height.toFloat(),0f,source.height.toFloat())
    private fun estimate(b:Bitmap):FloatArray {
        val step=(max(b.width,b.height)/360).coerceAtLeast(1)
        fun y(x:Int,t:Int):Int {
            val c=b.getPixel(x,t)
            return (Color.red(c)*3+Color.green(c)*6+Color.blue(c))/10
        }
        var sum=0L;var count=0
        for(i in 0 until b.width step step) for(j in 0 until b.height step step) {
            sum+=y(i,j);count++
        }
        val threshold=(sum/count+14).toInt().coerceIn(88,224)
        val result=full()
        val scores=FloatArray(4) { -Float.MAX_VALUE }
        val s=FloatArray(4)
        for(x in step until b.width-step step step) for(t in step until b.height-step step step) {
            if(y(x,t)<threshold || y(x-step,t)<threshold || y(x,t+step)<threshold) continue
            val u=x.toFloat()/b.width; val v=t.toFloat()/b.height
            s[0]=-u-v; s[1]=u-v; s[2]=u+v; s[3]=v-u
            for(i in 0..3) if(s[i]>scores[i]) {
                scores[i]=s[i];result[2*i]=x.toFloat();result[2*i+1]=t.toFloat()
            }
        }
        return if(valid(result) && abs((result[4]-result[0])*(result[5]-result[1]))>b.width*b.height*.15f) result else full()
    }
    private fun valid(q:FloatArray)=(0..3).all {
        val i=2*it;val j=(i+2)%8;val k=(i+4)%8
        (q[j]-q[i])*(q[k+1]-q[j+1])-(q[j+1]-q[i+1])*(q[k]-q[j])>16
    }
    private fun mappedCorners():FloatArray = mapped.also { transform().mapPoints(it,corners) }
    override fun onDraw(c:Canvas) {
        c.drawColor(bg)
        c.drawBitmap(source,transform(),imagePaint)
        val p=mappedCorners()
        outline.apply { rewind();moveTo(p[0],p[1]);for(i in 1..3) lineTo(p[i*2],p[i*2+1]);close() }
        c.save()
        c.clipOutPath(outline)
        c.drawColor(0x99051016.toInt())
        c.restore()
        paint.style=Paint.Style.STROKE
        paint.strokeWidth=d
        paint.color=0x8070848a.toInt()
        for(i in 1..2) {
            val f=i/3f
            fun at(a:Int,b:Int)=p[a]+(p[b]-p[a])*f
            c.drawLine(at(0,2),at(1,3),at(6,4),at(7,5),paint)
            c.drawLine(at(0,6),at(1,7),at(2,4),at(3,5),paint)
        }
        paint.color=highlight
        paint.strokeWidth=d*2
        c.drawPath(outline,paint)
        for(i in 0..3) {
            val a=i*2
            val b=(a+2)%8
            val x=p[a]; val y=p[a+1]
            paint.color=if(drag==i) Color.WHITE else highlight
            paint.style=Paint.Style.FILL
            c.drawCircle(x,y,(if(drag==i) 11 else 7)*d,paint)
            if(perspective) continue
            val dx=p[b]-x; val dy=p[b+1]-y
            val delta=min(.18f,14*d/max(1f,hypot(dx,dy)))
            paint.color=if(drag==4+i) Color.WHITE else highlight
            paint.strokeWidth=6*d
            paint.strokeCap=Paint.Cap.ROUND
            c.drawLine(x+dx*(.5f-delta),y+dy*(.5f-delta),x+dx*(.5f+delta),y+dy*(.5f+delta),paint)
        }
    }

    private fun target(x:Float,y:Float):Int {
        val p=mappedCorners()
        var hit=-1
        var best=26*d
        for(i in 0..3) {
            val dist=hypot(x-p[2*i],y-p[2*i+1])
            if(dist<best) { best=dist;hit=i }
        }
        if(hit>=0) return hit
        var inside=true
        for(i in 0..3) {
            val a=2*i; val b=(a+2)%8
            val dx=p[b]-p[a]; val dy=p[b+1]-p[a+1]
            val u=x-p[a]; val v=y-p[a+1]
            val cross=dx*v-dy*u
            if(cross<0) inside=false
            if(perspective || u*dx+v*dy !in 0f..(dx*dx+dy*dy)) continue
            val distance=abs(cross)/max(1f,hypot(dx,dy))
            if(distance<best) { best=distance;hit=i+4 }
        }
        return if(hit<0 && inside) move else hit
    }

    private fun adjust(x:Float,y:Float) {
        if(drag<0) {
            viewport.pan(x-downX,y-downY)
            downX=x; downY=y
            return
        }
        xy[0]=x-downX; xy[1]=y-downY
        inverse.mapVectors(xy)
        val dx=xy[0]; val dy=xy[1]
        val w=source.width.toFloat(); val h=source.height.toFloat()
        before.copyInto(next)
        if(drag==move) {
            val sx=dx.coerceIn(-(0..3).minOf { before[it*2] },w-(0..3).maxOf { before[it*2] })
            val sy=dy.coerceIn(-(0..3).minOf { before[it*2+1] },h-(0..3).maxOf { before[it*2+1] })
            for(i in 0..3) {
                next[i*2]=(before[i*2]+sx).coerceIn(0f,w)
                next[i*2+1]=(before[i*2+1]+sy).coerceIn(0f,h)
            }
        } else if(perspective) {
            val i=2*drag
            next[i]=(before[i]+dx).coerceIn(0f,w)
            next[i+1]=(before[i+1]+dy).coerceIn(0f,h)
            if(!valid(next)) return
        } else {
            val minSize=max(1f,36*d*inverse.mapRadius(1f))
            val minW=min(minSize,before[2]-before[0])
            val minH=min(minSize,before[5]-before[1])
            if(drag==0 || drag==3 || drag==7) {
                next[0]=(before[0]+dx).coerceIn(0f,max(0f,before[2]-minW))
                next[6]=next[0]
            }
            if(drag==1 || drag==2 || drag==5) {
                next[2]=(before[2]+dx).coerceIn(min(w,before[0]+minW),w)
                next[4]=next[2]
            }
            if(drag==0 || drag==1 || drag==4) {
                next[1]=(before[1]+dy).coerceIn(0f,max(0f,before[5]-minH))
                next[3]=next[1]
            }
            if(drag==2 || drag==3 || drag==6) {
                next[5]=(before[5]+dy).coerceIn(min(h,before[1]+minH),h)
                next[7]=next[5]
            }
        }
        next.copyInto(corners)
    }

    override fun onTouchEvent(event:MotionEvent):Boolean {
        if(viewport.pinch(event)) {
            if(event.actionMasked==MotionEvent.ACTION_POINTER_DOWN && drag!=-1) before.copyInto(corners)
            drag=-1
            invalidate()
            return true
        }
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                revision++
                downX=event.x; downY=event.y
                drag=target(downX,downY)
                corners.copyInto(before)
                transform().invert(inverse)
            }
            MotionEvent.ACTION_MOVE -> adjust(event.x,event.y)
            MotionEvent.ACTION_UP -> {
                adjust(event.x,event.y)
                drag=-1
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                before.copyInto(corners)
                drag=-1
            }
        }
        invalidate()
        return true
    }
    override fun performClick():Boolean { super.performClick();return true }

    private fun rectangle() {
        val l=(0..3).minOf { corners[2*it] }; val r=(0..3).maxOf { corners[2*it] }
        val t=(0..3).minOf { corners[2*it+1] }; val b=(0..3).maxOf { corners[2*it+1] }
        floatArrayOf(l,t,r,t,r,b,l,b).copyInto(corners)
    }

    fun open(dest:File,onSaved:(String,Int,Int)->Unit) = edit({ crop ->
        val result=crop.render(source)
        try {
            val output=File.createTempFile("scan_",".png",dest)
            try {
                output.outputStream().use { check(result.compress(Bitmap.CompressFormat.PNG,100,it)) }
                Triple(output,result.width,result.height)
            } catch(e:Throwable) {
                output.delete()
                throw e
            }
        } finally { result.recycle() }
    },{ it.first.delete() }) { _,(file,w,h) -> onSaved(file.name,w,h) }

    fun preview(current:PhotoCrop?,done:(PhotoCrop,Bitmap)->Unit) {
        current?.let {
            it.pixels(source).copyInto(corners)
            turns=it.turns
            perspective=it.perspective
        }
        edit({ it.render(source) },Bitmap::recycle,done)
    }

    @Suppress("DEPRECATION")
    private fun <T:Any> edit(process:(PhotoCrop)->T,discard:(T)->Unit,accept:(PhotoCrop,T)->Unit) {
        var saving=false
        val dialog=object:Dialog(host,android.R.style.Theme_Material_NoActionBar) {
            override fun dispatchTouchEvent(ev:MotionEvent)=saving || super.dispatchTouchEvent(ev)
        }
        val layout=LinearLayout(host).apply {
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(layout) { v,insets ->
            val bars=insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left,bars.top,bars.right,bars.bottom)
            insets
        }
        fun button(title:String,action:()->Unit)=host.command(title) { action() }.apply {
            setTextColor(Color.WHITE)
            minWidth=(70*d).roundToInt()
            minHeight=(48*d).roundToInt()
        }
        lateinit var done:TextView
        done=button("完成") {
            if(saving) return@button
            saving=true
            revision++
            val crop=PhotoCrop.of(source,corners,turns,perspective)
            done.text="保存中"
            dialog.setCancelable(false)
            App.bg {
                val result=runCatching { process(crop) }
                App.ui {
                    if (host.isDestroyed || host.isFinishing || !dialog.isShowing) result.getOrNull()?.let(discard)
                    else result.fold({ value ->
                        dialog.dismiss()
                        accept(crop,value)
                    }) {
                        saving=false
                        done.text="完成"
                        dialog.setCancelable(true)
                        host.notice("裁剪失败，请调整范围或检查可用空间")
                    }
                }
            }
        }.apply { setTextColor(highlight);paint.isFakeBoldText=true }
        layout.addView(host.row().apply {
            addView(button("取消") { dialog.dismiss() })
            addView(TextView(host).apply {
                text="裁剪与旋转";textSize=17f
                gravity=Gravity.CENTER; setTextColor(Color.WHITE)
            },LinearLayout.LayoutParams(0,-2,1f))
            addView(done)
        })
        layout.addView(this,LinearLayout.LayoutParams(-1,0,1f))
        val hint=TextView(host).apply {
            gravity=Gravity.CENTER
            textSize=13f
            setTextColor(0xffc4d2d6.toInt())
            setPadding(0,0,0,(d*5).toInt())
        }
        layout.addView(hint)
        val bar=host.row().apply { gravity=Gravity.CENTER }
        lateinit var mode:TextView
        fun refresh() {
            mode.text=if(perspective) "矩形裁剪" else "四角校正"
            hint.text=if(perspective) "拖动四角校正文档  ·  双指缩放"
                else "拖动边角裁剪  ·  框内移动  ·  双指缩放"
            invalidate()
        }
        fun detect() {
            val token=++revision
            App.bg {
                val area=runCatching { estimate(source) }.getOrNull()
                App.ui {
                    if(token!=revision || !dialog.isShowing) return@ui
                    if(area==null || area.contentEquals(full())) {
                        host.notice("未找到清晰边缘，可手动调整")
                    } else {
                        area.copyInto(corners)
                        perspective=true
                        viewport.reset()
                    }
                    refresh()
                }
            }
        }
        fun rotate(step:Int) {
            revision++
            turns=(turns+step+4)%4
            viewport.reset()
        }
        mode=button("四角校正") {
            revision++
            perspective=!perspective
            if(!perspective) rectangle()
            refresh()
        }
        bar.addView(button("左转 90°") { rotate(-1) })
        bar.addView(button("右转 90°") { rotate(1) })
        bar.addView(mode)
        bar.addView(button("自动找边",::detect))
        bar.addView(button("重置") {
            revision++
            turns=0
            perspective=false
            full().copyInto(corners)
            viewport.reset()
            refresh()
        })
        layout.addView(HorizontalScrollView(host).apply {
            isHorizontalScrollBarEnabled=false
            isFillViewport=true
            addView(bar)
        })
        dialog.setContentView(layout)
        dialog.window?.apply { statusBarColor=bg;navigationBarColor=bg }
        dialog.show()
        dialog.window?.setLayout(-1,-1)
        refresh()
        if(auto) detect()
    }
}
