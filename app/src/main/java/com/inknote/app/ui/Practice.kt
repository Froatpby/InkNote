package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.*
import android.view.Gravity
import android.widget.*
import com.inknote.app.data.*
import com.inknote.app.ink.*
import com.inknote.app.model.*
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

internal object Practice {
    private fun state(root: String) = JSONObject().put("practice", root).put("current", "answer")
        .put("layers", JSONObject()
            .put("base", JSONObject().put("name", "题面").put("locked", true))
            .put("answer", JSONObject().put("name", "本次作答"))
            .put("solution", JSONObject().put("name", "解析"))).toString()

    fun root(book: Notebook) = root(book.id, book.pages)
    private fun root(id: String, pages: List<Page>) = pages.firstNotNullOfOrNull { page ->
        Knowledge.meta(page.layerState).optString("practice").takeIf { it.isNotBlank() }
    } ?: id

    fun clean(source: Notebook, keepAll: Boolean = false): Notebook {
        val root = root(source)
        val book = Notebook(newId(), source.title.substringBeforeLast(" · 作答 ") + " · 作答 " +
            SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(Date()), pdfFile = source.pdfFile,
            layoutMode = source.layoutMode)
        for (p in source.pages) {
            val attempt = Knowledge.meta(p.layerState).has("practice")
            val copy = p.snapshotCopy()
            copy.notes = ""; copy.layerState = state(root)
            copy.items = ArrayList(p.visibleItems().filter { item ->
                when {
                    attempt -> item.layer == "base"
                    keepAll -> true
                    p.pdfIndex >= 0 -> false
                    else -> item is ImageItem || item is TextItem
                }
            }.map { it.transformed(Matrix()).apply { layer = "base"; meta = "" } })
            book.pages.add(copy)
        }
        return book
    }

    private fun rounds(root: String) = Repo.all().filter { e ->
        e.type == EntryType.NOTEBOOK && e.id != root && Repo.loadIndex(e.id)?.let { root(it.id,it.pages) == root } == true
    }.sortedByDescending { it.created }

    fun show(a: Activity, source: Notebook, at: Int, open: (String) -> Unit, compare: (String) -> Unit) {
        val family = root(source)
        val available = listOf("开始新一轮作答", "查看干净题面", "历史作答与对照") +
            if (family != source.id && Repo.getActive(family) != null) listOf("打开原笔记") else emptyList()
        a.chooseItem("试卷练习", available) { mode ->
            fun make(keep: Boolean) {
                val book = clean(source, keep)
                if (book.pages.none { it.pdfIndex >= 0 || it.items.isNotEmpty() }) {
                    a.notice("未找到印刷题面，请选择保留当前可见内容"); return
                }
                if (mode == 1) preview(a, book, Repo.notebookDir(source.id), at)
                else a.prepare("正在创建独立作答…", { Repo.publishBook(book, source.id) }) { open(it.id) }
            }
            when (mode) {
                0, 1 -> if (family == source.id) {
                    a.chooseItem("选择题面 · 原稿保持不变", listOf("只留 PDF 底图，扫描页保留图片和文字", "保留当前可见内容（含手写题目）")) { make(it == 1) }
                } else make(false)
                2 -> history(a, family, source.id, open, compare)
                3 -> open(family)
            }
        }
    }

    private fun history(a: Activity, family: String, current: String?, open: (String) -> Unit, compare: ((String) -> Unit)?) {
        a.prepare("正在查找历史作答…", { rounds(family).filter { it.id != current } }) { old ->
            if (old.isEmpty()) a.notice("还没有其他作答记录")
            else a.chooseItem("历史作答", old.map { it.name }) { i ->
                val id = old[i].id
                if (compare == null) open(id) else a.chooseItem(old[i].name, listOf("打开作答", "与当前笔记分屏对照")) {
                    if (it == 0) open(id) else compare(id)
                }
            }
        }
    }

    private fun preview(a: Activity, book: Notebook, dir: File, at: Int) {
        val pdf = try { book.pdfFile?.let { PdfPages(File(dir, it)) } }
            catch (_: Exception) { a.notice("无法读取试卷"); return }
        val body = a.column(); val controls = a.row(); body.addView(controls)
        val cv = InkCanvasView(a).apply { readOnly = true; setDocument(book, dir, pdf, at) }
        val counter = TextView(a)
        fun jump(index: Int) {
            val i = index.coerceIn(book.pages.indices); cv.restoreSplitPage(i)
            counter.text = "  ${i + 1} / ${book.pages.size}  "
        }
        cv.listener = object : InkCanvasView.Listener {
            override fun onPageInfo(current: Int, total: Int) { counter.text = "  ${current + 1} / $total  " }
        }
        controls.addView(a.pill("上一页") { jump(cv.currentPageIndex() - 1) }); controls.addView(counter)
        controls.addView(a.pill("下一页") { jump(cv.currentPageIndex() + 1) }); jump(at)
        body.addView(cv, -1, (a.resources.displayMetrics.heightPixels * .62).toInt())
        val dialog = AlertDialog.Builder(a).setView(body).setPositiveButton("返回作答", null).show()
        dialog.setOnDismissListener { pdf?.close() }
        dialog.window?.setLayout((a.resources.displayMetrics.widthPixels * .92).toInt(), -2)
    }

    fun wrong(a: Activity, source: String, item: String, question: String, answer: String, reveal: () -> Bitmap?, image: () -> Bitmap?) {
        val family = "card_${source}_$item"
        a.prepare("正在准备题目…", { requireNotNull(image()) { "题目图片已移除" } }) { bmp ->
            val file = "question_${newId()}.png"
            val height = (540f * bmp.height / bmp.width).coerceAtMost(480f)
            val width = height * bmp.width / bmp.height
            val text = TextItem(question, 26f, 20f, 540f, 16f, Color.BLACK)
            PageRenderer.layoutText(text)
            val top = text.bounds.bottom + 12f
            val page = Page(template = Template.BLANK, height = top + height + 760f, layerState = state(family))
            page.items.add(text); page.items.add(ImageItem(file, RectF(26f, top, 26f + width, top + height)))
            val name = "重做 · " + question.take(16) + " · 作答 " + SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(Date())
            val book = Notebook(newId(), name, arrayListOf(page))
            val dir = File(a.cacheDir, "draft_${book.id}").apply { mkdirs() }
            val tmp = File(dir, file)
            a.prepare("正在打开答题纸…", {
                try { tmp.outputStream().use { Exporter.writePng(bmp, it) } } finally { bmp.recycle() }
            }) {
                val body = a.column(); val bar = a.row(); val box = FrameLayout(a)
                val cv = InkCanvasView(a).apply { setDocument(book, dir, null) }
                val overlay = OverlayView(a); cv.overlay = overlay
                box.addView(cv); box.addView(overlay)
                var penName = "笔"
                val pen = a.pill(a.getString(com.inknote.app.R.string.ink_pen_selected, penName)) {}.apply { isSelected = true }
                val eraser = a.pill("橡皮") {}
                pen.bindWritingPen { tool ->
                    cv.tool = tool
                    pen.isSelected = true
                    penName = checkNotNull(tool.kind).label
                    pen.text = a.getString(com.inknote.app.R.string.ink_pen_selected, penName)
                    eraser.text = "橡皮"
                }
                eraser.setOnClickListener {
                    cv.tool = Tool.ERASER
                    pen.isSelected = false
                    pen.text = penName
                    eraser.text = "✓ 橡皮"
                }
                bar.addView(pen); bar.addView(eraser)
                bar.addView(a.pill("撤销") { cv.undoAction() }); bar.addView(a.pill("重做") { cv.redoAction() })
                bar.addView(a.pill("清空草稿") { cv.clearPage(0) })
                bar.addView(a.pill("看解析") {
                    a.prepare("正在打开解析…", reveal) { shown ->
                        val solution = a.column()
                        if (shown != null) solution.addView(ImageView(a).apply {
                            adjustViewBounds = true
                            setImageBitmap(shown)
                            contentDescription="点按放大解析"
                            setOnClickListener { ExcerptPreview.zoom(a,shown) }
                        })
                        solution.addView(TextView(a).apply { this.text = answer.ifBlank { "暂未填写文字解析" } })
                        AlertDialog.Builder(a).setTitle("答案与解析").setView(a.scrolling(solution))
                            .setPositiveButton("继续答题", null).show()
                    }
                })
                bar.addView(a.pill("历史作答") { history(a, family, null, { Knowledge.open(a, Knowledge.ref(it)) }, null) })
                body.addView(HorizontalScrollView(a).apply { addView(bar) })
                body.addView(box, -1, (a.resources.displayMetrics.heightPixels * .62).toInt())
                val dlg = AlertDialog.Builder(a).setView(body).setPositiveButton("保存作答", null)
                    .setNegativeButton("返回", null).setCancelable(false).show()
                dlg.window?.setLayout((a.resources.displayMetrics.widthPixels * .94).toInt(), -2)
                dlg.setOnDismissListener { dir.deleteRecursively() }
                fun exit() {
                    if (page.items.none { page.canEdit(it) }) dlg.dismiss()
                    else AlertDialog.Builder(a).setMessage("放弃这次未保存的作答？").setNegativeButton("继续答题", null)
                        .setPositiveButton("放弃") { _, _ -> dlg.dismiss() }.show()
                }
                dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { exit() }
                dlg.setOnKeyListener { _, key, event ->
                    if (key != android.view.KeyEvent.KEYCODE_BACK) false
                    else { if (event.action == android.view.KeyEvent.ACTION_UP) exit(); true }
                }
                dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    if (page.items.none { page.canEdit(it) }) a.notice("请先写下解答")
                    else a.prepare("正在保存作答…", { Repo.publishBook(book, source, mapOf(file to tmp)) }) {
                        dlg.dismiss(); a.notice("已保存，可在历史作答中查看")
                    }
                }
            }
        }
    }
}
