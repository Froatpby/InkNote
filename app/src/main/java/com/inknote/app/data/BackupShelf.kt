package com.inknote.app.data

import android.graphics.Bitmap
import com.inknote.app.App
import com.inknote.app.model.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest

internal data class BackupVersion(
    val time: Long, val id: String, val name: String, val type: EntryType, val folder: String?,
    val color: Int, val content: String, val scratch: String?, val assets: Map<String,String>,
    val preview: String?, val pages: Int
) {
    fun hashes() = assets.values + listOfNotNull(content,scratch,preview)
    fun json() = JSONObject().put("time",time).put("id",id).put("title",name).put("type",type.name)
        .put("folder",folder).put("color",color).put("content",content).put("scratch",scratch)
        .put("assets",JSONObject(assets)).put("preview",preview).put("pages",pages)
    companion object {
        fun read(o: JSONObject): BackupVersion {
            val files = o.getJSONObject("assets")
            val version = BackupVersion(o.getLong("time"),o.getString("id"),o.getString("title"),
                EntryType.valueOf(o.getString("type")),o.optString("folder").ifEmpty { null },o.getInt("color"),
                o.getString("content"),o.optString("scratch").ifEmpty { null },
                files.keys().asSequence().associateWith { files.getString(it) },
                o.optString("preview").ifEmpty { null },o.getInt("pages"))
            require(version.type != EntryType.FOLDER && version.id.isNotBlank())
            version.hashes().forEach { require(validDigest.matches(it)) }
            version.assets.keys.forEach(::safeAsset)
            return version
        }
    }
}

private val validDigest = Regex("[0-9a-f]{64}")
private fun safeAsset(name: String) {
    require(name.isNotBlank() && name != "." && name != ".." && name == File(name).name &&
        !name.contains('\\') && name !in setOf("notebook.bin","origin.txt","cover.png")) { "无效的笔记附件名" }
}
private fun ByteArray.digest() = MessageDigest.getInstance("SHA-256").digest(this).hex()
private fun objectName(hash: String): String {
    require(validDigest.matches(hash))
    return "cn28-$hash.bin"
}
private fun InputStream.checkedCopy(output: OutputStream, expected: String, limit: Long = Long.MAX_VALUE) {
    val md = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    var total = 0L
    while (true) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val n = read(buffer)
        if (n < 0) break
        total += n
        check(total <= limit) { "备份文件超过大小限制" }
        md.update(buffer,0,n)
        output.write(buffer,0,n)
    }
    check(md.digest().hex() == expected) { "备份内容校验失败，已停止" }
}

internal class BackupShelf(private val storage: BackupStorage) {
    private data class Catalog(val serial: Long, val versions: List<BackupVersion>) {
        val hashes by lazy { versions.flatMapTo(hashSetOf()) { it.hashes() } }
    }
    private fun indexName(slot: Int) = "cn28-index-$slot.json"
    private fun decode(stream: InputStream): Catalog {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(32768)
        while (true) {
            val n = stream.read(chunk)
            if (n < 0) break
            require(buffer.size()+n <= MAX_INDEX)
            buffer.write(chunk,0,n)
        }
        val wrapper = JSONObject(buffer.toString("UTF-8"))
        val data = wrapper.getString("data")
        check(data.toByteArray().digest() == wrapper.getString("sha256"))
        val root = JSONObject(data)
        require(root.getInt("format") == 1)
        val entries = root.getJSONArray("versions")
        return Catalog(root.getLong("serial"), List(entries.length()) { BackupVersion.read(entries.getJSONObject(it)) })
    }
    private fun catalogs(): List<Catalog> {
        var bad = false
        val values = (0..1).mapNotNull { slot ->
            val stream = storage.read(indexName(slot)) ?: return@mapNotNull null
            stream.use {
                try { decode(it).also { c -> require(c.serial > 0 && c.serial % 2 == slot.toLong()) } }
                catch (e: IOException) { throw e }
                catch (_: Exception) { bad = true; null }
            }
        }
        check(!bad || values.isNotEmpty()) { "备份索引损坏，原文件未覆盖，请检查存储位置" }
        return values.sortedByDescending { it.serial }
    }
    private fun commit(catalog: Catalog) {
        val key = indexName((catalog.serial % 2).toInt())
        val data = JSONObject().put("format",1).put("serial",catalog.serial)
            .put("versions",JSONArray().apply { catalog.versions.forEach { put(it.json()) } }).toString()
        val bytes = JSONObject().put("data",data).put("sha256",data.toByteArray().digest()).toString().toByteArray()
        require(bytes.size <= MAX_INDEX) { "备份索引过大，请减少保留版本" }
        storage.write(key,bytes.size.toLong()) { it.write(bytes) }
        check(storage.read(key)?.use(::decode) == catalog) { "写入备份索引后校验失败" }
    }
    fun list(): List<BackupVersion> = catalogs().firstOrNull()?.versions.orEmpty()
    private fun stream(hash: String) = storage.read(objectName(hash)) ?: error("备份中缺少文件，请选择其他版本")
    private fun verify(hash: String) = stream(hash).use { it.checkedCopy(object : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    },hash) }

    fun backup(keep: Int, includeScratch: Boolean, stopped: () -> Boolean = { false }): Int {
        require(keep in 1..30)
        val catalogs = catalogs()
        val previous = catalogs.firstOrNull() ?: Catalog(0,emptyList())
        val groups = previous.versions.groupBy { it.id }.toMutableMap()
        val checked = hashSetOf<String>()
        val known = previous.hashes
        val now = System.currentTimeMillis()
        fun active() {
            if (stopped() || Thread.currentThread().isInterrupted) throw InterruptedIOException("备份已暂停")
        }
        fun put(file: File): String {
            active()
            check(file.isFile) { "缺少原文件，已保留上次备份" }
            val hash = file.sha()
            if (checked.add(hash)) {
                val key = objectName(hash)
                val present = storage.exists(key)
                if (present && hash !in known) {
                    try { verify(hash); return hash } catch (_: IllegalStateException) { }
                }
                if (!present || hash !in known) {
                    storage.write(key,file.length()) { output ->
                        file.inputStream().use { it.checkedCopy(output,hash) }
                    }
                    verify(hash)
                }
            }
            return hash
        }
        var updates = 0
        val entries = synchronized(Repo) { Repo.all().filter { it.type != EntryType.FOLDER }.map {
            LibEntry(it.id,it.type,it.name,it.parentId,it.color,it.created,it.modified)
        } }
        for (entry in entries) {
            active()
            val id = entry.id
            require(id.isNotBlank() && id != "." && id != ".." && File(id).name == id && '\\' !in id)
            val main = when (entry.type) {
                EntryType.NOTEBOOK -> File(Repo.notebookDir(id),"notebook.bin")
                EntryType.MARKDOWN -> Repo.mdFile(id)
                EntryType.XMIND -> Repo.xmindFile(id)
                EntryType.FOLDER -> continue
            }
            val stamp = Repo.stamp(main)
            val content = put(main)
            val assets = linkedMapOf<String,String>()
            var pages = 0
            var scratch: String? = null
            var preview: String? = null
            if (entry.type == EntryType.NOTEBOOK) {
                val index = Repo.loadIndex(id) ?: error("无法读取《${entry.name}》")
                pages = index.pages.size
                check(pages > 0)
                fun asset(name: String) {
                    safeAsset(name)
                    assets.getOrPut(name) { put(File(Repo.notebookDir(id),name)) }
                }
                index.pdfFile?.let { asset(it) }
                for (page in index.pages) for (item in page.items) if (item is ImageItem) asset(item.fileName)
                if (includeScratch) scratchFile(App.instance,id).takeIf { it.isFile }?.let { scratch = put(it) }
                val last = groups[id]?.firstOrNull()
                preview = if (last?.content == content) last.preview else Repo.coverFile(id).takeIf { it.isFile }?.let { put(it) }
            }
            check(stamp == Repo.stamp(main)) { "《${entry.name}》刚刚发生变化，请稍后再试" }
            val version = BackupVersion(now,id,entry.name,entry.type,entry.parentId,entry.color,content,scratch,assets,preview,pages)
            val history = groups[id].orEmpty()
            if (history.firstOrNull()?.copy(time = now) != version) {
                updates++
                groups[id] = listOf(version) + history
            }
        }
        val versions = groups.values.flatMap { it.take(keep) }.sortedByDescending { it.time }
        if (versions != previous.versions) {
            active()
            val next = Catalog(previous.serial+1, versions)
            commit(next)
            val expired = catalogs.flatMapTo(hashSetOf()) { it.hashes }.apply {
                removeAll(next.hashes)
                removeAll(previous.hashes)
            }
            for (hash in expired) {
                active()
                runCatching { storage.remove(objectName(hash)) }
            }
        }
        return updates
    }

    data class Preview(val image: Bitmap? = null, val text: String = "")
    fun preview(v: BackupVersion): Preview {
        val work = java.nio.file.Files.createTempDirectory(App.instance.cacheDir.toPath(),"preview_").toFile()
        val temp = File(work,"notebook.bin")
        try {
            if (v.preview != null) {
                temp.outputStream().use { out -> stream(v.preview).use { it.checkedCopy(out,v.preview,16L*1024*1024) } }
                val opt = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(temp.path,opt)
                if (opt.outWidth in 1..4096 && opt.outHeight in 1..4096) {
                    return Preview(image = android.graphics.BitmapFactory.decodeFile(temp.path))
                }
            }
            temp.outputStream().use { out -> stream(v.content).use { it.checkedCopy(out,v.content) } }
            return when (v.type) {
                EntryType.MARKDOWN -> Preview(text=temp.bufferedReader().use { r ->
                    val b = CharArray(460)
                    String(b,0,r.read(b).coerceAtLeast(0))
                })
                EntryType.XMIND -> Preview(text = XMindParser.parse(temp).joinToString("\n") { it.root.title })
                EntryType.NOTEBOOK -> {
                    val book = temp.inputStream().use { NotebookSerializer.readFirstPage(v.id,it) }
                    val page = book.pages.first()
                    if (page.pdfIndex < 0) book.pdfFile = null
                    for (name in Versions.resources(book)) {
                        safeAsset(name)
                        val hash = v.assets[name] ?: error("预览缺少附件")
                        File(work,name).outputStream().use { out -> stream(hash).use { it.checkedCopy(out,hash) } }
                    }
                    Preview(Exporter.renderCover(page,work,book.pdfFile?.let { File(work,it) }))
                }
                else -> error("无法预览")
            }
        } finally { work.deleteRecursively() }
    }

    fun restore(v: BackupVersion): LibEntry {
        val temp = java.nio.file.Files.createTempDirectory(App.instance.cacheDir.toPath(),"single_").toFile()
        try {
            fun load(hash: String, name: String): File {
                val file = File(temp,name)
                file.outputStream().use { out -> stream(hash).use { it.checkedCopy(out,hash) } }
                return file
            }
            val main = load(v.content,"document")
            val title = v.name + " · 恢复"
            val parent = v.folder?.takeIf { Repo.getActive(it)?.type == EntryType.FOLDER }
            when (v.type) {
                EntryType.MARKDOWN -> return Repo.createMarkdown(title,parent,main.readText())
                EntryType.XMIND -> {
                    XMindParser.parse(main)
                    return Repo.createXMindFromBytes(title,parent,main.readBytes())
                }
                EntryType.NOTEBOOK -> {
                    val id = newId()
                    val book = main.inputStream().use { NotebookSerializer.read(id,it) }
                    check(book.pages.isNotEmpty())
                    book.title = title
                    val files = Versions.resources(book).associateWith { name ->
                        safeAsset(name)
                        val hash = v.assets[name] ?: error("缺少附件 $name")
                        load(hash,"asset_$hash")
                    }
                    val draft = v.scratch?.let { load(it,"scratch") }
                    val dest = scratchFile(App.instance,id)
                    if (draft != null) {
                        val scratch = draft.inputStream().use { NotebookSerializer.read(id,it) }
                        check(scratch.isInfiniteCanvas && scratch.pages.size == 1 && Versions.resources(scratch).isEmpty())
                        Repo.atomicWrite(dest) { out -> draft.inputStream().use { it.copyTo(out) } }
                    }
                    try {
                        return Repo.publishBook(book,null,files,parent,v.color)
                    } catch (e: Throwable) { dest.delete(); throw e }
                }
                else -> error("备份类型无效")
            }
        } finally { temp.deleteRecursively() }
    }
    companion object {
        private const val MAX_INDEX = 32*1024*1024
    }
}
