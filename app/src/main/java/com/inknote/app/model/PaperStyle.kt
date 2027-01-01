package com.inknote.app.model

import org.json.JSONObject

data class PaperStyle(val spacing: Int = 100, val lineColor: Int? = null, val intensity: Int = 100) {
    val scale get() = spacing.coerceIn(60, 180) / 100f

    fun tint(original: Int): Int {
        val color = lineColor ?: original
        val alpha = (original ushr 24) * intensity.coerceIn(10, 100) / 100
        return (alpha shl 24) or (color and 0xffffff)
    }

    fun encode() = JSONObject().apply {
        put("spacing", spacing)
        put("color", lineColor)
        put("intensity", intensity)
    }

    companion object {
        val DEFAULT = PaperStyle()
        fun decode(value: JSONObject?): PaperStyle {
            value ?: return DEFAULT
            return PaperStyle(value.optInt("spacing", 100).coerceIn(60, 180),
                if (value.isNull("color")) null else value.optInt("color") or -0x1000000,
                value.optInt("intensity", 100).coerceIn(10, 100))
        }
    }
}

data class PaperChoice(val template: Template, val background: Int, val style: PaperStyle = PaperStyle.DEFAULT) {
    constructor(page: Page) : this(page.template, page.bgColor, page.paperStyle)

    fun applyTo(page: Page) {
        page.template = template
        page.bgColor = background
        page.paperStyle = style
        page.touch()
    }
}
