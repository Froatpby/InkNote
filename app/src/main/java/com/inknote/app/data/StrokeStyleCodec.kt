package com.inknote.app.data

import com.inknote.app.model.PageItem
import com.inknote.app.model.Stroke
import com.inknote.app.model.StrokeKind
import com.inknote.app.model.StrokeTip
import org.json.JSONObject

internal object StrokeStyleCodec {
    private const val KEY = "inkStyle"
    private const val RAW = "inkRawMeta"

    class Style(val kind: StrokeKind, val meta: String = "")
    private val plain = StrokeKind.entries.map { Style(it) }

    private class Marker(val kind: StrokeKind, val fallback: StrokeKind) {
        val tag = """{"$KEY":"${kind.name}"}"""
        val prefix = tag.dropLast(1) + ","
    }
    private val markers = listOf(
        Marker(StrokeKind.BRUSH, StrokeKind.PEN),
        Marker(StrokeKind.CHISEL, StrokeKind.BALLPOINT),
        Marker(StrokeKind.DASHED, StrokeKind.BALLPOINT),
    )
    private val byKind = StrokeKind.entries.map { kind -> markers.find { it.kind == kind } }

    fun legacyId(kind: StrokeKind) = (byKind[kind.ordinal]?.fallback ?: kind).ordinal

    fun metadata(item: PageItem): String {
        val meta = item.meta
        if (item !is Stroke) return meta
        val marker = byKind[item.kind.ordinal] ?: return meta
        if (meta.isEmpty()) return marker.tag
        if (StrokeTip.onlyTip(meta) || canEmbed(meta)) {
            return buildString(marker.prefix.length + meta.length - 1) {
                append(marker.prefix)
                append(meta, 1, meta.length)
            }
        }
        return JSONObject().put(RAW, meta).put(KEY, item.kind.name).toString()
    }

    private fun canEmbed(meta: String): Boolean {
        if (!meta.startsWith('{') || !meta.endsWith('}')) return false
        val json = runCatching { JSONObject(meta) }.getOrNull() ?: return false
        return json.length() > 0 && !json.has(KEY) && !json.has(RAW)
    }

    fun decode(id: Int, meta: String): Style {
        val kind = StrokeKind.entries.getOrNull(id) ?: StrokeKind.PEN
        if (meta.isEmpty()) return plain[kind.ordinal]
        if (KEY !in meta) return Style(kind, meta)
        for (marker in markers) {
            if (id != marker.fallback.ordinal && id != marker.kind.ordinal) continue
            if (meta == marker.tag) return plain[marker.kind.ordinal]
            if (meta.startsWith(marker.prefix) && RAW !in meta) {
                return Style(marker.kind, "{" + meta.substring(marker.prefix.length))
            }
        }
        val json = runCatching { JSONObject(meta) }.getOrNull() ?: return Style(kind, meta)
        val name = json.optString(KEY)
        val marker = markers.find { it.kind.name == name && (id == it.fallback.ordinal || id == it.kind.ordinal) }
            ?: return Style(kind, meta)
        json.remove(KEY)
        val restored = when {
            json.length() == 0 -> ""
            json.length() == 1 && json.opt(RAW) is String -> json.getString(RAW)
            else -> json.toString()
        }
        return Style(marker.kind, restored)
    }
}
