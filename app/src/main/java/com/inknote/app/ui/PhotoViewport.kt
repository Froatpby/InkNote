package com.inknote.app.ui

import android.graphics.Matrix
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal class PhotoViewport(private val view:View) {
    private var zoom=1f
    private var x=0f
    private var y=0f
    private var span=0f
    private var fx=0f
    private var fy=0f
    private var pinching=false
    private val matrix=Matrix()

    fun reset() {
        x=0f; y=0f; zoom=1f
        view.invalidate()
    }

    fun transform(w:Int,h:Int,turns:Int=0,pad:Float=0f):Matrix {
        val width=if(turns%2==0) w else h
        val height=if(turns%2==0) h else w
        val fit=min((view.width-pad*2)/width,(view.height-pad*2)/height).coerceAtLeast(.001f)
        val dx=max(0f,(fit*width*zoom-view.width)/2+pad)
        val dy=max(0f,(fit*height*zoom-view.height)/2+pad)
        x=x.coerceIn(-dx,dx); y=y.coerceIn(-dy,dy)
        matrix.setTranslate(-w/2f,-h/2f)
        matrix.postRotate(90f*turns)
        matrix.postScale(fit*zoom,fit*zoom)
        matrix.postTranslate(view.width/2f+x,view.height/2f+y)
        return matrix
    }

    fun pan(dx:Float,dy:Float) {
        x+=dx; y+=dy
        view.invalidate()
    }

    fun pinch(e:MotionEvent):Boolean {
        if(e.actionMasked==MotionEvent.ACTION_DOWN) pinching=false
        if(e.pointerCount<2) return pinching
        pinching=true
        val cx=(e.x+e.getX(1)-view.width)/2
        val cy=(e.y+e.getY(1)-view.height)/2
        val distance=hypot(e.x-e.getX(1),e.y-e.getY(1))
        if(e.actionMasked==MotionEvent.ACTION_MOVE && span>1f) {
            val next=(zoom*distance/span).coerceIn(1f,8f)
            x=cx+(x-fx)*next/zoom
            y=cy+(y-fy)*next/zoom
            zoom=next
            view.invalidate()
        }
        fx=cx; fy=cy; span=distance
        return true
    }
}
