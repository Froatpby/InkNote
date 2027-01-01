package com.inknote.app.model

import org.json.JSONObject

data class StrokeTip(val start: Int = -1, val end: Int = -1) {
    val tapered get() = start > 0 || end > 0
    val metadata: String = if (start == -1 && end == -1) "" else
        PREFIX + ((start + 1) * LEVELS + end + 1) + "}"

    companion object {
        private const val PREFIX = "{\"inkTip\":"
        private const val LEVELS = 102
        val AUTO = StrokeTip()

        fun onlyTip(meta: String) = meta.startsWith(PREFIX) && meta.endsWith('}') &&
            meta.length in (PREFIX.length + 2)..(PREFIX.length + 6) &&
            (PREFIX.length until meta.lastIndex).all { meta[it] in '0'..'9' }

        fun read(meta: String): StrokeTip {
            if (!meta.contains("inkTip")) return AUTO
            val code = if (onlyTip(meta)) meta.substring(PREFIX.length, meta.lastIndex).toIntOrNull()
                else runCatching { JSONObject(meta).optInt("inkTip") }.getOrNull()
            if (code == null || code !in 1 until LEVELS * LEVELS) return AUTO
            return StrokeTip(code / LEVELS - 1, code % LEVELS - 1)
        }
    }
}
