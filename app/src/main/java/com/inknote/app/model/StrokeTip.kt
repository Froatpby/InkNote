package com.inknote.app.model

import org.json.JSONObject

/** -1 keeps the original pressure-dependent cap, zero keeps the full radius. */
data class StrokeTip(val start: Int = -1, val end: Int = -1) {
    val tapered get() = start > 0 || end > 0
    val metadata: String = if (start == -1 && end == -1) "" else
        PREFIX + ((start + 1) * LEVELS + end + 1) + "}"

    companion object {
        private const val PREFIX = "{\"inkTip\":"
        // Each end stores automatic and 0..100. A single number also fits
        // alongside question/answer fields in the existing metadata object.
        private const val LEVELS = 102
        val AUTO = StrokeTip()

        // The study index can skip the samples of a stroke carrying only its tip.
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
