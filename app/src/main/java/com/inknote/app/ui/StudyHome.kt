package com.inknote.app.ui

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.text.TextUtils
import android.view.*
import android.widget.*
import com.inknote.app.App
import com.inknote.app.R
import com.inknote.app.data.Repo

internal class StudyHome(private val host:Activity, val kind:Study.Kind) :
    Dialog(host,android.R.style.Theme_Material_Light_NoActionBar) {
    private val wrong=kind==Study.Kind.WRONG
    private var request=0
    private var rendered=false
    private var grid:GridView?=null
    private var bookOrder=emptyList<String>()
    private val theme=Palette.current
    private val accent=theme[R.color.brand]
    private val ink=theme[R.color.icon]
    private val muted=theme[R.color.icon_dim]
    private val paper=theme[R.color.bar]
    private val edge=dp(if(host.resources.configuration.screenWidthDp<600) 16 else 36)
    private val content=LinearLayout(host).apply {
        orientation=LinearLayout.VERTICAL
        setBackgroundColor(theme[R.color.desk])
    }
    private fun dp(n:Int)=UiKit.dp(host,n.toFloat())
    private fun label(value:String,size:Float,color:Int=ink,bold:Boolean=false)=TextView(host).apply {
        text=value; textSize=size; paint.isFakeBoldText=bold
        setTextColor(color); maxLines=1; ellipsize=TextUtils.TruncateAt.END
        gravity=Gravity.CENTER_VERTICAL
    }
    private fun button(title:String,primary:Boolean=false,action:()->Unit)=label(title,14f,
        if(primary) Color.WHITE else accent,true).apply {
        setPadding(dp(16),0,dp(16),0)
        gravity=Gravity.CENTER
        minimumHeight=dp(42)
        background=UiKit.rippleRound(host,if(primary) accent else theme[R.color.tool_sel],13f)
        setOnClickListener { action() }
    }
    private fun bar()=host.row().apply { setPadding(edge,0,edge,0) }
    private fun space(w:Int=0,h:Int=0)=Space(host).apply { layoutParams=LinearLayout.LayoutParams(dp(w),dp(h)) }

    private inner class Tile : LinearLayout(host) {
        val cover = host.row()
        val name = label("",18f,Color.WHITE,true).apply {
            maxLines=2
            gravity=Gravity.BOTTOM
        }
        val count = label("",14f,ink,true)
        val detail = label("",13f,muted)
        val directory = label("目录",14f,accent,true).apply {
            gravity=Gravity.CENTER
            background=UiKit.rippleRound(host,theme[R.color.tool_sel],10f)
            isFocusable=false
        }
        var color = 0
        init {
            orientation=VERTICAL
            setPadding(dp(13),dp(13),dp(13),dp(13))
            background=UiKit.roundBg(paper,dp(17).toFloat(),theme[R.color.bar_line],dp(1))
            cover.addView(space(w=10))
            if(wrong) cover.addView(View(host).apply { setBackgroundColor(0x42ffffff) },dp(2),-1)
            cover.addView(LinearLayout(host).apply {
                orientation=VERTICAL
                setPadding(dp(14),dp(14),dp(10),dp(14))
                addView(ImageView(host).apply {
                    setImageResource(if(wrong) R.drawable.ic_note_wrong else R.drawable.ic_note_cards)
                    setColorFilter(Color.WHITE)
                },dp(26),dp(26))
                addView(name,LayoutParams(-1,0,1f))
            },LayoutParams(0,-1,1f))
            addView(cover,-1,dp(if(wrong) 157 else 112))
            addView(space(h=12))
            addView(host.row().apply {
                addView(LinearLayout(host).apply {
                    orientation=VERTICAL
                    addView(count)
                    addView(space(h=5))
                    addView(detail)
                },LayoutParams(0,-2,1f))
                addView(directory,dp(48),dp(44))
            })
        }
    }

    @Suppress("DEPRECATION")
    override fun onStart() {
        super.onStart()
        window?.setLayout(-1,-1)
        window?.statusBarColor=paper
        window?.navigationBarColor=theme[R.color.desk]
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(content) { view,insets ->
            val bars=insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left,bars.top,bars.right,bars.bottom)
            insets
        }
        setContentView(content)
        content.addView(label("正在读取"+kind.label+"…",15f,muted).apply { gravity=Gravity.CENTER },-1,-1)
        reload()
    }

    override fun onStop() {
        stopTimer()
        request++
        (host as? AppearanceActivity)?.let { if(it.studyHome===this) it.studyHome=null }
        super.onStop()
    }

    fun reload() {
        val ticket=++request
        App.bg {
            val result=runCatching { Study.scan(kind) }
            App.ui {
                if(ticket==request && isShowing && !host.isDestroyed && !host.isFinishing) result.fold(::render) {
                    if(grid==null) dismiss()
                    host.notice("读取学习记录失败，请重试")
                }
            }
        }
    }

    fun resumeShelf() {
        if(rendered) reload()
    }

    private var dueRefresh:Runnable?=null
    private fun stopTimer() {
        dueRefresh?.let { content.removeCallbacks(it) }
        dueRefresh=null
    }

    internal fun render(shelf:Study.Shelf) {
        stopTimer()
        rendered=true
        request++
        val position=android.util.SparseArray<android.os.Parcelable>()
        grid?.saveHierarchyState(position)
        grid=null
        content.removeAllViews()
        val cards=shelf.cards
        val grouped=cards.groupBy { it.origin }
        val origins=if(wrong) grouped.keys + shelf.workbooks.keys else grouped.keys
        val books=bookOrder.filter { it in origins } + (origins - bookOrder.toSet())
        bookOrder=books
        val now=System.currentTimeMillis()
        val due=if(wrong) emptyList() else cards.filter { it.data.optLong("due")<=now }
        val nextDue=if(wrong) null else cards.asSequence().map { it.data.optLong("due") }.filter { it>now }.minOrNull()
        if(nextDue!=null) {
            dueRefresh=Runnable {
                if(isShowing && !host.isFinishing && !host.isDestroyed) render(shelf)
            }.also { content.postDelayed(it,(nextDue-now).coerceIn(500L,86_400_000L)) }
        }
        val pendingByOrigin=due.groupingBy { it.origin }.eachCount()
        val empty=if(wrong) books.isEmpty() else cards.isEmpty()
        fun startCrop() {
            if(wrong) StudyCapture.choose(host,shelf,null)
            else if(host is EditorActivity) { dismiss();host.startStudyCrop() }
            else if(shelf.documents.isEmpty()) host.notice("请先新建笔记或导入一本书")
            else host.chooseItem("选择要摘录的笔记",shelf.documents.map { it.name }) { i ->
                host.startActivity(Intent(host,EditorActivity::class.java)
                    .putExtra(EditorActivity.EXTRA_NOTEBOOK_ID,shelf.documents[i].id)
                    .putExtra("studyCrop",true))
            }
        }
        fun add() {
            if(!wrong && shelf.excerpts.isEmpty()) {
                android.app.AlertDialog.Builder(host).setTitle("暂无可添加的摘录")
                    .setMessage("先用笔记顶栏的剪刀框选一段内容，再从选区或这里添加。")
                    .setNegativeButton("返回",null).setPositiveButton("去摘录") { _,_->startCrop() }.show()
            } else Study.addFromShelf(host,kind,shelf)
        }
        fun runDeck(deck:List<Study.Card>) {
            if(deck.isEmpty()) { host.notice("今天的复习已完成");return }
            stopTimer()
            Study.practiceDeck(host,deck) {
                if(isShowing && !host.isFinishing && !host.isDestroyed) render(shelf)
            }
        }
        val header=host.row().apply {
            setBackgroundColor(paper)
            setPadding(dp(9),0,dp(16),0)
            addView(UiKit.iconBtn(host,R.drawable.ic_back,"返回",44f,11f) { dismiss() })
            addView(label(kind.label,21f,ink,true),LinearLayout.LayoutParams(0,-2,1f))
            addView(button(if(wrong) "＋ 添加错题" else "＋ 添加卡片",true,::add))
        }
        content.addView(header,-1,dp(68))
        content.addView(View(host).apply { setBackgroundColor(theme[R.color.bar_line]) },-1,dp(1))
        if(empty) {
            content.addView(LinearLayout(host).apply {
                gravity=Gravity.CENTER
                orientation=LinearLayout.VERTICAL
                addView(ImageView(host).apply {
                    setImageResource(if(wrong) R.drawable.ic_note_wrong else R.drawable.ic_note_cards)
                    setColorFilter(accent)
                    setPadding(dp(22),dp(22),dp(22),dp(22))
                    background=UiKit.roundBg(theme[R.color.tool_sel],dp(25).toFloat())
                },dp(92),dp(92))
                addView(space(h=20))
                addView(label(if(wrong) "还没有错题本" else "还没有复习卡片",21f,ink,true),-2,-2)
                addView(space(h=6))
                addView(label(if(wrong) "添加第一道题后，按原书自动分本" else "把一段摘录做成可以翻面的记忆卡",14f,muted),-2,-2)
                addView(space(h=22))
                if(!wrong || shelf.excerpts.isNotEmpty()) addView(button("从摘录添加",true,::add),dp(168),dp(44))
                addView(space(h=10))
                addView(button(if(wrong) "从文件摘录" else "去摘录",wrong && shelf.excerpts.isEmpty(),::startCrop),dp(168),dp(44))
            },-1,-1)
            return
        }
        val compact=host.resources.configuration.screenWidthDp<520
        fun overview(title:String,detail:String,action:String,run:()->Unit) {
            content.addView(space(h=if(compact) 10 else 18))
            content.addView(bar().apply {
                val panel=host.row().apply {
                    background=UiKit.roundBg(theme[R.color.tool_sel],dp(18).toFloat())
                    setPadding(dp(if(compact) 12 else 18),0,dp(if(compact) 12 else 18),0)
                    addView(LinearLayout(host).apply {
                        orientation=LinearLayout.VERTICAL
                        addView(label(title,if(compact) 16f else 19f,accent,true))
                        addView(space(h=3))
                        addView(label(detail,13f,muted))
                    },LinearLayout.LayoutParams(0,-2,1f))
                    addView(button(action,true,run))
                }
                addView(panel,-1,dp(if(compact) 76 else 88))
            })
        }
        if(wrong && shelf.questions.isNotEmpty()) {
            val total=shelf.questions.values.sumOf { it.size }
            val pending=shelf.questions.values.sumOf { list -> list.count { !it.hasSolution } }
            val marked=shelf.questions.values.sumOf { list -> list.count { it.bookmarked } }
            val action=when {
                pending>0 -> "待补解析"
                marked>0 -> "已加书签"
                else -> "全部"
            }
            overview("共 $total 道错题","待补解析 $pending  ·  已加书签 $marked",
                if(action=="全部") "查看目录" else action) {
                StudyDirectory.questions(host,shelf,initial=action)
            }
        } else if(!wrong) {
            val fresh=cards.count { it.data.optLong("due")==0L }
            val today=java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY,0);set(java.util.Calendar.MINUTE,0)
                set(java.util.Calendar.SECOND,0);set(java.util.Calendar.MILLISECOND,0)
            }.timeInMillis
            val graded=cards.count { it.data.optLong("lastReviewedAt") in today..now }
            val detail=buildList {
                add("共 ${cards.size} 张")
                if(graded>0) add("今日已评 $graded 张")
                if(fresh>0 && (!compact || graded==0)) add("新卡 $fresh 张")
                if(nextDue!=null && due.isEmpty() && (!compact || graded==0)) {
                    add("下次 "+java.text.SimpleDateFormat("MM-dd HH:mm",java.util.Locale.CHINA).format(java.util.Date(nextDue)))
                }
            }.joinToString("  ·  ")
            overview("今日待复习   ${due.size}",detail,if(due.isEmpty()) "再练一轮" else "开始复习") {
                val time=System.currentTimeMillis()
                runDeck(cards.filter { it.data.optLong("due")<=time }.ifEmpty { cards }.shuffled())
            }
            ReviewRound.resume(host,cards)?.let { saved ->
                content.addView(bar().apply {
                    addView(label("上次练到第 ${saved.position} / ${saved.size} 张",14f,muted),
                        LinearLayout.LayoutParams(0,-2,1f))
                    addView(button("继续复习") {
                        stopTimer()
                        saved.start(host) {
                            if(isShowing && !host.isFinishing && !host.isDestroyed) render(shelf)
                        }
                    })
                },-1,dp(54))
            }
        }
        val toolbar=bar()
        val heading=if(wrong) "我的错题本   ${books.size}" else "我的卡组   ${grouped.size}"
        toolbar.addView(label(if(compact) (if(wrong) "${books.size} 本" else "${grouped.size} 组") else heading,
            17f,ink,true),LinearLayout.LayoutParams(0,-2,1f))
        if(wrong && shelf.questions.isNotEmpty()) {
            if(shelf.questions.values.any { list -> list.any { !it.hasSolution || it.bookmarked } }) {
                toolbar.addView(button("全部错题") { StudyDirectory.questions(host,shelf) })
                toolbar.addView(space(w=6))
            }
            toolbar.addView(button("整理与导出") { Study.actions(host,shelf) })
        }
        if(!wrong) {
            toolbar.addView(button("卡片目录") { StudyDirectory.cards(host,cards,::runDeck) })
            toolbar.addView(space(w=6))
            toolbar.addView(button("随机复习") { runDeck(cards.shuffled()) })
        }
        content.addView(toolbar,-1,dp(70))
        val entries=if(wrong) books else books.filter { it in grouped }
        val resumeAt=shelf.questions.mapValues { (_,questions) -> questions.indexOfFirst { it.current }+1 }
        val grid=GridView(host).apply {
            id=android.R.id.list
            setPadding(edge,dp(4),edge,dp(24))
            clipToPadding=false
            horizontalSpacing=dp(18)
            verticalSpacing=dp(20)
            columnWidth=dp(if(host.resources.configuration.screenWidthDp<540) 166 else 218)
            numColumns=GridView.AUTO_FIT
            stretchMode=GridView.STRETCH_COLUMN_WIDTH
            selector=android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        }
        val colors=intArrayOf(0xff176c63.toInt(),0xff385b87.toInt(),0xff875a43.toInt(),0xff665383.toInt(),0xff486647.toInt())
        val names=entries.map { origin -> Repo.getActive(origin)?.name
            ?:Repo.getActive(shelf.workbooks[origin])?.name ?: "原书已移除" }
        grid.adapter=object:BaseAdapter() {
            override fun getCount()=entries.size
            override fun getItem(position:Int)=entries[position]
            override fun getItemId(position:Int)=position.toLong()
            override fun getView(position:Int,convert:View?,parent:ViewGroup):View {
                val origin=getItem(position)
                val items=grouped[origin].orEmpty()
                val questions=shelf.questions[origin].orEmpty()
                val count=questions.size
                val tone=colors[position%colors.size]
                val tile=convert as? Tile ?: Tile()
                if(tile.color != tone) {
                    tile.cover.background=UiKit.roundBg(tone,dp(11).toFloat())
                    tile.color=tone
                }
                tile.contentDescription=names[position]+if(wrong) " · $count 题" else " · ${items.size} 张卡片"
                tile.name.text=names[position]
                val pending=pendingByOrigin[origin] ?: 0
                tile.count.text=if(wrong) "$count 道错题" else if(compact) "${items.size} 张 · 待练 $pending" else "${items.size} 张 · 待复习 $pending"
                val last=resumeAt[origin] ?: 0
                tile.detail.text=when {
                    !wrong -> if(pending==0) "已完成 · 重新练习" else "按顺序复习  →"
                    last>0 -> "上次练到第 $last 题"
                    else -> questions.firstOrNull()?.title ?: "已保存的练习页"
                }
                tile.directory.visibility=if(!wrong || count>0) View.VISIBLE else View.GONE
                tile.directory.contentDescription=names[position]+if(wrong) "的错题目录" else "的卡片目录"
                tile.directory.setOnClickListener {
                    if(wrong) StudyDirectory.questions(host,shelf,origin)
                    else StudyDirectory.cards(host,items,::runDeck)
                }
                return tile
            }
        }
        grid.setOnItemClickListener { _,_,i,_ ->
            val origin=entries[i]
            if(wrong) WrongBooks.open(host,shelf,origin)
            else runDeck(grouped.getValue(origin))
        }
        content.addView(grid,LinearLayout.LayoutParams(-1,0,1f))
        this.grid=grid
        grid.restoreHierarchyState(position)
    }
}
