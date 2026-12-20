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

/** These roles only colour app chrome. Document and pen colours are stored separately. */
internal enum class Palette(val label: String, hex: String) {
    TEAL("墨青","106D66 085751 F4F7F7 F8FAFA FFFFFF E2E9E9 21363A 5E7376 E0F2EE"),
    BLUE("雾蓝","265EB0 1E4689 E4ECF7 EFF5FD F6F9FF D4DFEF 1F354F 506584 D7E7FF"),
    GRAY("石墨灰","37404C 212833 E8E9EB F3F4F5 FBFBFC D8DBDF 25282D 60666D E0E3E7"),
    IVORY("米白","785E3F 5D452C EFE9DC F7F2E8 FAF7EF E1DACC 40382D 746753 EAE0CC"),
    SAGE("松叶绿","416841 28482D E5ECDF EFF4EB F6F9F2 D3E1CC 24372A 566B55 D9EBD3"),
    LILAC("藤紫","674AB0 4C318C ECE8F7 F3F0FC FAF8FF DDD7EE 342B4B 695D83 E6DEFC");

    val colors = listOf(R.color.brand, R.color.brand_dark, R.color.desk, R.color.sidebar, R.color.bar,
        R.color.bar_line, R.color.icon, R.color.icon_dim, R.color.tool_sel)
        .zip(hex.split(" ").map { Color.parseColor("#$it") }).toMap()
    val paper: Int get() = if (this == IVORY) 0xfffbf8f0.toInt() else Color.WHITE
    operator fun get(id:Int) = colors.getValue(id)
    companion object {
        var current = TEAL
            private set
        fun load() {
            val saved = Prefs.getString("appPalette",TEAL.name)
            current = entries.firstOrNull { it.name == saved } ?: TEAL
        }
        fun choose(p: Palette) {
            Prefs.putString("appPalette", p.name)
            current = p
        }
    }
}

/** Repaint the controls in place. Recreating the editor would lose the live undo stacks. */
abstract class AppearanceActivity : AppCompatActivity() {
    private var displayed = Palette.current
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        displayed = Palette.current
        systemBars()
    }
    @Suppress("DEPRECATION")
    private fun systemBars() {
        window.statusBarColor = Palette.current[R.color.bar]
        window.navigationBarColor = Palette.current[R.color.bar]
        window.setBackgroundDrawable(ColorDrawable(Palette.current[R.color.desk]))
    }
    override fun onResume() {
        super.onResume()
        updateAppearance()
    }
    protected open fun refreshColors() {}
    internal fun updateAppearance() {
        val next = Palette.current
        if (displayed == next) return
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
        preferences?.dismiss()
        preferences=null
        super.onDestroy()
    }
}
