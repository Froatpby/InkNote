package com.inknote.app.ink

import kotlin.math.abs
import kotlin.math.min

internal enum class WritingFollow(val label: String, private val maxDpPerSecond: Float) {
    OFF("关闭", 0f),
    SLOW("很慢", 24f),
    GENTLE("舒缓", 40f),
    MODERATE("适中", 56f);

    fun shift(
        dx: Float, x: Float, elapsedMs: Long, strokeTravel: Float,
        viewWidth: Int, density: Float, pageLeft: Float, pageRight: Float,
    ): Float {
        if (this == OFF || elapsedMs <= 0 || viewWidth <= 0 || x !in 0f..viewWidth.toFloat()) return 0f
        if (dx == 0f) return 0f
        val right = dx > 0f
        val edge = min(88f * density, viewWidth * 0.16f)
        val distance = if (right) viewWidth - x else x
        if (distance >= edge) return 0f
        val room = if (right) pageRight - viewWidth else -pageLeft
        if (room <= 0f) return 0f

        val depth = 1f - distance / edge
        val ease = depth * depth * (3f - 2f * depth)
        val start = ((strokeTravel / density - 2f) / 10f).coerceIn(0f, 1f)
        val budget = maxDpPerSecond * density * min(elapsedMs, 32L) / 1000f
        val amount = min(room, min(budget, abs(dx) * 0.25f) * ease * start)
        return if (right) -amount else amount
    }
}
