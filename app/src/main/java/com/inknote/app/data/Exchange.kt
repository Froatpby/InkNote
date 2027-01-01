package com.inknote.app.data

import android.graphics.RectF
import android.util.Base64
import com.inknote.app.App
import com.inknote.app.model.*
import org.json.*
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest

internal fun ByteArray.hex() = joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }
internal fun File.sha(): String {
    val md = MessageDigest.getInstance("SHA-256")
    inputStream().buffered().use { src ->
        val b = ByteArray(65536)
        while (true) {
            val n = src.read(b)
            if (n < 0) break
            md.update(b,0,n)
        }
    }
    return md.digest().hex()
}

internal class Exchange {
    val root = App.instance.filesDir
    val records = LinkedHashMap<String,JSONObject>()
    val media = HashMap<String,File>()
    val changed = linkedSetOf<String>()
    val books = hashMapOf<String, Notebook>()
    private val generation = Repo.libraryGeneration.get()
    private var staged: List<String>? = null
    fun unchanged() = generation == Repo.libraryGeneration.get() &&
        snapshot.all { (f, s) -> s == (f.lastModified() to f.length()) }
    private val snapshot = hashMapOf<File,Pair<Long,Long>>()
    private fun watch(f: File): File {
        snapshot[f] = f.lastModified() to f.length()
        return f
    }
    private fun addFile(id: String, f: File) {
        require(f.isFile)
        watch(f)
        val sha = if (f.extension.lowercase() in setOf("png", "jpg", "jpeg", "pdf", "webp")) {
            val attrs = java.nio.file.Files.readAttributes(f.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java)
            val key = "${attrs.fileKey() ?: f.absolutePath}:${attrs.size()}:${attrs.lastModifiedTime()}:${attrs.creationTime()}"
            digestCache.get(key) ?: f.sha().also { digestCache.put(key, it) }
        } else f.sha()
        media[sha] = f
        records["$id/b/"+f.name] = JSONObject().put("hash",sha)
    }

    fun read() {
        val index = watch(File(root,"library.json"))
        require(index.exists() || Repo.all().isEmpty()) { "缺少书架索引" }
        val arr = if (index.exists()) JSONArray(index.readText()) else JSONArray()
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            val id = e.getString("id")
            e.remove("wrongBook")
            records["$id/e"] = e
            when (e.getString("type")) {
                "MARKDOWN" -> records["$id/md"] = JSONObject().put("text",watch(Repo.mdFile(id)).readText())
                "XMIND" -> addFile(id, Repo.xmindFile(id))
                "NOTEBOOK" -> {
                    val dir = Repo.notebookDir(id)
                    watch(File(dir,"notebook.bin"))
                    val nb = requireNotNull(Repo.loadNotebook(id)) { "无法读取 "+e.getString("name") }
                    e.put("pdf",nb.pdfFile ?: "").put("layout",nb.layoutMode.ordinal)
                    val assets = linkedSetOf<String>()
                    nb.pdfFile?.let { assets.add(it) }
                    if (File(dir,"origin.txt").exists()) assets.add("origin.txt")
                    nb.pages.forEachIndexed { j,p ->
                        records["$id/p/"+p.id] = JSONObject().apply {
                            put("order",j);put("w",p.width);put("h",p.height);put("template",p.template.ordinal)
                            put("pdf",p.pdfIndex);put("bg",p.bgColor);put("bookmark",p.bookmarked);put("label",p.bookmarkLabel)
                            put("infinite",p.isInfinite);put("notes",p.notes);put("layers",p.layerState)
                            if (p.paperStyle != PaperStyle.DEFAULT) put("paperStyle",p.paperStyle.encode())
                            put("m",JSONArray(listOf(p.marginLeft,p.marginTop,p.marginRight,p.marginBottom)))
                        }
                        p.items.forEachIndexed { k,t ->
                            if(t is ImageItem) assets.add(t.fileName)
                            records["$id/i/"+p.id+"/"+t.uid] = encode(t,k)
                        }
                    }
                    for(name in assets) addFile(id, File(dir,name))
                }
            }
        }
    }

    private fun encode(t: PageItem,k: Int) = JSONObject().apply {
        put("order",k);put("meta",StrokeStyleCodec.metadata(t));put("layer",t.layer)
        when(t) {
            is Stroke -> {
                put("t","ink");put("color",t.color);put("width",t.width);put("kind",StrokeStyleCodec.legacyId(t.kind))
                val buffer=ByteBuffer.allocate(t.points.size*4)
                buffer.asFloatBuffer().put(t.points)
                put("pts",Base64.encodeToString(buffer.array(),Base64.NO_WRAP))
            }
            is ImageItem -> {
                put("t","image");put("file",t.fileName)
                put("box",JSONArray(listOf(t.rect.left,t.rect.top,t.rect.right,t.rect.bottom)))
            }
            is TextItem -> {
                put("t","text");put("text",t.text);put("x",t.x);put("y",t.y)
                put("size",t.fontSize);put("width",t.boxWidth);put("color",t.color)
            }
            is TapeItem -> {
                put("t","tape");put("box",JSONArray(listOf(t.x1,t.y1,t.x2,t.y2)))
                put("width",t.thickness);put("color",t.color);put("shown",t.revealed)
            }
        }
    }
    private fun JSONObject.f(name: String)=getDouble(name).toFloat().also { require(it.isFinite()) }
    private fun JSONArray.f(i: Int)=getDouble(i).toFloat().also { require(it.isFinite()) }

    private fun decode(id: String,t: JSONObject): PageItem = with(t) {
        var meta = optString("meta")
        val item = when(getString("t")) {
            "ink" -> {
                val bytes=Base64.decode(getString("pts"),Base64.DEFAULT)
                require(bytes.size in 12..12000000 && bytes.size%12==0)
                val pts=FloatArray(bytes.size/4)
                ByteBuffer.wrap(bytes).asFloatBuffer().get(pts)
                require(pts.all { it.isFinite() })
                val style = StrokeStyleCodec.decode(getInt("kind"), meta)
                meta = style.meta
                Stroke(style.kind,getInt("color"),f("width"),pts)
            }
            "text" -> TextItem(getString("text"),f("x"),f("y"),f("width"),f("size"),getInt("color"))
            "image" -> getJSONArray("box").let { ImageItem(safe(getString("file")),RectF(it.f(0),it.f(1),it.f(2),it.f(3))) }
            "tape" -> getJSONArray("box").let { TapeItem(it.f(0),it.f(1),it.f(2),it.f(3),f("width"),getInt("color"),getBoolean("shown")) }
            else -> error("不支持的元素")
        }
        item.also { it.uid=id;it.meta=meta;it.layer=optString("layer","base") }
    }
    private fun safe(s: String) = s.also { require(it.matches(Regex("[a-zA-Z0-9_-][a-zA-Z0-9._-]{0,180}"))) }

    fun stage(out: File) {
        if(changed.isEmpty()) return
        out.mkdirs()
        val index=JSONArray()
        val byId=records.entries.groupBy { it.key.substringBefore('/') }
        val parents=hashMapOf<String,String>()
        for ((id,group) in byId) {
            safe(id)
            val e=records.getValue("$id/e")
            require(e.getString("id")==id)
            if(!e.isNull("parent")) parents[id]=e.getString("parent")
            val local = JSONObject(e.toString())
            local.remove("wrongBook")
            if (id !in changed) Repo.get(id)?.wrongBook?.let {
                if (e.getString("type") == "NOTEBOOK") local.put("wrongBook", it)
            }
            index.put(local)
            if(id !in changed) continue
            fun copyAsset(name:String, dest:File) {
                val f=media.getValue(records.getValue("$id/b/"+safe(name)).getString("hash"))
                val target=File(root,dest.relativeTo(out).path)
                if (f != target && (!target.isFile || !java.nio.file.Files.isSameFile(f.toPath(), target.toPath())) &&
                    (!target.isFile || target.length() != f.length() || target.sha() != f.sha())) {
                    Versions.linkOrCopy(f, dest)
                }
            }
            when(EntryType.valueOf(e.getString("type"))) {
                EntryType.FOLDER -> Unit
                EntryType.MARKDOWN -> File(out,"md/$id.md").apply { parentFile!!.mkdirs();writeText(records.getValue("$id/md").getString("text")) }
                EntryType.XMIND -> {
                    val name=group.single { "/b/" in it.key }.key.substringAfterLast('/')
                    val f=File(out,"xmind/$id.xmind")
                    copyAsset(name,f)
                    XMindParser.parse(if(f.exists()) f else Repo.xmindFile(id))
                }
                EntryType.NOTEBOOK -> {
                    val dir=File(out,"nb/$id").apply { mkdirs() }
                    val nb=Notebook(id,e.getString("name"),pdfFile=e.optString("pdf").ifEmpty { null },
                        lastPage=Repo.loadNotebook(id)?.lastPage ?: 0,layoutMode=LayoutMode.entries[e.optInt("layout")])
                    val items=group.filter { "/i/" in it.key }.groupBy { it.key.split('/')[2] }
                    val sorter=compareBy<Map.Entry<String,JSONObject>> { it.value.optInt("order") }.thenBy { it.key }
                    val names=linkedSetOf<String>()
                    if(records.containsKey("$id/b/origin.txt")) names.add("origin.txt")
                    nb.pdfFile?.let(names::add)
                    for(rec in group.filter { "/p/" in it.key }.sortedWith(sorter)) {
                        val pid=safe(rec.key.substringAfterLast('/'))
                        val p=rec.value
                        val m=p.getJSONArray("m")
                        val page=Page(pid,Template.entries[p.optInt("template")],p.f("w"),p.f("h"),p.optInt("pdf",-1),
                            p.optInt("bg",-1),arrayListOf(),m.f(0),m.f(1),m.f(2),m.f(3),p.optBoolean("bookmark"),
                            p.optString("label"),p.optBoolean("infinite"),p.optString("notes"),p.optString("layers"),
                            PaperStyle.decode(p.optJSONObject("paperStyle")))
                        require(page.width>0 && page.height>0)
                        for(row in items[pid].orEmpty().sortedWith(sorter)) {
                            val t=decode(safe(row.key.substringAfterLast('/')),row.value)
                            if(t is ImageItem) names.add(t.fileName)
                            page.items.add(t)
                        }
                        nb.pages.add(page)
                    }
                    require(nb.pages.size in 1..10000)
                    local.put("wrongBook", wrongBookSource(id, nb.pages) != null)
                    for (name in names) copyAsset(name,File(dir,name))
                    nb.lastPage=nb.lastPage.coerceIn(nb.pages.indices)
                    val file = File(dir,"notebook.bin")
                    file.outputStream().use { NotebookSerializer.write(nb,it) }
                    books[id] = file.inputStream().use { NotebookSerializer.read(id,it) }
                }
            }
        }
        for(key in parents.keys) {
            val path=hashSetOf<String>()
            var k=key
            while(k in parents) {
                require(path.add(k))
                k=parents.getValue(k)
                require(records["$k/e"]?.optString("type")=="FOLDER")
            }
        }
        File(out,"library.json").writeText(index.toString())
    }

    fun prepare(out: File) {
        if (changed.isEmpty()) return
        check(unchanged()) { "本地内容已变化，将重新同步" }
        val journal = File(out.parentFile, "rollback")
        val previous = File(journal, "previous")
        check(journal.mkdirs())
        val files=out.walkTopDown().filter { it.isFile }.map { it.relativeTo(out).path }.sortedBy { it=="library.json" }.toList()
        for(name in files) {
            val f=File(root,name)
            if (f.isFile) Versions.linkOrCopy(f, File(previous,name))
        }
        for (id in changed) if (Repo.get(id)?.type == EntryType.NOTEBOOK) Versions.capture(id, "同步前")
        Repo.atomicWrite(File(journal,"files"),JSONArray(files).toString().toByteArray())
        staged = files
    }

    fun applyStage(out: File) = synchronized(Repo) {
        if(changed.isEmpty()) return@synchronized
        if (staged == null) prepare(out)
        check(unchanged()) { "书架已修改，稍后重新同步" }
        val files = requireNotNull(staged)
        val journal = File(root, ".lan-commit")
        check(!journal.exists() && File(out.parentFile, "rollback").renameTo(journal))
        try {
            for(name in files) {
                val target=File(root,name)
                target.parentFile!!.mkdirs()
                java.nio.file.Files.move(File(out,name).toPath(),target.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
            check(journal.renameTo(File(root,".lan-history-"+System.currentTimeMillis())))
        } catch(e:Throwable) { recover(root);throw e }
        App.bg {
            root.listFiles()?.filter { it.name.startsWith(".lan-history-") }?.sortedByDescending { it.name }?.drop(5)?.forEach { it.deleteRecursively() }
        }
        Repo.reload()
        changed.forEach(Repo::markReplaced)
        com.inknote.app.ink.ImageCache.clear()
        for(id in changed) if (Repo.get(id)?.type==EntryType.NOTEBOOK) Repo.coverFile(id).delete()
    }

    companion object {
        private val digestCache = android.util.LruCache<String,String>(2048)
        fun recover(root:File) {
            val journal=File(root,".lan-commit")
            val f=File(journal,"files")
            if(f.exists()) {
                val a=JSONArray(f.readText())
                for(i in 0 until a.length()) {
                    val path=a.getString(i)
                    val old=File(journal,"previous/$path")
                    val dest=File(root,path)
                    if (old.isFile) {
                        dest.parentFile?.mkdirs()
                        val tmp = File(dest.parentFile, ".recover-${newId()}.tmp")
                        Versions.linkOrCopy(old, tmp)
                        java.nio.file.Files.move(tmp.toPath(), dest.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                        tmp.delete()
                    } else dest.delete()
                }
            }
            journal.deleteRecursively()
        }
    }
}
