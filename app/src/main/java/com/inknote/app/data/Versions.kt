package com.inknote.app.data

import com.inknote.app.App
import com.inknote.app.model.*
import java.io.File
import java.nio.file.Files

/** Notebooks are replaced by rename. A hard link therefore pins the old file intact.
 * Attachments have immutable, unique names and stay in the same notebook directory. */
internal object Versions {
    private fun folder(id: String) = File(Repo.notebookDir(id), ".versions")
    private val prefs get() = App.instance.getSharedPreferences("version-settings", 0)
    var days: Int
        get() = prefs.getInt("days", 30)
        set(v) { prefs.edit().putInt("days", v).apply() }
    var megabytes: Int
        get() = prefs.getInt("limit", 128)
        set(v) { prefs.edit().putInt("limit", v).apply() }

    data class Entry(val file: File, val time: Long, val reason: String)
    fun list(id: String): List<Entry> = folder(id).listFiles().orEmpty().mapNotNull { f ->
        val time = f.name.substringBefore('_').toLongOrNull() ?: return@mapNotNull null
        if (!f.isFile || f.extension != "bin") null else Entry(f, time, f.nameWithoutExtension.substringAfter('_'))
    }.sortedByDescending { it.time }

    @Synchronized fun prune(id: String) {
        val oldest = System.currentTimeMillis() - days * 86_400_000L
        var total = 0L
        list(id).forEachIndexed { i, v ->
            total += v.file.length()
            if (i > 0 && (v.time < oldest || total > megabytes * 1048576L || i >= 80)) v.file.delete()
        }
    }

    fun linkOrCopy(from: File, to: File) {
        require(from.isFile && !to.exists()) { "附件不存在或目标已被占用" }
        to.parentFile!!.mkdirs()
        try { Files.createLink(to.toPath(), from.toPath()) }
        catch (_: Exception) {
            val tmp = File.createTempFile("copy_", ".tmp", to.parentFile)
            try {
                from.inputStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
                check(tmp.renameTo(to))
            } finally { tmp.delete() }
        }
    }

    @Synchronized fun capture(id: String, reason: String, periodic: Boolean = false) {
        val from = File(Repo.notebookDir(id), "notebook.bin")
        if (!from.isFile) return
        val now = System.currentTimeMillis()
        val previous = list(id).firstOrNull()
        if (periodic && previous != null && now - previous.time < 600_000L) return
        val stamp = maxOf(now, (previous?.time ?: 0) + 1)
        linkOrCopy(from, File(folder(id), "${stamp}_${reason}.bin"))
        prune(id)
    }

    fun read(id: String, entry: Entry): Notebook {
        val dir = Repo.notebookDir(id)
        val nb = entry.file.inputStream().use { NotebookSerializer.read(id, it) }
        require(nb.pages.isNotEmpty())
        for (name in resources(nb)) {
            require(File(name).name == name && File(dir, name).isFile) { "附件缺失，已保留当前版本" }
        }
        return nb
    }

    fun resources(book: Notebook) = buildSet {
        book.pdfFile?.let(::add)
        book.pages.forEach { page -> page.items.forEach { if (it is ImageItem) add(it.fileName) } }
    }

    fun restored(current: Notebook, version: Notebook, page: Int?): Notebook {
        require(current.id == version.id && current.pdfFile == version.pdfFile)
        if (page == null) return version.also { it.title = current.title }
        val pages = ArrayList(current.pages)
        val selected = version.pages[page]
        val at = pages.indexOfFirst { it.id == selected.id }
        if (at >= 0) pages[at] = selected else pages.add(page.coerceAtMost(pages.size), selected)
        return Notebook(current.id, current.title, pages, current.pdfFile, pages.indexOf(selected), current.layoutMode)
    }
}
