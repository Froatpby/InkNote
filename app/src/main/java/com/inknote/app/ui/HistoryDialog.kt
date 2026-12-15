package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.view.Gravity
import android.widget.*
import com.inknote.app.App
import com.inknote.app.data.*
import com.inknote.app.ink.PdfPages
import com.inknote.app.model.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

internal fun Activity.notice(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
internal fun Activity.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
internal fun Activity.column() = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    val pad = UiKit.dp(context, 12f)
    setPadding(pad, pad / 2, pad, pad / 2)
}
internal fun Activity.scrolling(view: android.view.View) = ScrollView(this).apply { addView(view) }
internal fun Activity.pill(label: String, action: () -> Unit) = UiKit.pillText(this, label) { action() }
internal fun Activity.chooseItem(title: String, options: List<String>, selected: (Int) -> Unit) {
    AlertDialog.Builder(this).setTitle(title).setItems(options.toTypedArray()) { _, i -> selected(i) }
        .setNegativeButton("取消", null).show()
}
internal fun <T> Activity.prepare(title: String, work: () -> T, done: (T) -> Unit) {
    val wait = AlertDialog.Builder(this).setMessage(title).setCancelable(false).show()
    App.bg {
        val result = runCatching(work)
        App.ui {
            if (!isDestroyed && !isFinishing && wait.isShowing) {
                wait.dismiss()
                result.fold(done) { notice(it.message ?: "操作未完成") }
            }
        }
    }
}

internal object HistoryDialog {
    fun show(a: Activity, current: Notebook, index: Int, reload: (Notebook) -> Unit, open: (String) -> Unit) {
        val id = current.id
        val versions = Versions.list(id)
        val date = SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA)
        val labels = listOf("保存当前版本", "保留设置 · ${Versions.days} 天 · 每本 ${Versions.megabytes} MB") +
            versions.map { "${date.format(Date(it.time))}   ${it.reason}   ${Repo.formatBytes(it.file.length())}" }
        fun back() = show(a, current, index, reload, open)
        a.chooseItem("本机历史版本 · ${versions.size} 份", labels) { i ->
            when (i) {
                0 -> runCatching { Versions.capture(id, "手动保存") }.fold({ back() }, { a.notice("版本保存失败") })
                1 -> {
                    val days = listOf(7, 30, 90, 365)
                    val sizes = listOf(32, 128, 512, 1024)
                    a.chooseItem("保留期限", days.map { "$it 天" }) { d ->
                        a.chooseItem("每本空间上限 · 至少保留最近一份", sizes.map { "$it MB" }) { s ->
                            AlertDialog.Builder(a).setTitle("应用到所有笔记？")
                                .setMessage("每本最多保留 80 份。生成新版本时会清理超过 ${days[d]} 天或 ${sizes[s]} MB 的旧版本。")
                                .setNegativeButton("取消", null).setPositiveButton("应用") { _, _ ->
                                    Versions.days = days[d]; Versions.megabytes = sizes[s]; back()
                                }.show()
                        }
                    }
                }
                else -> a.prepare("正在读取版本…", { Versions.read(id, versions[i - 2]) }) { past ->
                    val initial = past.pages.indexOfFirst { it.id == current.pages[index].id }.takeIf { it >= 0 } ?: 0
                    preview(a, past, initial) { page, copy ->
                        if (copy) {
                            val book = Notebook(newId(), current.title + "（恢复副本）", past.pages, past.pdfFile, initial, past.layoutMode)
                            a.prepare("正在创建副本…", { Repo.publishBook(book, id) }) { open(it.id) }
                        } else {
                            val updated = Versions.restored(current, past, page)
                            a.prepare("正在恢复…", {
                                NotebookSerializer.write(updated)
                            }) { bytes ->
                                // The final rename and swapping the on-screen document share one UI turn.
                                // If this dialog was destroyed while preparing, nothing was replaced.
                                runCatching {
                                    Versions.capture(id, "恢复前")
                                    check(Repo.saveNotebookBytesOrdered(id, bytes, Repo.nextSaveSeq(id), true))
                                    Repo.markReplaced(id)
                                }.fold({
                                    reload(updated)
                                    runCatching { Repo.touch(id) }.onFailure { a.notice("已恢复，请检查书架时间") }
                                }, { a.notice("恢复未完成，已保留原笔记") })
                            }
                        }
                    }
                }
            }
        }
    }

    private fun preview(a: Activity, past: Notebook, start: Int, apply: (Int?, Boolean) -> Unit) {
        val body = a.column()
        val img = ImageView(a).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER }
        val bar = a.row().apply { gravity = Gravity.CENTER }
        var current = start
        val label = TextView(a)
        val dialog = AlertDialog.Builder(a).setTitle("历史版本预览").setView(body)
            .setNegativeButton("关闭", null).setPositiveButton("恢复选项", null).show()
        val dir = Repo.notebookDir(past.id)
        var request = 0
        fun render(index: Int) {
            current = index.coerceIn(past.pages.indices)
            val token = ++request
            label.text = "   ${current + 1} / ${past.pages.size}   "
            val page = past.pages[current]
            img.setImageDrawable(null)
            App.bg {
                val result = runCatching {
                    val pdf = past.pdfFile?.let { PdfPages(File(dir, it)) }
                    try { Exporter.renderPageBitmap(page, dir, pdf, 800) } finally { pdf?.close() }
                }
                App.ui {
                    if (token == request && dialog.isShowing) result.fold({ img.setImageBitmap(it) }, { a.notice("预览失败") })
                    else result.getOrNull()?.recycle()
                }
            }
        }
        bar.addView(a.pill("上一页") { render(current - 1) }); bar.addView(label)
        bar.addView(a.pill("下一页") { render(current + 1) }); body.addView(bar)
        body.addView(img, LinearLayout.LayoutParams(-1, (a.resources.displayMetrics.heightPixels * 0.45).toInt()))
        render(start)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            a.chooseItem("恢复方式", listOf("仅恢复预览页（已删除的页会插回）", "恢复整本内容", "整本另存为副本")) { choice ->
                if (choice == 2) { dialog.dismiss(); apply(null, true) }
                else AlertDialog.Builder(a).setTitle(if (choice == 0) "恢复预览页？" else "恢复整本笔记？")
                    .setMessage("将先保留当前版本。恢复后的内容会随下次同步发送到电脑。")
                    .setNegativeButton("取消", null).setPositiveButton("恢复") { _, _ ->
                        dialog.dismiss(); apply(current.takeIf { choice == 0 }, false)
                    }.show()
            }
        }
    }
}
