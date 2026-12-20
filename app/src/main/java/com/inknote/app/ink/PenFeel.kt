package com.inknote.app.ink

import com.inknote.app.Prefs
import com.inknote.app.model.StrokeKind
import com.inknote.app.model.StrokeTip
import org.json.JSONObject
import kotlin.math.pow
import kotlin.math.roundToInt

/** An immutable input profile. A down event captures it for the whole stroke. */
internal data class PenFeel(
    val kind: StrokeKind,
    val pressure: Boolean = true,
    val sensitivity: Int = 50,
    val light: Int = naturalLight(kind),
    val heavy: Int = 100,
    val tip: StrokeTip = StrokeTip.AUTO,
    val penSmooth: Int = 0,
    val touchSmooth: Int = 50,
    val speed: Int = 0,
) {
    private val exponent = 2.5f.pow((50 - sensitivity) / 50f)
    private val low = if (light == naturalLight(kind)) MIN_FORCE else forceForWidth(light)
    private val high = if (heavy == 100) 1f else forceForWidth(heavy)
    private val original = sensitivity == 50 && low == MIN_FORCE && high == 1f

    private fun forceForWidth(percent: Int) = StrokeBuilder.pressureForWidth(kind, percent / 100f)

    fun penForce(raw: Float): Float {
        if (!kind.pressureSensitive) return raw
        if (!pressure) return TOUCH_FORCE
        if (original) return raw
        val t = ((raw - MIN_FORCE) / (1f - MIN_FORCE)).coerceIn(0f, 1f)
        return low + (high - low) * t.pow(exponent)
    }

    // Use screen dp per ms. Finger contact area and document zoom are unrelated
    // to writing force. Ease short sampling intervals to avoid alternating widths.
    fun touchForce(previous: Float, dp: Float, ms: Long): Float {
        if (ms <= 0L) return previous
        val velocity = dp / ms
        val target = TOUCH_FORCE + speed * .0045f * (.45f - velocity) / (.45f + velocity)
        return previous + (target - previous) * (ms / (ms + 18f))
    }

    fun smoothing(finger: Boolean) = (if (finger) touchSmooth else penSmooth) * .01f

    private fun encode() = JSONObject().apply {
        put("pressure", pressure)
        put("sensitivity", sensitivity)
        put("light", light)
        put("heavy", heavy)
        put("start", tip.start)
        put("end", tip.end)
        put("penSmooth", penSmooth)
        put("touchSmooth", touchSmooth)
        put("speed", speed)
    }.toString()

    companion object {
        const val TOUCH_FORCE = .55f
        const val MIN_FORCE = .05f
        fun naturalLight(kind: StrokeKind) = (StrokeBuilder.radius(kind, 2f, MIN_FORCE) * 100).roundToInt()
        fun minimum(kind: StrokeKind) = (StrokeBuilder.radius(kind, 2f, 0f) * 100).roundToInt()

        private val keys = StrokeKind.entries.map { "penFeel.${it.name}" }
        private val cache = arrayOfNulls<Pair<String, PenFeel>>(keys.size)

        // The editor, second pane, practice sheets and scratch pad share the
        // same preferences. Only decode when the saved value changes.
        fun load(kind: StrokeKind): PenFeel {
            val raw = Prefs.getString(keys[kind.ordinal], "")
            cache[kind.ordinal]?.let { if (it.first == raw) return it.second }
            val profile = decode(kind, raw)
            cache[kind.ordinal] = raw to profile
            return profile
        }

        private fun decode(kind: StrokeKind, raw: String): PenFeel {
            if (raw.isEmpty()) return PenFeel(kind)
            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return PenFeel(kind)
            fun level(key: String, fallback: Int) = json.optInt(key, fallback).coerceIn(0, 100)
            val basic = PenFeel(kind, penSmooth = level("penSmooth", 0), touchSmooth = level("touchSmooth", 50))
            if (!kind.pressureSensitive) return basic
            val light = level("light", naturalLight(kind)).coerceIn(minimum(kind), 99)
            return basic.copy(
                pressure = json.optBoolean("pressure", true),
                sensitivity = level("sensitivity", 50),
                light = light, heavy = level("heavy", 100).coerceAtLeast(light + 1),
                tip = StrokeTip(json.optInt("start", -1).coerceIn(-1, 100), json.optInt("end", -1).coerceIn(-1, 100)),
                speed = level("speed", 0),
            )
        }

        fun save(profiles: Iterable<PenFeel>) = Prefs.editTools {
            for (p in profiles) {
                val key = keys[p.kind.ordinal]
                if (p == PenFeel(p.kind)) remove(key) else putString(key, p.encode())
            }
        }
    }
}
