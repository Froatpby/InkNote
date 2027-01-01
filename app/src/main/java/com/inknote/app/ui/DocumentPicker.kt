package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import com.inknote.app.App
import com.inknote.app.Prefs
import com.inknote.app.R
import com.inknote.app.data.Repo
import com.inknote.app.model.EntryType
import com.inknote.app.model.LibEntry

internal class DocumentPicker(private val a: Activity,private val owner:String?=null) {
    companion object {
        private val recentWindow = java.util.concurrent.TimeUnit.DAYS.toMillis(30)

        internal fun typeName(doc:LibEntry):String = when(doc.type) {
            EntryType.NOTEBOOK -> when(val tag=Repo.notebookOrigin(doc.id).trim().uppercase()) {
                "" -> "笔记"
                "INF" -> "无限画布"
                "XMIND" -> "导图批注"
                else -> tag
            }
            EntryType.XMIND -> "导图"
            EntryType.MARKDOWN -> "Markdown"
            EntryType.FOLDER -> "文件夹"
        }

        private fun nameCollator() =
            android.icu.text.Collator.getInstance(java.util.Locale.SIMPLIFIED_CHINESE).apply {
                (this as? android.icu.text.RuleBasedCollator)?.setNumericCollation(true)
            }

        fun sortByType(docs:List<LibEntry>, shelf:Boolean=false):List<LibEntry> {
            val collator=nameCollator()
            val groups=docs.groupBy(::typeName)
            return groups.keys.sortedWith { l,r ->
                val order=if(shelf) groups.getValue(l).first().type.compareTo(groups.getValue(r).first().type) else 0
                if(order!=0) order else collator.compare(l,r)
            }.flatMap { kind ->
                groups.getValue(kind).sortedWith { l,r -> collator.compare(l.name,r.name) }
            }
        }
    }
    internal enum class Order(val label:String) {
        FREQUENT("常用优先"), LAST("最近搭配"), MODIFIED("最近修改"), NAME("按名称"), TYPE("按类型");

        fun sort(owner:String,docs:List<LibEntry>):List<LibEntry> = when(this) {
            FREQUENT, LAST -> {
                val cutoff = System.currentTimeMillis() - recentWindow
                val last = docs.associate { it.id to Prefs.lastSplit(owner, it.id).takeIf { time -> time >= cutoff && time > 0L } }
                val recent = compareByDescending<LibEntry> { last[it.id] }
                if (this == LAST) docs.sortedWith(recent)
                else {
                    val uses = docs.associate { it.id to Prefs.splitUses(owner, it.id) }
                    docs.sortedWith(compareByDescending<LibEntry> { uses[it.id] }.then(recent))
                }
            }
            MODIFIED -> docs
            TYPE -> sortByType(docs)
            NAME -> {
                val collator=nameCollator()
                docs.sortedWith { l,r -> collator.compare(l.name,r.name) }
            }
        }
    }
    private data class Choice(
        val title: String,
        val icon: Int,
        val kind: String,
        val entry: LibEntry?,
        val run: (() -> Unit)?
    )

    private val choices = ArrayList<Choice>()

    fun action(title: String, icon: Int, run: () -> Unit) {
        choices.add(Choice(title, icon, "", null, run))
    }

    fun show(title: String, docs: List<LibEntry>, opened: Collection<String>, select: (LibEntry) -> Unit) {
        val actions=choices.toList()
        val saved=owner?.let(Prefs::splitOrder)
        var order=Order.entries.firstOrNull { it.name==saved } ?: Order.LAST
        val entries=docs.associate { doc ->
            val icon = when (doc.type) {
                EntryType.MARKDOWN -> R.drawable.ic_leaf
                EntryType.XMIND -> R.drawable.ic_map
                else -> R.drawable.ic_book
            }
            doc.id to Choice(doc.name, icon, if (doc.id in opened) "已打开" else "", doc) { select(doc) }
        }
        fun arrange(sorted:List<LibEntry>) {
            choices.clear()
            if(owner==null) {
                choices.addAll(actions)
                if(docs.isNotEmpty()) choices.add(Choice("按最近修改排序", 0, "", null, null))
            }
            var last:String?=null
            for(doc in sorted) {
                if(owner!=null && order==Order.TYPE) {
                    val group=typeName(doc)
                    if(group!=last) choices.add(Choice(group,0,"",null,null))
                    last=group
                }
                choices.add(entries.getValue(doc.id))
            }
        }
        if(owner==null) arrange(docs)
        val rows = object : BaseAdapter() {
            override fun getCount() = choices.size
            override fun getItem(position: Int) = choices[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun areAllItemsEnabled() = false
            override fun isEnabled(position: Int) = choices[position].run != null
            override fun getView(position: Int, old: View?, parent: ViewGroup): View =
                (old as? Row ?: Row()).apply { bind(choices[position],owner!=null && order==Order.TYPE) }
        }
        val builder=AlertDialog.Builder(a).setAdapter(rows) { _, i -> choices[i].run?.invoke() }
            .setNegativeButton("取消", null)
        if(owner==null) { builder.setTitle(title).show(); return }

        lateinit var dialog:AlertDialog
        var request=0
        fun refresh() {
            val ticket=++request
            fun display(sorted:List<LibEntry>) {
                arrange(sorted)
                rows.notifyDataSetChanged()
                if(dialog.isShowing) dialog.listView.setSelection(0)
            }
            if(order!=Order.TYPE) {
                display(order.sort(owner,docs))
                return
            }
            choices.clear()
            choices.add(Choice("正在按类型整理…",0,"",null,null))
            rows.notifyDataSetChanged()
            App.bg {
                val sorted=Order.TYPE.sort(owner,docs)
                App.ui {
                    if(ticket==request && dialog.isShowing && !a.isDestroyed && !a.isFinishing) display(sorted)
                }
            }
        }
        val head=a.column()
        val sorting=a.command(a.getString(R.string.split_order,order.label)) { anchor ->
            PopupMenu(a,anchor).apply {
                for(item in Order.entries) menu.add(0,item.ordinal,item.ordinal,item.label).isChecked=item==order
                menu.setGroupCheckable(0,true,true)
                setOnMenuItemClickListener {
                    order=Order.entries[it.itemId]
                    Prefs.saveSplitOrder(owner,order.name)
                    (anchor as TextView).text=a.getString(R.string.split_order,order.label)
                    refresh()
                    true
                }
                show()
            }
        }
        sorting.setTextColor(UiKit.color(a,R.color.brand))
        head.addView(a.row().apply {
            addView(TextView(a).apply {
                text=title
                textSize=18f
                paint.isFakeBoldText=true
                setTextColor(UiKit.color(a,R.color.icon))
                setPadding(UiKit.dp(a,10f),0,0,0)
            },LinearLayout.LayoutParams(0,-2,1f))
            if(docs.isNotEmpty()) addView(sorting)
        })
        val narrow=a.resources.configuration.screenWidthDp<500
        head.addView(a.row().apply {
            background=UiKit.roundBg(UiKit.color(a,R.color.tool_sel),UiKit.dp(a,12f).toFloat())
            for(action in actions) addView(a.row().apply {
                gravity=Gravity.CENTER
                addView(a.command(action.title,if(narrow) 0 else action.icon) {
                    dialog.dismiss()
                    action.run?.invoke()
                }.apply { if(narrow) { textSize=13f;setPadding(0,0,0,0) } })
            },LinearLayout.LayoutParams(0,-2,1f))
        })
        dialog=builder.setCustomTitle(head).create()
        refresh()
        dialog.show()
        dialog.window?.setLayout(minOf(UiKit.dp(a,660f),(a.resources.displayMetrics.widthPixels*.95f).toInt()),-2)
    }

    private inner class Row : LinearLayout(a) {
        private val icon = ImageView(a)
        private val title = TextView(a).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        private val detail = TextView(a).apply {
            textSize = 12f
            setTextColor(UiKit.color(a, R.color.icon_dim))
        }
        private fun dp(v: Int) = UiKit.dp(a, v.toFloat())

        init {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(5), dp(20), dp(5))
            addView(icon, LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(14) })
            addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(detail, LayoutParams(-2, -2).apply { marginStart = dp(8) })
        }

        fun bind(choice: Choice,grouped:Boolean) {
            val doc = choice.entry
            val heading = choice.run == null
            val tone = UiKit.color(a, if (doc != null) R.color.icon else R.color.brand)
            minimumHeight = dp(when { grouped && heading -> 28; grouped -> 48; heading -> 38; else -> 52 })
            title.text = choice.title
            title.textSize = if (heading) 12f else 15f
            title.setTextColor(if (heading) UiKit.color(a, R.color.icon_dim) else tone)
            setBackgroundColor(UiKit.color(a, if (heading) R.color.sidebar else R.color.bar))
            icon.visibility = if (heading) GONE else VISIBLE
            val format=doc?.let(::typeName).orEmpty()
            if (!heading) icon.setImageResource(when(format) {
                "PDF" -> R.drawable.ic_pdf
                "无限画布" -> R.drawable.ic_focus
                "导图批注" -> R.drawable.ic_map
                "DOC","DOCX","PPTX" -> R.drawable.ic_leaf
                else -> choice.icon
            })
            icon.imageTintList = ColorStateList.valueOf(tone)
            detail.text = choice.kind.ifEmpty { if(grouped) "" else format }
            detail.visibility=if(detail.text.isEmpty()) GONE else VISIBLE
        }
    }
}
