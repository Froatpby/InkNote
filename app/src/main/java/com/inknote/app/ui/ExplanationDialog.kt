package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.view.KeyEvent
import android.view.View
import android.widget.*
import com.inknote.app.R
import com.inknote.app.ink.ImageCache
import java.io.File

internal object ExplanationDialog {
    fun show(a:Activity,title:String,q:Study.Question,hasNext:Boolean,done:(Boolean)->Unit) {
        lateinit var dialog:AlertDialog
        val fields=a.column().apply { isFocusableInTouchMode=true }
        val scroll=a.scrolling(fields)
        val data=q.card.data
        val pending=mutableListOf<WrongBooks.Clip>()
        var staging=false
        var saving=false
        var afterStage:(()->Unit)?=null
        val previews=LinearLayout(a).apply { orientation=LinearLayout.VERTICAL }
        fun dp(n:Int)=UiKit.dp(a,n.toFloat())
        fun thumbnail(file:File,description:String)=ImageView(a).apply {
            contentDescription=description
            setImageBitmap(ImageCache.getOrRequest(file,512f) {
                if(isAttachedToWindow) setImageBitmap(ImageCache.getOrRequest(file,512f) {})
            })
            setOnClickListener {
                a.prepare("正在打开图片…",{ checkNotNull(Study.excerptImage(file)) { "图片已移除，请重新摘录" } }) {
                    if(dialog.isShowing) ExcerptPreview.zoom(a,it) else it.recycle()
                }
            }
        }
        fields.addView(a.row().apply {
            q.image?.let { addView(thumbnail(it,"点按放大题目"),LinearLayout.LayoutParams(0,dp(88),1f)) }
            addView(a.column().apply {
                addView(a.pill("查看原文") {
                    ReviewSource.show(a,q.card.captureSource ?: Knowledge.ref(q.card.book,q.card.page),"返回错题")
                })
                if(q.card.workbook!=null) addView(a.pill("已存解析") {
                    a.prepare("正在读取解析…",{ checkNotNull(Study.solution(q.card)) { "未找到解析图片" } }) {
                        if(dialog.isShowing) ExcerptPreview.zoom(a,it) else it.recycle()
                    }
                })
            })
        })
        fun field(name:String,value:String)=EditText(a).apply {
            hint=name
            setText(value)
            textSize=16f
            fields.addView(this)
        }
        val answer=field("正确答案与解析",data.optString("answer"))
        val reason=field("错因与 #知识点",data.optString("reason"))
        fun refresh() {
            previews.removeAllViews()
            for((index,clip) in pending.withIndex()) {
                val number=index+1
                fun move(to:Int) {
                    pending.add(to,pending.removeAt(index))
                    refresh()
                }
                previews.addView(a.row().apply {
                    addView(TextView(a).apply {
                        text=a.getString(R.string.explanation_clip,number)
                        setTextColor(UiKit.color(a,R.color.icon_dim))
                    },LinearLayout.LayoutParams(0,-2,1f))
                    if(index>0) addView(a.pill("上移") { move(index-1) })
                    if(index<pending.lastIndex) addView(a.pill("下移") { move(index+1) })
                    addView(a.pill("移除") {
                        pending.removeAt(index).file.delete()
                        refresh()
                    }.apply { contentDescription="移除第 $number 张摘录" })
                })
                previews.addView(thumbnail(clip.file,"待保存的解析图片 $number，点按放大"),-1,dp(116))
            }
        }
        fields.addView(previews)
        fields.addView(StudyCapture.solutionActions(a,q.card.origin) { image ->
            if(!dialog.isShowing) { image.recycle();return@solutionActions }
            staging=true
            a.prepare("正在准备摘录…",{ runCatching { WrongBooks.Clip.stage(a,image) } }) { result ->
                staging=false
                val queued=afterStage
                afterStage=null
                val clip=result.getOrElse { return@prepare a.notice("摘录未保存，请检查可用空间后重试") }
                if(!dialog.isShowing) clip.file.delete()
                else {
                    pending.add(clip)
                    refresh()
                    scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                    queued?.invoke()
                }
            }
        })
        fields.addView(TextView(a).apply {
            text="新摘录将按顺序追加，已有解析和单独编辑过的卡片答案会保留。"
            setTextColor(UiKit.color(a,R.color.icon_dim))
            textSize=13f
        })
        val builder=AlertDialog.Builder(a).setTitle(title.take(60)).setView(scroll).setCancelable(false)
            .setNegativeButton("取消",null).setPositiveButton("保存解析",null)
        if(hasNext) builder.setNeutralButton("保存并补下一题",null)
        dialog=builder.show()
        dialog.window?.setLayout(minOf(dp(700),(a.resources.displayMetrics.widthPixels*.95f).toInt()),-2)
        dialog.setOnDismissListener { pending.forEach { it.file.delete() } }
        fun dirty()=pending.isNotEmpty() || answer.text.toString()!=data.optString("answer") ||
            reason.text.toString()!=data.optString("reason")
        fun store(advance:Boolean) {
            if(!dialog.isShowing || saving) return
            if(staging) { afterStage={ store(advance) };return }
            if(!dirty()) {
                if(advance) a.notice("请先填写或摘录解析") else dialog.dismiss()
                return
            }
            val text=answer.text.toString().trim()
            if(advance && text.isBlank() && pending.isEmpty() && q.card.workbook==null) {
                a.notice("请先填写或摘录解析")
                return
            }
            saving=true
            WrongBooks.saveExplanation(a,q,text,reason.text.toString().trim(),pending.toList(),failed={ saving=false }) {
                dialog.dismiss()
                done(advance)
            }
        }
        fun leave() {
            if(saving || staging) return
            if(!dirty()) dialog.dismiss()
            else AlertDialog.Builder(a).setMessage("保存这道题的解析和错因？")
                .setNegativeButton("继续编辑",null)
                .setNeutralButton("放弃修改") { _,_->dialog.dismiss() }
                .setPositiveButton("保存") { _,_->store(false) }.show()
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { leave() }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { store(false) }
        if(hasNext) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { store(true) }
        dialog.setOnKeyListener { _,code,event ->
            if(code!=KeyEvent.KEYCODE_BACK) false
            else { if(event.action==KeyEvent.ACTION_UP) leave();true }
        }
    }
}
