package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.*
import android.view.View
import android.view.ViewGroup
import android.widget.*
import com.inknote.app.App
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.inknote.app.data.*
import com.inknote.app.ink.PageRenderer
import com.inknote.app.ink.PdfPages
import com.inknote.app.model.*
import java.io.File
import java.util.concurrent.Executors
import org.json.JSONObject

internal object AnnotationSummary {
    data class Mark(val index: Int, val type: String, val color: Int?, val rect: RectF)

    fun collect(book: Notebook, other: Sequence<Notebook> = emptySequence()): List<Mark> {
        val result = mutableListOf<Mark>()
        book.pages.forEachIndexed { i, page ->
            val marks = page.visibleItems().mapNotNull { item ->
                when (item) {
                    is Stroke -> Mark(i, if (item.kind == StrokeKind.HIGHLIGHTER) "荧光笔" else "手写", item.color, RectF(item.bounds))
                    is TextItem -> { PageRenderer.layoutText(item); Mark(i, "文字", item.color, item.bounds) }
                    is TapeItem -> Mark(i, "胶带", item.color, item.bounds)
                    is ImageItem -> Mark(i, if (Knowledge.meta(item.meta).has("source")) "摘录" else "图片", null, item.bounds)
                }
            }
            // Collapse adjacent strokes of the same tool and colour, never an entire page of handwriting.
            for ((key, group) in marks.groupBy { it.type to it.color }) {
                var last: Mark? = null
                for (m in group.sortedBy { it.rect.top }) {
                    val prev = last
                    if (prev != null && key.first in listOf("手写", "荧光笔") &&
                        m.rect.top <= prev.rect.bottom + 9 && m.rect.bottom - prev.rect.top < 125 &&
                        m.rect.left <= prev.rect.right + 54 && m.rect.right >= prev.rect.left - 54) {
                        prev.rect.union(m.rect)
                    } else { result.add(m); last = m }
                }
            }
        }
        val pages = book.pages.mapIndexed { i, p -> p.id to i }.toMap()
        for (nb in other + sequenceOf(book)) for (p in nb.pages) for (t in p.visibleItems()) {
            if (t.meta.isEmpty()) continue
            val src = Knowledge.meta(t.meta)
            if (src.optBoolean("summary")) continue
            val ref = src.optJSONObject("source") ?: continue
            if (ref.optString("doc") != book.id) continue
            val i = pages[ref.optString("page")] ?: continue
            val v = ref.optString("region").split(',').mapNotNull { it.toFloatOrNull() }
            if (v.size == 4 && v.all { it.isFinite() }) result.add(Mark(i, "摘录", null, RectF(v[0], v[1], v[2], v[3])))
        }
        return result.filter { m ->
            val p = book.pages[m.index]
            m.rect.inset(-32f, -20f)
            m.rect.intersect(0f, 0f, p.width, p.height) && m.rect.width() >= 4 && m.rect.height() >= 4
        }.distinct().sortedWith(compareBy({ it.index }, { it.rect.top }, { it.rect.left }))
    }

    fun show(a: Activity, book: Notebook, jump: (String, RectF) -> Unit, open: (String) -> Unit) {
        a.prepare("正在按页整理批注和摘录…", {
            collect(book, Repo.all().asSequence().filter { it.type == EntryType.NOTEBOOK && it.id != book.id }
                .mapNotNull { Repo.loadNotebook(it.id) })
        }) { marks ->
            if (marks.isEmpty()) a.notice("这份文档还没有可见批注")
            else display(a, book, marks, jump, open)
        }
    }

    private fun display(a: Activity, book: Notebook, marks: List<Mark>, jump: (String, RectF) -> Unit, open: (String) -> Unit) {
        val dir = Repo.notebookDir(book.id)
        val body = a.column()
        val bar = a.row(); body.addView(bar)
        val list = ListView(a)
        body.addView(list, LinearLayout.LayoutParams(-1, (a.resources.displayMetrics.heightPixels * .45).toInt()))
        val footer = a.row(); body.addView(footer)
        val dialog = AlertDialog.Builder(a).setView(body).setNegativeButton("关闭", null).create()
        val worker = Executors.newSingleThreadExecutor()
        var pdf: PdfPages? = null
        var closed = false
        dialog.setOnDismissListener {
            closed = true; worker.execute { pdf?.close() }; worker.shutdown()
        }
        var kind: String? = null
        var color: Int? = null
        var filtered = marks
        val chosen = linkedSetOf<Mark>()
        val pickKind = a.pill("全部类型") {}; bar.addView(pickKind)
        val pickColor = a.pill("全部颜色") {}; bar.addView(pickColor)
        val select = a.pill("全选") {}; bar.addView(select)
        val adapter = object : BaseAdapter() {
            override fun getCount() = filtered.size
            override fun getItem(position: Int) = filtered[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, old: View?, parent: ViewGroup): View {
                val m = getItem(position)
                val box = old as? LinearLayout ?: a.column().apply {
                    val line = a.row(); line.addView(CheckBox(a)); addView(line)
                    addView(ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER }, -1, UiKit.dp(a, 105f))
                }
                val check = (box.getChildAt(0) as LinearLayout).getChildAt(0) as CheckBox
                check.text = "第 ${m.index + 1} 页 · ${m.type}"
                check.isChecked = m in chosen
                check.setOnClickListener { if (check.isChecked) chosen.add(m) else chosen.remove(m); updateTitle() }
                val image = box.getChildAt(1) as ImageView
                image.contentDescription = "跳到第 ${m.index + 1} 页的${m.type}"
                image.setOnClickListener { dialog.dismiss(); jump(book.pages[m.index].id, m.rect) }
                if (image.tag != m && !closed) {
                    image.tag = m; image.setImageDrawable(null)
                    val current = java.util.concurrent.atomic.AtomicBoolean(true)
                    (box.tag as? java.util.concurrent.atomic.AtomicBoolean)?.set(false); box.tag = current
                    worker.execute {
                        if (!current.get() || worker.isShutdown) return@execute
                        val b = runCatching {
                            if (pdf == null) pdf = book.pdfFile?.let { PdfPages(File(dir, it)) }
                            val file = File.createTempFile("preview_", ".png", a.cacheDir)
                            try {
                                Exporter.renderCroppedRegionToFile(book.pages[m.index], m.rect, dir, pdf, file)
                                BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 2 })
                            } finally { file.delete() }
                        }.getOrNull()
                        App.ui {
                            if (closed || !current.get()) b?.recycle()
                            else if (b == null) image.setImageResource(android.R.drawable.ic_dialog_alert)
                            else image.setImageBitmap(b)
                        }
                    }
                }
                return box
            }
            fun updateTitle() {
                dialog.setTitle("批注汇总 · ${filtered.size} 条" + if (chosen.isEmpty()) "" else " · 已选 ${chosen.size}")
                footer.visibility = if (chosen.isEmpty()) View.GONE else View.VISIBLE
                select.text = if (chosen.isNotEmpty() && chosen.size == filtered.size) "取消全选" else "全选"
            }
            fun refresh() {
                filtered = marks.filter { (kind == null || it.type == kind) && (color == null || it.color == color) }
                chosen.clear(); updateTitle(); notifyDataSetChanged()
            }
        }
        list.adapter = adapter
        pickKind.setOnClickListener {
            val types = listOf("全部类型") + marks.map { it.type }.distinct()
            a.chooseItem("批注类型", types) { i ->
                kind = types[i].takeIf { i > 0 }; pickKind.text = types[i]
                color = null; pickColor.text = "全部颜色"; pickColor.setCompoundDrawablesWithIntrinsicBounds(null, null, null, null)
                adapter.refresh()
            }
        }
        pickColor.setOnClickListener {
            val colors = marks.filter { kind == null || it.type == kind }.mapNotNull { it.color }.distinct()
            val names = listOf("全部颜色") + colors.map { "●  #%06X".format(it and 0xffffff) }
            val choices = object : ArrayAdapter<String>(a, android.R.layout.simple_list_item_1, names) {
                override fun getView(pos: Int, v: View?, parent: ViewGroup): View {
                    val text = super.getView(pos, v, parent) as TextView
                    text.setBackgroundColor(if (pos == 0) Color.TRANSPARENT else colors[pos - 1] or Color.BLACK)
                    text.setTextColor(if (pos == 0) UiKit.color(a, com.inknote.app.R.color.icon) else if (Color.luminance(colors[pos - 1]) < .4f) Color.WHITE else Color.BLACK)
                    return text
                }
            }
            AlertDialog.Builder(a).setAdapter(choices) { _, i ->
                color = colors.getOrNull(i - 1); pickColor.text = names[i]; adapter.refresh()
            }.show()
        }
        select.setOnClickListener {
            if (chosen.size == filtered.size) chosen.clear() else chosen.addAll(filtered)
            adapter.updateTitle(); adapter.notifyDataSetChanged()
        }
        fun output(asPdf: Boolean) {
            val selected = filtered.filter { it in chosen }
            dialog.dismiss()
            a.prepare("正在整理 ${selected.size} 条批注…", { output(a, book, selected, asPdf) }) { (file, id) ->
                if (file != null) Exporter.shareFile(a, file, "application/pdf") else open(requireNotNull(id))
            }
        }
        footer.addView(a.pill("生成笔记") { output(false) }); footer.addView(a.pill("导出重点 PDF") { output(true) })
        dialog.show(); adapter.updateTitle()
    }

    // The summary contains only PNG crops. Embed them without an extra page rasterization.
    private fun writeClips(a: Activity, book: Notebook, files: Map<String, File>): File {
        val out = File(Exporter.exportDir(a), Exporter.safeFileName(book.title + "_" + newId().take(6), "pdf"))
        PDDocument().use { document ->
            for (page in book.pages) {
                val target = PDPage(PDRectangle(page.width, page.height))
                document.addPage(target)
                PDPageContentStream(document, target).use { stream ->
                    for (clip in page.items.filterIsInstance<ImageItem>()) {
                        val image = PDImageXObject.createFromFileByContent(files.getValue(clip.fileName), document)
                        val box = clip.rect
                        stream.drawImage(image, box.left, page.height - box.bottom, box.width(), box.height())
                    }
                }
            }
            document.save(out)
        }
        return out
    }

    internal fun output(a: Activity, book: Notebook, selected: List<Mark>, asPdf: Boolean): Pair<File?, String?> {
        val dir = Repo.notebookDir(book.id)
        val temp = File(a.cacheDir, "summary_" + newId()).apply { mkdirs() }
        val summary = Notebook(newId(), book.title + " · 重点")
        val files = mutableMapOf<String, File>()
        val pdf = book.pdfFile?.let { PdfPages(File(dir, it)) }
        try {
            var y = 28f
            for (m in selected) {
                val p = book.pages[m.index]
                val file = File(temp, "clip_${newId()}.png")
                val size = requireNotNull(Exporter.renderCroppedRegionToFile(p, m.rect, dir, pdf, file))
                val scale = minOf(539f / size.first, 780f / size.second, 1f)
                val h = size.second * scale
                if (summary.pages.isEmpty() || y + h > 816f) {
                    summary.pages.add(Page(template = Template.BLANK)); y = 28f
                }
                files[file.name] = file
                val clip = ImageItem(file.name, RectF(28f, y, 28 + size.first * scale, y + h))
                clip.meta = JSONObject().put("source", Knowledge.ref(book.id, p.id, m.rect)).put("summary", true).toString()
                summary.pages.last().items.add(clip); y += h + 22
            }
            return if (asPdf) writeClips(a, summary, files) to null
                else null to Repo.publishBook(summary, book.id, files).id
        } finally { pdf?.close(); temp.deleteRecursively() }
    }
}
