package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import org.json.JSONArray
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.view.Gravity
import android.view.View
import android.widget.*
import com.inknote.app.Prefs
import com.inknote.app.R
import com.inknote.app.ink.PageRenderer
import com.inknote.app.model.*
import org.json.JSONObject

private fun styleKey(infinite: Boolean) = if (infinite) "infinitePaperStyle" else "pagePaperStyle"

internal fun defaultPaper(infinite: Boolean): PaperChoice {
    val ordinal = if (infinite) Prefs.getInt("defaultInfTemplate", Template.DOTTED.ordinal) else Prefs.defaultTemplate
    val template = Template.entries.getOrNull(ordinal)?.takeIf { !infinite || it.repeatable }
        ?: if (infinite) Template.DOTTED else Template.LINED
    val data = runCatching { JSONObject(Prefs.getString(styleKey(infinite), "")) }.getOrNull()
    val background = data?.optInt("bg", Page.PAPER_WHITE) ?: Prefs.getInt("defaultPaperBg", Page.PAPER_WHITE)
    return PaperChoice(template, background or -0x1000000, PaperStyle.decode(data))
}

internal fun PaperChoice.remember(infinite: Boolean) {
    if (infinite) Prefs.putInt("defaultInfTemplate", template.ordinal) else Prefs.defaultTemplate = template.ordinal
    Prefs.putString(styleKey(infinite), style.encode().put("bg", background).toString())
}

internal class PaperCollection(infinite: Boolean) {
    private val key = if (infinite) "savedInfinitePapers" else "savedPagePapers"
    val entries = mutableListOf<Pair<String, PaperChoice>>()

    init {
        val values = runCatching { JSONArray(Prefs.getString(key, "[]")) }.getOrNull() ?: JSONArray()
        for (i in 0 until values.length()) {
            val value = values.optJSONObject(i) ?: continue
            val template = Template.entries.firstOrNull { it.name == value.optString("template") } ?: continue
            if (infinite && !template.repeatable) continue
            entries.add(value.optString("name", template.label) to
                PaperChoice(template, value.optInt("bg", Page.PAPER_WHITE), PaperStyle.decode(value)))
        }
    }

    fun save(name: String, choice: PaperChoice) {
        entries.remove(name to choice)
        entries.add(0, name to choice)
        persist()
    }

    fun remove(index: Int) {
        entries.removeAt(index)
        persist()
    }

    private fun persist() {
        val values = JSONArray()
        entries.forEach { (name, choice) ->
            values.put(choice.style.encode().put("name", name)
                .put("bg", choice.background).put("template", choice.template.name))
        }
        Prefs.putString(key, values.toString())
    }
}

private class PaperSample @JvmOverloads constructor(ctx: Context, infinite: Boolean = false) : View(ctx) {
    private val page = Page(isInfinite = infinite)
    private val bounds = RectF()
    init {
        background = UiKit.roundBg(Color.WHITE, UiKit.dpF(ctx, 7f))
        clipToOutline = true
    }

    fun display(choice: PaperChoice) {
        choice.applyTo(page)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (height <= 0 || width <= 0) return
        val scale = when (page.template) {
            Template.CORNELL -> height / 340f
            Template.MUSIC -> height / (140f + 72f * page.paperStyle.scale)
            else -> height / 144f
        }
        page.width = width / scale
        page.height = height / scale
        val shift = if (!page.isInfinite && page.template == Template.LINED) 54f else 0f
        page.height += shift
        canvas.save()
        canvas.scale(scale, scale)
        canvas.translate(0f, -shift)
        if (page.isInfinite) {
            bounds.set(0f, 0f, page.width, page.height)
            PageRenderer.drawInfiniteBackground(canvas, page, bounds, screenScale = scale * .5f)
        } else {
            canvas.drawColor(page.bgColor)
            PageRenderer.drawTemplate(canvas, page, if (height < UiKit.dp(context, 70f)) .95f / scale else 0f)
        }
        canvas.restore()
    }
}

internal class PaperSelector(private val host: Activity, infinite: Boolean = false, initial: PaperChoice = defaultPaper(infinite)) {
    val view = LinearLayout(host)
    private fun dp(n: Int) = UiKit.dp(host, n.toFloat())
    private val choices = mutableMapOf(infinite to initial)
    private var mode = infinite
    val choice get() = choices.getOrPut(mode) { defaultPaper(mode) }

    init {
        with(view) {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), dp(9), dp(12), dp(9))
            background = UiKit.rippleRound(host, Palette.current[R.color.desk], 14f, Palette.current[R.color.bar_line], 1f)
            setOnClickListener {
                PaperPicker(host, choice, mode).open { paper, _ -> select(paper) }
            }
        }
        render()
    }

    fun select(paper: PaperChoice) {
        choices[mode] = paper
        render()
    }

    fun setInfinite(value: Boolean) {
        mode = value
        render()
    }

    private fun render() = with(view) {
        removeAllViews()
        val paper = choice
        addView(PaperSample(host, mode).apply { display(paper) }, dp(76), dp(46))
        val bg = UiKit.PAPER_COLORS.firstOrNull { it.first == paper.background }?.second ?: "自选底色"
        val detail = if (paper.style == PaperStyle.DEFAULT || paper.template == Template.BLANK) bg else "$bg · 自定义"
        val info = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(6), 0)
            addView(TextView(host).apply {
                text = paper.template.label
                textSize = 15f
                paint.isFakeBoldText = true
                setTextColor(Palette.current[R.color.icon])
            })
            addView(TextView(host).apply {
                text = detail
                textSize = 12f
                setTextColor(Palette.current[R.color.icon_dim])
            })
        }
        addView(info, LinearLayout.LayoutParams(0, -2, 1f))
        addView(TextView(host).apply {
            text = "更换  ›"
            textSize = 14f
            setTextColor(Palette.current[R.color.brand])
        })
    }
}

internal class PaperPicker(
    host: Activity, private var choice: PaperChoice, private val infinite: Boolean,
    private val editing: Boolean = false, private val allowAll: Boolean = false
) : StyleSheet(host, if (infinite) "画布底纹" else "纸张模板") {
    private val templates = Template.entries.filter { !infinite || it.repeatable }
    private val samples = mutableMapOf<Template, PaperSample>()
    private val custom = column()
    private val library = host.command("我的模板") { savedPapers() }.apply { setTextColor(brand) }
    private val remember = CheckBox(host).apply {
        text = "设为新建默认"
        textSize = 13f
        setTextColor(dim)
        buttonTintList = ColorStateList.valueOf(brand)
    }

    fun open(done: (PaperChoice, Boolean) -> Unit) {
        fun apply(all: Boolean) {
            if (editing && remember.isChecked) choice.remember(infinite)
            dismiss()
            done(choice, all)
        }
        header.addView(library, 1)
        if (allowAll) actions.add(host.command("应用到全部页面") { apply(true) }, -2)
        confirm(if (editing) "应用" else "选用") { apply(false) }
        gallery()
        show()
    }

    private fun savedPapers() {
        val store = PaperCollection(infinite)
        val list = column()
        body.removeAllViews()
        library.visibility = View.GONE
        actions.visibility = View.GONE
        val top = row()
        top.add(host.command("‹  返回模板") { gallery() }, -2)
        top.add(Space(host), 0, 1, 1f)
        top.add(host.command("保存当前样式") {
            val name = EditText(host).apply {
                setSingleLine()
                setText(choice.template.label)
                selectAll()
                filters = arrayOf(android.text.InputFilter.LengthFilter(24))
            }
            val box = column().apply {
                setPadding(dp(20), dp(8), dp(20), 0)
                add(name)
            }
            AlertDialog.Builder(host).setTitle("保存到我的模板").setView(box)
                .setPositiveButton("保存") { _, _ ->
                    store.save(name.text.toString().trim().ifEmpty { choice.template.label }, choice)
                    savedPapers()
                }.setNegativeButton("取消", null).show()
        }.apply { setTextColor(brand) }, -2)
        body.add(top)
        body.add(list)
        if (store.entries.isEmpty()) {
            list.add(label("保存常用的纸色和线条搭配，下次就可以直接选用。", 14, false, dim).apply {
                gravity = Gravity.CENTER
                setPadding(dp(20), dp(24), dp(20), dp(24))
            })
        }
        store.entries.forEachIndexed { index, (name, paper) ->
            val strip = row()
            val select = row().apply {
                setPadding(dp(8), dp(8), dp(10), dp(8))
                background = UiKit.rippleRound(host, Palette.current[R.color.desk], 12f)
                add(PaperSample(host, infinite).apply { display(paper) }, dp(76), dp(48))
                add(label(name, 14, true).apply {
                    setPadding(dp(10), 0, 0, 0)
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, 0, -2, 1f)
                setOnClickListener {
                    choice = paper
                    gallery()
                }
            }
            strip.add(select, 0, -2, 1f)
            strip.add(host.command("删除") {
                AlertDialog.Builder(host).setTitle("删除「$name」？").setMessage("已使用这张模板的笔记会保留原样。")
                    .setPositiveButton("删除") { _, _ -> store.remove(index); savedPapers() }
                    .setNegativeButton("取消", null).show()
            }.apply { setTextColor(dim) }, -2)
            list.add(strip, gap = 8)
        }
        scroll.scrollTo(0, 0)
    }

    private fun gallery() {
        library.visibility = View.VISIBLE
        actions.visibility = View.VISIBLE
        body.removeAllViews()
        samples.clear()
        val tiles = mutableMapOf<Template, LinearLayout>()
        fun update() {
            tiles.forEach { (template, tile) ->
                val selected = template == choice.template
                tile.isSelected = selected
                tile.background = UiKit.rippleRound(host, if (selected) Palette.current[R.color.tool_sel] else panel,
                    12f, if (selected) brand else border, if (selected) 2f else 1f)
                (tile.getChildAt(1) as TextView).apply {
                    setTextColor(if (selected) brand else Palette.current[R.color.icon])
                    paint.isFakeBoldText = selected
                }
            }
        }
        val columns = if (infinite && host.resources.configuration.screenWidthDp >= 430) 4 else 3
        for (group in templates.chunked(columns)) {
            val strip = row()
            for (i in 0 until columns) {
                if (i > 0) strip.add(Space(host), dp(8), 1)
                val template = group.getOrNull(i)
                if (template == null) {
                    strip.add(Space(host), 0, 1, 1f)
                    continue
                }
                val tile = column()
                tiles[template] = tile
                tile.setPadding(dp(6), dp(6), dp(6), dp(3))
                val sample = PaperSample(host, infinite)
                samples[template] = sample
                sample.display(choice.copy(template = template))
                tile.add(sample, -1, dp(47))
                tile.add(label(template.label, 13).apply { gravity = Gravity.CENTER }, -1, dp(26))
                tile.setOnClickListener {
                    choice = choice.copy(template = template)
                    update()
                    options()
                }
                strip.add(tile, 0, -2, 1f)
            }
            body.add(strip, gap = if (body.childCount == 0) 0 else 8)
        }
        update()
        body.add(label("纸张底色", 14, true), gap = 14)
        body.add(swatches("底色", UiKit.PAPER_COLORS.map { it.first }, choice.background) {
            choice = choice.copy(background = it!!)
            samples.forEach { (template, sample) -> sample.display(choice.copy(template = template)) }
        }, gap = 4)
        body.add(custom, gap = 6)
        options()
        if (editing) body.add(remember, -1, dp(40))
        scroll.scrollTo(0, 0)
    }

    private fun options() {
        custom.removeAllViews()
        if (choice.template == Template.BLANK) return
        val description = if (choice.style == PaperStyle.DEFAULT) "自定义线条与间距" else
            "间距 ${choice.style.spacing}%  ·  浓度 ${choice.style.intensity}%"
        custom.add(host.command(description + "    ›") { details() }.apply {
            background = UiKit.rippleRound(host, Palette.current[R.color.desk], 12f)
            setTextColor(brand)
        })
    }

    private fun details() {
        body.removeAllViews()
        val top = row()
        top.add(host.command("‹  返回模板") { gallery() }.apply { setTextColor(brand) }, -2)
        top.add(Space(host), 0, 1, 1f)
        top.add(host.command("重置线条") {
            choice = choice.copy(style = PaperStyle.DEFAULT)
            details()
        }.apply { setTextColor(dim) }, -2)
        body.add(top)
        val preview = PaperSample(host, infinite)
        preview.display(choice)
        val frame = column().apply {
            setPadding(dp(2), dp(2), dp(2), dp(2))
            background = UiKit.roundBg(border, dp(9).toFloat())
            add(preview, -1, dp(144))
        }
        body.add(frame, gap = 6)
        fun update(style: PaperStyle) {
            choice = choice.copy(style = style)
            preview.display(choice)
        }
        body.add(label(choice.template.label + " · 线条颜色", 14, true), gap = 14)
        val colors = listOf(null, 0xff9cb3cb.toInt(), 0xff90ae9e.toInt(), 0xffcc9592.toInt(), 0xff838895.toInt(), Color.WHITE)
        body.add(swatches("线条颜色", colors, choice.style.lineColor) {
            update(choice.style.copy(lineColor = it))
        }, gap = 4)
        body.add(slider("间距", 60..180, choice.style.spacing) {
            update(choice.style.copy(spacing = it))
        }, gap = 8)
        body.add(slider("浓度", 10..100, choice.style.intensity) {
            update(choice.style.copy(intensity = it))
        })
        if (editing) body.add(remember, -1, dp(40))
        scroll.scrollTo(0, 0)
    }
}
