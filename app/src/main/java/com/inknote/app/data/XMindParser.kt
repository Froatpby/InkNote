package com.inknote.app.data

import android.util.Xml
import com.inknote.app.model.newId
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class XMindNode(
    val id: String,
    var title: String,
    val children: ArrayList<XMindNode> = ArrayList(),
    val labels: ArrayList<String> = ArrayList(),
    var note: String = "",
    var folded: Boolean = false,
    var extraJson: String? = null,
    val childGroup: String = "attached",
) {
    fun descendantCount(): Int {
        var c = 0
        for (ch in children) c += 1 + ch.descendantCount()
        return c
    }

    fun deepCopy(newIds: Boolean = false): XMindNode {
        val copy = XMindNode(
            id = if (newIds) newId() else id,
            title = title,
            children = ArrayList(children.size),
            labels = ArrayList(labels),
            note = note,
            folded = folded,
            extraJson = extraJson,
            childGroup = childGroup,
        )
        for (ch in children) copy.children.add(ch.deepCopy(newIds))
        return copy
    }

    fun findParentOf(target: XMindNode): XMindNode? {
        for (ch in children) {
            if (ch === target) return this
            val found = ch.findParentOf(target)
            if (found != null) return found
        }
        return null
    }

    fun contains(target: XMindNode): Boolean {
        if (this === target) return true
        for (ch in children) if (ch.contains(target)) return true
        return false
    }

    fun findById(targetId: String): XMindNode? {
        if (id == targetId) return this
        for (ch in children) {
            val found = ch.findById(targetId)
            if (found != null) return found
        }
        return null
    }
}

class XMindSheet(
    val id: String,
    var title: String,
    val root: XMindNode,
    var extraJson: String? = null,
) {
    fun deepCopy(newIds: Boolean = false): XMindSheet = XMindSheet(
        id = if (newIds) newId() else id,
        title = title,
        root = root.deepCopy(newIds),
        extraJson = extraJson,
    )
}

/**
 * Pure-Kotlin parser and serializer for modern XMind (ZEN / 2020-2026 `content.json`)
 * and legacy XMind 8 (`content.xml`) `.xmind` ZIP archives.
 */
object XMindParser {

    private val MANAGED_SHEET_KEYS = setOf("id", "class", "title", "rootTopic")
    private val MANAGED_NODE_KEYS = setOf("id", "class", "title", "labels", "branch", "children")
    private val editableChildGroups = listOf("attached", "detached", "callout")
    private val SKIP_ZIP_ENTRIES = setOf(
        "content.json",
        "content.xml",
        "manifest.json",
        "metadata.json",
        "META-INF/manifest.xml",
    )

    fun createBlank(title: String): ArrayList<XMindSheet> {
        val rootTitle = title.trim().ifBlank { "中心主题" }
        val root = XMindNode(
            id = newId(),
            title = rootTitle,
            children = arrayListOf(
                XMindNode(newId(), "分支主题 1"),
                XMindNode(newId(), "分支主题 2"),
                XMindNode(newId(), "分支主题 3"),
            ),
            extraJson = JSONObject().put("structureClass", "org.xmind.ui.map.unbalanced").toString(),
        )
        return arrayListOf(XMindSheet(newId(), "画布 1", root))
    }

    fun parse(file: File): ArrayList<XMindSheet> = file.inputStream().use { parse(it) }

    data class ParsedMap(val sheets: ArrayList<XMindSheet>, val activeIndex: Int)

    fun parse(input: InputStream): ArrayList<XMindSheet> = readMap(input).sheets

    fun readMap(input: InputStream): ParsedMap {
        var contentJson: ByteArray? = null
        var contentXml: ByteArray? = null
        var activeId: String? = null
        ZipInputStream(input.buffered()).use { zis ->
            while (true) {
                val ze = zis.nextEntry ?: break
                if (!ze.isDirectory) {
                    val name = ze.name.replace('\\', '/').trimStart('/')
                    if (name == "content.json") contentJson = zis.readBytes()
                    else if (name == "content.xml") contentXml = zis.readBytes()
                    else if (name == "metadata.json") {
                        val metadata = zis.readBytes().toString(Charsets.UTF_8)
                        activeId = try { JSONObject(metadata).optString("activeSheetId") } catch (_: org.json.JSONException) { null }
                    }
                }
                zis.closeEntry()
            }
        }
        val sheets = contentJson?.let { parseZenJson(String(it, Charsets.UTF_8)) } ?: contentXml?.let { parseLegacyXml(it) }
            ?: throw IllegalArgumentException("未在 .xmind 文件中找到思维导图内容（缺少 content.json / content.xml）")
        return ParsedMap(sheets, sheets.indexOfFirst { it.id == activeId }.coerceAtLeast(0))
    }

    /**
     * Serializes [sheets] into a standard XMind ZEN / 2020+ `.xmind` ZIP archive.
     * Preserves non-content resources (such as attachments/images) from [originalZipBytes] when provided.
     */
    fun serialize(
        sheets: List<XMindSheet>,
        originalZipBytes: ByteArray? = null,
        activeSheetId: String? = null,
    ): ByteArray {
        val effectiveSheets = if (sheets.isEmpty()) createBlank("中心主题") else sheets
        val contentArr = JSONArray()
        for (s in effectiveSheets) contentArr.put(serializeSheet(s))
        val contentBytes = contentArr.toString().toByteArray(Charsets.UTF_8)

        val baos = ByteArrayOutputStream()
        val manifestEntries = JSONObject()
        val written = HashSet<String>()
        var origMetadataBytes: ByteArray? = null

        ZipOutputStream(baos).use { zos ->
            // 1. Preserve original non-content resources (images, attachments, thumbnails, etc.)
            if (originalZipBytes != null && originalZipBytes.size >= 4 &&
                originalZipBytes[0] == 'P'.code.toByte() && originalZipBytes[1] == 'K'.code.toByte()
            ) {
                try {
                    ZipInputStream(ByteArrayInputStream(originalZipBytes)).use { zis ->
                        while (true) {
                            val ze = zis.nextEntry ?: break
                            val name = ze.name.replace('\\', '/').trimStart('/')
                            val isThumb = name.startsWith("Thumbnails/", ignoreCase = true)
                            if (!ze.isDirectory && name.isNotEmpty() && !name.contains("..") && !isThumb) {
                                if (name == "metadata.json") {
                                    origMetadataBytes = zis.readBytes()
                                } else if (name !in SKIP_ZIP_ENTRIES && written.add(name)) {
                                    zos.putNextEntry(ZipEntry(name))
                                    zis.copyTo(zos)
                                    zos.closeEntry()
                                    manifestEntries.put(name, JSONObject())
                                }
                            }
                            zis.closeEntry()
                        }
                    }
                } catch (_: Exception) {
                    // Ignore malformed extra entries; core content.json will still be written cleanly.
                }
            }

            // 2. Write content.json
            zos.putNextEntry(ZipEntry("content.json"))
            zos.write(contentBytes)
            zos.closeEntry()
            manifestEntries.put("content.json", JSONObject())

            // 3. Write metadata.json
            val metaObj = try {
                origMetadataBytes?.let { JSONObject(String(it, Charsets.UTF_8)) } ?: JSONObject()
            } catch (_: Exception) {
                JSONObject()
            }
            if (!metaObj.has("creator")) {
                metaObj.put("creator", JSONObject().put("name", "InkNote").put("version", "1.0"))
            }
            val activeId = activeSheetId?.takeIf { id -> effectiveSheets.any { it.id == id } }
                ?: effectiveSheets.first().id
            metaObj.put("activeSheetId", activeId)
            val metaBytes = metaObj.toString().toByteArray(Charsets.UTF_8)
            zos.putNextEntry(ZipEntry("metadata.json"))
            zos.write(metaBytes)
            zos.closeEntry()
            manifestEntries.put("metadata.json", JSONObject())

            // 4. Write manifest.json
            val manifestObj = JSONObject().put("file-entries", manifestEntries)
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(manifestObj.toString().toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return baos.toByteArray()
    }

    private fun serializeSheet(sheet: XMindSheet): JSONObject {
        val obj = parseExtraObj(sheet.extraJson)
        obj.put("id", sheet.id.ifBlank { newId() })
        obj.put("class", "sheet")
        obj.put("title", sheet.title.ifBlank { "画布" })
        obj.put("rootTopic", serializeNode(sheet.root))
        return obj
    }

    private fun serializeNode(node: XMindNode): JSONObject {
        val obj = parseExtraObj(node.extraJson)
        obj.put("id", node.id.ifBlank { newId() })
        obj.put("class", "topic")
        obj.put("title", node.title)

        val cleanLabels = node.labels.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanLabels.isNotEmpty()) {
            val la = JSONArray()
            for (l in cleanLabels) la.put(l)
            obj.put("labels", la)
        } else {
            obj.remove("labels")
        }

        if (node.note != noteText(obj.optJSONObject("notes"))) {
            if (node.note.isEmpty()) obj.remove("notes")
            else obj.put("notes", JSONObject().put("plain", JSONObject().put("content", node.note)))
        }

        if (node.folded) {
            obj.put("branch", "folded")
        } else {
            obj.remove("branch")
        }

        val groups = obj.optJSONObject("children") ?: JSONObject()
        for (child in node.children) {
            val group = groups.optJSONArray(child.childGroup) ?: JSONArray().also { groups.put(child.childGroup, it) }
            group.put(serializeNode(child))
        }
        if (groups.length() > 0) obj.put("children", groups) else obj.remove("children")
        return obj
    }

    private fun parseExtraObj(raw: String?): JSONObject {
        if (raw.isNullOrBlank()) return JSONObject()
        return try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
    }

    private fun extractExtra(obj: JSONObject, managedKeys: Set<String>): JSONObject {
        val extra = JSONObject()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k !in managedKeys) extra.put(k, obj.get(k))
        }
        return extra
    }

    // ---------------------------------------------------------------- XMind ZEN / 2020+ JSON

    private fun parseZenJson(jsonStr: String): ArrayList<XMindSheet> {
        val trimmed = jsonStr.trim()
        val arr = if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONArray().put(JSONObject(trimmed))
        val sheets = ArrayList<XMindSheet>()
        val seenIds = HashSet<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val rawSid = s.optString("id", "").ifBlank { newId() }
            val sid = if (seenIds.add(rawSid)) rawSid else newId().also { seenIds.add(it) }
            val stitle = s.optString("title", "画布 ${i + 1}").ifBlank { "画布 ${i + 1}" }
            val rootObj = s.optJSONObject("rootTopic") ?: continue
            val extra = extractExtra(s, MANAGED_SHEET_KEYS).takeIf { it.length() > 0 }?.toString()
            sheets.add(XMindSheet(sid, stitle, parseZenNode(rootObj, seenIds), extra))
        }
        if (sheets.isEmpty()) throw IllegalArgumentException("思维导图画布为空")
        return sheets
    }

    private fun noteText(notes: JSONObject?): String = notes?.let {
        it.optJSONObject("plain")?.optString("content")?.trim()?.ifEmpty { null }
            ?: it.optJSONObject("realHTML")?.optString("content")?.replace(Regex("<[^>]+>"), "")?.trim()
    }.orEmpty()

    private fun parseZenNode(o: JSONObject, seenIds: HashSet<String>, childGroup: String = "attached"): XMindNode {
        val rawId = o.optString("id", "").ifBlank { newId() }
        val id = if (seenIds.add(rawId)) rawId else newId().also { seenIds.add(it) }
        val title = o.optString("title", "").ifBlank { "（无标题主题）" }
        val labels = ArrayList<String>()
        o.optJSONArray("labels")?.let { la ->
            for (i in 0 until la.length()) {
                val t = la.optString(i).trim()
                if (t.isNotEmpty()) labels.add(t)
            }
        }
        val note = noteText(o.optJSONObject("notes"))
        val extra = extractExtra(o, MANAGED_NODE_KEYS)
        val kids = ArrayList<XMindNode>()
        o.optJSONObject("children")?.let { groups ->
            for (group in editableChildGroups) {
                val topics = groups.optJSONArray(group) ?: continue
                for (index in 0 until topics.length()) topics.optJSONObject(index)?.let { kids.add(parseZenNode(it, seenIds, group)) }
            }
            val otherGroups = JSONObject()
            for (key in groups.keys()) if (key !in editableChildGroups) otherGroups.put(key, groups.get(key))
            if (otherGroups.length() > 0) extra.put("children", otherGroups)
        }
        val folded = o.optString("branch", "") == "folded"
        return XMindNode(id, title, kids, labels, note, folded, extra.takeIf { it.length() > 0 }?.toString(), childGroup)
    }

    // ---------------------------------------------------------------- XMind 8 Legacy XML

    private fun parseLegacyXml(bytes: ByteArray): ArrayList<XMindSheet> {
        val xp = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(ByteArrayInputStream(bytes), "UTF-8")
        }
        val sheets = ArrayList<XMindSheet>()
        val seenIds = HashSet<String>()
        var idx = 0
        while (xp.eventType != XmlPullParser.END_DOCUMENT) {
            if (xp.eventType == XmlPullParser.START_TAG && xp.name == "sheet") {
                val rawSid = xp.getAttributeValue(null, "id")?.ifBlank { null } ?: newId()
                val sid = if (seenIds.add(rawSid)) rawSid else newId().also { seenIds.add(it) }
                val depth = xp.depth
                var title = "画布 ${idx + 1}"
                var root: XMindNode? = null
                xp.next()
                while (!(xp.eventType == XmlPullParser.END_TAG && xp.name == "sheet" && xp.depth == depth) &&
                    xp.eventType != XmlPullParser.END_DOCUMENT
                ) {
                    if (xp.eventType == XmlPullParser.START_TAG) {
                        when (xp.name) {
                            "title" -> if (xp.depth == depth + 1) title = xp.nextText().ifBlank { title }
                            "topic" -> if (root == null) root = parseXmlTopic(xp, seenIds)
                        }
                    }
                    xp.next()
                }
                if (root != null) {
                    sheets.add(XMindSheet(sid, title, root))
                    idx++
                }
            }
            xp.next()
        }
        if (sheets.isEmpty()) throw IllegalArgumentException("未在 XMind XML 中找到画布")
        return sheets
    }

    private fun parseXmlTopic(xp: XmlPullParser, seenIds: HashSet<String>): XMindNode {
        val depth = xp.depth
        val rawId = xp.getAttributeValue(null, "id")?.ifBlank { null } ?: newId()
        val id = if (seenIds.add(rawId)) rawId else newId().also { seenIds.add(it) }
        val folded = xp.getAttributeValue(null, "branch") == "folded"
        var title = ""
        val kids = ArrayList<XMindNode>()
        val labels = ArrayList<String>()
        var note = ""
        var inNotes = false

        xp.next()
        while (!(xp.eventType == XmlPullParser.END_TAG && xp.name == "topic" && xp.depth == depth) &&
            xp.eventType != XmlPullParser.END_DOCUMENT
        ) {
            when (xp.eventType) {
                XmlPullParser.START_TAG -> when (xp.name) {
                    "title" -> if (xp.depth == depth + 1) title = xp.nextText()
                    "label" -> labels.add(xp.nextText().trim())
                    "notes" -> inNotes = true
                    "plain" -> if (inNotes) note = xp.nextText().trim()
                    "topic" -> kids.add(parseXmlTopic(xp, seenIds))
                }
                XmlPullParser.END_TAG -> if (xp.name == "notes") inNotes = false
            }
            xp.next()
        }
        return XMindNode(id, title.ifBlank { "（无标题主题）" }, kids, ArrayList(labels.filter { it.isNotEmpty() }), note, folded)
    }
}
