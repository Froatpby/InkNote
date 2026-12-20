package com.inknote.app

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.inknote.app.data.Repo
import com.inknote.app.ink.WritingFollow
import org.json.JSONObject
import java.util.concurrent.Executors

data class SplitMemory(
    val kind: String,
    val rightId: String,
    val vertical: Boolean,
    val ratio: Float,
    val reversed: Boolean = false,
)

// Dynamic pane limits are measured by the editor. Only guard corrupt persisted ratios here.
internal fun Float.validSplitRatio() = if (isFinite()) coerceIn(.01f, .99f) else .5f

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO)
        com.inknote.app.ui.Palette.load()
        com.inknote.app.data.Exchange.recover(filesDir)
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(this)
        Repo.init(this)
    }

    companion object {
        lateinit var instance: App
            private set
        val io = Executors.newFixedThreadPool(3)
        // Keep confirmations ahead of queued thumbnail work and bound the
        // number of simultaneous high-resolution bitmap allocations.
        internal val excerpts = Executors.newSingleThreadExecutor()
        val saveExec = Executors.newSingleThreadExecutor()
        val main = Handler(Looper.getMainLooper())

        fun bg(work: () -> Unit) { io.execute { try { work() } catch (e: Throwable) { e.printStackTrace() } } }
        fun saveBg(work: () -> Unit) { saveExec.execute { try { work() } catch (e: Throwable) { e.printStackTrace() } } }
        fun ui(work: () -> Unit) { main.post(work) }
    }
}

object Prefs {
    private fun splitPages() = App.instance.getSharedPreferences("splitPages", Context.MODE_PRIVATE)

    fun readSplitPage(owner: String, document: String) = splitPages().getInt("$owner:$document", 0)

    fun writeSplitPage(owner: String, document: String, page: Int) {
        if (readSplitPage(owner, document) != page) splitPages().edit().putInt("$owner:$document", page).apply()
    }

    fun forgetSplitPages(id: String) {
        val pages = splitPages()
        val editor = pages.edit()
        pages.all.keys.filter { it.startsWith("$id:") || it.endsWith(":$id") }.forEach { editor.remove(it) }
        editor.apply()
    }

    private fun sp() = App.instance.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    internal var writingFollow: WritingFollow
        get() {
            val name = sp().getString("writingFollow", null)
            return WritingFollow.entries.firstOrNull { it.name == name } ?: WritingFollow.GENTLE
        }
        set(value) = sp().edit().putString("writingFollow", value.name).apply()

    var rackHidden: Boolean
        get() = sp().getBoolean("rackHidden",false)
        set(v) = sp().edit().putBoolean("rackHidden",v).apply()

    var stylusOnly: Boolean
        get() = sp().getBoolean("stylusOnly", true)
        set(v) = sp().edit().putBoolean("stylusOnly", v).apply()

    // Opt in separately from 1.6's automatic repair. A real UP ends the
    // stroke by default, even after upgrading with the old setting enabled.
    var joinSeparateTouches: Boolean
        get() = sp().getBoolean("joinSeparateTouches", false)
        set(v) = sp().edit().putBoolean("joinSeparateTouches", v).apply()

    var fingerTapUndo: Boolean
        get() = sp().getBoolean("fingerTapUndo", true)
        set(v) = sp().edit().putBoolean("fingerTapUndo", v).apply()

    var holdToShape: Boolean
        get() = sp().getBoolean("holdToShape", true)
        set(v) = sp().edit().putBoolean("holdToShape", v).apply()

    var scribbleErase: Boolean
        get() = sp().getBoolean("scribbleErase", true)
        set(v) = sp().edit().putBoolean("scribbleErase", v).apply()

    var splitIndependentTools: Boolean
        get() = sp().getBoolean("splitIndependentTools", true)
        set(v) = sp().edit().putBoolean("splitIndependentTools", v).apply()

    var rememberSplitState: Boolean
        get() = sp().getBoolean("rememberSplitState", true)
        set(v) = sp().edit().putBoolean("rememberSplitState", v).apply()

    @Synchronized
    fun getSplitMemory(leftId: String): SplitMemory? {
        if (leftId.isEmpty()) return null
        return try {
            val root = JSONObject(sp().getString("splitMemoryMap", "{}") ?: "{}")
            val obj = root.optJSONObject(leftId) ?: return null
            val kind = obj.optString("kind", "")
            if (kind.isEmpty()) return null
            SplitMemory(
                kind = kind,
                rightId = obj.optString("rightId", ""),
                vertical = obj.optBoolean("vertical", false),
                ratio = obj.optDouble("ratio", 0.5).toFloat().validSplitRatio(),
                reversed = obj.optBoolean("reversed", false),
            )
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun saveSplitMemory(leftId: String, mem: SplitMemory) {
        if (leftId.isEmpty()) return
        try {
            val root = JSONObject(sp().getString("splitMemoryMap", "{}") ?: "{}")
            val entry = JSONObject().apply {
                put("kind", mem.kind)
                put("rightId", mem.rightId)
                put("vertical", mem.vertical)
                put("ratio", mem.ratio.validSplitRatio().toDouble())
                put("reversed", mem.reversed)
                put("ts", System.currentTimeMillis())
            }
            root.put(leftId, entry)
            // Keep most recent 50 document split pairings
            if (root.length() > 50) {
                val keys = ArrayList<Pair<String, Long>>()
                val it = root.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    keys.add(k to (root.optJSONObject(k)?.optLong("ts", 0L) ?: 0L))
                }
                keys.sortBy { it.second }
                for (i in 0 until (keys.size - 50)) root.remove(keys[i].first)
            }
            sp().edit().putString("splitMemoryMap", root.toString()).apply()
        } catch (_: Exception) {}
    }

    @Synchronized
    fun clearSplitMemory(leftId: String) {
        if (leftId.isEmpty()) return
        try {
            val root = JSONObject(sp().getString("splitMemoryMap", "{}") ?: "{}")
            if (root.has(leftId)) {
                root.remove(leftId)
                sp().edit().putString("splitMemoryMap", root.toString()).apply()
            }
        } catch (_: Exception) {}
    }

    @Synchronized
    fun clearSplitMemoryByRightId(rightId: String) {
        if (rightId.isEmpty()) return
        try {
            val root = JSONObject(sp().getString("splitMemoryMap", "{}") ?: "{}")
            val toRemove = ArrayList<String>()
            val it = root.keys()
            while (it.hasNext()) {
                val k = it.next()
                if (root.optJSONObject(k)?.optString("rightId", "") == rightId) toRemove.add(k)
            }
            if (toRemove.isNotEmpty()) {
                toRemove.forEach { root.remove(it) }
                sp().edit().putString("splitMemoryMap", root.toString()).apply()
            }
        } catch (_: Exception) {}
    }

    var defaultTemplate: Int
        get() = sp().getInt("defaultTemplate", 1)
        set(v) = sp().edit().putInt("defaultTemplate", v).apply()

    var mdFontScale: Float
        get() = sp().getFloat("mdFontScale", 1f)
        set(v) = sp().edit().putFloat("mdFontScale", v).apply()

    internal fun editTools(edit: android.content.SharedPreferences.Editor.() -> Unit) {
        sp().edit().apply(edit).apply()
    }

    fun getInt(key: String, def: Int) = sp().getInt(key, def)
    fun putInt(key: String, v: Int) = sp().edit().putInt(key, v).apply()
    fun getFloat(key: String, def: Float) = sp().getFloat(key, def)
    fun putFloat(key: String, v: Float) = sp().edit().putFloat(key, v).apply()
    fun getString(key: String, def: String) = sp().getString(key, def) ?: def
    fun putString(key: String, v: String) = sp().edit().putString(key, v).apply()
}
