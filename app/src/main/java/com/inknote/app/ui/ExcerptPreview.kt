package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.*
import android.view.*
import android.widget.*
import com.inknote.app.App
import com.inknote.app.R
import com.inknote.app.data.Repo

internal object ExcerptPreview {
    internal class Picture(a:Activity,private val enlargeOnTap:Boolean=false):View(a) {
        private val viewport=PhotoViewport(this)
        private val paint=Paint(Paint.FILTER_BITMAP_FLAG)
        private val taps=GestureDetector(a,object:GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e:MotionEvent)=true
            override fun onSingleTapConfirmed(e:MotionEvent):Boolean {
                if(!enlargeOnTap || !isShown || a.isDestroyed || a.isFinishing) return false
                image?.let { zoom(a,it) }
                return true
            }
            override fun onDoubleTapEvent(e:MotionEvent)=e.actionMasked==MotionEvent.ACTION_UP
        })
        private var x=0f
        private var y=0f
        var image:Bitmap?=null
            set(value) { field=value;viewport.reset() }
        override fun onDraw(canvas:Canvas) {
            val bmp=image ?: return
            canvas.drawColor(Color.WHITE)
            canvas.drawBitmap(bmp,viewport.transform(bmp.width,bmp.height),paint)
        }
        override fun onTouchEvent(event:MotionEvent):Boolean {
            val doubleTap=taps.onTouchEvent(event)
            if(viewport.pinch(event)) return true
            if(event.actionMasked==MotionEvent.ACTION_UP && doubleTap) performClick()
            if(event.actionMasked==MotionEvent.ACTION_MOVE) viewport.pan(event.x-x,event.y-y)
            x=event.x; y=event.y
            return true
        }
        override fun performClick():Boolean {
            super.performClick()
            viewport.reset()
            return true
        }
    }

    fun zoom(a:Activity,image:Bitmap) {
        val view=Picture(a).apply {
            this.image=image
            contentDescription="解析图片，双指缩放，双击复原"
        }
        val dialog=AlertDialog.Builder(a).setView(view).setPositiveButton("返回",null).show()
        dialog.window?.setLayout(-1,-1)
        dialog.setOnDismissListener { view.image=null }
    }

    fun show(a:Activity,card:Study.Card,kind:Study.Kind,
             load:()->Bitmap?={ card.preview?.let(Study::excerptImage) },
             solution:Boolean=false,reselectLabel:String="重新选择",confirm:(Study.Card,Bitmap)->Unit) {
        val wrong=kind==Study.Kind.WRONG
        val name=Repo.getActive(card.origin)?.name ?: card.title
        val metrics=a.resources.displayMetrics
        fun dp(n:Int)=UiKit.dp(a,n.toFloat())
        val picture=Picture(a).apply { contentDescription="摘录预览，双指缩放，双击复原" }
        val status=TextView(a).apply {
            gravity=Gravity.CENTER
            text="正在加载摘录…"
        }
        val body=a.column().apply {
            isFocusableInTouchMode=true
            setPadding(dp(22),dp(6),dp(22),0)
            addView(TextView(a).apply {
                text=if(solution) "插入当前错题的解析" else
                    a.getString(if(wrong) R.string.preview_wrong_target else R.string.preview_card_target,name)
                setTextColor(UiKit.color(a,R.color.brand))
                textSize=15f
                maxLines=2
            })
            addView(TextView(a).apply {
                text=card.sourceLabel?.let { "来源　$it\n收录于　${card.title}" }
                    ?: a.getString(R.string.preview_location,card.title)
                textSize=13f
                maxLines=2
                setPadding(0,dp(4),0,dp(10))
            })
            addView(FrameLayout(a).apply {
                setBackgroundColor(UiKit.color(a,R.color.desk))
                setPadding(dp(2),dp(2),dp(2),dp(2))
                addView(picture,-1,-1)
                addView(status,-1,-1)
            },LinearLayout.LayoutParams(-1,minOf(dp(430),(metrics.heightPixels*.46f).toInt()),1f))
        }
        val title=EditText(a).apply {
            hint=if(wrong) "题目名称（选填）" else "卡片标题（选填）"
            textSize=15f
            isSingleLine=true
            filters=arrayOf(android.text.InputFilter.LengthFilter(60))
        }
        if(!solution) body.addView(title)
        val builder=AlertDialog.Builder(a).setTitle(if(solution) "预览解析" else if(wrong) "预览错题" else "预览卡片")
            .setView(body).setNegativeButton(reselectLabel,null)
            .setPositiveButton(if(solution) "插入解析" else "确认添加",null)
        if(wrong) builder.setNeutralButton(if(solution) "裁剪解析" else "裁剪题目",null)
        val dialog=builder.show()
        dialog.window?.setLayout(minOf(dp(800),(metrics.widthPixels*.94f).toInt()),-2)
        var original:Bitmap?=null
        var crop:PhotoCrop?=null
        val trim=dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        trim?.isEnabled=false
        trim?.setOnClickListener {
            val source=original ?: return@setOnClickListener
            ScanSheet(a,source,false).preview(crop) { change,result ->
                if(dialog.isShowing) {
                    crop=change
                    picture.image=result
                } else result.recycle()
            }
        }
        val add=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        add.isEnabled=false
        add.setOnClickListener {
            if(!add.isEnabled || !dialog.isShowing) return@setOnClickListener
            add.isEnabled=false
            val image=picture.image ?: return@setOnClickListener
            val data=org.json.JSONObject(card.data.toString())
                .put("question",title.text.toString().trim().ifBlank { card.title })
            if(card.preview!=null) crop?.let { data.put("questionCrop",it.json()) }
            dialog.dismiss()
            confirm(card.copy(data=data),image)
        }
        dialog.setOnDismissListener { picture.image=null;original=null }
        App.bg {
            val bmp=runCatching(load).getOrNull()
            App.ui {
                if(!dialog.isShowing || a.isDestroyed || a.isFinishing) bmp?.recycle()
                else if(bmp==null) status.text="无法读取原图，请重新选择摘录"
                else {
                    original=bmp
                    picture.image=bmp
                    status.visibility=View.GONE
                    trim?.isEnabled=true
                    add.isEnabled=true
                }
            }
        }
    }
}
