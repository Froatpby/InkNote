package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import com.inknote.app.R
import com.inknote.app.data.Repo
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object StudyDirectory {
    internal data class Row(val card:Study.Card, val title:String, val detail:String, val image:File?,
                            val keywords:String, val filters:Set<String>, val question:Study.Question?=null) {
        val searchable by lazy(LazyThreadSafetyMode.NONE) { ExcerptLocations.searchable(keywords) }
    }
    internal fun select(rows:List<Row>, query:String, filter:String):List<Row> {
        val words=query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        return rows.filter { row ->
            (filter=="全部" || filter in row.filters) && words.all { row.searchable.contains(it,true) }
        }
    }

    fun questions(a:Activity,shelf:Study.Shelf,origin:String?=null,initial:String="全部") {
        fun entries():List<Row> {
            val rows=mutableListOf<Row>()
            for ((id,questions) in shelf.questions) {
                if(origin!=null && origin!=id) continue
                val book=Repo.getActive(id)?.name ?: Repo.getActive(shelf.workbooks[id])?.name.orEmpty()
                for ((i,q) in questions.withIndex()) {
                    val tags=buildSet {
                        if(q.bookmarked) add("已加书签")
                        if(!q.hasSolution) add("待补解析")
                        if(q.current) add("上次练到这里")
                    }
                    val detail=buildList {
                        if(origin==null) add(book)
                        addAll(tags)
                        if(q.hasSolution) add("有解析")
                    }.joinToString("  ·  ")
                    val title="第 ${i+1} 题    "+q.title.lineSequence().first()
                    rows.add(Row(q.card,title,detail,q.image,
                        "$book $title ${q.card.title} ${q.card.sourceLabel.orEmpty()} ${q.card.data.optString("reason")}",tags,q))
                }
            }
            return rows
        }
        val rows=entries()
        val start=if(origin==null) 0 else rows.indexOfFirst { it.question?.current==true }.coerceAtLeast(0)
        show(a,rows,"错题目录","搜索书名、题目、错因或知识点",listOf("全部","已加书签","待补解析"),
            start,{ "整理 $it 题" },{ Study.actions(a,shelf,it) },initial,::entries) { card ->
            WrongBooks.open(a,shelf,card.origin,card.key)
        }
    }

    fun cards(a:Activity,cards:List<Study.Card>,run:(List<Study.Card>)->Unit) {
        val now=System.currentTimeMillis()
        val date=SimpleDateFormat("MM-dd HH:mm",Locale.CHINA)
        val names=mutableMapOf<String,String>()
        val rows=cards.map { card ->
            val name=names.getOrPut(card.origin) { Repo.getActive(card.origin)?.name ?: card.title }
            val title=card.data.optString("question").ifBlank { card.title }
            val due=card.data.optLong("due")
            val tags=buildSet {
                if(due<=now) add("待复习")
                if(due==0L) add("新卡")
                if(card.data.optInt("lastGrade",-1) in 0..1) add("需巩固")
            }
            val status=when {
                due==0L -> "新卡"
                due<=now -> "待复习"
                else -> date.format(Date(due))+" 复习"
            }
            val detail=listOfNotNull(status,if("需巩固" in tags) "需巩固" else null,name).joinToString("  ·  ")
            val safePreview=card.preview?.takeIf {
                (card.data.optJSONArray("masks")?.length() ?: 0)==0 && !card.data.has("members")
            }
            Row(card,title.lineSequence().first(),detail,safePreview,"$name $title ${card.title} ${card.sourceLabel.orEmpty()}",tags)
        }
        show(a,rows,"卡片目录","搜索书名、卡片标题或来源页",listOf("全部","待复习","新卡","需巩固"),
            0,{ "复习 $it 张" },run) { run(listOf(it)) }
    }

    private fun show(a:Activity,entries:List<Row>,title:String,hint:String,filters:List<String>,
                     start:Int,caption:(Int)->String,batch:(List<Study.Card>)->Unit,initial:String="全部",
                     reload:(()->List<Row>)?=null,open:(Study.Card)->Unit) {
        var rows=entries
        lateinit var afterEdit:()->Unit
        fun dp(n:Int)=UiKit.dp(a,n.toFloat())
        val brand=UiKit.color(a,R.color.brand)
        val muted=UiKit.color(a,R.color.icon_dim)
        val box=a.column().apply { isFocusableInTouchMode=true;setPadding(dp(18),dp(14),dp(18),dp(6)) }
        val info=TextView(a).apply { textSize=18f; paint.isFakeBoldText=true;setTextColor(UiKit.color(a,R.color.icon)) }
        box.addView(info)
        val query=EditText(a).apply { this.hint=hint;isSingleLine=true;textSize=15f;minimumHeight=dp(45) }
        box.addView(query)
        val chips=a.row()
        box.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled=false;addView(chips) })
        val empty=TextView(a).apply {
            text="没有匹配项，试试其他关键词或筛选条件"
            setTextColor(muted);gravity=Gravity.CENTER;minimumHeight=dp(72)
        }
        box.addView(empty)
        var choice=initial
        var matches=if(choice=="全部") rows else select(rows,"",choice)
        lateinit var dialog:AlertDialog
        fun explain(row:Row) {
            val q=row.question ?: return
            val index=matches.indexOf(row)
            if(index<0) return
            val next=matches.asSequence().drop(index+1).firstOrNull {
                it.question?.face!=null && !it.question.hasSolution
            }
            ExplanationDialog.show(a,row.title,q,next!=null) { advance ->
                afterEdit()
                if(advance && next!=null && dialog.isShowing) {
                    matches.find { it.question===next.question }?.let {
                        dialog.listView.setSelection(matches.indexOf(it))
                        explain(it)
                    }
                }
            }
        }
        fun adapter():StudyRows {
            val shown=matches
            return StudyRows(a,shown.map { it.title+"\n"+it.detail },shown.map { it.image },{ i ->
                val question=shown[i].question
                when {
                    question==null -> "编辑"
                    question.face==null -> null
                    question.face.data.has("exerciseKey") -> "复习"
                    else -> "制卡"
                }
            },explanation=if(reload==null) null else { i ->
                val q=shown[i].question
                if(q?.face==null) null else if(q.hasSolution) "解析" else "补解析"
            },onExplain={ i -> explain(shown[i]) }) { i ->
                val row=shown[i]
                if(row.question!=null) Study.linkQuestion(a,row.question) { dialog.dismiss() }
                else Study.manageCard(a,row.card) { dialog.dismiss() }
            }
        }
        dialog=AlertDialog.Builder(a).setCustomTitle(box).setAdapter(adapter(),null)
            .setNegativeButton("返回",null).setPositiveButton(caption(rows.size),null).show()
        dialog.window?.apply {
            setLayout(minOf(dp(700),(a.resources.displayMetrics.widthPixels*.95f).toInt()),-2)
            clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        }
        val list=dialog.listView
        val action=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        fun refresh(initial:Boolean=false) {
            if(!initial) {
                matches=select(rows,query.text.toString(),choice)
                list.adapter=adapter()
            }
            info.text=a.getString(R.string.study_result_count,title,matches.size,rows.size)
            action.text=caption(matches.size)
            action.isEnabled=matches.isNotEmpty()
            empty.visibility=if(matches.isEmpty()) View.VISIBLE else View.GONE
            for(i in filters.indices) {
                val b=chips.getChildAt(i) as TextView
                b.isSelected=choice==filters[i]
                b.setTextColor(if(b.isSelected) Color.WHITE else brand)
                b.background=UiKit.rippleRound(a,if(b.isSelected) brand else UiKit.color(a,R.color.tool_sel),12f)
            }
            list.setSelection(if(initial && choice=="全部") (start-1).coerceAtLeast(0) else 0)
        }
        afterEdit={
            if(dialog.isShowing && reload!=null) {
                val position=list.firstVisiblePosition
                val offset=list.getChildAt(0)?.top ?: 0
                rows=reload()
                refresh()
                if(matches.isNotEmpty()) list.setSelectionFromTop(position.coerceIn(matches.indices),offset)
            }
        }
        for(filter in filters) chips.addView(a.pill(filter) {
            choice=filter
            refresh()
        },LinearLayout.LayoutParams(-2,dp(40)).apply { marginEnd=dp(6) })
        query.doAfterTextChanged { refresh() }
        list.setOnItemClickListener { _,_,index,_ ->
            val row=matches.getOrNull(index) ?: return@setOnItemClickListener
            dialog.dismiss()
            open(row.card)
        }
        action.setOnClickListener {
            if(matches.isEmpty()) return@setOnClickListener
            dialog.dismiss()
            batch(matches.map { it.card })
        }
        refresh(true)
    }
}
