package com.inknote.app.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.*
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.inknote.app.Prefs
import com.inknote.app.R

internal data class ThemeTints(
    val accent: Int = 0xff9d435f.toInt(),
    val surface: Int = 0xffe7afa6.toInt(),
    val strength: Int = 20
) {
    fun save() {
        Prefs.putInt("customAccent", accent)
        Prefs.putInt("customSurface", surface)
        Prefs.putInt("customStrength", strength)
    }

    companion object {
        fun saved(): ThemeTints {
            val defaults = ThemeTints()
            return ThemeTints(Prefs.getInt("customAccent", defaults.accent),
                Prefs.getInt("customSurface", defaults.surface),
                Prefs.getInt("customStrength", defaults.strength).coerceIn(5, 35))
        }
    }
}

internal data class Palette(val name: String, val label: String, val colors: Map<Int, Int>) {
    val paper: Int get() = if (this == IVORY) 0xfffbf8f0.toInt() else Color.WHITE
    operator fun get(id: Int) = colors.getValue(id)

    companion object {
        private val roles = listOf(R.color.brand, R.color.brand_dark, R.color.desk, R.color.sidebar, R.color.bar,
            R.color.bar_line, R.color.icon, R.color.icon_dim, R.color.tool_sel)
        private fun preset(name: String, label: String, hex: String) =
            Palette(name, label, roles.zip(hex.split(" ").map { Color.parseColor("#$it") }).toMap())

        val TEAL = preset("TEAL","墨青","106D66 085751 F4F7F7 F8FAFA FFFFFF E2E9E9 21363A 5E7376 E0F2EE")
        val BLUE = preset("BLUE","雾蓝","265EB0 1E4689 E4ECF7 EFF5FD F6F9FF D4DFEF 1F354F 506584 D7E7FF")
        val GRAY = preset("GRAY","石墨灰","37404C 212833 E8E9EB F3F4F5 FBFBFC D8DBDF 25282D 60666D E0E3E7")
        val IVORY = preset("IVORY","米白","785E3F 5D452C EFE9DC F7F2E8 FAF7EF E1DACC 40382D 746753 EAE0CC")
        val SAGE = preset("SAGE","松叶绿","416841 28482D E5ECDF EFF4EB F6F9F2 D3E1CC 24372A 566B55 D9EBD3")
        val LILAC = preset("LILAC","藤紫","674AB0 4C318C ECE8F7 F3F0FC FAF8FF DDD7EE 342B4B 695D83 E6DEFC")
        val entries = listOf(TEAL, BLUE, GRAY, IVORY, SAGE, LILAC)

        fun custom(tints: ThemeTints): Palette {
            val mix = androidx.core.graphics.ColorUtils::blendARGB
            val tint = mix(tints.surface or -0x1000000, 0xff80909c.toInt(), .1f)
            val desk = mix(Color.WHITE, tint, tints.strength / 100f)
            var accent = tints.accent or -0x1000000
            while (androidx.core.graphics.ColorUtils.calculateContrast(accent, desk) < 4.5)
                accent = mix(accent, Color.BLACK, .06f)
            val ink = mix(0xff202630.toInt(), accent, .23f)
            val values = listOf(accent, mix(accent, Color.BLACK, .24f), desk, mix(desk, Color.WHITE, .46f),
                mix(desk, Color.WHITE, .83f), mix(desk, ink, .12f), ink,
                mix(ink, Color.WHITE, .26f), mix(Color.WHITE, accent, .14f))
            val used = mutableSetOf<Int>()
            val colors = values.map {
                var color = it
                val step = if (Color.blue(it) < 128) 1 else -1
                while (!used.add(color)) color += step
                color
            }
            return Palette("CUSTOM", "自定义主题", roles.zip(colors).toMap())
        }

        var current = TEAL
            private set
        fun load() {
            val saved = Prefs.getString("appPalette",TEAL.name)
            if (saved != "STUDIO") Themes.use(null)
            current = when (saved) {
                "STUDIO" -> Themes.load()?.palette() ?: TEAL
                "CUSTOM" -> custom(ThemeTints.saved())
                else -> entries.firstOrNull { it.name == saved } ?: TEAL
            }
        }
        fun choose(p: Palette, scene: StudioTheme? = null) {
            Themes.use(scene)
            Prefs.putString("appPalette", p.name)
            current = p
        }
    }
}

abstract class AppearanceActivity : AppCompatActivity() {
    internal var studyHome: StudyHome? = null
    private var onSolutionFile:((android.net.Uri)->Unit)?=null
    private val selectSolutionFile=registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        val accept=onSolutionFile
        onSolutionFile=null
        if(uri!=null && !isFinishing && !isDestroyed) accept?.invoke(uri)
    }

    internal fun pickSolutionFile(accept:(android.net.Uri)->Unit) {
        onSolutionFile=accept
        try { selectSolutionFile.launch(arrayOf("application/pdf")) }
        catch(_:android.content.ActivityNotFoundException) {
            onSolutionFile=null
            notice("无法打开系统文件选择器，请先将 PDF 导入书架")
        }
    }

    private var studioFile: ((android.net.Uri) -> Unit)? = null
    private fun studioResult(uri: android.net.Uri?) {
        val accept = studioFile
        studioFile = null
        if (uri != null && !isFinishing && !isDestroyed) accept?.invoke(uri)
    }
    private val studioOpen = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(), ::studioResult)
    private val studioExport = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/zip"), ::studioResult)

    internal fun studioDocument(save: Boolean, image: Boolean = false, result: (android.net.Uri) -> Unit) {
        studioFile = result
        try {
            if (save) studioExport.launch("CasualNotes-theme.zip")
            else studioOpen.launch(arrayOf(if (image) "image/*" else "*/*"))
        } catch (_: android.content.ActivityNotFoundException) {
            studioFile = null
            notice("未找到系统文件选择器")
        }
    }

    private var visibleScene = Themes.current
    private var displayed = Palette.current
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        displayed = Palette.current
        systemBars()
    }
    @Suppress("DEPRECATION")
    protected open fun systemBars() {
        window.statusBarColor = Palette.current[R.color.bar]
        window.navigationBarColor = Palette.current[R.color.bar]
        window.setBackgroundDrawable(ColorDrawable(Palette.current[R.color.desk]))
    }
    override fun onResume() {
        super.onResume()
        updateAppearance()
        studyHome?.takeIf { it.isShowing }?.resumeShelf()
    }
    protected open fun refreshColors() {}
    internal fun updateAppearance() {
        val next = Palette.current
        if (displayed == next && visibleScene == Themes.current) return
        visibleScene = Themes.current
        val replacements = displayed.colors.map { (key,v) -> v to next[key] }.toMap()
        displayed = next
        systemBars()
        fun background(d:Drawable?) {
            when (d) {
                is ColorDrawable -> replacements[d.color]?.let { d.color=it }
                is GradientDrawable -> d.color?.let { c -> replacements[c.defaultColor]?.let { d.setColor(it) } }
                is RippleDrawable -> {
                    d.setColor(ColorStateList.valueOf((next[R.color.brand] and 0x00ffffff) or 0x22000000))
                    if (d.numberOfLayers>0) background(d.getDrawable(0))
                }
            }
        }
        fun paint(v: View) {
            if (v is com.inknote.app.ink.InkCanvasView) {
                v.displayWhite = next.paper
                v.setFrameColor(next[R.color.brand])
            }
            background(v.background)
            if (v is TextView) {
                v.compoundDrawableTintList?.let { tint ->
                    replacements[tint.defaultColor]?.let { v.compoundDrawableTintList = ColorStateList.valueOf(it) }
                }
                replacements[v.currentTextColor]?.let { color ->
                    v.setTextColor(color)
                    v.compoundDrawables.filterNotNull().forEach { it.mutate().setTint(color) }
                }
                replacements[v.currentHintTextColor]?.let { v.setHintTextColor(it) }
            }
            if (v is ImageView) v.imageTintList?.let { tint ->
                replacements[tint.defaultColor]?.let { v.imageTintList=ColorStateList.valueOf(it) }
            }
            if (v is ViewGroup && v !is androidx.recyclerview.widget.RecyclerView)
                for (i in 0 until v.childCount) paint(v.getChildAt(i))
            v.invalidate()
        }
        paint(findViewById(android.R.id.content))
        refreshColors()
    }
    private var preferences: SettingsDialog? = null
    internal fun showPreferences(page:SettingsPage=SettingsPage.LOOK, ink:IntArray?=null, changed:(PreferenceChange)->Unit={}) {
        if (isFinishing || isDestroyed || preferences?.isShowing==true) return
        preferences = SettingsDialog(this,page,ink,changed).also { panel ->
            panel.setOnDismissListener { if(preferences===panel) preferences=null }
            panel.show()
        }
    }

    override fun onDestroy() {
        studyHome?.dismiss()
        preferences?.dismiss()
        preferences=null
        super.onDestroy()
    }
}
