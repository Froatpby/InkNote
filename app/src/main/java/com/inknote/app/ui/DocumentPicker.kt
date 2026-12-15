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
import android.widget.TextView
import com.inknote.app.R
import com.inknote.app.data.Repo
import com.inknote.app.model.EntryType
import com.inknote.app.model.LibEntry

/** Tabs and split view share the same list. Read cover metadata for visible rows only. */
internal class DocumentPicker(private val a: Activity) {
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
        if (docs.isNotEmpty()) choices.add(Choice("按最近修改排序", 0, "", null, null))
        for (doc in docs) {
            val icon = when (doc.type) {
                EntryType.MARKDOWN -> R.drawable.ic_leaf
                EntryType.XMIND -> R.drawable.ic_map
                else -> R.drawable.ic_book
            }
            choices.add(Choice(doc.name, icon, if (doc.id in opened) "已打开" else "", doc) { select(doc) })
        }
        val rows = object : BaseAdapter() {
            override fun getCount() = choices.size
            override fun getItem(position: Int) = choices[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun areAllItemsEnabled() = false
            override fun isEnabled(position: Int) = choices[position].run != null
            override fun getView(position: Int, old: View?, parent: ViewGroup): View =
                (old as? Row ?: Row()).apply { bind(choices[position]) }
        }
        AlertDialog.Builder(a).setTitle(title).setAdapter(rows) { _, i -> choices[i].run?.invoke() }
            .setNegativeButton("取消", null).show()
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

        fun bind(choice: Choice) {
            val doc = choice.entry
            val heading = choice.run == null
            val tone = UiKit.color(a, if (doc != null) R.color.icon else R.color.brand)
            minimumHeight = dp(if (heading) 38 else 52)
            title.text = choice.title
            title.textSize = if (heading) 12f else 15f
            title.setTextColor(if (heading) UiKit.color(a, R.color.icon_dim) else tone)
            setBackgroundColor(UiKit.color(a, if (heading) R.color.sidebar else R.color.bar))
            icon.visibility = if (heading) GONE else VISIBLE
            if (!heading) icon.setImageResource(choice.icon)
            icon.imageTintList = ColorStateList.valueOf(tone)
            detail.text = choice.kind.ifEmpty {
                when (doc?.type) {
                    EntryType.NOTEBOOK -> when (val origin = Repo.notebookOrigin(doc.id)) {
                        "" -> "笔记"
                        "INF" -> "无限画布"
                        else -> origin
                    }
                    EntryType.XMIND -> "导图"
                    EntryType.MARKDOWN -> "Markdown"
                    else -> ""
                }
            }
        }
    }
}
