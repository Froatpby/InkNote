package com.inknote.app.data

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.inknote.app.Prefs
import com.inknote.app.ink.ImageCache
import com.inknote.app.model.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object Repo {
    private lateinit var root: File
    internal val libraryGeneration = AtomicLong()
    private val replacedBooks = ConcurrentHashMap<String, Long>()
    internal fun bookGeneration(id: String) = replacedBooks[id] ?: 0L
    @Synchronized
    internal fun markReplaced(id: String) {
        indexes.remove(id)
        replacedBooks[id] = libraryGeneration.incrementAndGet()
        nbLastWrittenSeq[id] = nextSaveSeq(id)
    }
    private val entries = LinkedHashMap<String, LibEntry>()
    private val originCache = ConcurrentHashMap<String, String>()
    private val hasPdfCache = ConcurrentHashMap<String, Boolean>()
    private val nbLocks = ConcurrentHashMap<String, Any>()
    private val nbSeqGen = ConcurrentHashMap<String, AtomicLong>()
    private val nbLastWrittenSeq = ConcurrentHashMap<String, Long>()

    private class CachedIndex(val index: NotebookSerializer.Index, val stamp:FileStamp) {
        val weight: Int = (512L + index.pages.sumOf { page ->
            if (page.layerState.isNotEmpty()) page.refreshLayers()
            768L + 2L * (page.notes.length + page.layerState.length + page.bookmarkLabel.length) +
                page.items.sumOf { item ->
                    384L + 2L * (item.uid.length + item.meta.length + item.layer.length) + when (item) {
                        is Stroke -> item.points.size * 4L
                        is TextItem -> item.text.length * 2L
                        is ImageItem -> item.fileName.length * 2L
                        is TapeItem -> 0L
                    }
                }
        }).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
    private val indexes = object : android.util.LruCache<String,CachedIndex>(8 * 1024 * 1024) {
        override fun sizeOf(key:String, value:CachedIndex) = value.weight
    }
    internal fun clearIndexes() = indexes.evictAll()

    val COVER_COLORS = intArrayOf(
        0xFF3D6BF5.toInt(), 0xFF1F9D8B.toInt(), 0xFFE0563B.toInt(), 0xFFF2A93B.toInt(),
        0xFF8E5BD9.toInt(), 0xFF2B2F36.toInt(), 0xFFD94F8A.toInt(), 0xFF5E8C31.toInt(),
    )

    fun init(ctx: Context) {
        root = ctx.filesDir
        File(root, "nb").mkdirs()
        File(root, "md").mkdirs()
        File(root, "xmind").mkdirs()
        load()
    }

    fun reload() {
        File(root, "nb").mkdirs()
        File(root, "md").mkdirs()
        File(root, "xmind").mkdirs()
        load()
    }

    private fun indexFile() = File(root, "library.json")

    @Synchronized
    private fun load() {
        clearIndexes()
        libraryGeneration.incrementAndGet()
        entries.clear()
        originCache.clear()
        hasPdfCache.clear()
        val f = indexFile()
        if (!f.exists()) return
        try {
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                try {
                    val o = arr.getJSONObject(i)
                    val e = readEntry(o)
                    entries[e.id] = e
                } catch (itemEx: Exception) {
                    itemEx.printStackTrace()
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun readEntry(obj: JSONObject) = LibEntry(
        obj.getString("id"), EntryType.valueOf(obj.getString("type")), obj.getString("name"),
        if (obj.isNull("parent")) null else obj.getString("parent"), obj.optInt("color", COVER_COLORS[0]),
        obj.optLong("created"), obj.optLong("modified"), obj.optBoolean("starred", false), obj.optLong("deletedAt", 0L),
    ).apply {
        if (type == EntryType.NOTEBOOK) wrongBook = obj.opt("wrongBook") as? Boolean
    }

    @Synchronized
    fun persist() {
        val arr = JSONArray()
        for (e in entries.values) {
            arr.put(JSONObject().apply {
                put("id", e.id); put("type", e.type.name); put("name", e.name)
                put("parent", e.parentId ?: JSONObject.NULL); put("color", e.color)
                put("created", e.created); put("modified", e.modified)
                put("starred", e.starred)
                if (e.type == EntryType.NOTEBOOK) e.wrongBook?.let { put("wrongBook", it) }
                if (e.deletedAt > 0L) put("deletedAt", e.deletedAt)
            })
        }
        atomicWrite(indexFile(), arr.toString().toByteArray())
        libraryGeneration.incrementAndGet()
    }

    @Synchronized
    fun all(): List<LibEntry> = entries.values.filter { !it.isTrashed }

    @Synchronized
    internal fun shelfEntries(): List<LibEntry> = entries.values.filter { it.onShelf }

    internal fun indexShelf(pending: List<LibEntry>) {
        for (entry in pending) synchronized(lockFor(entry.id)) {
            if (entry.wrongBook == null) {
                val index = loadIndex(entry.id)
                entry.wrongBook = index != null && wrongBookSource(entry.id, index.pages) != null
            }
        }
    }

    @Synchronized
    fun starred(): List<LibEntry> = entries.values.filter { it.onShelf && it.starred }

    internal const val RECENT_LIMIT = 20

    @Synchronized
    fun recent(limit: Int = RECENT_LIMIT): List<LibEntry> =
        entries.values.filter { it.onShelf && it.type != EntryType.FOLDER }.sortedByDescending { it.modified }.take(limit)

    private fun hasPdf(id: String): Boolean =
        hasPdfCache.getOrPut(id) { File(notebookDir(id), "source.pdf").exists() }

    @Synchronized
    fun pdfNotebooks(): List<LibEntry> =
        entries.values.filter { it.onShelf && it.type == EntryType.NOTEBOOK && hasPdf(it.id) }

    @Synchronized
    fun markdownDocs(): List<LibEntry> =
        entries.values.filter { !it.isTrashed && it.type == EntryType.MARKDOWN }

    @Synchronized
    fun xmindDocs(): List<LibEntry> =
        entries.values.filter { !it.isTrashed && it.type == EntryType.XMIND }

    @Synchronized
    fun trashed(): List<LibEntry> = entries.values.filter { e ->
        e.isTrashed && (e.parentId == null || entries[e.parentId]?.isTrashed != true)
    }.sortedByDescending { it.deletedAt }

    @Synchronized
    fun trashedCount(): Int = trashed().size

    fun toggleStar(id: String): Boolean {
        val next = synchronized(this) {
            val e = entries[id] ?: return false
            e.starred = !e.starred
            e.starred
        }
        persist()
        return next
    }

    fun setStarred(ids: Collection<String>, starred: Boolean) {
        synchronized(this) {
            for (id in ids) entries[id]?.starred = starred
        }
        persist()
    }

    fun setColor(id: String, color: Int) {
        synchronized(this) { entries[id]?.color = color }
        persist()
    }

    @Synchronized
    fun children(parentId: String?): List<LibEntry> =
        entries.values.filter { it.onShelf && it.parentId == parentId }

    @Synchronized
    fun trashedChildrenCount(folderId: String): Int =
        entries.values.count { it.parentId == folderId }

    @Synchronized
    fun search(q: String): List<LibEntry> =
        entries.values.filter { it.onShelf && it.name.contains(q, ignoreCase = true) }

    @Synchronized
    fun get(id: String?): LibEntry? = id?.let { entries[it] }

    @Synchronized
    fun getActive(id: String?): LibEntry? = id?.let { entries[it] }?.takeIf { !it.isTrashed }

    @Synchronized
    fun folders(): List<LibEntry> = entries.values.filter { !it.isTrashed && it.type == EntryType.FOLDER }

    fun path(id: String?): List<LibEntry> {
        val out = ArrayList<LibEntry>()
        val visited = HashSet<String>()
        var cur = get(id)
        while (cur != null && visited.add(cur.id)) { out.add(0, cur); cur = get(cur.parentId) }
        return out
    }

    @Synchronized
    private fun add(e: LibEntry): LibEntry {
        entries[e.id] = e
        try { persist() } catch (ex: Exception) { entries.remove(e.id); throw ex }
        return e
    }

    fun createFolder(name: String, parent: String?, color: Int = COVER_COLORS[0]): LibEntry {
        val now = System.currentTimeMillis()
        return add(LibEntry(newId(), EntryType.FOLDER, name, parent, color, now, now))
    }

    internal fun publishBook(book: Notebook, source: String?, assets: Map<String, File> = emptyMap(),
                             folder: String? = null, color: Int? = null): LibEntry {
        val id = book.id
        val dir = notebookDir(id)
        require(id.matches(Regex("[a-f0-9]{16}")) && book.pages.isNotEmpty() && dir.mkdir())
        try {
            val original = source?.let { notebookDir(it) }
            for (name in Versions.resources(book)) {
                require(name == File(name).name && name != "notebook.bin")
                Versions.linkOrCopy(assets[name] ?: File(requireNotNull(original), name), File(dir, name))
            }
            if (book.pdfFile != null) File(dir, "origin.txt").writeText("PDF")
            else if (book.isInfiniteCanvas) File(dir, "origin.txt").writeText("INF")
            saveNotebook(book)
            val parent = getActive(source)
            val now = System.currentTimeMillis()
            return add(LibEntry(id, EntryType.NOTEBOOK, book.title, folder ?: parent?.parentId,
                color ?: parent?.color ?: COVER_COLORS[0], now, now).apply {
                wrongBook = wrongBookSource(id, book.pages) != null
            })
        } catch (e: Exception) { dir.deleteRecursively(); throw e }
    }

    fun createNotebook(
        title: String, parent: String?, color: Int, template: Template, bg: Int,
        w: Float, h: Float, isInfinite: Boolean = false, paperStyle: PaperStyle = PaperStyle.DEFAULT,
    ): LibEntry {
        val id = newId()
        val nb = Notebook(id, title)
        nb.pages.add(Page(template = template, width = w, height = h, bgColor = bg, isInfinite = isInfinite, paperStyle = paperStyle))
        saveNotebook(nb)
        if (isInfinite) File(notebookDir(id), "origin.txt").writeText("INF")
        originCache[id] = if (isInfinite) "INF" else ""
        hasPdfCache[id] = false
        val now = System.currentTimeMillis()
        return add(LibEntry(id, EntryType.NOTEBOOK, title, parent, color, now, now))
    }

    fun importPdf(ctx: Context, uri: Uri, parent: String?, titleOverride: String? = null): LibEntry {
        val id = newId()
        val dir = notebookDir(id).apply { mkdirs() }
        try {
            val pdf = File(dir, "source.pdf")
            val inp = ctx.contentResolver.openInputStream(uri) ?: throw IllegalStateException("无法读取所选 PDF 文件")
            inp.use { src -> FileOutputStream(pdf).use { src.copyTo(it) } }
            val title = titleOverride
                ?: displayName(ctx, uri)?.removeSuffix(".pdf")?.removeSuffix(".PDF")?.ifBlank { null }
                ?: "PDF 文档"
            return createFromPdfFile(id, pdf, title, parent)
        } catch (t: Throwable) {
            dir.deleteRecursively()
            originCache.remove(id)
            hasPdfCache.remove(id)
            throw t
        }
    }

    internal fun readPdfPages(id:String,pdf:File,title:String):Notebook {
        val nb = Notebook(id, title, pdfFile = pdf.name)
        ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r ->
                if (r.pageCount <= 0) throw IllegalArgumentException("PDF 文件不包含任何页面")
                for (i in 0 until r.pageCount) {
                    r.openPage(i).use { p ->
                        nb.pages.add(
                            Page(
                                template = Template.BLANK,
                                width = p.width.toFloat().coerceAtLeast(100f),
                                height = p.height.toFloat().coerceAtLeast(100f),
                                pdfIndex = i,
                            )
                        )
                    }
                }
            }
        }
        return nb
    }

    fun createFromPdfFile(id: String, pdf: File, title: String, parent: String?, coverColor: Int = COVER_COLORS[2]): LibEntry {
        val nb=readPdfPages(id,pdf,title)
        saveNotebook(nb)
        originCache.remove(id)
        hasPdfCache[id] = true
        val now = System.currentTimeMillis()
        return add(LibEntry(id, EntryType.NOTEBOOK, title, parent, coverColor, now, now))
    }

    fun notebookOrigin(id: String): String = originCache.getOrPut(id) {
        val dir = notebookDir(id)
        val tagFile = File(dir, "origin.txt")
        if (tagFile.exists()) {
            val t = try { tagFile.readText().trim() } catch (_: Exception) { "" }
            if (t.isNotEmpty()) return@getOrPut t
        }
        if (hasPdf(id)) "PDF" else ""
    }

    fun invalidateNotebookMeta(id: String) {
        originCache.remove(id)
        hasPdfCache.remove(id)
    }

    fun importMarkdown(ctx: Context, uri: Uri, parent: String?): LibEntry {
        val id = newId()
        val text = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("无法读取 Markdown 文件")
        atomicWrite(mdFile(id), text)
        val name = displayName(ctx, uri)?.substringBeforeLast('.')?.ifBlank { null } ?: "Markdown 文档"
        val now = System.currentTimeMillis()
        return add(LibEntry(id, EntryType.MARKDOWN, name, parent, COVER_COLORS[5], now, now))
    }

    fun createMarkdown(name: String, parent: String?, text: String = "# $name\n\n"): LibEntry {
        val id = newId()
        atomicWrite(mdFile(id), text.toByteArray())
        val now = System.currentTimeMillis()
        return add(LibEntry(id, EntryType.MARKDOWN, name, parent, COVER_COLORS[5], now, now))
    }

    fun importXMind(ctx: Context, uri: Uri, parent: String?): LibEntry {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("无法读取 .xmind 文件")
        XMindParser.parse(bytes.inputStream())
        val name = displayName(ctx, uri)?.removeSuffix(".xmind")?.removeSuffix(".XMIND")?.ifBlank { null } ?: "思维导图"
        return createXMindFromBytes(name, parent, bytes)
    }

    fun createXMindFromBytes(name: String, parent: String?, bytes: ByteArray): LibEntry {
        val id = newId()
        atomicWrite(xmindFile(id), bytes)
        val now = System.currentTimeMillis()
        return add(LibEntry(id, EntryType.XMIND, name, parent, COVER_COLORS[4], now, now))
    }

    fun createXMind(name: String, parent: String?): LibEntry {
        val cleanName = name.trim().ifBlank { "未命名思维导图" }
        val sheets = XMindParser.createBlank(cleanName)
        val bytes = XMindParser.serialize(sheets)
        return createXMindFromBytes(cleanName, parent, bytes)
    }

    fun saveXMindOrdered(id: String, bytes: ByteArray, seq: Long): Boolean {
        val key = "xmind_$id"
        synchronized(lockFor(key)) {
            if (getActive(id)?.type != EntryType.XMIND) return false
            val prev = nbLastWrittenSeq[key]
            if (prev != null && seq < prev) return false
            atomicWrite(xmindFile(id), bytes)
            nbLastWrittenSeq[key] = seq
        }
        touch(id)
        return true
    }

    fun nextXMindSaveSeq(id: String): Long = nextSaveSeq("xmind_$id")

    fun rename(id: String, name: String) {
        synchronized(this) { entries[id]?.name = name }
        persist()
    }

    fun move(id: String, parent: String?) {
        moveMany(listOf(id), parent)
    }

    fun touch(id: String) {
        synchronized(this) { entries[id]?.modified = System.currentTimeMillis() }
        persist()
    }

    @Synchronized
    fun moveMany(ids: Collection<String>, parent: String?): Int {
        if (parent != null && getActive(parent)?.type != EntryType.FOLDER) return 0
        val selected = ids.mapNotNull { getActive(it) }.associateBy { it.id }
        if (path(parent).any { it.id in selected }) return 0
        val roots = selected.values.filter { entry -> path(entry.parentId).none { it.id in selected } }
        for (entry in roots) entry.parentId = parent
        if (roots.isNotEmpty()) persist()
        return roots.size
    }

    private var lastTrashBatch = 0L
    @Synchronized
    fun moveToTrash(ids: Collection<String>): Long {
        val used = entries.values.mapTo(HashSet()) { it.deletedAt }
        var batch = maxOf(System.currentTimeMillis(),lastTrashBatch+1)
        while (batch in used) batch++
        lastTrashBatch = batch
        changeTrashBatch(ids, 0L, batch, entries.values.groupBy { it.parentId })
        persist()
        return batch
    }

    @Synchronized
    internal fun undoTrash(ids: Collection<String>, batch: Long): Boolean {
        val remaining = ids.filter { batch > 0 && entries[it]?.deletedAt == batch }
        if (remaining.isEmpty()) return false
        restoreFromTrash(remaining)
        return true
    }

    private fun changeTrashBatch(ids: Collection<String>, from: Long, to: Long, children: Map<String?, List<LibEntry>>) {
        val pending = ArrayDeque(ids.mapNotNull { entries[it] })
        while (pending.isNotEmpty()) {
            val entry = pending.removeLast()
            if (entry.deletedAt != from) continue
            entry.deletedAt = to
            if (entry.type == EntryType.FOLDER) pending.addAll(children[entry.id].orEmpty())
        }
    }

    @Synchronized
    fun restoreFromTrash(ids: Collection<String>) {
        val selected = ids.mapNotNull { entries[it] }.filter { it.isTrashed }
        val children = entries.values.groupBy { it.parentId }
        for ((batch, items) in selected.groupBy { it.deletedAt }) {
            changeTrashBatch(items.map { it.id }, batch, 0L, children)
        }
        for (entry in selected) {
            if (getActive(entry.parentId) == null) entry.parentId = null
        }
        persist()
    }

    fun emptyTrash() {
        val trashedIds = synchronized(this) { entries.values.filter { it.isTrashed }.map { it.id } }
        deleteMany(trashedIds)
    }

    fun deleteMany(ids: Collection<String>) {
        if (ids.isEmpty()) return
        for (id in ids) deleteInternal(id)
        persist()
    }

    fun delete(id: String) {
        deleteInternal(id)
        persist()
    }

    private fun deleteInternal(id: String) {
        val e = get(id) ?: return
        if (e.type == EntryType.FOLDER) {
            val kids = synchronized(this) { entries.values.filter { it.parentId == id }.map { it.id } }
            kids.forEach { deleteInternal(it) }
        }
        synchronized(this) { entries.remove(id) }
        when (e.type) {
            EntryType.NOTEBOOK -> {
                synchronized(lockFor(id)) {
                    indexes.remove(id)
                    notebookDir(id).deleteRecursively()
                }
                originCache.remove(id)
                hasPdfCache.remove(id)
                nbLastWrittenSeq.remove(id)
                nbSeqGen.remove(id)
            }
            EntryType.MARKDOWN -> mdFile(id).delete()
            EntryType.XMIND -> {
                val key = "xmind_$id"
                synchronized(lockFor(key)) {
                    xmindFile(id).delete()
                }
                nbLastWrittenSeq.remove(key)
                nbSeqGen.remove(key)
            }
            else -> {}
        }
        Prefs.clearSplitMemory(id)
        Prefs.clearSplitMemoryByRightId(id)
        Prefs.forgetSplitPages(id)
        Prefs.forgetScratchSize(id)
        android.util.AtomicFile(scratchFile(com.inknote.app.App.instance, id)).delete()
    }

    private fun dirSize(f: File): Long {
        if (!f.exists()) return 0L
        if (f.isFile) return f.length()
        var sum = 0L
        f.listFiles()?.forEach { sum += dirSize(it) }
        return sum
    }

    fun entrySizeBytes(id: String): Long {
        val e = get(id) ?: return 0L
        return when (e.type) {
            EntryType.NOTEBOOK -> dirSize(notebookDir(id))
            EntryType.MARKDOWN -> mdFile(id).takeIf { it.exists() }?.length() ?: 0L
            EntryType.XMIND -> xmindFile(id).takeIf { it.exists() }?.length() ?: 0L
            EntryType.FOLDER -> {
                val kids = synchronized(this) { entries.values.filter { it.parentId == id }.map { it.id } }
                kids.sumOf { entrySizeBytes(it) }
            }
        }
    }

    fun storageSummary(): Triple<Long, Long, Int> {
        val snapshot = synchronized(this) { entries.values.toList() }
        var activeBytes = 0L
        var trashBytes = 0L
        var activeDocs = 0
        for (e in snapshot) {
            if (e.type == EntryType.FOLDER) continue
            val sz = when (e.type) {
                EntryType.NOTEBOOK -> dirSize(notebookDir(e.id))
                EntryType.MARKDOWN -> mdFile(e.id).takeIf { it.exists() }?.length() ?: 0L
                EntryType.XMIND -> xmindFile(e.id).takeIf { it.exists() }?.length() ?: 0L
                else -> 0L
            }
            if (e.isTrashed) trashBytes += sz else { activeBytes += sz; activeDocs++ }
        }
        return Triple(activeBytes, trashBytes, activeDocs)
    }

    fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(java.util.Locale.getDefault(), "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024L * 1024L -> String.format(java.util.Locale.getDefault(), "%.2f MB", bytes / (1024.0 * 1024.0))
        else -> String.format(java.util.Locale.getDefault(), "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    }

    fun exportBackupZip(ctx: Context, outUri: Uri): Int {
        persist()
        var fileCount = 0
        ctx.contentResolver.openOutputStream(outUri)?.use { raw ->
            ZipOutputStream(BufferedOutputStream(raw)).use { zos ->
                fun addFile(f: File, relPath: String) {
                    if (!f.exists() || !f.isFile) return
                    val n = f.name
                    if (n.endsWith(".tmp") || n.endsWith(".bak")) return
                    zos.putNextEntry(ZipEntry(relPath))
                    BufferedInputStream(FileInputStream(f)).use { it.copyTo(zos) }
                    zos.closeEntry()
                    fileCount++
                }
                fun addDir(dir: File, prefix: String) {
                    if (!dir.exists() || !dir.isDirectory) return
                    dir.listFiles()?.forEach { child ->
                        val rel = "$prefix/${child.name}"
                        if (child.isDirectory) addDir(child, rel) else addFile(child, rel)
                    }
                }
                addFile(indexFile(), "library.json")
                addDir(File(root, "nb"), "nb")
                addDir(File(root, "md"), "md")
                addDir(File(root, "xmind"), "xmind")
            }
        } ?: throw IllegalStateException("无法打开目标文件写入备份")
        return fileCount
    }

    fun importBackupZip(ctx: Context, inUri: Uri): Int {
        val stage = java.nio.file.Files.createTempDirectory(root.toPath(), ".restore_new_").toFile()
        val stageCanon = stage.canonicalPath + File.separator
        var extracted = 0
        var totalBytes = 0L
        val maxExtractBytes = 2L * 1024L * 1024L * 1024L
        val buf = ByteArray(16 * 1024)
        try {
            ctx.contentResolver.openInputStream(inUri)?.use { raw ->
                ZipInputStream(BufferedInputStream(raw)).use { zis ->
                    while (true) {
                        val ze = zis.nextEntry ?: break
                        if (ze.isDirectory) { zis.closeEntry(); continue }
                        val name = ze.name.replace('\\', '/').trimStart('/')
                        if (name != "library.json" && !name.startsWith("nb/") && !name.startsWith("md/") && !name.startsWith("xmind/")) {
                            zis.closeEntry(); continue
                        }
                        if (name.endsWith(".tmp") || name.endsWith(".bak")) {
                            zis.closeEntry(); continue
                        }
                        val outFile = File(stage, name)
                        if (!outFile.canonicalPath.startsWith(stageCanon)) {
                            throw SecurityException("检测到非法备份路径：$name")
                        }
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                val r = zis.read(buf)
                                if (r <= 0) break
                                totalBytes += r
                                if (totalBytes > maxExtractBytes) throw IOException("备份解压体积超出安全上限")
                                fos.write(buf, 0, r)
                            }
                        }
                        zis.closeEntry()
                        extracted++
                    }
                }
            } ?: throw IllegalStateException("无法读取备份文件")

            val stagedIndex = File(stage, "library.json")
            if (!stagedIndex.exists()) throw IllegalArgumentException("所选压缩包不是有效的笔记备份文件（缺少 library.json）")
            validateBackup(stage, JSONArray(stagedIndex.readText()))

            synchronized(this) {
                val names = listOf("nb", "md", "xmind", "library.json")
                for (name in names.dropLast(1)) {
                    val dir = File(stage, name)
                    if (!dir.isDirectory && !dir.mkdir()) throw IOException("无法准备恢复目录：$name")
                }
                val backupDir = java.nio.file.Files.createTempDirectory(root.toPath(), ".restore_old_").toFile()
                val moved = ArrayList<String>()
                val installed = ArrayList<String>()
                try {
                    for (name in names) {
                        val live = File(root, name)
                        if (live.exists()) {
                            if (!live.renameTo(File(backupDir, name))) throw IOException("无法暂存原文件：$name")
                            moved.add(name)
                        }
                        if (!File(stage, name).renameTo(live)) throw IOException("无法恢复文件：$name")
                        installed.add(name)
                    }
                    reload()
                    ImageCache.clear()
                } catch (t: Throwable) {
                    var rolledBack = true
                    for (name in installed.asReversed()) {
                        if (!File(root, name).renameTo(File(stage, name))) rolledBack = false
                    }
                    for (name in moved.asReversed()) {
                        if (!File(backupDir, name).renameTo(File(root, name))) rolledBack = false
                    }
                    if (!rolledBack) throw IOException("恢复未完成，原数据保留在 ${backupDir.name}", t)
                    backupDir.delete()
                    reload()
                    throw t
                }
                backupDir.deleteRecursively()
            }
            return extracted
        } finally {
            stage.deleteRecursively()
        }
    }

    private fun requireFile(dir: File, name: String): File {
        val file = File(dir, name)
        require(name.isNotBlank() && file.name == name && file.isFile) { "缺少有效文件：$name" }
        return file
    }

    private fun readCompleteNotebook(dir: File, id: String): Notebook {
        val book = requireFile(dir, "notebook.bin").inputStream().use { NotebookSerializer.read(id, it) }
        require(book.pages.isNotEmpty()) { "笔记没有页面：${book.title}" }
        book.pdfFile?.let { requireFile(dir, it) }
        for (page in book.pages) for (item in page.items) if (item is ImageItem) requireFile(dir, item.fileName)
        return book
    }

    private fun validateBackup(stage: File, index: JSONArray) {
        val byId = HashMap<String, LibEntry>()
        for (pos in 0 until index.length()) {
            val entry = readEntry(index.getJSONObject(pos))
            val id = entry.id
            require(id.isNotBlank() && id != "." && id != ".." && File(id).name == id && byId.put(id, entry) == null) { "备份索引中的文档标识无效或重复" }
            when (entry.type) {
                EntryType.NOTEBOOK -> readCompleteNotebook(File(stage, "nb/$id"), id)
                EntryType.MARKDOWN -> requireFile(File(stage, "md"), "$id.md")
                EntryType.XMIND -> XMindParser.parse(requireFile(File(stage, "xmind"), "$id.xmind"))
                EntryType.FOLDER -> Unit
            }
        }
        val checked = HashSet<String>()
        for (entry in byId.values) {
            val path = HashSet<String>()
            var current = entry
            while (current.id !in checked) {
                require(path.add(current.id)) { "备份中的文件夹存在循环引用" }
                val parent = current.parentId ?: break
                current = byId[parent]?.takeIf { it.type == EntryType.FOLDER }
                    ?: throw IllegalArgumentException("备份中的上级文件夹无效")
            }
            checked.addAll(path)
        }
    }

    fun duplicate(id: String): LibEntry? {
        val entry = getActive(id) ?: return null
        val nid = newId()
        val title = entry.name + " 副本"
        val target = when (entry.type) {
            EntryType.NOTEBOOK -> notebookDir(nid)
            EntryType.MARKDOWN -> mdFile(nid)
            EntryType.XMIND -> xmindFile(nid)
            EntryType.FOLDER -> return null
        }
        val reserved = if (entry.type == EntryType.NOTEBOOK) target.mkdir() else target.createNewFile()
        if (!reserved) throw IOException("无法创建副本")
        try {
            when (entry.type) {
                EntryType.NOTEBOOK -> {
                    val book = synchronized(lockFor(id)) {
                        val source = notebookDir(id)
                        val original = readCompleteNotebook(source, nid)
                        val files = source.listFiles() ?: throw IOException("无法读取笔记目录")
                        for (child in files) {
                            if (child.isFile && child.name != "notebook.bin" && !child.name.endsWith(".tmp") && !child.name.endsWith(".bak")) {
                                child.copyTo(File(target, child.name))
                            }
                        }
                        original
                    }
                    book.title = title
                    atomicWrite(File(target, "notebook.bin")) { NotebookSerializer.write(book, it) }
                }
                EntryType.MARKDOWN -> mdFile(id).copyTo(target, overwrite = true)
                EntryType.XMIND -> {
                    xmindFile(id).copyTo(target, overwrite = true)
                    XMindParser.parse(target)
                }
                EntryType.FOLDER -> error("文件夹不能复制")
            }
            synchronized(this) {
                val current = getActive(id) ?: throw IOException("原文档已不存在")
                val now = System.currentTimeMillis()
                return add(LibEntry(nid, current.type, title, current.parentId, current.color, now, now))
            }
        } catch (ex: Exception) {
            target.deleteRecursively()
            throw ex
        }
    }

    fun notebookDir(id: String) = File(root, "nb/$id")
    fun coverFile(id: String) = File(notebookDir(id), "cover.png")
    fun mdFile(id: String) = File(root, "md/$id.md")
    fun xmindFile(id: String) = File(root, "xmind/$id.xmind")

    internal data class FileStamp(val modified:FileTime,val size:Long,val identity:Any?)
    internal fun stamp(file:File):FileStamp {
        val attrs=Files.readAttributes(file.toPath(),BasicFileAttributes::class.java)
        return FileStamp(attrs.lastModifiedTime(),attrs.size(),attrs.fileKey())
    }

    internal fun loadIndex(id: String): NotebookSerializer.Index? = synchronized(lockFor(id)) {
        val file = File(notebookDir(id), "notebook.bin")
        val stamp=try { stamp(file) } catch (_:IOException) { return@synchronized null }
        indexes.get(id)?.let { if (it.stamp == stamp) return@synchronized it.index }
        val generation = libraryGeneration.get()
        try {
            val index = file.inputStream().use { NotebookSerializer.readIndex(id, it) }
            val entry = CachedIndex(index,stamp)
            if (entry.weight <= indexes.maxSize() && generation == libraryGeneration.get()) indexes.put(id,entry)
            index
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    internal fun coverSource(id: String): Pair<Page, File?>? = synchronized(lockFor(id)) {
        val dir = notebookDir(id)
        val source = File(dir, "notebook.bin")
        if (!source.isFile) return@synchronized null
        val book = source.inputStream().use { NotebookSerializer.readFirstPage(id, it) }
        val page = book.pages.firstOrNull() ?: return@synchronized null
        page to book.pdfFile?.let { File(dir, it) }
    }

    fun loadNotebook(id: String): Notebook? {
        synchronized(lockFor(id)) {
            val f = File(notebookDir(id), "notebook.bin")
            if (!f.exists()) return null
            return try {
                f.inputStream().use { NotebookSerializer.read(id, it) }.also { book ->
                    get(id)?.let { book.title = it.name }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                null
            }
        }
    }

    private fun lockFor(id: String): Any = nbLocks.computeIfAbsent(id) { Any() }

    fun nextSaveSeq(id: String): Long = nbSeqGen.computeIfAbsent(id) { AtomicLong(0L) }.incrementAndGet()

    internal fun updateStoredBook(id: String, change: (Notebook) -> Boolean): Notebook {
        val result = synchronized(lockFor(id)) {
            val generation = bookGeneration(id)
            val book = checkNotNull(loadNotebook(id)) { "笔记已移除" }
            if (!change(book)) return book
            check(saveNotebookOrdered(book, nextSaveSeq(id), expectedGeneration = generation)) { "笔记已更新或移除" }
            markReplaced(id)
            book
        }
        touch(id)
        return result
    }

    fun saveNotebook(nb: Notebook) {
        saveNotebookOrdered(nb, nextSaveSeq(nb.id), requireActiveEntry = false)
    }

    internal fun saveNotebookOrdered(nb: Notebook, seq: Long, requireActiveEntry: Boolean = true,
                                     expectedGeneration: Long? = null): Boolean =
        saveOrdered(nb.id, seq, requireActiveEntry, nb.pages, expectedGeneration) { NotebookSerializer.write(nb, it) }

    fun saveNotebookBytes(id: String, bytes: ByteArray) {
        val seq = nextSaveSeq(id)
        saveNotebookBytesOrdered(id, bytes, seq, requireActiveEntry = false)
    }

    fun saveNotebookBytesOrdered(id: String, bytes: ByteArray, seq: Long, requireActiveEntry: Boolean = false,
                                 pages: List<Page>? = null): Boolean =
        saveOrdered(id, seq, requireActiveEntry, pages, null) { it.write(bytes) }

    private fun saveOrdered(id: String, seq: Long, requireActiveEntry: Boolean, pages: List<Page>?,
                            expectedGeneration: Long?, write: (FileOutputStream) -> Unit): Boolean {
        fun current(): Boolean = (!requireActiveEntry || getActive(id)?.type == EntryType.NOTEBOOK) &&
            (expectedGeneration == null || bookGeneration(id) == expectedGeneration) &&
            seq >= (nbLastWrittenSeq[id] ?: Long.MIN_VALUE)

        val dir = notebookDir(id)
        val lock = lockFor(id)
        synchronized(lock) {
            if (!current()) return false
            dir.mkdirs()
        }
        val wrongBook = pages?.let { wrongBookSource(id, it) != null }
        val file = File(dir, "notebook.bin")
        return stageWrite(file, write) { tmp ->
            synchronized(lock) {
                if (!current()) return@stageWrite false
                runCatching { Versions.capture(id, "自动保存前", periodic = true) }.onFailure { it.printStackTrace() }
                synchronized(this) {
                    if (!current()) return@stageWrite false
                    commitFile(tmp, file)
                    indexes.remove(id)
                    entries[id]?.wrongBook = wrongBook
                    nbLastWrittenSeq[id] = seq
                    libraryGeneration.incrementAndGet()
                    true
                }
            }
        }
    }

    fun writeCoverIfPresent(id: String, pngBytes: ByteArray): Boolean {
        synchronized(lockFor(id)) {
            if (get(id) == null) return false
            atomicWrite(coverFile(id), pngBytes)
            return true
        }
    }

    fun atomicWrite(f: File, bytes: ByteArray) {
        atomicWrite(f) { it.write(bytes) }
    }

    internal fun atomicWrite(f: File, write: (FileOutputStream) -> Unit) {
        f.parentFile?.mkdirs()
        stageWrite(f, write) { commitFile(it, f) }
    }

    private fun <T> stageWrite(f: File, write: (FileOutputStream) -> Unit, commit: (File) -> T): T {
        val tmp = File(f.parentFile, "${f.name}.${Thread.currentThread().id}.${System.nanoTime()}.tmp")
        try {
            FileOutputStream(tmp).use { write(it); it.fd.sync() }
            return commit(tmp)
        } finally {
            tmp.delete()
        }
    }

    private fun commitFile(tmp: File, f: File) {
        if (tmp.renameTo(f)) return
        val bak = if (f.exists()) File(f.parentFile, "${f.name}.${System.nanoTime()}.bak") else null
        if (bak != null && !f.renameTo(bak)) throw IOException("Failed to rotate existing file: ${f.name}")
        if (!tmp.renameTo(f)) {
            bak?.renameTo(f)
            throw IOException("Failed to commit file: ${f.name}")
        }
        bak?.delete()
    }

    fun displayName(ctx: Context, uri: Uri): String? {
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0)
            }
        } catch (_: Exception) {}
        return uri.lastPathSegment?.substringAfterLast('/')
    }
}

internal fun scratchFile(context: Context, owner: String): File =
    File(context.noBackupFilesDir, "scratch-" + java.util.UUID.nameUUIDFromBytes(owner.toByteArray()) + ".bin")
