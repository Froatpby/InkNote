package com.inknote.app.ui

import android.graphics.*
import android.util.LruCache
import com.inknote.app.App
import com.inknote.app.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal data class StudioTheme(
    val name: String = "言叶之庭",
    val title: String = "言叶之庭",
    val caption: String = "檐下听雨，叶间拾光。",
    val accent: Int = 0xff136757.toInt(),
    val tint: Int = 0xffa6ceb0.toInt(),
    val font: Int = 1,
    val side: Int = 0,
    val dock: Int = 2,
    val columns: Int = 0,
    val banner: Int = 21,
    val opacity: Int = 91,
    val shelfWidth: Int = 100, val shelfX: Int = 0,
    val radius: Int = 22,
    val shadow: Int = 5,
    val blur: Int = 0,
    val light: Int = 94,
    val titleX: Int = 3, val titleY: Int = 28,
    val dateX: Int = 3, val dateY: Int = 84,
    val stampX: Int = 82, val stampY: Int = 68,
    val shortcut: Int = 1, val actionX: Int = 97, val actionY: Int = 50,
    val date: Boolean = true,
    val stamp: Boolean = false,
    val covers: Boolean = false,
    val icons: Boolean = true,
    val editor: Boolean = true,
    val assets: Map<String, String> = emptyMap(),
    val scene: String = "rain_garden"
) {
    val typeface get() = when (font) {
        1 -> Typeface.SERIF
        2 -> Typeface.create("sans-serif-rounded", Typeface.NORMAL)
        3 -> Typeface.MONOSPACE
        else -> Typeface.DEFAULT
    }
    fun shelfFraction(dp: Float) = if (dp < 550f) 1f else maxOf(460f / dp, shelfWidth / 100f)
    fun gridColumns(widthDp: Float): Int {
        val available = (widthDp - 24f).coerceAtLeast(1f)
        if (columns > 0) return minOf(columns, (available / 150f).toInt().coerceAtLeast(1))
        return (available / 151f).toInt().coerceIn(if (available >= 310f) 2 else 1, 6)
    }

    fun resetPositions(): StudioTheme {
        val d = StudioTheme()
        return copy(titleX=d.titleX, titleY=d.titleY, dateX=d.dateX, dateY=d.dateY,
            stampX=d.stampX, stampY=d.stampY, actionX=d.actionX, actionY=d.actionY)
    }

    val shade get() = Color.rgb(Color.red(accent) / 3, Color.green(accent) / 3, Color.blue(accent) / 3)
    fun palette() = Palette.custom(ThemeTints(accent, tint, 26)).copy(name = "STUDIO", label = name)
    fun panel(color: Int) = (opacity * 255 / 100 shl 24) or (color and 0xffffff)

    fun json(local: Boolean) = JSONObject().apply {
        put("format", 1)
        put("layoutRevision", 3)
        put("scene", scene)
        put("name", name); put("title", title); put("caption", caption)
        put("accent", accent); put("tint", tint); put("font", font)
        put("side", side); put("dock", dock); put("columns", columns)
        put("banner", banner); put("opacity", opacity); put("radius", radius)
        put("shelfWidth", shelfWidth); put("shelfX", shelfX)
        put("shadow", shadow); put("blur", blur); put("light", light)
        put("titleX", titleX); put("titleY", titleY); put("dateX", dateX); put("dateY", dateY)
        put("stampX", stampX); put("stampY", stampY)
        put("shortcut", shortcut); put("actionX", actionX); put("actionY", actionY)
        put("date", date); put("stamp", stamp); put("covers", covers)
        put("icons", icons); put("editor", editor)
        if (local) put("assets", JSONObject(assets))
    }

    companion object {
        val presets = listOf(
            StudioTheme(),
            StudioTheme(name="你的名字。", title="你的名字。", caption="暮色落下，彗星划过湖面。",
                scene="comet", accent=0xff4852a4.toInt(), tint=0xffbec4f5.toInt(),
                radius=16, light=100, font=0, banner=24, opacity=90),
            StudioTheme(name="秒速五厘米", title="秒速五厘米", caption="列车向远方，春天在窗边。",
                scene="sakura", accent=0xff97445f.toInt(), tint=0xffecc3ca.toInt(),
                radius=26, light=97, banner=23, opacity=92, dock=3)
        )
        val shortcuts = listOf("隐藏", "继续书写", "新建笔记", "复习卡片", "全文搜索")
        fun read(json: JSONObject, local: Boolean = false, packedCover: Boolean = false): StudioTheme {
            require(json.optInt("format") == 1)
            val d = StudioTheme()
            fun n(key: String, fallback: Int, range: IntRange = 0..100) =
                json.optInt(key, fallback).coerceIn(range)
            val files = if (local) json.optJSONObject("assets") else null
            val assets = ThemeFiles.slots.mapNotNull { key ->
                files?.optString(key)?.takeIf { it.matches(Regex("[0-9a-f-]{36}")) }?.let { key to it }
            }.toMap()
            val useCover = json.optBoolean("covers", false) &&
                (json.optInt("layoutRevision") >= 3 || "cover" in assets || packedCover)
            val theme = StudioTheme(
                json.optString("name", d.name).trim().take(28).ifBlank { "我的主题" },
                json.optString("title", d.title).take(28), json.optString("caption", d.caption).take(70),
                json.optInt("accent", d.accent) or -0x1000000, json.optInt("tint", d.tint) or -0x1000000,
                n("font", d.font, 0..3), n("side", d.side, 0..2), n("dock", d.dock, 0..4),
                n("columns", 0, 0..6), n("banner", d.banner, 15..52), n("opacity", d.opacity, 72..100),
                n("shelfWidth", d.shelfWidth, 55..100), n("shelfX", 0),
                n("radius", d.radius, 0..34), n("shadow", d.shadow, 0..12),
                n("blur", 0, 0..20), n("light", d.light, 30..100),
                n("titleX", d.titleX), n("titleY", d.titleY), n("dateX", d.dateX), n("dateY", d.dateY),
                n("stampX", d.stampX), n("stampY", d.stampY),
                n("shortcut", d.shortcut, 0..4), n("actionX", d.actionX), n("actionY", d.actionY),
                json.optBoolean("date", true), json.optBoolean("stamp"), useCover,
                json.optBoolean("icons", true), json.optBoolean("editor", true), assets,
                presets.firstOrNull { it.scene == json.optString("scene") }?.scene ?: d.scene)
            if (json.has("layoutRevision")) return theme
            val oldGarden = d.copy(banner=34, shelfWidth=72, titleX=6, titleY=47, dateX=7, dateY=86,
                actionX=96, actionY=14)
            return if (theme == oldGarden) d else theme
        }
    }
}

internal object Themes {
    var current: StudioTheme? = null
        private set
    val dock get() = current?.dock ?: Prefs.getInt("toolDock", 0).coerceIn(0, 4)

    fun changeDock(value: Int) {
        val theme = current
        if (theme == null) Prefs.putInt("toolDock", value) else use(theme.copy(dock = value))
    }

    fun previous() = runCatching { StudioTheme.read(JSONObject(Prefs.getString("studio.active", "")), true) }.getOrNull()

    fun load(): StudioTheme? {
        current = previous()
        return current
    }

    fun use(theme: StudioTheme?) {
        current = theme
        if (theme != null) Prefs.putString("studio.active", theme.json(true).toString())
    }

    fun saved(): List<StudioTheme> {
        val list = runCatching { JSONArray(Prefs.getString("studio.saved", "[]")) }.getOrNull() ?: return emptyList()
        return (0 until list.length()).mapNotNull { runCatching { StudioTheme.read(list.getJSONObject(it), true) }.getOrNull() }
    }

    fun save(theme: StudioTheme, remove: Boolean = false) {
        val list = saved().filterNot { it.name == theme.name }.toMutableList()
        if (!remove) list.add(0, theme)
        Prefs.putString("studio.saved", JSONArray(list.map { it.json(true) }).toString())
    }
}

internal object ThemeFiles {
    val slots = listOf("garden", "cover", "stamp", "logo", "all", "recent", "star", "folder", "settings")
    private val directory get() = File(App.instance.filesDir, "studio").apply { mkdirs() }
    private val cache = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun prune() {
        val keep = (Themes.saved() + listOfNotNull(Themes.previous())).flatMap { it.assets.values }.toSet()
        val before = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        directory.listFiles()?.filter { it.name !in keep && it.lastModified() < before &&
            it.name.matches(Regex("[0-9a-f-]{36}")) }?.forEach { it.delete() }
    }

    fun trim() = cache.evictAll()

    private fun input(id: String?, scene: String): InputStream {
        if (id == null) return App.instance.assets.open("themes/$scene.webp")
        require(id.matches(Regex("[0-9a-f-]{36}")))
        return File(directory, id).inputStream()
    }

    private fun decode(stream: InputStream, edge: Int): Bitmap {
        val data = readBytes(stream, 16 * 1024 * 1024)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
        BitmapFactory.decodeByteArray(data, 0, data.size, options)
        require(options.outWidth in 1..16384 && options.outHeight in 1..16384)
        val size = maxOf(options.outWidth, options.outHeight)
        options.inJustDecodeBounds = false
        while (size / options.inSampleSize > edge * 1.4f) options.inSampleSize *= 2
        val source = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size, options))
        val ratio = minOf(1f, edge.toFloat() / maxOf(source.width, source.height))
        if (ratio == 1f) return source
        return Bitmap.createScaledBitmap(source, maxOf(1, (source.width * ratio).toInt()),
            maxOf(1, (source.height * ratio).toInt()), true).also { if (it !== source) source.recycle() }
    }

    fun image(theme: StudioTheme, slot: String, edge: Int, ready: (Bitmap) -> Unit) {
        val id = theme.assets[slot] ?: if (slot == "garden" || slot == "cover") theme.assets["garden"] else return
        val key = "${id ?: theme.scene}/$edge"
        cache.get(key)?.let { ready(it); return }
        App.io.execute {
            val bitmap = runCatching {
                synchronized(this) {
                    cache.get(key) ?: input(id, theme.scene).use { decode(it, edge) }.also { cache.put(key, it) }
                }
            }.getOrNull() ?: return@execute
            App.main.post { ready(bitmap) }
        }
    }

    fun store(stream: InputStream, slot: String, packed: Boolean = false): String {
        require(slot in slots)
        val bytes = if (packed) readBytes(stream, 16 * 1024 * 1024) else null
        val bitmap = decode(bytes?.inputStream() ?: stream, when (slot) { "garden" -> 3072; "cover" -> 1440; "stamp" -> 768; else -> 256 })
        val id = UUID.randomUUID().toString()
        val file = File(directory, id)
        try {
            file.outputStream().buffered().use {
                if (bytes != null) it.write(bytes) else {
                    val format = if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                    check(bitmap.compress(format, 96, it))
                }
            }
            require(file.length() in 1..16L * 1024 * 1024)
            return id
        } catch (e: Exception) {
            file.delete()
            throw e
        } finally { bitmap.recycle() }
    }

    private fun readBytes(stream: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(16384)
        while (true) {
            val count = stream.read(chunk)
            if (count < 0) break
            require(out.size() + count <= limit)
            out.write(chunk, 0, count)
        }
        return out.toByteArray()
    }

    fun export(theme: StudioTheme, output: OutputStream) {
        ZipOutputStream(output.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("theme.json"))
            zip.write(theme.json(false).toString().toByteArray())
            zip.closeEntry()
            for (slot in slots) {
                val id = theme.assets[slot]
                if (id == null && slot != "garden") continue
                zip.putNextEntry(ZipEntry("$slot.img"))
                input(id, theme.scene).use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    fun importPack(stream: InputStream): StudioTheme {
        val files = mutableMapOf<String, String>()
        var theme: JSONObject? = null
        try {
            ZipInputStream(stream.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.name == "theme.json") {
                        require(theme == null)
                        theme = JSONObject(String(readBytes(zip, 32768), Charsets.UTF_8))
                    } else {
                        val slot = slots.firstOrNull { entry.name == "$it.img" } ?: error("未知素材")
                        require(slot !in files)
                        files[slot] = store(zip, slot, packed = true)
                    }
                    zip.closeEntry()
                }
            }
            return StudioTheme.read(requireNotNull(theme), packedCover = "cover" in files).copy(assets = files)
        } catch (e: Exception) {
            files.values.forEach { File(directory, it).delete() }
            throw e
        }
    }
}
