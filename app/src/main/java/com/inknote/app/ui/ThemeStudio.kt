package com.inknote.app.ui

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.widget.*
import com.inknote.app.App
import com.inknote.app.R
import com.inknote.app.data.Exporter
import java.io.File

internal class ThemeStudio(private val activity: AppearanceActivity, private val changed: () -> Unit) :
    StyleSheet(activity, "主题工作室") {
    private var draft = Themes.current ?: Themes.previous() ?: StudioTheme()
    private val wide = host.resources.configuration.screenWidthDp >= 800
    private val art = ImageView(host)
    private val banner = GardenBanner(host)
    private val preview = FrameLayout(host)
    private val shelf = column()
    private val rail = column()
    private val tabs = row()
    private val titleView = label("", 16, true)
    private val busy = ProgressBar(host)
    private var page = 0
    private var loading = false
    private val sections = listOf("场景", "布局", "素材", "主题库")

    override fun onStart() {
        super.onStart()
        if (wide) window?.setLayout(minOf(dp(940), host.window.decorView.width - dp(36)), -2)
    }

    fun open() {
        val left = column()
        val right = column()
        root.removeView(scroll)
        val content = LinearLayout(host).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        preview.background = UiKit.roundBg(border, dp(16).toFloat())
        preview.clipToOutline = true
        preview.addView(art, -1, -1)
        preview.addView(View(host).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0x8006221d.toInt(), Color.TRANSPARENT))
        }, -1, -1)
        preview.addView(rail)
        preview.addView(shelf)
        preview.addView(banner)
        banner.moved = {
            draft = draft.copy(titleX=it.titleX, titleY=it.titleY, dateX=it.dateX, dateY=it.dateY,
                stampX=it.stampX, stampY=it.stampY, actionX=it.actionX, actionY=it.actionY)
        }
        preview.addOnLayoutChangeListener { _,l,t,r,b,ol,ot,or,ob ->
            if (r-l != or-ol || b-t != ob-ot) placePreview()
        }
        left.add(preview, -1, if (wide) 0 else dp(154), if (wide) 1f else 0f)
        val caption = row()
        titleView.isSingleLine = true
        titleView.ellipsize = android.text.TextUtils.TruncateAt.END
        caption.add(titleView, 0, -2, 1f)
        caption.add(host.command("重置位置") {
            set(draft.resetPositions())
        }.apply { setTextColor(brand) }, -2)
        left.add(caption)
        if (wide) left.add(label("拖动标题、日期、贴纸或快捷入口，调整它们在书架上的位置。", 13, false, dim))
        sections.forEachIndexed { i, text ->
            tabs.add(host.command(text) { page = i; render() }.apply { setPadding(0,0,0,0) }, 0, dp(40), 1f)
        }
        right.add(tabs)
        right.add(scroll, -1, 0, 1f, 8)
        if (wide) {
            content.add(left, 0, -1, 1.18f)
            content.add(Space(host), dp(22), 1)
            content.add(right, 0, -1, 1f)
        } else {
            content.add(left)
            content.add(right, -1, 0, 1f)
        }
        root.addView(content, 1, LinearLayout.LayoutParams(-1, dp(if (wide) 428 else 590), 1f))
        actions.add(host.command("另存主题") { saveAs() }.apply { setTextColor(brand) }, -2)
        actions.add(busy.apply { visibility = View.GONE }, dp(26), dp(26))
        confirm("应用主题") {
            if (!loading) {
                Palette.choose(draft.palette(), draft)
                dismiss()
                changed()
            }
        }
        set(draft)
        render()
        show()
    }

    private fun StudioTheme.shelfSpace() = host.resources.configuration.screenWidthDp -
        if (side == 2) 24f else 254f

    private fun StudioTheme.previewColumns() = gridColumns(shelfSpace() * shelfFraction(shelfSpace()))

    private fun placePreview() {
        val width = preview.width
        val height = preview.height
        if (width == 0 || height == 0) return
        val gap = dp(6)
        val sidebar = if (draft.side == 2 || !wide) 0 else width / 5
        val start = if (draft.side == 0) sidebar else 0
        val hero = if (wide) maxOf(dp(78), height * draft.banner / 100) else height
        fun place(view: View, x: Int, y: Int, w: Int, h: Int) {
            view.layoutParams = FrameLayout.LayoutParams(maxOf(0,w), maxOf(0,h)).apply {
                leftMargin = x
                topMargin = y
            }
        }
        place(banner, start + gap, 0, width - sidebar - 2 * gap, hero)
        place(rail, if (draft.side == 1) width - sidebar else gap, gap, sidebar-gap, height-2*gap)
        val room = width - sidebar - 2 * gap
        val shelfWidth = (room * draft.shelfFraction(draft.shelfSpace())).toInt()
        place(shelf, start + gap + (room-shelfWidth)*draft.shelfX/100, hero, shelfWidth, height-hero-gap)
        shelf.visibility = if (wide) View.VISIBLE else View.GONE
        rail.visibility = if (sidebar == 0) View.GONE else View.VISIBLE
    }

    private fun set(theme: StudioTheme) {
        val old = draft
        val first = rail.childCount == 0
        draft = theme
        if (first || old.scene != theme.scene || old.light != theme.light || old.blur != theme.blur || old.assets != theme.assets)
            art.wallpaper(theme, true)
        if (first || old.accent != theme.accent || old.title != theme.title || old.caption != theme.caption || old.date != theme.date ||
            old.font != theme.font || old.assets != theme.assets || old.stamp != theme.stamp || old.banner != theme.banner ||
            old.shortcut != theme.shortcut || old.actionX != theme.actionX || old.actionY != theme.actionY ||
            old.titleX != theme.titleX || old.titleY != theme.titleY || old.dateX != theme.dateX ||
            old.dateY != theme.dateY || old.stampX != theme.stampX || old.stampY != theme.stampY)
            banner.bind(theme, true)
        titleView.text = theme.name
        titleView.typeface = theme.typeface
        if (first || old.side != theme.side || old.banner != theme.banner || old.shelfWidth != theme.shelfWidth ||
            old.shelfX != theme.shelfX) placePreview()
        if (!wide) return
        val count = theme.previewColumns()
        if (!first && old.previewColumns() == count &&
            old.copy(light=theme.light, blur=theme.blur, banner=theme.banner, shelfWidth=theme.shelfWidth,
                shelfX=theme.shelfX) == theme) return
        val palette = theme.palette()
        val ink = palette[R.color.brand]
        for (box in listOf(rail,shelf)) {
            box.background = UiKit.roundBg(theme.panel(palette[R.color.bar]), dp(theme.radius).toFloat() / 2)
            box.clipToOutline = true
            box.elevation = dp(theme.shadow).toFloat() * .5f
            box.removeAllViews()
            box.setPadding(dp(8),dp(8),dp(8),dp(8))
        }
        for (name in listOf("全部文档","最近编辑","星标收藏","错题本","复习卡片")) {
            rail.add(label(name, 11, name == "全部文档", ink).apply {
                gravity = Gravity.CENTER
                typeface = theme.typeface
                if (name == "全部文档") background = UiKit.roundBg(palette[R.color.tool_sel], dp(8).toFloat())
            }, -1, dp(28))
        }
        shelf.add(label("全部文档", 14, true, ink).apply { typeface = theme.typeface })
        val books = row()
        repeat(count) { index ->
            if (index > 0) books.add(Space(host), dp(7), 1)
            val title = listOf("随笔","手记","灵感")[index % 3]
            val cell = FrameLayout(host)
            val book = if (theme.covers) {
                ImageView(host).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    background = UiKit.roundBg(theme.tint, dp(theme.radius) * .32f)
                    ThemeFiles.image(theme, "cover", 480) {
                        setImageDrawable(StudioCover(it, theme, title, index))
                    }
                }
            } else column().apply {
                setPadding(dp(6), dp(5), dp(6), dp(4))
                background = UiKit.roundBg(Color.WHITE, dp(4).toFloat(), palette[R.color.bar_line], 1)
                add(label(title,9,true,ink), -1, dp(15))
                repeat(5) { n ->
                    add(View(host).apply { setBackgroundColor(if (n == index % 5) theme.tint else 0xffd7dbe1.toInt()) },
                        if (n == 4) dp(16) else -1, dp(2), gap=4)
                }
            }
            cell.addView(book, FrameLayout.LayoutParams(dp(46), dp(61), Gravity.CENTER))
            books.add(cell, 0, dp(62), 1f)
        }
        shelf.add(books, gap = 10)
    }

    private fun render() {
        for (i in sections.indices) {
            (tabs.getChildAt(i) as TextView).apply {
                setTextColor(if (page == i) brand else dim)
                background = UiKit.rippleRound(host, if (page == i) Palette.current[R.color.tool_sel] else Color.TRANSPARENT, 12f)
                paint.isFakeBoldText = page == i
            }
        }
        body.removeAllViews()
        when (page) {
            0 -> scene()
            1 -> layout()
            2 -> materials()
            else -> library()
        }
        scroll.scrollTo(0,0)
    }

    private fun link(title: String, value: String, action: () -> Unit) {
        val line = row()
        line.minimumHeight = dp(46)
        line.add(label(title, 14, true), -2)
        line.add(label(value, 13, false, dim).apply {
            setPadding(dp(12),0,dp(6),0)
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        },0,-2,1f)
        line.add(label("›",18,false,brand),-2)
        line.background = UiKit.rippleRound(host,Color.TRANSPARENT,10f)
        line.setOnClickListener { action() }
        body.add(line)
    }

    private fun toggle(title: String, checked: Boolean, change: (Boolean) -> Unit) {
        val line = row()
        val toggle = androidx.appcompat.widget.SwitchCompat(host).apply {
            isChecked = checked
            contentDescription = title
            thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),intArrayOf(brand,dim))
            setOnCheckedChangeListener { _, on -> change(on) }
        }
        line.add(label(title),0,dp(43),1f)
        line.add(toggle,-2)
        line.setOnClickListener { toggle.toggle() }
        body.add(line)
    }

    private fun options(label: String, choices: List<String>, selected: Int, change: (Int) -> Unit) {
        link(label, choices[selected]) {
            AlertDialog.Builder(host).setTitle(label).setSingleChoiceItems(choices.toTypedArray(),selected) { dialog,i ->
                change(i)
                dialog.dismiss()
                render()
            }.show()
        }
    }

    private fun input(title: String, value: String, limit: Int, confirm: (String) -> Unit) {
        val field = EditText(host).apply {
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(limit))
            setText(value)
            selectAll()
        }
        AlertDialog.Builder(host).setTitle(title).setView(column().apply {
            setPadding(dp(20),dp(10),dp(20),0)
            add(field)
        }).setPositiveButton("确定") { _, _ -> confirm(field.text.toString().trim()) }
            .setNegativeButton("取消",null).show()
    }

    private fun scene() {
        if (!wide) body.add(label("拖动标题、日期、贴纸和快捷入口来排版。",12,false,dim))
        link("标题",draft.title.ifBlank { "已隐藏" }) {
            input("标题 · 留空隐藏",draft.title,28) { set(draft.copy(title=it)); render() }
        }
        link("题句",draft.caption.ifBlank { "已隐藏" }) {
            input("题句 · 留空隐藏",draft.caption,70) { set(draft.copy(caption=it)); render() }
        }
        toggle("显示日期",draft.date) { set(draft.copy(date=it)) }
        options("快捷入口",StudioTheme.shortcuts,draft.shortcut) { set(draft.copy(shortcut=it)) }
        options("字体",listOf("默认","衬线","圆体","等宽"),draft.font) { set(draft.copy(font=it)) }
        val colors = row()
        listOf("主题色" to draft.accent,"面板色调" to draft.tint).forEachIndexed { i,(name,color) ->
            val chip = row()
            chip.add(ColorDotView(host,32f).apply { dotColor=color; isClickable=false },dp(38),dp(38))
            chip.add(label(name,13,true,brand),-2)
            chip.setOnClickListener {
                InkColors.show(host,color,null,opaque=true) {
                    set(if (i==0) draft.copy(accent=it) else draft.copy(tint=it))
                    render()
                }
            }
            colors.add(chip,0,dp(48),1f)
        }
        body.add(colors)
        body.add(slider("背景亮度",30..100,draft.light) { set(draft.copy(light=it)) })
        body.add(slider("背景模糊",0..20,draft.blur,false) { set(draft.copy(blur=it)) })
        toggle("在书写区纸张外显示背景",draft.editor) { set(draft.copy(editor=it)) }
    }

    private fun layout() {
        options("侧栏位置",listOf("左侧","右侧","折叠"),draft.side) { set(draft.copy(side=it)) }
        options("书架列数",listOf("自动","单列","两列","三列","四列","五列","六列"),draft.columns) { set(draft.copy(columns=it)) }
        options("笔栏位置",listOf("顶部","底部","悬浮","左侧","右侧"),draft.dock) { set(draft.copy(dock=it)) }
        body.add(slider("横幅高度",15..52,draft.banner) { set(draft.copy(banner=it)) })
        if (wide) {
            body.add(slider("书架宽度",55..100,draft.shelfWidth) { set(draft.copy(shelfWidth=it)) })
            body.add(slider("书架横向位置",0..100,draft.shelfX) { set(draft.copy(shelfX=it)) })
        }
        body.add(slider("面板不透明度",72..100,draft.opacity) { set(draft.copy(opacity=it)) })
        body.add(slider("圆角",0..34,draft.radius,false) { set(draft.copy(radius=it)) })
        body.add(slider("阴影",0..12,draft.shadow,false) { set(draft.copy(shadow=it)) })
        toggle("统一笔记本封面",draft.covers) { set(draft.copy(covers=it)) }
        toggle("使用手绘导航图标",draft.icons) { set(draft.copy(icons=it)) }
    }

    private fun materials() {
        body.add(label("点选素材可替换图片。透明贴纸可在预览中拖动。",12,false,dim),gap=4)
        val labels = listOf("书架背景","笔记封面","装饰贴纸","书架标志","全部文档图标","最近编辑图标","收藏图标","文件夹图标","设置图标")
        ThemeFiles.slots.forEachIndexed { i,slot ->
            val custom = slot in draft.assets
            val value = when {
                custom -> "已导入"
                slot == "garden" -> StudioTheme.presets.first { it.scene == draft.scene }.name
                slot == "cover" -> if (draft.covers) "跟随背景" else "文档首页"
                slot == "stamp" -> "添加"
                else -> "默认"
            }
            link(labels[i],value) {
                fun pick() = activity.studioDocument(false,true) { uri ->
                    runTask({ requireNotNull(host.contentResolver.openInputStream(uri)).use { ThemeFiles.store(it,slot) } }) { id ->
                        set(draft.copy(assets=draft.assets + (slot to id), stamp=draft.stamp || slot=="stamp",
                            covers=draft.covers || slot=="cover"))
                        render()
                    }
                }
                if (!custom) pick() else AlertDialog.Builder(host).setTitle(labels[i])
                    .setItems(arrayOf("更换图片","恢复默认")) { _,n ->
                        if (n == 0) pick() else {
                            set(draft.copy(assets=draft.assets - slot, covers=draft.covers && slot != "cover"))
                            render()
                        }
                    }.show()
            }
        }
    }

    private fun saveAs() {
        input("保存主题",draft.name,28) { text ->
            val theme = draft.copy(name=text.ifBlank { "我的主题" })
            fun save() {
                Themes.save(theme)
                set(theme)
                page=3
                render()
                activity.notice("主题已保存")
            }
            if (Themes.saved().any { it.name == theme.name }) {
                AlertDialog.Builder(host).setTitle("覆盖同名主题？")
                    .setPositiveButton("覆盖") { _,_ -> save() }.setNegativeButton("取消",null).show()
            } else save()
        }
    }

    private fun <T> runTask(work: () -> T, done: (T) -> Unit) {
        if (loading) return
        loading = true
        busy.visibility = View.VISIBLE
        App.bg {
            val result = runCatching(work)
            App.ui {
                loading = false
                busy.visibility = View.GONE
                if (isShowing && !host.isDestroyed) {
                    result.onSuccess(done).onFailure { activity.notice("处理失败，请检查文件格式、大小和存储空间") }
                }
            }
        }
    }

    private fun library() {
        val buttons = row()
        buttons.add(host.command("导入") {
            activity.studioDocument(false) { uri ->
                runTask({ requireNotNull(host.contentResolver.openInputStream(uri)).use(ThemeFiles::importPack) }) {
                    set(it)
                    render()
                    activity.notice("已载入预览，可另存或应用")
                }
            }
        },0,-2,1f)
        buttons.add(host.command("导出") {
            val theme = draft
            activity.studioDocument(true) { uri ->
                runTask({ requireNotNull(host.contentResolver.openOutputStream(uri)).use { ThemeFiles.export(theme,it) } }) {
                    activity.notice("主题包已导出")
                }
            }
        },0,-2,1f)
        buttons.add(host.command("分享") {
            val theme = draft
            runTask({
                File(Exporter.exportDir(host),Exporter.safeFileName(theme.name,"zip")).also { file ->
                    file.outputStream().use { ThemeFiles.export(theme,it) }
                }
            }) { file ->
                runCatching { Exporter.shareFile(host,file,"application/zip","分享主题") }
                    .onFailure { activity.notice("无法打开分享面板") }
            }
        },0,-2,1f)
        buttons.background = UiKit.roundBg(Palette.current[R.color.tool_sel],dp(14).toFloat())
        body.add(buttons)
        body.add(label("导出和分享包含当前预览的布局与图片，不包含笔记。",12,false,dim),gap=10)
        body.add(label("内置主题",14,true),gap=18)
        val designs = row()
        StudioTheme.presets.forEachIndexed { index, preset ->
            if (index > 0) designs.add(Space(host), dp(8), 1)
            val tile = column()
            val selected = draft == preset
            tile.background = UiKit.roundBg(if (selected) preset.tint else border, dp(12).toFloat())
            tile.setPadding(dp(3), dp(3), dp(3), dp(5))
            tile.add(ImageView(host).apply {
                wallpaper(preset, true)
                clipToOutline = true
                background = UiKit.roundBg(preset.tint, dp(10).toFloat())
            }, -1, dp(66))
            tile.add(label(preset.name, 13, selected, if (selected) preset.shade else Palette.current[R.color.icon]).apply {
                gravity = Gravity.CENTER
            }, -1, dp(28))
            tile.setOnClickListener { set(preset); render() }
            designs.add(tile, 0, -2, 1f)
        }
        body.add(designs, gap=10)
        body.add(label("我的主题",14,true),gap=12)
        val saved = Themes.saved()
        if (saved.isEmpty()) body.add(label("点「另存主题」保存当前设计。",13,false,dim),gap=12)
        for (theme in saved) {
            val item = row()
            item.add(ImageView(host).apply {
                wallpaper(theme,true)
                clipToOutline=true
                background=UiKit.roundBg(border,dp(8).toFloat())
            },dp(68),dp(42))
            item.add(label(theme.name,14,true).apply {
                setPadding(dp(12),0,0,0)
                maxLines=2
            },0,-2,1f)
            item.setOnClickListener { set(theme); render() }
            item.add(host.command("删除") {
                AlertDialog.Builder(host).setTitle("删除「${theme.name}」？")
                    .setPositiveButton("删除") { _,_ -> Themes.save(theme,true); render() }
                    .setNegativeButton("取消",null).show()
            }.apply { setTextColor(dim) },-2)
            body.add(item,gap=10)
        }
    }
}
