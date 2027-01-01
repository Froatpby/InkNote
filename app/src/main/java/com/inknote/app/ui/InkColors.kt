package com.inknote.app.ui

import android.app.*
import android.graphics.*
import android.view.*
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import com.inknote.app.Prefs

object InkColors {
    private fun read(key:String)=Prefs.getString(key,"").split(",").mapNotNull { it.toIntOrNull() }
    private fun remember(key:String,c:Int,remove:Boolean=false) {
        val list=read(key).filterNot { it==c }
        Prefs.putString(key,(if(remove) list else listOf(c)+list).take(40).joinToString(","))
    }
    fun show(ctx:Activity,start:Int,source:View?,mixed:Boolean=false,opaque:Boolean=false,applyColor:(Int)->Unit) {
        fun dp(x:Int)=UiKit.dp(ctx,x.toFloat())
        fun column()=LinearLayout(ctx).apply { orientation=LinearLayout.VERTICAL }
        val box=column().apply { setPadding(dp(18),dp(6),dp(18),dp(12)) }
        val list=column()
        val row=LinearLayout(ctx).apply { gravity=Gravity.CENTER_VERTICAL }
        val sample=ColorDotView(ctx,38f)
        val hex=EditText(ctx).apply { isSingleLine=true;hint="#RRGGBB" }
        val star=Button(ctx)
        row.addView(sample);row.addView(hex,LinearLayout.LayoutParams(0,-2,1f));row.addView(star)
        box.addView(row)
        val sets=Spinner(ctx)
        sets.adapter=ArrayAdapter(ctx,android.R.layout.simple_spinner_dropdown_item,listOf("常用与全色系","最近使用","我的收藏","柔和色","深色纸张","荧光色"))
        box.addView(sets);box.addView(list)
        val bars=listOf("红","绿","蓝","不透明度").map { title ->
            val line=LinearLayout(ctx).apply { gravity=Gravity.CENTER_VERTICAL }
            val value=TextView(ctx)
            val bar=SeekBar(ctx).apply { max=255 }
            line.addView(TextView(ctx).apply { text=title },dp(70),-2)
            line.addView(bar,LinearLayout.LayoutParams(0,dp(40),1f))
            line.addView(value,dp(44),-2)
            box.addView(line)
            bar to value
        }
        if (opaque) (bars.last().first.parent as View).visibility=View.GONE
        var current=start
        var updating=false
        var use:Button?=null
        fun display(c:Int,skip:Boolean=false) {
            updating=true;current=if(opaque) c or -0x1000000 else c;sample.dotColor=current
            sample.visibility=View.VISIBLE
            star.isEnabled=true
            use?.isEnabled=true
            if(!skip) hex.setText("#%06X".format(c and 0xffffff))
            listOf(Color.red(c),Color.green(c),Color.blue(c),Color.alpha(c)).forEachIndexed { i,v ->
                bars[i].first.progress=v
                bars[i].second.text=if(i==3) ("%d%%".format(v*100/255)) else v.toString()
            }
            star.text=if(c in read("favs")) "★ 已收藏" else "☆ 收藏"
            updating=false
        }
        bars.forEach { (b,_)-> b.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            override fun onStartTrackingTouch(b:SeekBar) {}
            override fun onStopTrackingTouch(b:SeekBar) {}
            override fun onProgressChanged(b:SeekBar,p:Int,user:Boolean) {
                if(!updating) display(Color.argb(bars[3].first.progress,bars[0].first.progress,bars[1].first.progress,bars[2].first.progress))
            }
        }) }
        hex.doAfterTextChanged {
            if(!updating) it.toString().removePrefix("#").takeIf { s->s.length==6 }?.toIntOrNull(16)?.let { rgb ->
                display((current and -0x1000000) or rgb,true)
            }
        }
        fun colors(pos:Int) {
            list.removeAllViews()
            val alpha=Color.alpha(current)
            fun variants(s:Float,v:Float)=List(12) { Color.HSVToColor(alpha,floatArrayOf(it*30f,s,v)) }
            val cs=when(pos){
                1->read("recentColors")
                2->read("favs")
                3->variants(.26f,.82f)+variants(.40f,.76f)
                4->variants(.46f,1f)+variants(.18f,.98f)
                5->UiKit.HL_COLORS.toList()+variants(.55f,1f).map { (it and 0xffffff) or 0x78000000 }
                else -> UiKit.INK_COLORS.map { (it and 0xffffff) or (alpha shl 24) }+
                    List(6) { variants(1f-it*.145f,.48f+it*.103f) }.flatten()
            }
            if(cs.isEmpty()) list.addView(TextView(ctx).apply { text="暂无颜色" })
            cs.chunked(((ctx.resources.displayMetrics.widthPixels/dp(36))-3).coerceIn(4,8)).forEach { line ->
                val group=LinearLayout(ctx)
                for(c in line) group.addView(ColorDotView(ctx,30f).apply {
                    dotColor=c;contentDescription="#%08X".format(c);setOnClickListener { display(c) }
                })
                list.addView(group)
            }
        }
        star.setOnClickListener {
            remember("favs",current,current in read("favs")); display(current);colors(sets.selectedItemPosition)
        }
        sets.onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(a:AdapterView<*>) {}
            override fun onItemSelected(a:AdapterView<*>,v:View?,i:Int,id:Long) { colors(i) }
        }
        display(start)
        val dlg=AlertDialog.Builder(ctx).setTitle(if(mixed) "调色板 · 多种颜色" else "调色板").setView(ScrollView(ctx).apply { addView(box) })
            .setPositiveButton("使用"){_,_-> remember("recentColors",current);applyColor(current) }
            .setNegativeButton("取消",null)
        if(source!=null) dlg.setNeutralButton("页面取色"){_,_->
            source.postDelayed({
                if(!source.isAttachedToWindow) return@postDelayed
                val mask=View(ctx)
                val parent=source.parent as? ViewGroup ?: return@postDelayed
                mask.setOnTouchListener { _,event->
                    if(event.action==MotionEvent.ACTION_UP) {
                        val xy=IntArray(2)
                        source.getLocationInWindow(xy)
                        parent.removeView(mask)
                        val x=xy[0]+event.x.toInt(); val y=xy[1]+event.y.toInt()
                        val bmp=Bitmap.createBitmap(1,1,Bitmap.Config.ARGB_8888)
                        PixelCopy.request(ctx.window,Rect(x,y,x+1,y+1),bmp,{ status->
                            val c=if(status==PixelCopy.SUCCESS) (bmp.getPixel(0,0) and 0xffffff) or (current and -0x1000000) else current
                            bmp.recycle()
                            if(!ctx.isDestroyed) show(ctx,c,source,mixed && status!=PixelCopy.SUCCESS,opaque,applyColor)
                        },source.handler)
                    } else if(event.action==MotionEvent.ACTION_CANCEL) parent.removeView(mask)
                    true
                }
                parent.addView(mask,ViewGroup.LayoutParams(-1,-1))
                Toast.makeText(ctx,"点按页面取色",Toast.LENGTH_SHORT).show()
            },250)
        }
        val dialog=dlg.show()
        if(mixed) {
            use=dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply { isEnabled=false }
            star.isEnabled=false
            sample.visibility=View.INVISIBLE
            hex.text.clear()
        }
    }
}
