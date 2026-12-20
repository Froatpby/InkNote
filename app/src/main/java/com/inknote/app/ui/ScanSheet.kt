package com.inknote.app.ui

import android.app.*
import android.graphics.*
import android.view.*
import android.widget.*
import com.inknote.app.App
import java.io.File
import kotlin.math.*

/** All four corners stay in source pixels until the user confirms. */
internal class ScanSheet(private val host:Activity, private val source:Bitmap, auto:Boolean):View(host) {
    private val d=resources.displayMetrics.density
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val transform=Matrix()
    private val inverse=Matrix()
    private val outline=Path()
    private val mapped=FloatArray(8)
    private val next=FloatArray(8)
    private val xy=FloatArray(2)
    private val corners=if(auto) estimate(source) else full()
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
    private fun viewPoints()=mapped.also { transform.mapPoints(it, corners) }
    override fun onDraw(c:Canvas) {
        c.drawColor(0xff162535.toInt())
        val angle=90f*turns
        val s=min((width-44*d)/(if(turns%2==0) source.width else source.height),
            (height-44*d)/(if(turns%2==0) source.height else source.width))
        transform.setTranslate(-source.width/2f,-source.height/2f)
        transform.postRotate(angle);transform.postScale(s,s);transform.postTranslate(width/2f,height/2f)
        c.drawBitmap(source,transform,null)
        val p=viewPoints()
        outline.apply { rewind();moveTo(p[0],p[1]);for(i in 1..3) lineTo(p[i*2],p[i*2+1]);close() }
        paint.color=0xff36d7e5.toInt();paint.style=Paint.Style.STROKE;paint.strokeWidth=2*d
        c.drawPath(outline,paint)
        paint.style=Paint.Style.FILL
        for(i in 0..3)c.drawCircle(p[i*2],p[i*2+1],if(drag==i) 13*d else 8*d,paint)
    }
    override fun onTouchEvent(event:MotionEvent):Boolean {
        if(event.action==MotionEvent.ACTION_DOWN) {
            val p=viewPoints()
            drag=(0..3).minBy { hypot(event.x-p[it*2],event.y-p[it*2+1]) }
        }
        if(event.action==MotionEvent.ACTION_MOVE && drag>=0) {
            xy[0]=event.x; xy[1]=event.y
            if (!transform.invert(inverse)) return true
            inverse.mapPoints(xy)
            corners.copyInto(next)
            next[2*drag]=xy[0].coerceIn(0f,source.width.toFloat())
            next[2*drag+1]=xy[1].coerceIn(0f,source.height.toFloat())
            if(valid(next)) next.copyInto(corners)
        }
        if(event.action==MotionEvent.ACTION_UP || event.action==MotionEvent.ACTION_CANCEL) drag=-1
        invalidate();return true
    }
    fun open(dest:File,onSaved:(String,Int,Int)->Unit) {
        val layout=LinearLayout(host).apply { orientation=LinearLayout.VERTICAL }
        layout.addView(this,-1,(resources.displayMetrics.heightPixels*.54f).toInt())
        val bar=LinearLayout(host).apply { gravity=Gravity.CENTER }
        layout.addView(bar)
        bar.addView(UiKit.pillText(host,"旋转 90°") { turns=(turns+1)%4;invalidate() })
        bar.addView(UiKit.pillText(host,"自动找边") { estimate(source).copyInto(corners);invalidate() })
        bar.addView(UiKit.pillText(host,"保留全图") { full().copyInto(corners);invalidate() })
        AlertDialog.Builder(host).setTitle("拖动四角调整范围").setView(layout)
            .setNegativeButton("取消",null).setPositiveButton("确认裁剪") { _,_ ->
                App.bg {
                    try {
                        val p=corners.clone()
                        fun length(i:Int,j:Int)=hypot(p[2*i]-p[2*j],p[2*i+1]-p[2*j])
                        val w=max(length(0,1),length(2,3)).roundToInt().coerceIn(1,3600)
                        val h=max(length(0,3),length(1,2)).roundToInt().coerceIn(1,3600)
                        val m=Matrix()
                        check(m.setPolyToPoly(p,0,floatArrayOf(0f,0f,w.toFloat(),0f,w.toFloat(),h.toFloat(),0f,h.toFloat()),0,4))
                        val ow=if(turns%2==0) w else h
                        val oh=if(turns%2==0) h else w
                        m.postRotate(turns*90f,w/2f,h/2f);m.postTranslate((ow-w)/2f,(oh-h)/2f)
                        val result=Bitmap.createBitmap(ow,oh,Bitmap.Config.ARGB_8888)
                        Canvas(result).drawBitmap(source,m,Paint(Paint.FILTER_BITMAP_FLAG))
                        val output=File.createTempFile("scan_",".png",dest)
                        output.outputStream().use { check(result.compress(Bitmap.CompressFormat.PNG,100,it)) }
                        result.recycle()
                        App.ui {
                            if (!host.isDestroyed && !host.isFinishing) onSaved(output.name, ow, oh)
                            else output.delete()
                        }
                    } catch(e:Exception) { App.ui { Toast.makeText(host,"裁剪失败，请调整四角重试",Toast.LENGTH_LONG).show() } }
                }
            }.show()
    }
}
