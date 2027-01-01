package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.graphics.Color
import com.inknote.app.App
import android.widget.*
import com.inknote.app.Prefs
import com.inknote.app.R
import com.inknote.app.data.Exporter
import com.inknote.app.data.Repo
import com.inknote.app.data.Versions
import com.inknote.app.ink.*
import com.inknote.app.model.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal object ReviewSheet {
    private const val MASK = "mask"
    private const val ANSWER = "answer"
    private const val TINT = 0xffffe39b.toInt()
    private const val INK = 0xff174482.toInt()

    private fun layers(editMask: Boolean, reveal: Boolean, back: Boolean): String {
        fun state(locked:Boolean,hidden:Boolean) = JSONObject().put("locked",locked).put("hidden",hidden)
        return JSONObject().put("current",if(editMask) MASK else ANSWER)
            .put("layers",JSONObject()
                .put("base",state(true,reveal && back))
                .put("back",state(true,!reveal))
                .put(MASK,state(!editMask,reveal))
                .put(ANSWER,state(editMask,reveal))).toString()
    }

    private fun masks(p:Page) = JSONArray().apply {
        for(t in p.items.filterIsInstance<TapeItem>()) put(JSONArray()
            .put(t.x1).put(t.y1).put(t.x2).put(t.y2).put(t.thickness))
    }

    private fun prepare(card:Study.Card,dir:File): Page {
        try {
            check(dir.mkdir())
            val members=card.data.optJSONArray("members")
            val asset=card.preview?.takeIf { members==null && it.isFile }
            val file=File(dir,"front.png")
            val book=if(asset!=null) {
                Versions.linkOrCopy(asset,file)
                null
            } else {
                val nb=checkNotNull(Repo.loadNotebook(card.book)) { "原笔记已移除" }
                val front=checkNotNull(Study.picture(card,false,true,nb)) { "未找到摘录图片" }
                try { file.outputStream().use { Exporter.writePng(front,it) } } finally { front.recycle() }
                nb
            }
            val bitmap=checkNotNull(ImageCache.get(file)) { "未能加载题面" }
            val height=560f*bitmap.height/bitmap.width
            val rect=RectF(18f,18f,578f,18f+height)
            val space=if(card.data.has("exerciseKey")) 270f else 70f
            val page=Page(template=Template.BLANK,width=596f,height=maxOf(235f,height+space))
            page.items.add(ImageItem(file.name,rect))
            if(book!=null) {
                val source=checkNotNull(book.pages.find { it.id==card.page }) { "来源页已移除" }
                val ids=hashSetOf(card.item)
                if(members!=null) for(i in 0 until members.length()) ids.add(members.optString(i))
                if(source.items.any { it is TapeItem && it.uid in ids }) {
                    val back=checkNotNull(Study.picture(card,true,true,book))
                    val backFile=File(dir,"back.png")
                    try { backFile.outputStream().use { Exporter.writePng(back,it) } } finally { back.recycle() }
                    checkNotNull(ImageCache.get(backFile)) { "未能加载背面" }
                    page.items.add(ImageItem(backFile.name,RectF(rect)).apply { layer="back" })
                }
            }
            val saved=card.data.optJSONArray("masks") ?: JSONArray()
            for(i in 0 until saved.length()) {
                val row=saved.optJSONArray(i) ?: continue
                val v=FloatArray(5) { row.optDouble(it).toFloat() }
                if(v.all { it.isFinite() } && v[4] in 4f..100f)
                    page.items.add(TapeItem(v[0],v[1],v[2],v[3],v[4],TINT).apply { layer=MASK })
            }
            return page
        } catch(e:Throwable) {
            dir.deleteRecursively()
            throw e
        }
    }

    internal fun interval(data:JSONObject, grade:Int):Int {
        val days=data.optInt("interval",1).coerceIn(1,365)
        return when(grade) {
            0 -> 0
            1 -> 1
            2 -> minOf(365,days*2)
            3 -> minOf(365,days*4)
            else -> error("无效的掌握程度")
        }
    }

    internal fun grade(data:JSONObject, grade:Int, now:Long) {
        val days=interval(data,grade)
        data.put("interval",days).put("due",now+if(days==0) 600000L else days*86400000L)
            .put("lastGrade",grade).put("lastReviewedAt",now)
    }

    internal class Draft(val answers:List<PageItem>,val tool:Tool,val revealed:Boolean,val showSolution:Boolean)

    fun open(a:Activity,card:Study.Card,index:Int,count:Int,onExit:()->Unit={},
             onSkip:(()->Unit)?=null,round:ReviewRound?=null,next:()->Unit) {
        val dir=File(a.cacheDir,"review_"+newId())
        val wait=AlertDialog.Builder(a).setMessage("正在打开复习卡片…").setCancelable(false).show()
        App.bg {
            val result=runCatching { prepare(card,dir) }
            App.ui {
                if(a.isDestroyed || a.isFinishing || !wait.isShowing) {
                    App.bg { dir.deleteRecursively() }
                    return@ui
                }
                wait.dismiss()
                result.fold({ present(a,card,it,dir,index,count,onExit,onSkip,round,next) }) { err ->
                    val prompt=AlertDialog.Builder(a).setTitle("第 ${index+1} 张卡片无法打开")
                        .setMessage(err.message ?: "请检查题面或原摘录")
                        .setNegativeButton("退出复习") { _,_->onExit() }.setOnCancelListener { onExit() }
                        .setPositiveButton("重试") { _,_->open(a,card,index,count,onExit,onSkip,round,next) }
                    if(onSkip!=null) prompt.setNeutralButton("跳过") { _,_->onSkip() }
                    prompt.show()
                }
            }
        }
    }

    private fun present(a:Activity,card:Study.Card,page:Page,dir:File,index:Int,count:Int,
                        onExit:()->Unit,onSkip:(()->Unit)?,round:ReviewRound?,next:()->Unit) {
        val original=masks(page).toString()
        val back=page.items.any { it.layer=="back" }
        val linked=card.data.has("exerciseKey")
        val draft=round?.takeDraft(index)
        if(draft!=null) page.items.addAll(draft.answers)
        var mode=draft?.tool ?: if (linked || back || page.items.any { it is TapeItem }) Tool.PEN else Tool.TAPE
        var revealed=draft?.revealed ?: false
        page.layerState=layers(mode==Tool.TAPE,revealed,back)
        val cv=InkCanvasView(a).apply {
            strokeColor[0]=INK
            strokeWidth[0]=1.45f
            tapeColor=TINT
            tapeThickness=28f
            tool=mode
            setDocument(Notebook(newId(),"复习",arrayListOf(page)),dir,null)
        }
        val metrics=a.resources.displayMetrics
        val palette=Palette.current
        val brand=palette[R.color.brand]
        val ink=palette[R.color.icon]
        val dim=palette[R.color.icon_dim]
        val paper=palette[R.color.bar]
        fun dp(n:Int)=UiKit.dp(a,n.toFloat())
        fun label(value:String,size:Float,color:Int,bold:Boolean=false)=TextView(a).apply {
            text=value; textSize=size; setTextColor(color)
            paint.isFakeBoldText=bold
            gravity=Gravity.CENTER_VERTICAL
        }
        val narrow=metrics.widthPixels<dp(520)
        val inset=dp(if(narrow) 8 else 18)
        val body=a.column().apply {
            setPadding(inset,dp(12),inset,dp(12))
            setBackgroundColor(palette[R.color.desk])
        }
        val header=a.row()
        val quit=UiKit.iconBtn(a,R.drawable.ic_close,"退出复习",40f,10f) {}
        header.addView(quit)
        val heading=if(narrow) "${index+1} / $count" else a.getString(R.string.review_heading,index+1,count,
            Repo.getActive(card.origin)?.name ?: card.title)
        val title=label(heading,16f,ink,true).apply {
            setSingleLine();ellipsize=android.text.TextUtils.TruncateAt.END
        }
        header.addView(title,LinearLayout.LayoutParams(0,-2,1f))
        val note=a.pill(if(linked) "回到错题" else "回到笔记") {}
        val skip=a.pill("跳过") {}
        if(onSkip!=null) header.addView(skip)
        header.addView(note)
        val edit=a.pill("编辑背面") {}
        if(narrow) for(button in listOf(skip,note,edit)) {
            button.setPadding(dp(6),dp(6),dp(6),dp(6))
            button.minWidth=dp(42)
            button.minHeight=dp(42)
        }
        edit.setTextColor(brand)
        header.addView(edit)
        body.addView(header)
        val progress=ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal).apply {
            max=count
            progress=index+1
            progressTintList=android.content.res.ColorStateList.valueOf(brand)
        }
        body.addView(progress,-1,dp(12))
        val cardView=a.column().apply {
            background=UiKit.roundBg(paper,dp(20).toFloat(),palette[R.color.bar_line],dp(1))
            elevation=dp(2).toFloat()
            setPadding(dp(16),dp(12),dp(16),dp(10))
        }
        body.addView(cardView,LinearLayout.LayoutParams(-1,0,1f).apply { topMargin=dp(10);bottomMargin=dp(10) })
        val caption=a.row()
        val badge=label("正面",13f,brand,true).apply {
            gravity=Gravity.CENTER
            background=UiKit.roundBg(palette[R.color.tool_sel],dp(10).toFloat())
        }
        caption.addView(badge,dp(58),dp(32))
        caption.addView(label(card.data.optString("question",card.title),17f,ink,true).apply {
            setSingleLine()
            ellipsize=android.text.TextUtils.TruncateAt.END
            setPadding(dp(14),0,0,0)
        },LinearLayout.LayoutParams(0,-2,1f))
        caption.addView(a.pill("查看原文") {
            ReviewSource.show(a,card.captureSource ?: Knowledge.ref(card.book,card.page))
        })
        val compare=a.pill("对照题面") {}
        caption.addView(compare)
        cardView.addView(caption)
        val bar=a.row()
        val track=HorizontalScrollView(a).apply { addView(bar); isHorizontalScrollBarEnabled=false }
        val answer=label(card.data.optString("answer"),17f,ink,true).apply {
            setPadding(dp(10),0,dp(10),0)
            gravity=Gravity.CENTER
            maxLines=2
            ellipsize=android.text.TextUtils.TruncateAt.END
            setOnClickListener {
                if(text.isNotBlank()) AlertDialog.Builder(a).setTitle("答案与解析").setMessage(text)
                    .setPositiveButton("返回",null).show()
            }
        }
        val overlay=OverlayView(a)
        cv.overlay=overlay
        val solution=ExcerptPreview.Picture(a,enlargeOnTap=true).apply { contentDescription="卡片背面解析" }
        val stage=FrameLayout(a).apply {
            addView(cv,FrameLayout.LayoutParams(-1,-1))
            addView(overlay,FrameLayout.LayoutParams(-1,-1))
            addView(solution,FrameLayout.LayoutParams(-1,-1))
        }
        cardView.addView(stage,LinearLayout.LayoutParams(-1,0,1f))
        val strip=FrameLayout(a).apply {
            addView(track,FrameLayout.LayoutParams(-2,-1,Gravity.CENTER))
            addView(answer,FrameLayout.LayoutParams(-1,-1))
        }
        cardView.addView(strip,-1,dp(48))
        val hint=label("",13f,dim).apply { gravity=Gravity.CENTER;maxLines=2 }
        val undoGrade=if(round?.canUndo==true) a.pill("撤销上次评分") {}.apply { setTextColor(brand) } else null
        body.addView(a.row().apply {
            addView(hint,LinearLayout.LayoutParams(0,-1,1f))
            if(undoGrade!=null) addView(undoGrade)
        },-1,dp(38))
        val controls=a.row().apply { gravity=Gravity.CENTER }
        val flip=a.pill("翻面看答案") {}.apply {
            background=UiKit.rippleRound(a,brand,14f)
            textSize=16f
            paint.isFakeBoldText=true
            setTextColor(Color.WHITE)
        }
        controls.addView(flip,LinearLayout.LayoutParams(dp(230),dp(48)))
        val grades=a.row()
        controls.addView(grades,LinearLayout.LayoutParams(if(metrics.widthPixels<dp(620)) -1 else -2,-2))
        body.addView(controls,-1,dp(54))
        val dialog=AlertDialog.Builder(a).setView(body).setCancelable(false).show()
        dialog.window?.setLayout(minOf(dp(1100),(metrics.widthPixels*.98f).toInt()),(metrics.heightPixels*.96f).toInt())
        dialog.setOnDismissListener { solution.image=null;App.bg { dir.deleteRecursively() } }
        val buttons=linkedMapOf<Tool,TextView>()
        var showSolution=draft?.showSolution ?: false
        var version=0
        fun paint() {
            cv.tool=if(revealed) Tool.HAND else mode
            cv.readOnly=revealed
            val state=layers(mode==Tool.TAPE,revealed,back)
            if(page.layerState != state) {
                page.layerState=state
                page.touch()
                cv.invalidate()
                overlay.invalidate()
            }
            val custom=revealed && showSolution && solution.image!=null
            solution.visibility=if(custom) View.VISIBLE else View.GONE
            cv.visibility=if(custom) View.INVISIBLE else View.VISIBLE
            overlay.visibility=cv.visibility
            badge.text=if(revealed) "背面" else "正面"
            badge.background=UiKit.roundBg(if(revealed) brand else palette[R.color.tool_sel],dp(10).toFloat())
            badge.setTextColor(if(revealed) Color.WHITE else brand)
            flip.visibility=if(revealed) View.GONE else View.VISIBLE
            grades.visibility=if(revealed) View.VISIBLE else View.GONE
            track.visibility=if(revealed) View.INVISIBLE else View.VISIBLE
            answer.visibility=if(revealed) View.VISIBLE else View.INVISIBLE
            compare.visibility=if(revealed && solution.image!=null) View.VISIBLE else View.GONE
            compare.text=if(custom) "对照题面" else "查看背面"
            hint.text=when {
                revealed && !back && page.items.none { it is TapeItem } && solution.image==null && answer.text.isBlank() ->
                    "背面还没有答案，点右上角「编辑背面」添加解析。"
                revealed -> if(index+1==count) "选择掌握程度，完成本轮复习" else "选择掌握程度，进入下一张"
                mode==Tool.TAPE -> "拖动胶带遮住答案，再选手写或文字。也可以直接翻面。"
                mode==Tool.TEXT -> "轻点空白处输入，点已填文字可以修改。"
                mode==Tool.ERASER -> "橡皮只擦除本轮作答。"
                linked -> "在题面下方作答，翻面核对解析。本轮笔迹不会写入错题本。"
                else -> "在胶带上写下答案，然后翻面核对。"
            }
            for((tool,button) in buttons) {
                val active=tool==mode.sheetButton
                if(button.tag==active) continue
                button.tag=active
                button.isSelected=active
                button.setTextColor(UiKit.color(a,if(button.isSelected) R.color.bar else R.color.icon))
                button.background=UiKit.rippleRound(a,UiKit.color(a,if(button.isSelected) R.color.brand else R.color.bar),16f)
            }
        }
        fun refreshBack() {
            val request=++version
            solution.image=null
            answer.text=card.data.optString("answer")
            if(!SolutionSheet.hasBack(card) && card.workbook==null) return
            App.bg {
                val result=runCatching { SolutionSheet.cardPreview(a,card) }
                App.ui {
                    if(dialog.isShowing && request==version) {
                        result.onFailure { answer.text=it.message ?: "背面未能载入" }
                        solution.image=result.getOrNull()
                        if(revealed) paint()
                    } else result.getOrNull()?.recycle()
                }
            }
        }
        refreshBack()
        edit.setOnClickListener {
            SolutionSheet.editBack(a,card) {
                revealed=true
                showSolution=true
                refreshBack()
                paint()
            }
        }
        compare.setOnClickListener { showSolution=!showSolution;paint() }
        flip.setOnClickListener { revealed=true;showSolution=true;paint() }
        fun select(tool:Tool) {
            if (mode==Tool.TAPE) cv.setAllTapesRevealed(false)
            mode=tool
            paint()
        }
        for((tool,name) in listOf(Tool.TAPE to "胶带",Tool.PEN to "手写",Tool.TEXT to "文字",Tool.ERASER to "橡皮")) {
            buttons[tool]=a.sheetToolButton(tool,name,::select).also(bar::addView)
        }
        bar.addView(a.pill("胶带宽度") {
            val widths=listOf(14,22,28,38,52,72)
            a.chooseItem("胶带宽度",widths.map { "$it pt" }) { i ->
                cv.tapeThickness=widths[i].toFloat()
                mode=Tool.TAPE
                paint()
            }
        })
        bar.addView(a.pill("撤销") { cv.undoAction() })
        bar.addView(a.pill("重做") { cv.redoAction() })
        fun clear(tool:Tool) {
            val last=mode
            mode=tool
            paint()
            cv.clearPage(0)
            mode=last
            paint()
        }
        bar.addView(a.pill("重新作答") { clear(Tool.PEN) })
        bar.addView(a.pill("清除胶带") { clear(Tool.TAPE) })
        val input=a.pill("") {}
        fun inputState() { input.text=if(cv.stylusOnlyOverride ?: Prefs.stylusOnly) "仅手写笔" else "手指与笔" }
        inputState()
        input.setOnClickListener { cv.stylusOnlyOverride=!(cv.stylusOnlyOverride ?: Prefs.stylusOnly);inputState() }
        bar.addView(input)
        cv.listener=object:InkCanvasView.Listener {
            override fun onTextRequest(pageIndex:Int,existing:TextItem?,x:Float,y:Float) {
                if(revealed) return
                val field=EditText(a).apply { this.hint="输入答案";setText(existing?.text);setSelection(text.length) }
                val mask=page.items.lastOrNull { it is TapeItem && it.bounds.contains(x,y) } as? TapeItem
                val font=mask?.let { (it.thickness*.56f).coerceIn(9f,24f) } ?: 16f
                val left=(mask?.let { minOf(it.x1,it.x2) } ?: existing?.x ?: x).coerceIn(0f,page.width-26f)
                val available=page.width-left-4f
                val width=(mask?.let { kotlin.math.abs(it.x2-it.x1) } ?: existing?.boxWidth ?: available)
                    .coerceIn(20f,available)
                fun response(value:String):TextItem {
                    val paint=android.graphics.Paint().apply { textSize=font }
                    val size=if(mask==null) existing?.fontSize ?: font else
                        font*((width-2f)/paint.measureText(value).coerceAtLeast(1f)).coerceIn(8f/font,1f)
                    val top=(mask?.let { (it.y1+it.y2)*.5f-size*.7f } ?: existing?.y ?: y)
                        .coerceIn(0f,page.height-size*1.5f)
                    return TextItem(value,left,top,width,size,INK)
                }
                AlertDialog.Builder(a).setTitle("填写答案").setView(field)
                    .setPositiveButton("确定") { _,_ ->
                        val value=field.text.toString()
                        val item=if(value.isBlank()) null else response(value)
                        cv.putText(0,existing,item)
                    }.setNegativeButton("取消",null).show()
                field.requestFocus()
            }
        }
        var saving=false
        fun responses()=Draft(page.items.filter { it.layer==ANSWER },mode,revealed,showSolution)
        fun finish(grade:Int?=null, after:()->Unit = onExit) {
            if(saving || !dialog.isShowing) return
            saving=true
            val saved=masks(page)
            if(grade!=null || saved.toString()!=original) {
                var before=emptyMap<String,Long>()
                Study.save(a,card,Study.Kind.REVIEW,failed={ saving=false },change={ data ->
                    data.put("masks",saved)
                    if (grade!=null) {
                        before=ReviewRound.schedule(data)
                        grade(data,grade,System.currentTimeMillis())
                    }
                }) {
                    if(grade!=null) round?.graded(index,before,responses())
                    dialog.dismiss()
                    after()
                }
            } else { dialog.dismiss();after() }
        }
        undoGrade?.setOnClickListener { finish { round?.undo(index,responses()) } }
        if(onSkip!=null) skip.setOnClickListener { finish(after=onSkip) }
        quit.setOnClickListener { finish() }
        dialog.setOnKeyListener { _,key,event ->
            if(key!=android.view.KeyEvent.KEYCODE_BACK) false
            else { if(event.action==android.view.KeyEvent.ACTION_UP) finish(); true }
        }
        note.setOnClickListener { finish { onExit();Knowledge.open(a,Knowledge.ref(card.book,card.page)) } }
        val compact=metrics.widthPixels<dp(620)
        val options=listOf(if(compact) "正面" else "继续作答","忘记了","困难","一般","简单")
        val accents=listOf(dim,0xffb0423a.toInt(),0xff98550c.toInt(),0xff2c5f9c.toInt(),brand)
        for((i,name) in options.withIndex()) {
            val hue=accents[i]
            fun choose() {
                if(i==0) { revealed=false;paint() }
                else finish(i-1,next)
            }
            val button=LinearLayout(a).apply {
                orientation=LinearLayout.VERTICAL
                gravity=Gravity.CENTER
                background=UiKit.rippleRound(a,(hue and 0xffffff) or 0x18000000,12f)
                addView(label(name,if(compact) 13f else 15f,hue,true).apply {
                    gravity=Gravity.CENTER
                    setOnClickListener { choose() }
                })
                if(i>0) {
                    val days=interval(card.data,i-1)
                    val delay=if(days==0) "10 分钟" else "$days 天"
                    addView(label(delay,if(compact) 10f else 12f,hue).apply { gravity=Gravity.CENTER })
                    contentDescription="$name，$delay 后复习"
                }
                setOnClickListener { choose() }
            }
            grades.addView(button,LinearLayout.LayoutParams(if(compact) 0 else dp(105),dp(46),
                if(compact) 1f else 0f).apply { marginStart=dp(if(compact) 3 else 10) })
        }
        paint()
    }
}
