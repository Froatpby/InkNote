package com.inknote.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.MotionEvent
import android.graphics.PointF
import android.graphics.Color
import android.graphics.RectF
import android.widget.ImageButton
import android.widget.ImageView
import org.json.JSONObject
import org.robolectric.shadows.ShadowAlertDialog
import android.view.ViewGroup
import android.widget.PopupWindow
import android.widget.TextView
import com.inknote.app.data.Repo
import com.inknote.app.model.*
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.ink.PenFeel
import com.inknote.app.ink.Tool
import com.inknote.app.ui.*
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=[34], application=App::class, qualifiers="w1280dp-h800dp-land-mdpi")
class WorkspaceTest {
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup)
        (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun idle() = Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    private fun capture(v: View, name: String) {
        val target = System.getenv("INKNOTE_PREVIEW_DIR") ?: return
        val bitmap = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bitmap))
        File(target, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    private fun sample(): String {
        val id = Repo.createNotebook("高等数学 · 微积分", null, 0xff246e66.toInt(), Template.DOTTED, -1, 600f, 840f).id
        val book = Repo.loadNotebook(id)!!
        val ink = 0xff203b45.toInt()
        val teal = 0xff126d67.toInt()
        val items = book.pages.first().items
        fun line(value: String, y: Float, size: Float, color: Int) {
            items.add(TextItem(value, 56f, y, 485f, size, color))
        }
        line("第一章    函数与极限", 38f, 22f, ink)
        line("01     连续的定义", 98f, 16f, teal)
        line("设函数 f 在点 a 的某个邻域内有定义。", 136f, 14f, ink)
        line("当 x 趋近于 a 时，若 f(x) 的极限等于 f(a)，则称 f 在 a 处连续。", 162f, 14f, ink)
        items.add(Stroke(StrokeKind.HIGHLIGHTER,0x70ffe47c,14f,floatArrayOf(196f,173f,1f,343f,173f,1f)))
        line("02     判断步骤", 225f, 16f, teal)
        line("函数在该点有定义，极限存在，且两者相等。", 261f, 14f, ink)
        line("例    f(x) = x² 在 x = 2 处连续，极限与函数值均为 4。", 300f, 14f, ink)
        Repo.saveNotebook(book)
        return id
    }
    private fun open(id: String = sample()) = Robolectric.buildActivity(EditorActivity::class.java,
        Intent(App.instance, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_NOTEBOOK_ID, id)).setup()
    private fun panel(a: EditorActivity) = EditorActivity::class.java.getDeclaredField("activePopup").run {
        isAccessible = true
        get(a) as PopupWindow
    }
    private fun text(v: View, name: String) = all(v).first {
        it.isShown && (it is TextView && it.text == name || it is ImageButton && it.contentDescription == name)
    }
    private fun visibleTools(v: View) = all(v).filterIsInstance<ToolButtonView>().filter { it.isShown }.map { it.glyph }
    private fun moreTools(a: EditorActivity, rack: PenRack): View {
        all(rack).single { it.isShown && it.contentDescription?.endsWith("颜色与粗细") == true }.performClick()
        idle()
        return panel(a).contentView
    }

    private fun checkEditor(size: String) {
        val c = open()
        val a = c.get()
        val root = a.window.decorView
        idle()
        capture(root, "editor-$size")
        val rack = all(root).filterIsInstance<PenRack>().single()
        assertEquals("书写工具应完整显示", 0, rack.getChildAt(0).width - rack.width)
        val input = all(root).filterIsInstance<android.widget.ImageButton>().single {
            it.contentDescription?.startsWith("仅手写笔书写")==true
        }
        val original = input.drawable
        assertTrue(input.isShown && input.width > 0)
        assertTrue(input.performClick())
        idle()
        assertFalse(Prefs.stylusOnly)
        assertNotSame(original, input.drawable)
        assertTrue(input.contentDescription.startsWith("手指和手写笔书写"))
        if (size=="wide") capture(root,"editor-touch")
        assertTrue(input.performClick())
        idle()
        assertTrue(Prefs.stylusOnly)
        assertTrue(all(rack).filterIsInstance<ToolButtonView>().any { it.isShown && it.glyph == ToolGlyph.ERASER })
        assertFalse(all(rack).any { it.contentDescription?.startsWith("笔盒") == true })
        val visible = all(rack).filterIsInstance<ToolButtonView>().filter { it.isShown }
        val expected = StrokeKind.entries.map { ToolGlyph.valueOf(it.name) } + listOf(
            ToolGlyph.ERASER, ToolGlyph.TAPE, ToolGlyph.LASER)
        assertEquals(expected.size, all(rack).filterIsInstance<ToolButtonView>().size)
        val defaults = listOf(ToolGlyph.PEN, ToolGlyph.HIGHLIGHTER, ToolGlyph.ERASER, ToolGlyph.PENCIL,
            ToolGlyph.TAPE, ToolGlyph.LASER)
        if (size == "wide") assertEquals(defaults, visible.map { it.glyph })
        else assertTrue(visible.all { it.glyph in defaults })
        if (visible.size < expected.size) {
            selectSettings(rack,"更多笔具、颜色与粗细")
            val more = panel(a).contentView
            val extra = all(more).filterIsInstance<ToolButtonView>().filter { it.isShown }
            assertEquals(expected.toSet(), (visible + extra).map { it.glyph }.toSet())
            assertEquals(expected.size, visible.size + extra.size)
            assertTrue(text(more, "管理笔具").isShown)
            assertEquals(5, all(more).filterIsInstance<WidthDotView>().size)
            val chosen = extra.last()
            chosen.performClick()
            idle()
            assertTrue(all(rack).filterIsInstance<ToolButtonView>().any {
                it.glyph == chosen.glyph && it.isShown && it.isPicked
            })
            selectSettings(rack,"钢笔")
            selectSettings(rack,"更多笔具、颜色与粗细")
            selectSettings(panel(a).contentView,"笔画粗细 5")
            assertFalse(all(rack).filterIsInstance<WidthDotView>().any { it.isPicked })
            selectSettings(rack,"更多笔具、颜色与粗细")
            assertEquals("笔画粗细 5", all(panel(a).contentView).filterIsInstance<WidthDotView>().single { it.isPicked }.contentDescription)
            panel(a).dismiss()
        }
        assertEquals(listOf("笔画粗细 1","笔画粗细 2","笔画粗细 3"),
            all(rack).filterIsInstance<WidthDotView>().filter { it.isShown }.map { it.contentDescription })
        assertEquals(1, all(root).filterIsInstance<TextView>().count { it.isShown && it.text == "高等数学 · 微积分" })
        for (label in listOf("文件","插入","页面","阅读","学习","分屏")) {
            val entry = text(root, label)
            assertTrue(entry.width > 0)
            assertTrue(entry.performClick())
            idle()
            if (label == "分屏") break
            val pw = panel(a)
            assertTrue(pw.isShowing)
            if (label == "插入") capture(pw.contentView, "insert-$size")
            if (label == "页面") capture(pw.contentView, "page-$size")
            val items = all(pw.contentView).filterIsInstance<TextView>().map { it.text.toString() }
            assertFalse("PDF 批注汇总" in items)
            assertEquals(label=="插入", "插入空白" in items)
            assertEquals(label=="学习", "试卷练习" in items)
            assertEquals(label=="文件", "历史版本" in items)
            assertEquals(label=="页面", "删除当前页" in items)
            pw.dismiss()
            idle()
        }
        c.pause().stop().destroy()
    }
    @Test fun writingModeIconsSwitchWithoutChangingThePen() {
        val c = open()
        val root = c.get().window.decorView
        idle()
        val rack = all(root).filterIsInstance<PenRack>().single()
        val view = all(root).filterIsInstance<InkCanvasView>().single()
        val input = all(root).single { it.contentDescription?.startsWith("仅手写笔书写")==true }
        val originalTool = view.tool
        val preview = Bitmap.createBitmap(608, 132, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(preview)
        canvas.drawColor(0xfff3f7f7.toInt())
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        for (only in listOf(true, false)) {
            assertEquals(only, Prefs.stylusOnly)
            val left = if (only) 312f else 16f
            paint.color = Color.WHITE
            canvas.drawRoundRect(left, 14f, left + 280f, 118f, 20f, 20f, paint)
            canvas.save()
            canvas.translate(left + 16f, 26f)
            canvas.scale(2f, 2f)
            input.draw(canvas)
            canvas.restore()
            paint.color = 0xff1d3543.toInt()
            paint.textSize = 20f
            paint.isFakeBoldText = true
            canvas.drawText(if (only) "仅手写笔" else "手指和手写笔", left + 112f, 61f, paint)
            paint.color = 0xff506874.toInt()
            paint.textSize = 16f
            paint.isFakeBoldText = false
            canvas.drawText(if (only) "手指滑动翻页" else "适合普通电容笔", left + 112f, 87f, paint)
            assertTrue(input.performClick())
            idle()
            assertEquals(originalTool, view.tool)
        }
        System.getenv("INKNOTE_PREVIEW_DIR")?.let { dir ->
            File(dir, "input-modes.png").outputStream().use { preview.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        preview.recycle()
        c.pause().stop().destroy()
    }

    @Test fun wideEditor() = checkEditor("wide")
    @Test @Config(qualifiers="w800dp-h1200dp-port-mdpi") fun portraitEditor() = checkEditor("portrait")
    @Test @Config(qualifiers="w360dp-h720dp-port-night-mdpi") fun narrowEditor() = checkEditor("narrow")
    @Test @Config(qualifiers="w1219dp-h706dp-land-mdpi")
    @Suppress("DEPRECATION")
    fun gardenShelfUsesTheAvailableWidthAndFitsTwoRows() {
        val previous = Palette.current
        val scene = Themes.current
        val theme = StudioTheme()
        Palette.choose(theme.palette(), theme)
        try {
            Repo.createMarkdown("CasualNotes 使用指南",null,"# 欢迎使用 CasualNotes\n\n在这里记录每天的灵感。")
            listOf("快速笔记","高等数学","雨天随笔","读书摘记","课堂记录","练习本","设计草图").forEach {
                Repo.createNotebook(it, null, Color.BLUE, Template.GRID, -1, 595f,842f)
            }
            val controller = Robolectric.buildActivity(LibraryActivity::class.java).setup()
            idle()
            val root = controller.get().window.decorView
            val grid = all(root).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().single()
            assertEquals(6, (grid.layoutManager as androidx.recyclerview.widget.GridLayoutManager).spanCount)
            assertTrue(grid.width > root.width * .75f)
            assertTrue(grid.height >= root.height * .64f)
            assertEquals(Color.TRANSPARENT,controller.get().window.statusBarColor)
            val last = grid.findViewHolderForAdapterPosition(7)!!.itemView
            val cover = (last as ViewGroup).getChildAt(0)
            assertTrue(cover.width < cover.height)
            assertTrue(cover.width <= 122)
            val info = all(last).filterIsInstance<TextView>().first { it.text.contains(" · ") }
            assertTrue(last.top + info.top + (info.parent as View).top + info.height <= grid.height)
            assertEquals(0,info.layout.getEllipsisCount(0))
            val guide = text(root, "CasualNotes 使用指南") as TextView
            assertTrue(guide.lineCount in 1..2)
            assertEquals(0,guide.layout.getEllipsisCount(guide.lineCount - 1))
            capture(root,"garden-books")
            all(root).first { it.contentDescription == "切换网格和列表" }.performClick()
            idle()
            assertEquals(1, (grid.layoutManager as androidx.recyclerview.widget.GridLayoutManager).spanCount)
            text(root,"选择").performClick()
            idle()
            text(root,"完成").performClick()
            idle()
            controller.pause().stop().destroy()
        } finally {
            Palette.choose(previous,scene)
        }
    }

    private fun checkShelf(size: String) {
        Repo.createNotebook("物理实验记录", null, 0xff546e90.toInt(), Template.GRID, -1, 600f, 840f)
        Repo.createNotebook("概率论与数理统计", null, 0xffA05A49.toInt(), Template.LINED, -1, 600f, 840f)
        Repo.createFolder("本学期资料", null)
        sample()
        val c = Robolectric.buildActivity(LibraryActivity::class.java).setup()
        idle()
        val root = c.get().window.decorView
        capture(root, "shelf-$size")
        if (size=="wide") {
            assertEquals("CasualNotes",c.get().title.toString())
            assertTrue(text(root,"CasualNotes").isShown)
            val icon = c.get().getDrawable(R.mipmap.ic_launcher) as android.graphics.drawable.AdaptiveIconDrawable
            assertNotNull(icon.monochrome)
            val preview = ImageView(c.get()).apply {
                setImageDrawable(icon)
                layout(0,0,216,216)
            }
            capture(preview,"launcher")
            text(root,"复习卡片")
            text(root,"错题本")
            text(root,"设置")
        }
        assertTrue(text(root, "选择").performClick())
        idle()
        assertTrue(text(root, "完成").performClick())
        c.pause().stop().destroy()
    }
    @Test fun selectedImageOnlyShowsRelevantActions() {
        val c = open()
        val root = c.get().window.decorView
        idle()
        val cv = all(root).filterIsInstance<InkCanvasView>().first()
        val file = File(Repo.notebookDir(cv.notebook!!.id), "selection.png")
        val img = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        file.outputStream().use { img.compress(Bitmap.CompressFormat.PNG,100,it) }
        img.recycle()
        cv.insertImage(file.name, 64, 48)
        idle()
        assertTrue(text(root, "裁剪与旋转").isShown)
        assertFalse(all(root).filterIsInstance<TextView>().any { it.text == "改色" && it.isShown })
        assertFalse(all(root).filterIsInstance<TextView>().any { it.text in listOf("字号","粗细") && it.isShown })
        assertTrue(text(root,"资料").performClick())
        idle()
        val pw = panel(c.get())
        assertTrue(text(pw.contentView,"复制到系统剪贴板").isShown)
        assertFalse(all(pw.contentView).filterIsInstance<TextView>().any { it.text == "打开原文" })
        pw.dismiss()
        cv.clearSelection()
        idle()
        assertFalse(all(root).filterIsInstance<TextView>().any { it.isShown && it.text == "资料" })
        c.pause().stop().destroy()
    }

    @Test fun infiniteCanvasSkipsPageAndPracticeActions() {
        val id = Repo.createNotebook("灵感",null,0,Template.BLANK,-1,600f,840f,true).id
        val c = open(id)
        idle()
        val root = c.get().window.decorView
        assertFalse(all(root).any { it.isShown && it.contentDescription=="学习" })
        assertFalse(all(root).any { it.isShown && it.contentDescription == "书签标记（长按命名）" })
        text(root,"页面").performClick()
        idle()
        val pw = panel(c.get())
        val labels = all(pw.contentView).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue("纸张模板与颜色" in labels)
        assertFalse("删除当前页" in labels)
        assertFalse("扩展页边留白" in labels)
        pw.dismiss()
        c.pause().stop().destroy()
    }

    @Test fun miniMapMovesTheViewportWithoutChangingInkAndRemembersItsFoldState() {
        val id = Repo.createNotebook("无界", null, 0, Template.DOTTED, -1, 800f, 600f, true).id
        val c = open(id)
        idle()
        val root = c.get().window.decorView
        val cv = all(root).filterIsInstance<InkCanvasView>().single()
        val map = all(root).filterIsInstance<CanvasMiniMap>().single()
        assertTrue(map.isShown)
        val view = all(map).single { it.contentDescription?.startsWith("小地图，") == true }
        fun render() {
            map.onPreDraw()
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            image.recycle()
        }
        render()
        val start = cv.viewPosition()!!
        val x = view.width * .5f
        val y = view.height * .5f
        motion(view, MotionEvent.ACTION_DOWN, x, y)
        motion(view, MotionEvent.ACTION_MOVE, x - 50, y - 20)
        motion(view, MotionEvent.ACTION_UP, x - 50, y - 20)
        val dragged = cv.viewPosition()!!
        assertTrue(dragged.x < start.x && dragged.y < start.y)
        assertEquals(start.zoom, dragged.zoom, .001f)
        render()
        motion(view, MotionEvent.ACTION_DOWN, x + 55, y)
        motion(view, MotionEvent.ACTION_UP, x + 55, y)
        assertTrue(cv.viewPosition()!!.x > dragged.x)
        cv.restorePosition(start.copy(x = -840f, y = 940f, zoom = 3f))
        idle()
        render()
        all(map).single { it.contentDescription?.startsWith("缩放 ") == true }.performClick()
        assertEquals(1f, cv.zoomRatio(), .001f)
        assertEquals(-840f, cv.viewPosition()!!.x, .1f)
        text(map, "显示全部内容").performClick()
        assertEquals(start.x, cv.viewPosition()!!.x, .1f)
        assertTrue(cv.notebook!!.pages.first().items.isEmpty())
        assertFalse(cv.undo.canUndo)
        text(map, "收起小地图").performClick()
        idle()
        assertFalse(view.isShown)
        assertTrue(text(map, "展开小地图").width > 0)
        c.pause().stop().destroy()
        val again = open(id)
        idle()
        val reopened = again.get().window.decorView
        text(reopened, "展开小地图").performClick()
        idle()
        assertTrue(text(reopened, "收起小地图").isShown)
        again.pause().stop().destroy()
    }

    @Test fun miniMapRendersOnlyVisibleInkWithinABoundedPreview() {
        val page = Page(isInfinite = true)
        val visible = Stroke(StrokeKind.BALLPOINT, Color.BLUE, 5f, floatArrayOf(-400f, 80f, 1f, 400f, 80f, 1f))
        val hidden = Stroke(StrokeKind.PEN, Color.RED, 6f, floatArrayOf(2500f, 0f, 1f, 2600f, 800f, 1f))
        hidden.layer = "secret"
        page.layerState = """{"layers":{"secret":{"hidden":true}}}"""
        page.items.add(hidden)
        assertNull(MapPreview.render(page))
        page.items.add(visible)
        val image = MapPreview.render(page)!!
        assertEquals(visible.bounds, image.bounds)
        assertEquals(480, image.bitmap.width)
        assertTrue(Color.alpha(image.bitmap.getPixel(240, image.bitmap.height / 2)) > 0)
        assertNull(visible.cachedPath)
        page.layerState = ""
        assertTrue(MapPreview.render(page)!!.bounds.contains(hidden.bounds))
    }

    @Test fun miniMapLoadsSmallImagesSeparatelyFromTheFullSizeCache() {
        val dir = App.instance.cacheDir
        val image = File(dir, "board-preview.png")
        val source = Bitmap.createBitmap(1024, 512, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.GREEN)
        image.outputStream().use { source.compress(Bitmap.CompressFormat.PNG, 100, it) }
        source.recycle()
        val page = Page(isInfinite = true)
        page.items.add(ImageItem(image.name, RectF(-300f, 100f, 300f, 400f)))
        val preview = MapPreview.render(page, dir)!!
        assertEquals(Color.GREEN, preview.bitmap.getPixel(240,120))
        assertEquals(128, com.inknote.app.ink.ImageCache.thumbnail(image)!!.width)
        assertEquals(1024, com.inknote.app.ink.ImageCache.get(image)!!.width)
    }

    @Test fun markdownSearchNavigationAndEditingRefreshTheCorrectHighlights() {
        val md = Repo.createMarkdown("搜索",null,"# Test\n\nitem first\n\n**item** second")
        val editor = Robolectric.buildActivity(MarkdownActivity::class.java,
            Intent(App.instance,MarkdownActivity::class.java).putExtra(MarkdownActivity.EXTRA_ENTRY_ID,md.id)).setup()
        idle()
        val root = editor.get().window.decorView
        text(root,"文档内查找").performClick()
        val inputs = all(root).filterIsInstance<android.widget.EditText>()
        inputs.single { it.isShown }.setText("item")
        idle()
        assertTrue(text(root,"1/2").isShown)
        text(root,"下一个").performClick()
        assertTrue(text(root,"2/2").isShown)
        val shown = all(root).filterIsInstance<TextView>().single { it.isShown && it.text.contains("second") }
        val spanned = shown.text as android.text.Spanned
        val spans = spanned.getSpans(0, spanned.length, android.text.style.BackgroundColorSpan::class.java)
        assertEquals(2,spans.size)
        val active = spans.single { it.backgroundColor == 0xFFFF9800.toInt() }
        assertEquals(spanned.toString().lastIndexOf("item"), spanned.getSpanStart(active))
        text(root,"分屏编辑").performClick()
        inputs.single { it.text.contains("first") }.setText("item changed")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
        assertTrue(text(root,"1/1").isShown)
        assertEquals("item changed",shown.text.toString())
        editor.pause().stop().destroy()
    }

    @Test fun markdownAndMapGroupFileActions() {
        val md = Repo.createMarkdown("学习计划", null, "# 学习计划")
        DocumentRotation.save(md.id, 1)
        val read = Robolectric.buildActivity(MarkdownActivity::class.java,
            Intent(App.instance, MarkdownActivity::class.java).putExtra(MarkdownActivity.EXTRA_ENTRY_ID, md.id)).setup()
        idle()
        val reader = all(read.get().window.decorView).filterIsInstance<DocumentViewport>().single()
        assertEquals(1, reader.turns)
        assertEquals(reader.height, reader.getChildAt(0).width)
        assertTrue(text(read.get().window.decorView, "文件").performClick())
        idle()
        read.pause().stop().destroy()
        val id = Repo.createXMind("课程大纲", null).id
        DocumentRotation.save(id, 3)
        val c = Robolectric.buildActivity(XMindActivity::class.java,
            Intent(App.instance, XMindActivity::class.java).putExtra(XMindActivity.EXTRA_ENTRY_ID, id)).setup()
        val root = c.get().window.decorView
        for (i in 0..100) {
            idle()
            if (all(root).filterIsInstance<TextView>().any { it.isShown && it.text in listOf("添加分支", "子节点") }) break
            Thread.sleep(15)
        }
        val labels = all(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text }
        assertTrue(labels.any { it in listOf("添加分支", "子节点") })
        assertFalse("整理分支" in labels)
        val mapFrame = all(root).filterIsInstance<DocumentViewport>().single()
        assertEquals(3, mapFrame.turns)
        assertEquals(mapFrame.width, mapFrame.getChildAt(0).height)
        capture(root, "map")
        assertTrue(text(root, "文件").performClick())
        idle()
        c.pause().stop().destroy()
    }

    @Test fun fileRotationPreservesPageAndInkCoordinatesOnReopen() {
        val book = Repo.loadNotebook(sample())!!
        repeat(11) { book.pages.add(Page(width=842f, height=595f)) }
        Repo.saveNotebook(book)
        val c = open(book.id)
        idle()
        val root = c.get().window.decorView
        val cv = all(root).filterIsInstance<InkCanvasView>().single()
        val viewport = all(root).filterIsInstance<DocumentViewport>().single { it.isShown }
        cv.scrollToPage(5)
        fun turn(label: String, expected: Int) {
            text(root,"文件").performClick()
            idle()
            assertTrue(all(panel(c.get()).contentView).single { it.contentDescription == label }.performClick())
            idle()
            assertEquals(expected, viewport.turns)
            assertEquals(expected, DocumentRotation.read(book.id))
            assertEquals(5, cv.currentPageIndex())
            assertEquals(if (expected % 2 == 1) viewport.height else viewport.width, cv.width)
            assertEquals(if (expected % 2 == 1) viewport.width else viewport.height, cv.height)
            val rect = cv.boundsIn(viewport)
            assertEquals(0f,rect.left,.01f)
            assertEquals(0f,rect.top,.01f)
            assertEquals(viewport.width.toFloat(),rect.right,.01f)
            assertEquals(viewport.height.toFloat(),rect.bottom,.01f)
        }
        turn("向左旋转 90°", 3)
        val p = cv.viewPosition()!!
        assertEquals(421f, p.x, 1f)
        assertEquals(297.5f, p.y, 1f)
        assertEquals(0,DocumentRotation.read("other"))
        val pos = cv.pointIn(viewport, cv.width*.25f, cv.height*.4f)
        assertEquals(viewport.width*.4f,pos.x,.1f)
        assertEquals(viewport.height*.75f,pos.y,.1f)
        val page = cv.notebook!!.pages[5]
        cv.stylusOnlyOverride = false
        cv.tool = Tool.PEN
        motion(viewport,0,pos.x,pos.y)
        motion(viewport,2,pos.x+20,pos.y-22)
        motion(viewport,1,pos.x+30,pos.y-32)
        assertEquals(1,page.items.size)
        val stroke = page.items.single() as Stroke
        turn("旋转 180°", 1)
        turn("向右旋转 90°", 2)
        turn("恢复原方向", 0)
        assertSame(stroke,page.items.single())
        val zoomed = InkCanvasView.ViewPosition(page.id, 404f, 276f, 4f)
        cv.restorePosition(zoomed)
        idle()
        turn("向左旋转 90°", 3)
        val after = cv.viewPosition()!!
        assertEquals(zoomed.zoom, after.zoom, .01f)
        assertEquals(zoomed.x, after.x, .1f)
        assertEquals(zoomed.y, after.y, .1f)
        c.pause().stop().destroy()
        val reopened = open(book.id)
        idle()
        assertEquals(3,all(reopened.get().window.decorView).filterIsInstance<DocumentViewport>().single { it.isShown }.turns)
        reopened.pause().stop().destroy()
    }

    @Test fun rotationOnlyTurnsIndividualPagesAndKeepsTheScrollAxis() {
        val book = Repo.loadNotebook(sample())!!
        repeat(6) { book.pages.add(Page(width = 842f, height = 595f)) }
        Repo.saveNotebook(book)
        val controller = open(book.id)
        idle()
        val root = controller.get().window.decorView
        val viewport = all(root).filterIsInstance<DocumentViewport>().single { it.isShown }
        val cv = all(viewport).filterIsInstance<InkCanvasView>().single()
        val pages = cv.notebook!!.pages
        fun sheet(i: Int): RectF {
            val page = pages[i]
            val region = ImageItem("", RectF(0f, 0f, page.width, page.height))
            return cv.boundsIn(viewport, cv.selectionScreenRect(InkCanvasView.Selection(i, listOf(region))))
        }
        for (angle in listOf(1, 3, 2, 0)) {
            viewport.turns = angle
            idle()
            cv.setLayoutMode(LayoutMode.VERTICAL)
            cv.scrollToPage(2)
            val before = sheet(2)
            assertEquals(18f * cv.scale, sheet(3).top - before.bottom, .1f)
            assertEquals(18f * cv.scale, before.top - sheet(1).bottom, .1f)
            assertEquals(before.centerX(), sheet(3).centerX(), .1f)
            assertEquals((if (angle % 2 == 0) 595f else 842f) * cv.scale, before.height(), .1f)
            cv.stylusOnlyOverride = angle % 2 == 1
            cv.tool = if (cv.stylusOnlyOverride == true) Tool.PEN else Tool.HAND
            val x = viewport.width * .5f
            val y = viewport.height * .85f
            val travel = before.bottom - viewport.height * .42f
            val main = Shadows.shadowOf(android.os.Looper.getMainLooper())
            motion(viewport, 0, x, y)
            main.idleFor(java.time.Duration.ofMillis(80))
            motion(viewport, 2, x, y - travel)
            assertEquals("drag turns=$angle", before.top - travel, sheet(2).top, .1f)
            main.idleFor(java.time.Duration.ofMillis(160))
            motion(viewport, 2, x, y - travel)
            motion(viewport, 1, x, y - travel)
            main.idleFor(java.time.Duration.ofMillis(350))
            cv.computeScroll()
            assertEquals("turns=$angle", before.top - travel, sheet(2).top, 1f)
            assertEquals(before.left, sheet(2).left, 1f)
            assertTrue(cv.isPageVisible(2) && cv.isPageVisible(3))
            assertEquals(3, cv.currentPageIndex())
            cv.stylusOnlyOverride = false
            cv.tool = Tool.PEN
            val count = pages[3].items.size
            motion(viewport, 0, x, y)
            motion(viewport, 2, x + 20, y - 12)
            motion(viewport, 1, x + 40, y - 22)
            assertEquals(count + 1, pages[3].items.size)
            assertTrue(pages[2].items.isEmpty())
            cv.setLayoutMode(LayoutMode.HORIZONTAL_SINGLE)
            cv.scrollToPage(2)
            assertEquals(18f * cv.scale, sheet(3).left - sheet(2).right, .1f)
            assertEquals(sheet(2).centerY(), sheet(3).centerY(), .1f)
            cv.setLayoutMode(LayoutMode.HORIZONTAL_DOUBLE)
            cv.scrollToPage(2)
            assertEquals(4f * cv.scale, sheet(3).left - sheet(2).right, .1f)
            assertEquals(32f * cv.scale, sheet(4).left - sheet(3).right, .1f)
            assertTrue(cv.nextPage(false))
            assertEquals(4, cv.currentPageIndex())
            assertTrue(cv.nextPage(false))
            assertEquals(6, cv.currentPageIndex())
            assertEquals(x, sheet(6).centerX(), .1f)
        }
        controller.pause().stop().destroy()
    }

    @Test fun rotatedVerticalScrollKeepsItsPlaceWhenSplitOpens() {
        val book = Repo.loadNotebook(sample())!!
        repeat(5) { book.pages.add(Page(width = 600f, height = 840f)) }
        Repo.saveNotebook(book)
        DocumentRotation.save(book.id, 3)
        val controller = open(book.id)
        idle()
        val root = controller.get().window.decorView
        val viewport = all(root).filterIsInstance<DocumentViewport>().single { it.isShown }
        val cv = all(viewport).filterIsInstance<InkCanvasView>().single()
        cv.scrollToPage(2)
        val corner = InkCanvasView.Selection(2, listOf(ImageItem("", RectF(0f, 0f, 600f, 840f))))
        fun position() = (12f - cv.boundsIn(viewport, cv.selectionScreenRect(corner)).top) / cv.scale
        cv.tool = Tool.HAND
        motion(viewport, 0, 300f, 420f)
        motion(viewport, 2, 300f, 210f)
        motion(viewport, 3, 300f, 210f)
        val before = position()
        assertTrue(before > 100f)
        enterSplit(controller.get())
        assertEquals(before, position(), .1f)
        assertEquals(2, cv.currentPageIndex())
        controller.pause().stop().destroy()
    }

    @Test fun pdfActionsFollowDocumentAndPageType() {
        val c = open()
        idle()
        val root = c.get().window.decorView
        val cv = all(root).filterIsInstance<InkCanvasView>().first()
        val book = cv.notebook!!
        val page = book.pages.first()
        book.pdfFile = "example.pdf"
        fun choices(label: String): List<String> {
            text(root, label).performClick()
            idle()
            val pw = panel(c.get())
            val values = all(pw.contentView).filterIsInstance<TextView>().map { it.text.toString() }
            pw.dismiss()
            return values
        }
        assertTrue("PDF 批注汇总" in choices("学习"))
        assertTrue("PDF 目录" in choices("阅读"))
        assertFalse("选取本页文字与高亮" in choices("阅读"))
        page.pdfIndex = 0
        assertTrue("选取本页文字与高亮" in choices("阅读"))
        book.pdfFile = null
        page.pdfIndex = -1
        c.pause().stop().destroy()
    }

    @Test fun toolsStayReachableAcrossTabletWidths() {
        val c = open()
        idle()
        val root = c.get().window.decorView
        val rack = all(root).filterIsInstance<PenRack>().single()
        val header = all(root).filterIsInstance<NotebookHeader>().single()
        header.status.visibility = View.VISIBLE
        header.syncState = "手动同步"
        header.title.text = "长标题".repeat(48)
        header.document(false)
        val overflows = mutableListOf<String>()
        for (folded in listOf(false,true)) for (floating in listOf(false, true)) {
            header.setFolded(folded)
            rack.configure(if(floating) 2 else 0)
            for (w in (320..1280 step 4) + listOf(1366, 1600)) {
                val exact = View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY)
                for (v in listOf(header, rack)) {
                    v.measure(exact, View.MeasureSpec.UNSPECIFIED)
                    v.layout(0,0,w,v.measuredHeight)
                }
                assertTrue("摘录入口 $w", all(header).any { it.contentDescription == "摘录" && it.isShown })
                if (rack.getChildAt(0).width > w) overflows += "笔栏 $w → ${rack.getChildAt(0).width}"
                assertTrue("标题宽度 $w", header.title.width > 0)
                val track = all(header).filterIsInstance<android.widget.HorizontalScrollView>().single()
                val identity = header.title.parent as View
                val controls = all(header).single { it.contentDescription == "设置" }.parent as View
                if (track.top < identity.bottom) {
                    val gap = if (w >= 960) 32 else 16
                    assertTrue("标题和菜单的间距 $w", track.left - identity.right >= gap)
                    assertTrue("菜单和工具的间距 $w", controls.left - track.right >= gap)
                }
                assertTrue("文档操作和右侧工具不能重叠 $w", controls.left >= identity.right)
                assertTrue("标题栏左右边界 $w", identity.left >= 0 && controls.right <= w)
                if (track.getChildAt(0).width > track.width) overflows += "导航 $w → ${track.getChildAt(0).width}"
            }
        }
        assertTrue(overflows.joinToString(), overflows.isEmpty())
        c.pause().stop().destroy()
    }

    @Test fun headerKeepsPageCommandsAndMovesBookmarkToTheActivePager() {
        val c = open()
        val a = c.get()
        val root = a.window.decorView
        idle()
        val header = all(root).filterIsInstance<NotebookHeader>().single()
        val bookmark = all(root).single { it.contentDescription == "书签标记（长按命名）" }
        val pageNumber = all(root).single { it.contentDescription == "页面管理（长按跳转页码）" }
        assertSame(pageNumber.parent, bookmark.parent)
        assertFalse(all(header).any { it.contentDescription in listOf("新增一页", "页面与书签管理", "书签标记（长按命名）") })
        val view = all(root).filterIsInstance<InkCanvasView>().single()
        assertTrue(bookmark.performClick())
        assertTrue(view.notebook!!.pages.first().bookmarked)
        assertTrue(bookmark.performLongClick())
        idle()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        val field = all(dialog.window!!.decorView).filterIsInstance<android.widget.EditText>().single()
        field.setText("常用公式")
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        idle()
        assertEquals("常用公式",view.notebook!!.pages.first().bookmarkLabel)
        text(root, "页面").performClick()
        commandFrom(a, "在本页后加页")
        assertEquals(2,view.pageCount)
        assertEquals(1,view.currentPageIndex())
        assertFalse(view.notebook!!.pages.last().bookmarked)
        assertFalse(pageNumber.isShown)
        assertFalse(bookmark.isShown)
        assertTrue(all(root).single { it.contentDescription == "页面总览，当前 2 / 2，长按跳转页码" }.performClick())
        idle()
        val overview = org.robolectric.shadows.ShadowDialog.getLatestDialog() as PageOverviewDialog
        assertTrue(overview.isShowing)
        overview.dismiss()
        val (left,right) = enterSplit(a)
        assertTrue(bookmark.performClick())
        assertTrue(right.notebook!!.pages.first().bookmarked)
        assertFalse(left.notebook!!.pages.last().bookmarked)
        c.pause().stop().destroy()
    }

    @Test fun shelfTypeSortOrdersNamesInsideEachFormatInTheCurrentFolder() {
        val folder=Repo.createFolder("本周资料",null)
        Repo.createFolder("第 10 章",folder.id)
        Repo.createFolder("第 2 章",folder.id)
        fun book(name:String,tag:String,modified:Long) {
            val entry=Repo.createNotebook(name,folder.id,Color.GRAY,Template.BLANK,-1,600f,840f)
            File(Repo.notebookDir(entry.id),"origin.txt").writeText(tag)
            Repo.invalidateNotebookMeta(entry.id)
            entry.modified=modified
        }
        book("习题 10","PDF",100)
        book("习题 4","DOCX",90)
        book("习题 2","PDF",20)
        book("习题 1","DOCX",10)
        val host=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val root=host.get().window.decorView
        idle()
        (text(root,folder.name).parent as View).performClick()
        idle()
        all(root).first { it.contentDescription=="排序，当前最近修改" }.performClick()
        idle()
        val popup=Shadows.shadowOf(App.instance).latestPopupWindow
        all(popup.contentView).first { it.contentDescription=="按类型" }.performClick()
        idle()
        val grid=all(root).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().first()
        val expected=listOf("第 2 章","第 10 章","习题 1","习题 4","习题 2","习题 10")
        assertEquals(expected.size,grid.adapter!!.itemCount)
        for (i in expected.indices) text(grid.findViewHolderForAdapterPosition(i)!!.itemView,expected[i])
        host.pause().stop().destroy()
    }

    @Test fun splitTypesUseRealFormatsAndNaturalNameOrder() {
        val owner=sample()
        fun doc(name:String,format:String=""):LibEntry {
            val entry=Repo.createNotebook(name,null,Color.GRAY,Template.BLANK,-1,600f,840f)
            if(format.isNotEmpty()) {
                File(Repo.notebookDir(entry.id),"origin.txt").writeText(format)
                Repo.invalidateNotebookMeta(entry.id)
            }
            return entry
        }
        val ten=doc("习题 10","PDF")
        doc("随堂记录")
        doc("教材配套课件","PPTX")
        val two=doc("习题 2","PDF")
        doc("随手画","INF")
        doc("试题集","DOCX")
        Repo.createMarkdown("公式整理",null)
        Repo.createXMind("复习导图",null)
        val docs=Repo.all().filter { it.id!=owner }
        val sorted=DocumentPicker.Order.TYPE.sort(owner,docs)
        val labels=sorted.map(DocumentPicker::typeName)
        assertEquals(listOf(two.id,ten.id),sorted.filter { DocumentPicker.typeName(it)=="PDF" }.map { it.id })
        assertEquals(7,labels.distinct().size)
        assertEquals(7,labels.filterIndexed { i,s -> labels.getOrNull(i-1)!=s }.size)
        val c=open(owner)
        idle()
        text(c.get().window.decorView,"分屏").performClick()
        idle()
        val d=ShadowAlertDialog.getLatestAlertDialog()
        text(d.window!!.decorView,"最近搭配 ▾").performClick()
        idle()
        val menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu()
        assertTrue(menu.menu.performIdentifierAction(DocumentPicker.Order.TYPE.ordinal,0))
        val list=d.listView
        for(i in 0..200) {
            idle()
            if(list.count==sorted.size+labels.distinct().size) break
            Thread.sleep(10)
        }
        assertEquals(sorted.size+labels.distinct().size,list.count)
        val headers=(0 until list.count).filter { !list.adapter.isEnabled(it) }.map {
            all(list.adapter.getView(it,null,list)).filterIsInstance<TextView>().first().text.toString()
        }
        assertEquals(labels.distinct(),headers)
        capture(d.window!!.decorView,"split-by-type")
        d.dismiss()
        c.pause().stop().destroy()
    }

    @Test fun splitRankingBelongsToTheLeftBookAndRestoresDontIncreaseIt() {
        val owner=sample()
        fun note(name:String)=Repo.createNotebook(name,null,Color.BLUE,Template.BLANK,-1,600f,840f)
        val b=note("课堂笔记")
        val c=note("期末复习")
        val d=note("微积分习题集")
        val books=listOf(d,c,b)
        val frequent = DocumentPicker.Order.FREQUENT
        assertEquals(books,frequent.sort(owner,books))
        val controller=open(owner)
        val a=controller.get()
        val root=a.window.decorView
        idle()
        fun picker():android.app.AlertDialog {
            text(root,"分屏").performClick()
            idle()
            return ShadowAlertDialog.getLatestAlertDialog()
        }
        fun choose(name:String) {
            val list=picker().listView
            val i=(0 until list.count).single { j ->
                all(list.adapter.getView(j,null,list)).filterIsInstance<TextView>().any { it.text==name }
            }
            list.performItemClick(list.adapter.getView(i,null,list),i,i.toLong())
            idle()
        }
        fun close() {
            text(root,"分屏").performClick()
            commandFrom(a,"关闭分屏")
        }
        choose(b.name); close()
        choose(b.name); close()
        choose(c.name); close()
        assertEquals(2L,Prefs.splitUses(owner,b.id))
        assertEquals(1L,Prefs.splitUses(owner,c.id))
        assertEquals(listOf(b,c,d),frequent.sort(owner,books))
        assertEquals(books,frequent.sort(d.id,books))
        assertEquals(listOf(c,b,d),DocumentPicker.Order.LAST.sort(owner,books))
        val dialog=picker()
        fun first()=all(dialog.listView.adapter.getView(0,null,dialog.listView)).filterIsInstance<TextView>().first().text.toString()
        assertEquals(c.name,first())
        capture(dialog.window!!.decorView,"split-picker")
        text(dialog.window!!.decorView,"最近搭配 ▾").performClick()
        idle()
        val menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu()
        assertTrue(menu.menu.performIdentifierAction(frequent.ordinal, 0))
        idle()
        assertEquals(b.name,first())
        text(dialog.window!!.decorView,"常用优先 ▾").performClick()
        idle()
        val orders = org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu()
        val modified=DocumentPicker.Order.MODIFIED
        assertTrue(orders.menu.performIdentifierAction(modified.ordinal,0))
        idle()
        assertEquals(modified.name,Prefs.splitOrder(owner))
        assertNull(Prefs.splitOrder(d.id))
        assertEquals(Repo.all().filter { it.id!=owner && it.type!=EntryType.FOLDER }.maxBy { it.modified }.name,first())
        dialog.dismiss()
        choose(b.name)
        controller.pause().stop().destroy()
        val restored=open(owner)
        waitForDialog { it.getButton(-1)?.text=="恢复分屏" }.getButton(-1).performClick()
        idle()
        assertEquals(2,all(restored.get().window.decorView).filterIsInstance<InkCanvasView>().count { it.isShown })
        assertEquals(3L,Prefs.splitUses(owner,b.id))
        restored.pause().stop().destroy()
        Prefs.forgetSplitPages(b.id)
        assertEquals(0L,Prefs.splitUses(owner,b.id))
        assertEquals(1L,Prefs.splitUses(owner,c.id))
    }

    @Test fun recentSplitSelectionsAreIndependentAcrossReopensAndExpireToShelfOrder() {
        fun note(name: String) = Repo.createNotebook(name, null, Color.BLUE, Template.BLANK, -1, 600f, 840f)
        val first = note("文件 1")
        val second = note("文件 2")
        val a = note("讲义 A")
        val b = note("讲义 B")
        fun pick(owner: LibEntry, select: LibEntry? = null): String {
            val controller = open(owner.id)
            idle()
            val editor = controller.get()
            val root = editor.window.decorView
            text(root, "分屏").performClick()
            idle()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val list = dialog.listView
            fun title(index: Int) = all(list.adapter.getView(index, null, list))
                .filterIsInstance<TextView>().first().text.toString()
            val top = title(0)
            if (select == null) dialog.dismiss() else {
                val i = (0 until list.count).single { title(it) == select.name }
                assertTrue(list.performItemClick(list.adapter.getView(i, null, list), i, i.toLong()))
                idle()
                text(root, "分屏").performClick()
                commandFrom(editor, "关闭分屏")
            }
            controller.pause().stop().destroy()
            return top
        }
        pick(first, b)
        pick(first, a)
        pick(second, b)
        val newest = note("刚修改的文件")
        assertEquals(a.name, pick(first))
        assertEquals(b.name, pick(second))
        assertEquals(0L, Prefs.splitUses(second.id, a.id))
        val history = App.instance.getSharedPreferences("splitPages", android.content.Context.MODE_PRIVATE)
        val old = System.currentTimeMillis() - java.util.concurrent.TimeUnit.DAYS.toMillis(31)
        history.edit().putLong("${first.id}:last:${b.id}", old)
            .putLong("${first.id}:last:${a.id}", old).apply()
        assertEquals(newest.name, pick(first))
        assertEquals(b.name, pick(second))
        Repo.delete(b.id)
        assertEquals(0L, Prefs.lastSplit(second.id, b.id))
        val remaining = Repo.shelfEntries().filter { it.id != second.id && it.type != EntryType.FOLDER }
            .sortedByDescending { it.modified }
        assertEquals(remaining, DocumentPicker.Order.LAST.sort(second.id, remaining))
    }

    @Test fun splitMenusReplaceOnlyTheOppositeDocumentAndCanSwitchBack() {
        val other = Repo.createNotebook("临时参照",null,Color.BLUE,Template.BLANK,-1,600f,840f)
        val editor = open()
        val a = editor.get()
        val root = a.window.decorView
        val (left,right) = enterSplit(a)
        val owner = left.notebook!!.id
        val book = right.notebook!!.id
        fun pane(id:String) = all(root).filterIsInstance<InkCanvasView>().single { it.isShown && it.notebook?.id == id }
        fun command(button:String,label:String) {
            text(root,button).performClick()
            idle()
            assertFalse(all(panel(a).contentView).filterIsInstance<TextView>().any {
                it.text=="草稿纸" || it.text=="收起草稿纸"
            })
            assertTrue(text(root,"草稿纸").isShown)
            commandFrom(a,label)
        }
        fun change(button:String) {
            command(button,"切换对屏文档")
            val list = ShadowAlertDialog.getLatestAlertDialog().listView
            val i = (0 until list.count).first { pos ->
                all(list.adapter.getView(pos,null,list)).filterIsInstance<TextView>().any { it.text == other.name }
            }
            assertTrue(list.performItemClick(list.adapter.getView(i,null,list),i,i.toLong()))
            idle()
        }
        right.addPageAfter(0)
        assertEquals(1,right.currentPageIndex())
        left.putText(0,null,TextItem("切换前写入",10f,200f,160f,16f,Color.BLACK))
        command("分屏","交换主、副屏位置")
        change("副屏选项")
        assertEquals(1L, Prefs.splitUses(book, other.id))
        assertEquals(0L, Prefs.splitUses(other.id, book))
        assertSame(right,pane(book))
        assertEquals(1,right.currentPageIndex())
        assertEquals(other.id,pane(other.id).notebook!!.id)
        command("副屏选项","换回主屏文档")
        assertSame(right,pane(book))
        assertEquals(1,right.currentPageIndex())
        val original = pane(owner)
        assertTrue(original.notebook!!.pages[0].items.filterIsInstance<TextItem>().any { it.text == "切换前写入" })
        change("分屏")
        assertSame(original,pane(owner))
        assertNotNull(pane(other.id))
        command("分屏","换回副屏文档")
        assertSame(original,pane(owner))
        assertEquals(1,pane(book).currentPageIndex())
        editor.pause().stop().destroy()
    }

    @Test fun splitPickerKeepsSameFileComparisonInTheDedicatedActionOnly() {
        val c=open()
        val a=c.get()
        val root=a.window.decorView
        val (left,right)=enterSplit(a)
        val id=left.notebook!!.id
        val companion=right.notebook!!.id
        fun panes()=all(root).filterIsInstance<InkCanvasView>().filter { it.isShown }
        fun compare(button:String,excluded:String) {
            text(root,button).performClick()
            commandFrom(a,"切换对屏文档")
            val dialog=ShadowAlertDialog.getLatestAlertDialog()
            val list=dialog.listView
            for(i in 0 until list.count) {
                val row=list.adapter.getView(i,null,list)
                assertFalse(all(row).filterIsInstance<TextView>().any { it.text==excluded })
            }
            if(button=="分屏") capture(dialog.window!!.decorView,"comparison-action")
            assertTrue(text(dialog.window!!.decorView,"同文对照").performClick())
            idle()
        }
        left.addPageAfter(0)
        right.addPageAfter(0)
        right.putText(1,null,TextItem("副屏刚写的笔记",24f,64f,190f,16f,Color.BLACK))
        compare("分屏",left.notebook!!.title)
        assertEquals(listOf(id,id),panes().map { it.notebook!!.id })
        val ref=panes().single { it.readOnly }
        ref.scrollToPage(0)
        assertEquals(1,left.currentPageIndex())
        text(root,"分屏").performClick()
        commandFrom(a,"换回副屏文档")
        assertEquals(1,panes().single { it.notebook!!.id==companion }.currentPageIndex())
        compare("副屏选项","课本")
        assertEquals(listOf(companion,companion),panes().map { it.notebook!!.id })
        val editable=panes().single { !it.readOnly }
        val original=panes().single { it.readOnly }
        assertEquals(1,editable.currentPageIndex())
        assertEquals(0,original.currentPageIndex())
        assertEquals("副屏刚写的笔记",(original.notebook!!.pages[1].items.single() as TextItem).text)
        assertTrue(text(root,"副屏加新页").isShown)
        editable.putText(1,null,TextItem("对照时继续书写",24f,110f,190f,16f,Color.BLACK))
        assertEquals(1,original.notebook!!.pages[1].items.size)
        assertEquals(2,editable.notebook!!.pages[1].items.size)
        idle()
        capture(root,"same-file")
        text(root,"副屏选项").performClick()
        commandFrom(a,"换回主屏文档")
        assertEquals(setOf(id,companion),panes().map { it.notebook!!.id }.toSet())
        assertTrue(panes().none { it.readOnly })
        assertSame(editable,panes().single { it.notebook!!.id == companion })
        c.pause().stop().destroy()
        assertEquals(2,Repo.loadNotebook(companion)!!.pages[1].items.size)
    }

    private fun compareHere(a:EditorActivity,secondary:Boolean) {
        text(a.window.decorView,if(secondary) "副屏选项" else "分屏").performClick()
        commandFrom(a,"切换对屏文档")
        text(ShadowAlertDialog.getLatestAlertDialog().window!!.decorView,"同文对照").performClick()
        idle()
    }

    @Test fun secondaryComparisonKeepsEditorThroughSwapCloseUndoAndReopen() {
        val c=open()
        val a=c.get()
        val root=a.window.decorView
        val (old,editor)=enterSplit(a)
        val id=editor.notebook!!.id
        fun panes()=all(root).filterIsInstance<InkCanvasView>().filter { it.isShown }
        fun compare(secondary:Boolean) {
            compareHere(a,secondary)
            assertSame(editor,panes().single { !it.readOnly })
            assertEquals(secondary,panes().first().readOnly)
            assertEquals(secondary,all(root).any { it.isShown && it.contentDescription=="副屏加新页" })
        }
        editor.addPageAfter(0)
        editor.putText(1,null,TextItem("进入对照前",20f,50f,180f,18f,Color.BLACK))
        compare(true)
        assertFalse(old in panes())
        assertEquals(1,editor.currentPageIndex())
        assertTrue(editor.undo.canUndo)
        editor.putText(1,null,TextItem("在副屏写入",20f,100f,180f,18f,Color.BLACK))
        val ref=panes().single { it.readOnly }
        assertEquals(1,ref.notebook!!.pages[1].items.size)
        compare(false)
        assertEquals(0,editor.currentPageIndex())
        assertEquals(1,ref.currentPageIndex())
        assertEquals(2,ref.notebook!!.pages[1].items.size)
        compare(true)
        assertEquals(1,editor.currentPageIndex())
        text(root,"分屏").performClick()
        commandFrom(a,"交换主、副屏位置")
        assertSame(editor,panes().first())
        editor.putText(1,null,TextItem("关闭前写入",20f,150f,180f,18f,Color.BLACK))
        text(root,"关闭分屏").performClick()
        idle()
        assertSame(editor,panes().single())
        assertFalse(editor.readOnly)
        assertEquals(3,editor.notebook!!.pages[1].items.size)
        editor.undoAction()
        assertEquals(2,editor.notebook!!.pages[1].items.size)
        c.pause().stop().destroy()
        assertNull(Prefs.getSplitMemory(id))
        val saved=Repo.loadNotebook(id)!!
        assertEquals(listOf("进入对照前","在副屏写入"),saved.pages[1].items.filterIsInstance<TextItem>().map { it.text })
    }

    @Test fun changingSecondaryAndReturningNeverPromotesAStaleReference() {
        val c=open()
        val a=c.get()
        val root=a.window.decorView
        val (_,editor)=enterSplit(a)
        val third=Repo.createNotebook("第三本",null,Color.BLUE,Template.BLANK,-1,600f,840f)
        fun panes()=all(root).filterIsInstance<InkCanvasView>().filter { it.isShown }
        compareHere(a,true)
        editor.putText(0,null,TextItem("新写入",50f,100f,160f,16f,Color.BLACK))
        text(root,"分屏").performClick()
        commandFrom(a,"切换对屏文档")
        val list=ShadowAlertDialog.getLatestAlertDialog().listView
        val i=(0 until list.count).single { pos ->
            all(list.adapter.getView(pos,null,list)).filterIsInstance<TextView>().any { it.text==third.name }
        }
        list.performItemClick(list.adapter.getView(i,null,list),i,i.toLong())
        idle()
        assertSame(editor,panes().first())
        assertTrue(panes().none { it.readOnly })
        assertEquals(third.id,panes().last().notebook!!.id)
        text(root,"分屏").performClick()
        commandFrom(a,"换回副屏文档")
        assertTrue(panes().first().readOnly)
        assertSame(editor,panes().last())
        assertTrue(panes().all { (it.notebook!!.pages.first().items.single() as TextItem).text=="新写入" })
        c.pause().stop().destroy()
    }

    @Test fun secondaryComparisonRestoresBothPositionsAndAcceptsExcerptsFromMain() {
        val c=open()
        val a=c.get()
        val (_,editor)=enterSplit(a)
        val id=editor.notebook!!.id
        editor.addPageAfter(0)
        editor.addPageAfter(1)
        editor.putText(1,null,TextItem("摘录原文",30f,80f,170f,18f,Color.BLACK))
        editor.scrollToPage(2)
        compareHere(a,true)
        val original=all(a.window.decorView).filterIsInstance<InkCanvasView>().single { it.readOnly && it.isShown }
        original.scrollToPage(1)
        c.pause().stop().destroy()
        val reopened=open(id)
        waitForDialog { it.getButton(-1)?.text=="恢复分屏" }.getButton(-1).performClick()
        idle()
        val root=reopened.get().window.decorView
        val panes=all(root).filterIsInstance<InkCanvasView>().filter { it.isShown }
        val source=panes.first()
        val target=panes.last()
        assertTrue(source.readOnly)
        assertFalse(target.readOnly)
        assertEquals(1,source.currentPageIndex())
        assertEquals(2,target.currentPageIndex())
        text(root,"摘录").performClick()
        idle()
        val area=source.selectionScreenRect(InkCanvasView.Selection(1,listOf(ImageItem("frame",RectF(10f,50f,300f,140f)))))
        pull(source,area.left,area.top,area.width(),area.height())
        text(root,"完成摘录").performClick()
        for(n in 0..200) {
            idle()
            if(target.notebook!!.pages[2].items.isNotEmpty()) break
            Thread.sleep(10)
        }
        assertTrue(target.notebook!!.pages[2].items.single() is ImageItem)
        assertTrue(source.notebook!!.pages[2].items.isEmpty())
        reopened.pause().stop().destroy()
        assertTrue(Repo.loadNotebook(id)!!.pages[2].items.single() is ImageItem)
    }

    @Test fun editorContinuedExcerptInsertsOneImageOnFirstSheetWithBothSources() = joinedEditorExcerpt(manual = true)
    @Test fun editorAutoJoinsSeparateBoxesAfterPageTurnWithBothSources() = joinedEditorExcerpt(manual = false)

    private fun joinedEditorExcerpt(manual: Boolean) {
        val c=open()
        val root=c.get().window.decorView
        idle()
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        val pages=cv.notebook!!.pages
        cv.addPageAfter(0)
        cv.putText(1,null,TextItem("第二页",60f,80f,160f,15f,Color.BLACK))
        cv.scrollToPage(0)
        text(root,"摘录").performClick()
        idle()
        fun select(index:Int) {
            val area=cv.selectionScreenRect(InkCanvasView.Selection(index,listOf(ImageItem("bounds",RectF(42f,40f,400f,182f)))))
            pull(cv,area.left,area.top,area.width(),area.height())
        }
        select(0)
        if (manual) {
            text(root,"跨页续选").performClick()
            idle()
            assertEquals(1,cv.currentPageIndex())
            text(root,"撤回首段").performClick()
            idle()
            assertEquals(0,cv.currentPageIndex())
            select(0)
            text(root,"跨页续选").performClick()
        } else cv.nextPage(false)
        idle()
        select(1)
        if (!manual) {
            assertTrue(text(root,"已自动拼接 · 第 1、2 页").isShown)
            assertTrue(text(root,"只留本段").isShown)
        }
        text(root,"完成摘录").performClick()
        for(n in 0..200) {
            idle()
            if(pages.first().items.any { it is ImageItem }) break
            Thread.sleep(10)
        }
        val image=pages.first().items.filterIsInstance<ImageItem>().single()
        assertEquals(0,cv.currentPageIndex())
        assertEquals(pages.map { it.id },Knowledge.sourceParts(JSONObject(image.meta).getJSONObject("source")).map { it.getString("page") })
        assertTrue(pages[1].items.none { it is ImageItem })
        cv.undoAction()
        assertTrue(pages.first().items.none { it is ImageItem })
        c.pause().stop().destroy()
    }

    @Test fun changingMainFromReadOnlyReferenceKeepsOriginalAndReturnsToComparison() {
        val owner = sample()
        val other = Repo.createNotebook("临时画布",null,Color.BLUE,Template.BLANK,-1,600f,840f,isInfinite=true)
        val c = open(owner)
        val a = c.get()
        val root = a.window.decorView
        idle()
        fun panes() = all(root).filterIsInstance<InkCanvasView>().filter { it.isShown }
        text(root,"分屏").performClick()
        idle()
        text(ShadowAlertDialog.getLatestAlertDialog().window!!.decorView,"同文对照").performClick()
        idle()
        panes().single { !it.readOnly }.putText(0,null,TextItem("最新批注",20f,80f,150f,20f,Color.BLUE))
        text(root,"副屏选项").performClick()
        commandFrom(a,"切换对屏文档")
        val list = ShadowAlertDialog.getLatestAlertDialog().listView
        val index = (0 until list.count).first { pos ->
            all(list.adapter.getView(pos,null,list)).filterIsInstance<TextView>().any { it.text == other.name }
        }
        list.performItemClick(list.adapter.getView(index,null,list),index,index.toLong())
        idle()
        assertEquals(setOf(owner,other.id),panes().map { it.notebook!!.id }.toSet())
        val original = panes().single { it.notebook!!.id == owner }
        assertFalse(original.readOnly)
        assertTrue(original.notebook!!.pages.first().items.filterIsInstance<TextItem>().any { it.text == "最新批注" })
        text(root,"副屏选项").performClick()
        commandFrom(a,"换回主屏文档")
        assertEquals(2,panes().size)
        assertTrue(panes().all { it.notebook!!.id == owner })
        assertEquals(1,panes().count { it.readOnly })
        c.pause().stop().destroy()
    }

    @Test fun splitAndNotebookPickerSwitchWithoutTakingSpaceFromTheCanvas() {
        val other = Repo.createNotebook("课堂草稿", null, 0xff355270.toInt(), Template.LINED, -1, 600f, 840f)
        val c = open()
        val a = c.get()
        val root = a.window.decorView
        idle()
        fun choose(name: String) {
            idle()
            val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            val list = dialog.listView
            val position = (0 until list.count).first { i ->
                val row = list.adapter.getView(i, null, list)
                all(row).filterIsInstance<TextView>().any { it.text == name }
            }
            assertTrue(list.adapter.isEnabled(position))
            assertTrue(list.performItemClick(list.adapter.getView(position, null, list), position, position.toLong()))
            idle()
        }
        fun notebooks() = all(root).filterIsInstance<InkCanvasView>().filter { it.isShown }.map { it.notebook!!.id }
        text(root, "分屏").performClick()
        choose("课堂草稿")
        assertEquals(2, notebooks().size)
        assertTrue(other.id in notebooks())
        val header = all(root).filterIsInstance<NotebookHeader>().single()
        assertEquals("高等数学 · 微积分", header.title.text.toString())
        val secondary = text(root, "课堂草稿")
        capture(root, "split")
        text(root, "文件").performClick()
        idle()
        val file = panel(a)
        text(file.contentView, "当前笔记 · 课堂草稿")
        (text(file.contentView, "重命名").parent.parent as View).performClick()
        idle()
        val rename = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        val edit = all(rename.window!!.decorView).filterIsInstance<android.widget.EditText>().single()
        assertEquals("课堂草稿", edit.text.toString())
        edit.setText("课堂练习")
        rename.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        idle()
        assertEquals("课堂练习", (secondary as TextView).text.toString())
        assertEquals("高等数学 · 微积分", header.title.text.toString())
        header.title.performClick()
        idle()
        val primary = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        assertEquals("高等数学 · 微积分", all(primary.window!!.decorView)
            .filterIsInstance<android.widget.EditText>().single().text.toString())
        primary.dismiss()
        idle()
        text(root, "分屏").performClick()
        idle()
        val menu = panel(a)
        val close = text(menu.contentView, "关闭分屏")
        (close.parent.parent as View).performClick()
        idle()
        assertEquals(1, notebooks().size)
        assertFalse(other.id in notebooks())
        val initialHeight = all(root).filterIsInstance<InkCanvasView>().single { it.isShown }.height
        selectSettings(root,"打开或新建笔记")
        choose("课堂练习")
        assertEquals(listOf(other.id), notebooks())
        assertEquals("课堂练习", header.title.text.toString())
        assertEquals(initialHeight, all(root).filterIsInstance<InkCanvasView>().single { it.isShown }.height)
        assertFalse(all(root).filterIsInstance<TextView>().any { it.isShown && it.text == "高等数学 · 微积分" })
        selectSettings(root,"打开或新建笔记")
        val list = ShadowAlertDialog.getLatestAlertDialog().listView
        val opened = (0 until list.count).map { index ->
            all(list.adapter.getView(index,null,list)).filterIsInstance<TextView>().map { it.text.toString() }
        }.filter { "已打开" in it }
        assertTrue("课堂练习" in opened.single())
        choose("高等数学 · 微积分")
        assertEquals("高等数学 · 微积分", header.title.text.toString())
        assertEquals(initialHeight, all(root).filterIsInstance<InkCanvasView>().single { it.isShown }.height)
        assertFalse(all(root).filterIsInstance<TextView>().any { it.text == "×" && it.isShown })
        c.pause().stop().destroy()
    }

    private fun overview(root:View):PageOverviewDialog {
        val grid = all(root).single { it.contentDescription=="页面管理（长按跳转页码）" }
        if (grid.isShown) grid.performClick()
        else all(root).single { it.isShown && it.contentDescription?.startsWith("页面总览，当前 ") == true }.performClick()
        idle()
        return org.robolectric.shadows.ShadowDialog.getLatestDialog() as PageOverviewDialog
    }

    @Test fun readingJumpSearchAndReturnKeepTheOriginalViewport() {
        val book=Repo.loadNotebook(sample())!!
        repeat(5) { book.pages.add(Page(notes=if(it==1 || it==3) "植物学" else "")) }
        Repo.saveNotebook(book)
        val c=open(book.id)
        val a=c.get()
        val root=a.window.decorView
        idle()
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        val shortcuts=all(root).filterIsInstance<ReadingTools>().single()
        cv.restorePosition(InkCanvasView.ViewPosition(book.pages[0].id, 256f, 372f, 1.6f))
        idle()
        val from=cv.viewPosition()!!
        shortcuts.jump(3)
        idle()
        assertEquals(3,cv.currentPageIndex())
        assertFalse(all(root).filterIsInstance<TextView>().any { it.isShown && it.text.startsWith("回到第") })
        text(root,"阅读").performClick()
        commandFrom(a,"回到第 1 页")
        idle()
        assertEquals(from.zoom,cv.zoomRatio(),.01f)
        assertEquals(from.y,cv.viewPosition()!!.y,.2f)

        text(root,"阅读").performClick()
        commandFrom(a,"在文档中搜索")
        val dlg=studyDialog("搜索")
        val box=dlg.window!!.decorView
        val list=all(box).filterIsInstance<android.widget.ListView>().single()
        all(box).filterIsInstance<android.widget.EditText>().single().setText("植物学")
        dlg.getButton(-1).performClick()
        waitForDialog { it===dlg && list.count==2 }
        list.performItemClick(list.adapter.getView(0,null,list),0,0L)
        idle()
        assertEquals(2,cv.currentPageIndex())
        text(root,"下一个搜索结果").performClick()
        idle()
        assertEquals(4,cv.currentPageIndex())
        text(root,"2/2")
        capture(root,"search-results")
        text(root,"上一个搜索结果").performClick()
        assertEquals(2,cv.currentPageIndex())
        assertFalse(all(root).filterIsInstance<TextView>().any { it.isShown && it.text.startsWith("回到第") })
        text(root,"阅读").performClick()
        commandFrom(a,"回到第 1 页")
        idle()
        assertEquals(from.pageId,cv.viewPosition()!!.pageId)
        shortcuts.search()
        val again=studyDialog("搜索")
        assertEquals("植物学",all(again.window!!.decorView).filterIsInstance<android.widget.EditText>().single().text.toString())
        again.dismiss()
        c.pause().stop().destroy()
    }

    @Test fun mainPageJumpIsVisibleAndKeepsReturnInTheReadingMenu() {
        Prefs.putInt("toolDock",2)
        val c=open()
        val root=c.get().window.decorView
        idle()
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        cv.addPageAfter(0)
        val number = all(root).filterIsInstance<TextView>().single { it.isShown && it.contentDescription == "页面总览，当前 2 / 2，长按跳转页码" }
        assertEquals("2 / 2", number.text.toString())
        assertTrue((number.parent as View).width <= 86)
        assertFalse(all(root).any { it.isShown && it.contentDescription in listOf("上一页","下一页","书签标记（长按命名）") })
        number.performClick()
        idle()
        val dialog=org.robolectric.shadows.ShadowDialog.getLatestDialog() as PageOverviewDialog
        val panel=dialog.window!!.decorView
        val input=all(panel).filterIsInstance<android.widget.EditText>().single()
        val slider = all(panel).filterIsInstance<android.widget.SeekBar>().single()
        assertTrue(input.isShown)
        assertEquals(1, slider.max)
        assertEquals(1, slider.progress)
        input.setText("3")
        text(panel,"跳转").performClick()
        idle()
        assertTrue(dialog.isShowing)
        assertNotNull(input.error)
        assertEquals(1,cv.currentPageIndex())
        input.setText("1")
        assertEquals(0, slider.progress)
        text(panel,"跳转").performClick()
        idle()
        assertFalse(dialog.isShowing)
        assertEquals(0,cv.currentPageIndex())
        number.performLongClick()
        idle()
        val quick=ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(text(quick.window!!.decorView, "添加书签").isShown)
        quick.dismiss()
        idle()
        assertFalse(all(root).filterIsInstance<TextView>().any { it.isShown && it.text.startsWith("回到第") })
        cv.addPageAfter(0)
        idle()
        text(root,"阅读").performClick()
        commandFrom(c.get(),"回到第 3 页")
        idle()
        assertEquals(2,cv.currentPageIndex())
        text(root,"页面").performClick()
        commandFrom(c.get(),"跳转页码")
        text(ShadowAlertDialog.getLatestAlertDialog().window!!.decorView,"首页 (1)").performClick()
        idle()
        assertEquals(0,cv.currentPageIndex())
        c.pause().stop().destroy()
    }

    @Test fun overviewExportsOnlyChosenBookmarksAndCanUndoWithoutClosing() {
        val nb=Repo.loadNotebook(sample())!!
        repeat(4) { nb.pages.add(Page(bookmarked=it==0 || it==3)) }
        Repo.saveNotebook(nb)
        val c=open(nb.id)
        val a=c.get()
        idle()
        val dialog=overview(a.window.decorView)
        val root=dialog.window!!.decorView
        val cv=all(a.window.decorView).filterIsInstance<InkCanvasView>().single()
        text(root,"书签大纲 (2)").performClick()
        text(root,"多选").performClick()
        text(root,"全选书签页").performClick()
        idle()
        text(root,"导出 PDF").performClick()
        assertArrayEquals(intArrayOf(1,4),EditorActivity::class.java.getDeclaredField("pendingRange").run {
            isAccessible=true
            get(a) as IntArray
        })
        text(root,"删除所选").performClick()
        studyDialog("删除选中的 2 页？").getButton(-1).performClick()
        idle()
        assertEquals(3,cv.pageCount)
        capture(root,"overview-undo")
        text(root,"已删除 2 页  ·  撤销").performClick()
        idle()
        assertTrue(dialog.isShowing)
        assertEquals(nb.pages.map { it.id },cv.notebook!!.pages.map { it.id })
        assertEquals(2,all(root).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().single().adapter!!.itemCount)
        dialog.dismiss()
        c.pause().stop().destroy()
    }

    @Test fun compareMenuSeparatesSwitchingTheWriterFromRefreshingTheReference() {
        val c=open()
        val a=c.get()
        val root=a.window.decorView
        idle()
        text(root,"分屏").performClick()
        idle()
        text(ShadowAlertDialog.getLatestAlertDialog().window!!.decorView,"同文对照").performClick()
        idle()
        fun panels()=all(root).filterIsInstance<InkCanvasView>().filter { it.isShown }
        val editor=panels().single { !it.readOnly }
        val ref=panels().single { it.readOnly }
        val size=ref.notebook!!.pages.first().items.size
        editor.putText(0,null,TextItem("新批注",10f,10f,120f,18f,Color.BLACK))
        text(root,"分屏").performClick()
        idle()
        capture(panel(a).contentView,"compare-menu")
        commandFrom(a,"切换编辑侧")
        assertSame(editor,panels().last())
        assertTrue(editor.undo.canUndo)
        assertEquals(size,ref.notebook!!.pages.first().items.size)
        text(root,"副屏选项").performClick()
        commandFrom(a,"刷新原文")
        assertEquals(size+1,ref.notebook!!.pages.first().items.size)
        editor.undoAction()
        assertEquals(size,editor.notebook!!.pages.first().items.size)
        assertEquals(size+1,ref.notebook!!.pages.first().items.size)
        editor.addPageAfter(0)
        idle()
        text(root,"分屏").performClick()
        commandFrom(a,"切换编辑侧")
        assertSame(editor,panels().first())
        assertEquals(1,editor.currentPageIndex())
        assertEquals(0,ref.currentPageIndex())
        assertEquals(1,ref.pageCount)
        c.pause().stop().destroy()
    }

    @Test fun saveFailureStaysVisibleUntilRetryAndOldTrashUndoCannotRestoreNewerDeletion() {
        val id=sample()
        val c=open(id)
        val root=c.get().window.decorView
        idle()
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        cv.putText(0,null,TextItem("未保存的文字",10f,10f,120f,18f,Color.BLACK))
        val ids=listOf(id)
        val batch=Repo.moveToTrash(ids)
        c.pause().resume()
        idle()
        val retry=text(root,"笔记未保存 · 点击重试")
        assertTrue(Repo.undoTrash(ids,batch))
        retry.performClick()
        assertFalse(retry.isShown)
        assertEquals("未保存的文字",(Repo.loadNotebook(id)!!.pages.first().items.last() as TextItem).text)
        c.pause().stop().destroy()
        val first=Repo.moveToTrash(ids)
        Repo.restoreFromTrash(ids)
        val second=Repo.moveToTrash(ids)
        assertFalse(Repo.undoTrash(ids,first))
        assertNull(Repo.getActive(id))
        assertTrue(Repo.undoTrash(ids,second))
    }

    @Test fun multiPageDeleteCombinesTapsAndRangesAndUndoesAsOneEdit() {
        val nb=Repo.loadNotebook(sample())!!
        for(i in 2..12) nb.pages.add(Page(bookmarked=i==2 || i==7,bookmarkLabel="习题 $i").apply {
            items.add(TextItem("第 $i 讲",50f,48f,300f,24f,0xff12685f.toInt()))
        })
        Repo.saveNotebook(nb)
        val ids=nb.pages.map { it.id }
        val c=open(nb.id)
        idle()
        val editor=c.get().window.decorView
        val cv=all(editor).filterIsInstance<InkCanvasView>().single()
        cv.scrollToPage(6)
        val dialog=overview(editor)
        val root=dialog.window!!.decorView
        val list=all(root).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().single()
        text(root,"多选").performClick()
        idle()
        assertFalse(text(root,"删除所选").isEnabled)
        val one=list.findViewHolderForAdapterPosition(0)!!.itemView
        all(one).single { it.contentDescription=="第 1 页，未选中" }.performClick()
        idle()
        text(root,"已选 1 页")
        text(root,"按页码").performClick()
        val input=studyDialog("选中")
        val field=all(input.window!!.decorView).filterIsInstance<android.widget.EditText>().single()
        field.setText("1-15")
        input.getButton(-1).performClick()
        assertTrue(input.isShowing)
        assertNotNull(field.error)
        field.setText("2-4，4、6,10")
        input.getButton(-1).performClick()
        idle()
        text(root,"已选 6 页")
        for(i in 0..10) { Thread.sleep(10);idle() }
        capture(root,"multi-pages")
        text(root,"删除所选").performClick()
        val cancel=studyDialog("删除选中的 6 页？")
        capture(cancel.window!!.decorView,"confirm-pages")
        cancel.getButton(-2).performClick()
        idle()
        assertEquals(ids,cv.notebook!!.pages.map { it.id })
        text(root,"已选 6 页")
        text(root,"删除所选").performClick()
        studyDialog("删除选中的 6 页？").getButton(-1).performClick()
        idle()
        val kept=listOf(4,6,7,8,10,11).map { ids[it] }
        assertEquals(kept,cv.notebook!!.pages.map { it.id })
        assertEquals(6,list.adapter!!.itemCount)
        assertEquals(1,cv.currentPageIndex())
        dialog.dismiss()
        cv.undoAction()
        assertEquals(ids,cv.notebook!!.pages.map { it.id })
        assertEquals(6,cv.currentPageIndex())
        cv.redoAction()
        assertEquals(kept,cv.notebook!!.pages.map { it.id })
        c.pause().stop().destroy()
        assertEquals(kept,Repo.loadNotebook(nb.id)!!.pages.map { it.id })
    }

    @Test fun batchDeleteOnlyTouchesFilteredBookmarksAndKeepsOnePageWhenAllAreRemoved() {
        val nb=Repo.loadNotebook(sample())!!
        repeat(7) { nb.pages.add(Page(bookmarked=it==2 || it==5)) }
        Repo.saveNotebook(nb)
        val c=open(nb.id)
        idle()
        val editor=c.get().window.decorView
        val cv=all(editor).filterIsInstance<InkCanvasView>().single()
        val dialog=overview(editor)
        val root=dialog.window!!.decorView
        text(root,"书签大纲 (2)").performClick()
        idle()
        text(root,"多选").performClick()
        idle()
        text(root,"全选书签页").performClick()
        text(root,"删除所选").performClick()
        studyDialog("删除选中的 2 页？").getButton(-1).performClick()
        idle()
        val remaining=nb.pages.filterNot { it.bookmarked }.map { it.id }
        assertEquals(remaining,cv.notebook!!.pages.map { it.id })
        text(root,"全部页面").performClick()
        idle()
        text(root,"多选").performClick()
        text(root,"全选").performClick()
        text(root,"删除所选").performClick()
        studyDialog("删除选中的 6 页？").getButton(-1).performClick()
        idle()
        assertTrue(cv.notebook!!.pages.single().items.isEmpty())
        dialog.dismiss()
        cv.undoAction()
        assertEquals(remaining,cv.notebook!!.pages.map { it.id })
        cv.undoAction()
        assertEquals(nb.pages.map { it.id },cv.notebook!!.pages.map { it.id })
        c.pause().stop().destroy()
    }

    @Test fun batchDeleteWorkbookPagesSurvivesRescansReopenAndUndo() {
        val nb=Repo.loadNotebook(sample())!!
        for(i in 0..3) nb.pages.first().items[i].meta=Study.update(JSONObject(),Study.Kind.WRONG,
            JSONObject().put("question","习题 ${i+1}"))
        Repo.saveNotebook(nb)
        val wb=WrongBooks.prepare(Study.scan(Study.Kind.WRONG),nb.id).book
        val c=open(wb.id)
        idle()
        val cv=all(c.get().window.decorView).filterIsInstance<InkCanvasView>().single()
        fun checkTitles(vararg titles:String) {
            assertTrue(c.get().saveStudyBook(cv.notebook!!))
            val shelf=Study.scan(Study.Kind.WRONG)
            assertEquals(titles.toList(),shelf.questions[nb.id].orEmpty().map { it.title })
            assertFalse(WrongBooks.prepare(shelf,nb.id).changed)
        }
        assertTrue(cv.deletePages(setOf(0,2)))
        checkTitles("习题 2","习题 4")
        assertTrue(cv.deletePages(setOf(0)))
        checkTitles("习题 4")
        cv.undoAction()
        checkTitles("习题 2","习题 4")
        cv.undoAction()
        checkTitles("习题 1","习题 2","习题 3","习题 4")
        cv.redoAction()
        checkTitles("习题 2","习题 4")
        assertTrue(cv.deletePages(setOf(0,1)))
        checkTitles()
        c.pause().stop().destroy()
        assertEquals(nb.id,WrongBooks.source(Repo.loadNotebook(wb.id)!!))
        assertTrue(Study.scan(Study.Kind.WRONG).wrongDeck().isEmpty())
        assertEquals(4,Repo.loadNotebook(nb.id)!!.pages.first().items.count { it.meta.contains("wrongQuestion") })
        val deleted=Study.scan(Study.Kind.WRONG)
        assertEquals(4,deleted.removedSources.size)
        val explicit=deleted.removedSources[2]
        assertTrue(WrongBooks.prepare(deleted,nb.id,target=explicit.key).changed)
        val restored=Study.scan(Study.Kind.WRONG)
        assertEquals(explicit.key,restored.wrongDeck().single().key)
        assertEquals(3,restored.removedSources.size)
    }

    @Test fun pageOverviewKeepsTheRightThumbnailAndPageAfterFastScrollingAndFiltering() {
        val id = sample()
        val book = Repo.loadNotebook(id)!!
        repeat(69) { book.pages.add(Page()) }
        val target = book.pages.last()
        target.bookmarked = true
        target.bookmarkLabel = "最后一页"
        target.bgColor = Color.CYAN
        Repo.saveNotebook(book)
        val c = open(id)
        idle()
        val editor = c.get().window.decorView
        text(editor, "页面").performClick()
        commandFrom(c.get(), "页面总览")
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog() as PageOverviewDialog
        val root = dialog.window!!.decorView
        val list = all(root).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().single()
        for (index in listOf(45, 0, 69, 26)) {
            list.scrollToPosition(index)
            idle()
        }
        text(root, "书签大纲 (1)").performClick()
        idle()
        assertEquals(1, list.adapter!!.itemCount)
        val cell = list.findViewHolderForAdapterPosition(0)!!.itemView
        val image = all(cell).filterIsInstance<ImageView>().first { it.tag != null }
        assertTrue(image.tag.toString().startsWith(target.id))
        for (i in 0..200) {
            idle()
            if (image.drawable is android.graphics.drawable.BitmapDrawable) break
            Thread.sleep(10)
        }
        val bitmap = (image.drawable as android.graphics.drawable.BitmapDrawable).bitmap
        assertEquals(Color.CYAN, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
        assertTrue((image.parent as View).performClick())
        idle()
        assertFalse(dialog.isShowing)
        val canvas = all(editor).filterIsInstance<InkCanvasView>().first()
        assertEquals(69, canvas.currentPageIndex())
        c.pause().stop().destroy()
    }

    @Test fun jumpToParentFromShelfSearchAndUndoTrash() {
        val folder=Repo.createFolder("资料集",null)
        val file=Repo.createMarkdown("极限练习",folder.id,"A")
        Repo.createMarkdown("课后作业",folder.id,"B")
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val a=c.get()
        val root=a.window.decorView
        idle()
        val search=all(root).filterIsInstance<android.widget.EditText>().single { it.hint=="搜索书架" }
        search.setText("极限练习")
        idle()
        LibraryActivity::class.java.getDeclaredMethod("showEntryInfoDialog",LibEntry::class.java).apply {
            isAccessible=true
            invoke(a,file)
        }
        studyDialog("打开所在文件夹").getButton(-3).performClick()
        idle()
        assertTrue(search.text.isEmpty())
        text(root,"课后作业")
        val grid=all(root).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().first()
        assertNotNull((0 until grid.childCount).map { grid.getChildAt(it) }.single { child ->
            all(child).filterIsInstance<TextView>().any { it.text == file.name }
        }.foreground)
        LibraryActivity::class.java.getDeclaredMethod("moveEntriesToTrash",List::class.java).apply {
            isAccessible=true
            invoke(a,listOf(file.id))
        }
        idle()
        assertNull(Repo.getActive(file.id))
        text(root,"撤销").performClick()
        idle()
        assertEquals(folder.id,Repo.getActive(file.id)?.parentId)
        c.pause().stop().destroy()
    }

    @Test fun refiningShelfSearchAndClearingItShowsCurrentResults() {
        Repo.createMarkdown("几何一",null,"A")
        Repo.createMarkdown("几何二",null,"B")
        val editor=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        idle()
        val root=editor.get().window.decorView
        val search=all(root).filterIsInstance<android.widget.EditText>().single { it.hint=="搜索书架" }
        fun query(term:String):Set<String> {
            search.setText(term)
            idle()
            return all(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toSet()
        }
        assertTrue(query("几").containsAll(listOf("几何一","几何二")))
        val adapter = all(root).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().first().adapter!!
        var resets = 0
        adapter.registerAdapterDataObserver(object : androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
            override fun onChanged() { resets++ }
        })
        assertTrue(query("几何").containsAll(listOf("几何一","几何二")))
        val second=query("几何二")
        assertTrue("几何二" in second && "几何一" !in second)
        assertTrue("搜索「几何二」" in second)
        assertTrue("没有找到匹配项" in query("几何三"))
        assertTrue(query("几何").containsAll(listOf("几何一","几何二")))
        assertEquals(0, resets)
        assertTrue(query("").containsAll(listOf("几何一","几何二")))
        editor.pause().stop().destroy()
    }

    @Test fun shelfSelectionIsLocalAndLongMarkdownOnlyLoadsAPreview() {
        sample()
        val longLine = "摘录开头" + "文字".repeat(30_000)
        Repo.createMarkdown("长文", null, longLine)
        val c = Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val root = c.get().window.decorView
        idle()
        val list = all(root).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().first()
        text(root, "选择").performClick()
        idle()
        var resets = 0
        val observer = object : androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
            override fun onChanged() { resets++ }
        }
        list.adapter!!.registerAdapterDataObserver(observer)
        val cell = list.findViewHolderForAdapterPosition(0)!!.itemView
        assertTrue(all(cell).first { it is android.widget.FrameLayout && it.isClickable }.performClick())
        idle()
        assertTrue(text(root, "已选 1 项").isShown)
        assertEquals(0, resets)
        text(root, "全选").performClick()
        idle()
        assertTrue(text(root, "取消全选").isShown)
        assertEquals(0, resets)
        list.adapter!!.unregisterAdapterDataObserver(observer)
        fun preview() = all(root).filterIsInstance<TextView>().firstOrNull { it.text.startsWith("摘录开头") }
        for (i in 0..100) {
            idle()
            if (preview() != null) break
            Thread.sleep(10)
        }
        assertTrue(preview()!!.text.length <= 1024)
        assertEquals(longLine, Repo.mdFile(Repo.search("长文").single().id).readText())
        c.pause().stop().destroy()
    }

    @Test fun wideShelf() = checkShelf("wide")
    @Test @Config(qualifiers="w360dp-h720dp-port-mdpi") fun narrowShelf() = checkShelf("narrow")

    private fun motion(v: View, what: Int, x: Float, y: Float) {
        val time=android.os.SystemClock.uptimeMillis()
        val event=MotionEvent.obtain(time,time,what,x,y,0)
        v.dispatchTouchEvent(event)
        event.recycle()
        idle()
    }
    private fun enterSplit(a:EditorActivity):Pair<InkCanvasView,InkCanvasView> {
        val root=a.window.decorView
        val id=Repo.createNotebook("课本",null,0xff246e66.toInt(),Template.LINED,-1,600f,840f).id
        idle()
        text(root,"分屏").performClick()
        idle()
        val list=ShadowAlertDialog.getLatestAlertDialog().listView
        val i=(0 until list.count).first { pos ->
            all(list.adapter.getView(pos,null,list)).filterIsInstance<TextView>().any { it.text=="课本" }
        }
        assertTrue(list.performItemClick(list.adapter.getView(i,null,list),i,i.toLong()))
        idle()
        val panels=all(root).filterIsInstance<InkCanvasView>().filter { it.isShown }
        assertEquals(2,panels.size)
        return panels.first { it.notebook!!.id!=id } to panels.first { it.notebook!!.id==id }
    }
    private fun commandFrom(a:EditorActivity,label:String) {
        idle()
        val t=text(panel(a).contentView,label)
        assertTrue((t.parent.parent as View).performClick())
        idle()
    }
    private fun moveTo(source:InkCanvasView,target:InkCanvasView,cancel:Boolean=false) {
        val r=source.selectionScreenRect(source.selection!!)
        val dest=target.originIn(source)
        val x=dest.x+target.width*.51f
        val y=dest.y+target.height*.37f
        motion(source,0,r.centerX(),r.centerY())
        motion(source,2,x,y)
        motion(source,if(cancel) 3 else 1,x,y)
    }

    private fun dragExcerpt(root: View, source: InkCanvasView, target: InkCanvasView) {
        val selected = source.selection!!
        val rect = source.selectionScreenRect(selected)
        val start = source.originIn(root)
        val end = target.originIn(root)
        val sx = start.x + rect.left + rect.width()*.34f
        val sy = start.y + rect.centerY()
        val tx = end.x + target.width*.42f
        val ty = end.y + target.height*.29f
        val frames = System.getenv("INKNOTE_CAPTURE_DRAG") == "1"
        fun frame(n: Int) {
            if (frames) capture(root,"drag-"+n.toString().padStart(3,'0'))
        }
        frame(0)
        motion(root,MotionEvent.ACTION_DOWN,sx,sy)
        val steps = if (frames) 90 else 20
        for (step in 1..steps) {
            val t = step.toFloat()/steps
            val f = t*t*(3f-2f*t)
            motion(root,MotionEvent.ACTION_MOVE,sx+(tx-sx)*f,sy+(ty-sy)*f)
            assertSame(selected,source.selection)
            assertNull(target.selection)
            frame(step)
        }
        motion(root,MotionEvent.ACTION_UP,tx,ty)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
        val placed = target.selectionScreenRect(target.selection!!)
        assertEquals(tx-end.x, placed.left + placed.width()*.34f, 1f)
        assertEquals(ty-end.y, placed.centerY(), 1f)
        frame(steps+1)
    }
    @Test fun continuousWritingSavesBeforeTheUserPauses() {
        Prefs.stylusOnly = false
        val id = sample()
        val c = open(id)
        idle()
        val view = all(c.get().window.decorView).filterIsInstance<InkCanvasView>().first()
        val items = view.notebook!!.pages.first().items
        val count = items.size
        val main = Shadows.shadowOf(android.os.Looper.getMainLooper())
        repeat(13) { i ->
            motion(view, MotionEvent.ACTION_DOWN, 420f, 380f + i * 10)
            motion(view, MotionEvent.ACTION_UP, 475f, 380f + i * 10)
            main.idleFor(java.time.Duration.ofMillis(1000))
        }
        assertEquals(count + 13, items.size)
        App.saveExec.submit {}.get(10, java.util.concurrent.TimeUnit.SECONDS)
        idle()
        assertTrue(Repo.loadNotebook(id)!!.pages.first().items.size >= count + 12)
        c.pause().stop().destroy()
        assertEquals(count + 13, Repo.loadNotebook(id)!!.pages.first().items.size)
    }

    @Test fun completingAnExcerptDuringAFingerStrokeKeepsBothEdits() {
        Prefs.stylusOnly = false
        val c = open()
        val root = c.get().window.decorView
        idle()
        val view = all(root).filterIsInstance<InkCanvasView>().first()
        val page = view.notebook!!.pages.first()
        val count = page.items.size
        val tool = view.tool
        text(root, "插入").performClick()
        commandFrom(c.get(), "框选摘录")
        idle()
        motion(view, 0, 270f, 121f)
        motion(view, 2, 520f, 215f)
        motion(view, 1, 520f, 215f)
        text(root, "完成摘录").performClick()
        motion(view, 0, 380f, 450f)
        motion(view, 2, 470f, 452f)
        val dir = Repo.notebookDir(view.notebook!!.id)
        for (i in 0..200) {
            idle()
            if (dir.listFiles()?.any { it.name.startsWith("crop_") && it.length() > 0 } == true) break
            Thread.sleep(10)
        }
        idle()
        motion(view, 1, 550f, 460f)
        val main = Shadows.shadowOf(android.os.Looper.getMainLooper())
        for (i in 0..120) {
            main.idleFor(java.time.Duration.ofMillis(80))
            if (page.items.size >= count + 2) break
            Thread.sleep(10)
        }
        assertEquals(tool, view.tool)
        assertEquals(count + 2, page.items.size)
        assertTrue(page.items[count] is Stroke)
        assertTrue(page.items.last() is ImageItem)
        view.undoAction()
        assertTrue(page.items.last() is Stroke)
        view.undoAction()
        assertEquals(count, page.items.size)
        c.pause().stop().destroy()
    }

    @Test fun idleEditorDoesNotRewriteAnUnchangedBookOnPause() {
        val c = open()
        idle()
        val generation = Repo.libraryGeneration.get()
        c.pause()
        assertEquals(generation, Repo.libraryGeneration.get())
        c.stop().destroy()
    }

    @Test fun eachPaneRestoresItsOwnToolAndLinkedToolsReturnTogether() {
        Prefs.stylusOnly = false
        Prefs.putInt("autoPen", 1)
        Prefs.splitIndependentTools = true
        val c = open()
        val root = c.get().window.decorView
        val (left, right) = enterSplit(c.get())
        fun pick(glyph: ToolGlyph) {
            all(root).filterIsInstance<ToolButtonView>().first { it.glyph == glyph && it.isShown }.performClick()
            idle()
        }
        fun tap(view: InkCanvasView) {
            motion(view, MotionEvent.ACTION_DOWN, 200f, 410f)
            motion(view, MotionEvent.ACTION_UP, 200f, 410f)
        }
        pick(ToolGlyph.HIGHLIGHTER)
        text(root,"添加文字").performClick()
        idle()
        assertEquals("TEXT",right.tool.name)
        assertEquals("PEN",left.tool.name)
        text(root,"添加文字").performClick()
        idle()
        assertEquals("HIGHLIGHTER",right.tool.name)
        pick(ToolGlyph.ERASER)
        tap(left)
        pick(ToolGlyph.ERASER)
        tap(right)
        assertEquals("HIGHLIGHTER", right.tool.name)
        assertEquals("ERASER", left.tool.name)
        tap(left)
        assertEquals("PEN", left.tool.name)
        Prefs.splitIndependentTools = false
        pick(ToolGlyph.PENCIL)
        repeat(2) { text(root,"添加文字").performClick();idle() }
        assertEquals("PENCIL",left.tool.name)
        assertEquals("PENCIL",right.tool.name)
        pick(ToolGlyph.ERASER)
        tap(right)
        assertEquals("PENCIL", right.tool.name)
        assertEquals(right.tool, left.tool)
        c.pause().stop().destroy()
    }

    @Test fun handWrittenQuestionCanBeReviewedDirectlyAndCopiedWithoutMixingStrokes() {
        Prefs.stylusOnly = false
        val id = Repo.createNotebook("课堂笔记", null, Color.BLUE, Template.BLANK, -1, 600f, 840f).id
        val c = open(id)
        val root = c.get().window.decorView
        idle()
        val view = all(root).filterIsInstance<InkCanvasView>().single()
        for (y in listOf(180f, 320f)) {
            motion(view,0,480f,y)
            motion(view,2,610f,y)
            motion(view,1,740f,y)
        }
        selectSettings(root,"套索")
        idle()
        motion(view,0,400f,120f)
        motion(view,2,820f,120f)
        motion(view,2,820f,395f)
        motion(view,2,400f,395f)
        motion(view,1,400f,120f)
        assertEquals(2,view.selection!!.items.size)
        val studyActions = setOf("加入错题本","制作复习卡片","编辑错题","编辑复习卡片")
        assertFalse(all(root).filterIsInstance<TextView>().any { it.isShown && it.text in studyActions })
        capture(root,"lasso-actions")
        text(root,"资料").performClick()
        idle()
        val menu = panel(c.get()).contentView
        capture(menu,"lasso-materials")
        assertTrue(text(menu,"加入错题本").isShown)
        commandFrom(c.get(),"制作复习卡片")
        waitForDialog { it.getButton(-1)?.isEnabled==true }.getButton(-1).performClick()
        idle()
        assertFalse(all(root).filterIsInstance<TextView>().any { it.isShown && it.text in studyActions })
        text(root,"资料").performClick()
        idle()
        assertTrue(text(panel(c.get()).contentView,"编辑复习卡片").isShown)
        commandFrom(c.get(),"加入错题本")
        waitForDialog { it.getButton(-1)?.isEnabled==true }.getButton(-1).performClick()
        idle()
        awaitWorkbook(id)
        fun checkSelection(): Set<String> {
            val items = view.selection!!.items
            val members = JSONObject(items.first().meta).getJSONObject("wrongQuestion").getJSONArray("members")
            val ids = items.map { it.uid }.toSet()
            assertEquals(ids, (0 until members.length()).map { members.getString(it) }.toSet())
            return ids
        }
        val before = checkSelection()
        view.duplicateSelection()
        assertTrue(checkSelection().intersect(before).isEmpty())
        view.undoAction()
        text(root,"学习").performClick()
        commandFrom(c.get(),"错题本")
        val study=home()
        val screen=study.window!!.decorView
        text(screen,"课堂笔记")
        text(screen,"整理与导出").performClick()
        idle()
        val choices=waitForDialog { it.listView!=null }.listView
        val details = (0 until choices.count).single { choices.getItemAtPosition(it)=="逐题查看与解析" }
        choices.performItemClick(choices.adapter.getView(details,null,choices),details,details.toLong())
        idle()
        val card = ShadowAlertDialog.getLatestAlertDialog()
        fun picture() = all(card.window!!.decorView).filterIsInstance<ImageView>()
            .mapNotNull { (it.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap }.maxByOrNull { it.width }
        for (i in 0..180) {
            idle()
            if ((picture()?.width ?: 0) > 120) break
            Thread.sleep(10)
        }
        val bmp = picture()!!
        assertTrue(bmp.height > bmp.width / 3)
        for (half in 0..1) {
            assertTrue((half*bmp.height/2 until (half+1)*bmp.height/2).any { y ->
                Color.red(bmp.getPixel(bmp.width/2,y)) < 160
            })
        }
        card.dismiss()
        c.pause().stop().destroy()
    }

    @Test fun splitDragPaintsEveryStepAcrossDividerAndRetainsOffCenterGrip() {
        val editor = open()
        val root = editor.get().window.decorView
        val (left,right) = enterSplit(editor.get())
        val stage = all(root).filterIsInstance<DropPreview>().single().parent as View
        val file = left.dir!!.resolve("crop_drag.png")
        val solid = Bitmap.createBitmap(240,140,Bitmap.Config.ARGB_8888)
        solid.eraseColor(Color.MAGENTA)
        file.outputStream().use { com.inknote.app.data.Exporter.writePng(solid,it) }
        solid.recycle()
        assertNotNull(com.inknote.app.ink.ImageCache.get(file))
        assertTrue(left.insertImage(file.name,240,140))
        idle()
        val s = left.selection!!
        val r = left.selectionScreenRect(s)
        val grip = .34f
        val y = r.centerY()
        motion(left,0,r.left + grip*r.width(),y)
        val loc = left.originIn(stage)
        val pixels = Bitmap.createBitmap(stage.width,stage.height,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(pixels)
        val row = IntArray(stage.width)
        var missing = 0
        var maxError = 0f
        var minWidth = Int.MAX_VALUE
        for (offset in -100..100 step 4) {
            val pointer = left.width + offset.toFloat()
            motion(left,2,pointer,y)
            pixels.eraseColor(Color.TRANSPARENT)
            stage.draw(canvas)
            pixels.getPixels(row,0,row.size,0,(y+loc.y).toInt(),row.size,1)
            val first = row.indexOfFirst { it == Color.MAGENTA }
            val last = row.indexOfLast { it == Color.MAGENTA }
            if (first < 0) { missing++; continue }
            minWidth = maxOf(0,minOf(minWidth,last-first+1))
            val actual = first + grip*(last-first+1)
            maxError = maxOf(maxError,kotlin.math.abs(actual-loc.x-pointer))
            assertSame(s,left.selection)
            assertTrue(right.notebook!!.pages.single().items.isEmpty())
        }
        pixels.recycle()
        println("DRAG missing=$missing/51 maxError=$maxError minWidth=$minWidth original=${r.width()}")
        val dest = right.originIn(left)
        val x = right.width * .44f
        motion(left,1,dest.x+x,y)
        val placed = right.selectionScreenRect(right.selection!!)
        assertEquals(0,missing)
        assertTrue("off-center grip moved by $maxError",maxError < 2.5f)
        assertTrue(minWidth > r.width()*.9f)
        assertEquals(x,placed.left + grip*placed.width(),1f)
        assertEquals(s.items.single().uid,right.selection!!.items.single().uid)
        editor.pause().stop().destroy()
    }

    @Test fun verticalDragCoversHeaderReversesAndSettlesAtClampedEdge() {
        val editor = open()
        val a = editor.get()
        val root = a.window.decorView
        val (left,right) = enterSplit(a)
        text(root,"分屏").performClick()
        commandFrom(a,"切换为上下分屏")
        idle()
        val preview = all(root).filterIsInstance<DropPreview>().single()
        val file = left.dir!!.resolve("crop_vertical.png")
        val bitmap = Bitmap.createBitmap(400,140,Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.GREEN)
        file.outputStream().use { com.inknote.app.data.Exporter.writePng(bitmap,it) }
        bitmap.recycle()
        assertNotNull(com.inknote.app.ink.ImageCache.get(file))
        assertTrue(left.insertImage(file.name,400,140))
        val original = left.selection!!
        val r = left.selectionScreenRect(original)
        val x = r.centerX()
        val y = r.top + .4f*r.height()
        val origin = right.originIn(left)
        val gap = (left.height+origin.y)/2f
        assertTrue(origin.y > left.height)
        motion(left,0,x,y)
        motion(left,2,x,gap)
        assertTrue(preview.isShown)
        motion(left,2,x,origin.y+right.height/2f)
        assertTrue(preview.isShown)
        motion(left,2,x,y)
        motion(left,3,x,y)
        assertFalse(preview.isShown)
        assertSame(original,left.selection)
        assertTrue(right.notebook!!.pages.single().items.isEmpty())
        motion(left,0,x,y)
        motion(left,2,x,gap)
        motion(left,1,x,gap)
        assertSame(original,left.selection)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
        assertFalse(preview.isShown)
        motion(left,0,x,y)
        motion(left,2,x,origin.y+24f)
        motion(left,1,x,origin.y+24f)
        val placed = checkNotNull(right.selection)
        assertEquals(0f,placed.bounds.top,.5f)
        assertEquals(original.items.single().uid,placed.items.single().uid)
        moveTo(right,left)
        assertEquals(original.items.single().uid,left.selection!!.items.single().uid)
        assertTrue(right.notebook!!.pages.single().items.isEmpty())
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
        assertFalse(preview.isShown)
        text(root,"分屏").performClick()
        commandFrom(a,"交换主、副屏位置")
        idle()
        val back = right.originIn(left)
        assertTrue(back.y<0)
        val sel = left.selectionScreenRect(left.selection!!)
        motion(left,0,sel.centerX(),sel.centerY())
        motion(left,2,sel.centerX(),-5f)
        assertTrue(preview.isShown)
        motion(left,2,sel.centerX(),back.y+right.height/2f)
        motion(left,1,sel.centerX(),back.y+right.height/2f)
        assertEquals(original.items.single().uid,right.selection!!.items.single().uid)
        right.undoAction()
        assertTrue(right.notebook!!.pages.single().items.isEmpty())
        editor.pause().stop().destroy()
    }

    @Test fun rotatedPanesKeepTheDropAtThePointOfContact() {
        val id = sample()
        DocumentRotation.save(id, -1)
        val c = open(id)
        val root = c.get().window.decorView
        val (left, right) = enterSplit(c.get())
        val rightFrame = all(root).filterIsInstance<DocumentViewport>().single { right in all(it) }
        rightFrame.turns = 1
        idle()
        right.pasteText("课堂例题",20f,Color.BLACK)
        idle()
        val selected = right.selection!!
        val source = right.boundsIn(root, right.selectionScreenRect(selected))
        val target = left.pointIn(root, left.width*.51f, left.height*.42f)
        motion(root,0,source.centerX(),source.centerY())
        motion(root,2,target.x,target.y)
        motion(root,1,target.x,target.y)
        idle()
        assertTrue(right.notebook!!.pages.first().items.isEmpty())
        val placed = left.boundsIn(root, left.selectionScreenRect(left.selection!!))
        assertEquals(target.x,placed.centerX(),2f)
        assertEquals(target.y,placed.centerY(),2f)
        left.undoAction()
        assertEquals(1,right.notebook!!.pages.first().items.size)
        c.pause().stop().destroy()
    }

    @Test fun moveAtDropAcrossBothAxesWithPairedUndo() {
        val c = open()
        val a = c.get()
        val root = a.window.decorView
        val (left, right) = enterSplit(a)
        right.pasteText("课堂例题",20f,Color.BLACK)
        idle()
        val old = right.selection!!.items.single()
        val first = left.notebook!!.pages.first()
        val second = right.notebook!!.pages.first()
        val count = first.items.size
        moveTo(right,left,true)
        assertEquals(count, first.items.size)
        assertSame(old, second.items.single())
        moveTo(right,left)
        assertTrue(second.items.isEmpty())
        assertEquals(old.uid, first.items.last().uid)
        assertEquals(count+1, first.items.size)
        val hit = left.selectionScreenRect(left.selection!!)
        assertEquals(left.width*.51f,hit.centerX(),2f)
        assertEquals(left.height*.37f,hit.centerY(),2f)
        left.undoAction()
        assertEquals(count,first.items.size)
        assertSame(old, second.items.single())
        right.redoAction()
        assertTrue(second.items.isEmpty())
        text(root,"分屏").performClick()
        commandFrom(a,"切换为上下分屏")
        text(root,"分屏").performClick()
        commandFrom(a,"交换主、副屏位置")
        left.pasteText("交换上下",18f,Color.BLACK)
        assertFalse(right.undo.canUndo)
        moveTo(left,right)
        assertEquals(1,second.items.size)
        assertEquals(count+1,first.items.size)
        right.undoAction()
        assertTrue(second.items.isEmpty())
        left.undoAction()
        assertTrue(right.undo.canUndo)
        right.undoAction()
        assertEquals(count,first.items.size)
        assertSame(old,second.items.single())
        right.pasteText("新分支",18f,Color.BLACK)
        assertFalse(left.undo.canRedo)
        c.pause().stop().destroy()
    }

    @Test fun closingSplitCommitsBothSidesAndKeepsNewerLocalUndo() {
        val c = open()
        val root = c.get().window.decorView
        val (left, right) = enterSplit(c.get())
        val count = left.notebook!!.pages.first().items.size
        right.pasteText("独一份", 18f, Color.BLACK)
        val uid = right.selection!!.items.single().uid
        moveTo(right, left)
        left.pasteText("之后的编辑", 18f, Color.BLACK)
        selectSettings(root, "关闭分屏")
        assertTrue(Repo.loadNotebook(right.notebook!!.id)!!.pages.first().items.isEmpty())
        assertEquals(uid, Repo.loadNotebook(left.notebook!!.id)!!.pages.first().items[count].uid)
        left.undoAction()
        left.undoAction()
        assertEquals(count+1, left.notebook!!.pages.first().items.size)
        assertEquals(uid, left.notebook!!.pages.first().items.last().uid)
        c.pause().stop().destroy()
    }

    @Test fun missingImageKeepsTheOriginalSelectionAndBothUndoStacks() {
        val c = open()
        val (left, right) = enterSplit(c.get())
        val count = left.notebook!!.pages.first().items.size
        assertTrue(right.insertImage("absent.png", 100, 70))
        val image = right.selection!!.items.single()
        moveTo(right, left)
        assertSame(image, right.selection!!.items.single())
        assertEquals(count, left.notebook!!.pages.first().items.size)
        assertFalse(left.undo.canUndo)
        right.undoAction()
        assertTrue(right.notebook!!.pages.first().items.isEmpty())
        c.pause().stop().destroy()
    }

    @Test fun cropIsSelectedAndMovesWithoutDuplicatesAfterSaving() {
        val c = open()
        val root = c.get().window.decorView
        val (left,right) = enterSplit(c.get())
        val count = left.notebook!!.pages[0].items.size
        text(root,"摘录").performClick()
        idle()
        motion(left,0,55f,94f)
        motion(left,2,520f,215f)
        motion(left,1,520f,215f)
        text(root,"完成摘录").performClick()
        for (i in 0..200) {
            idle()
            if (left.selection != null) break
            Thread.sleep(10)
        }
        val original = left.selection!!.items.single() as ImageItem
        assertTrue(all(root).filterIsInstance<TextView>().none { it.isShown && it.text in listOf("放在本屏","发送到对屏") })
        assertNotNull(com.inknote.app.ink.ImageCache.get(File(Repo.notebookDir(left.notebook!!.id), original.fileName)))
        capture(root,"excerpt")
        repeat(3) { i ->
            val from = if (i % 2 == 0) left else right
            val to = if (i % 2 == 0) right else left
            if (i == 0) dragExcerpt(root,from,to) else moveTo(from,to)
            val moved = to.selection!!.items.single() as ImageItem
            assertEquals(original.uid, moved.uid)
            assertEquals(original.fileName, moved.fileName)
            assertTrue(File(Repo.notebookDir(to.notebook!!.id),moved.fileName).isFile)
            assertEquals(left.notebook!!.id,JSONObject(moved.meta).getJSONObject("source").getString("doc"))
            assertEquals(count+1, left.notebook!!.pages[0].items.size + right.notebook!!.pages[0].items.size)
            assertNull(from.selection)
        }
        right.duplicateSelection()
        assertEquals(2,right.notebook!!.pages[0].items.size)
        right.undoAction()
        c.pause().stop().destroy()
        assertEquals(count,Repo.loadNotebook(left.notebook!!.id)!!.pages.first().items.size)
        assertEquals(original.uid,Repo.loadNotebook(right.notebook!!.id)!!.pages.first().items.single().uid)
    }

    @Test @Config(qualifiers="w1120dp-h787dp-land-mdpi")
    fun tabletToolbarAndSinglePaneExcerpt() {
        Palette.choose(Palette.GRAY)
        Prefs.stylusOnly = false
        val id = Repo.createNotebook("未命名笔记本", null, Color.BLUE, Template.LINED, -1, 595f, 842f).id
        val c = open(id)
        val root = c.get().window.decorView
        idle()
        val header = all(root).filterIsInstance<NotebookHeader>().single()
        val rack = all(root).filterIsInstance<PenRack>().single()
        val cv = all(root).filterIsInstance<InkCanvasView>().single()
        header.syncState = "未同步"
        header.status.visibility = View.VISIBLE
        idle()
        fun captureBars(name: String) {
            val dir = System.getenv("INKNOTE_PREVIEW_DIR") ?: return
            val b = Bitmap.createBitmap(root.width, rack.originIn(root).y.toInt()+rack.height+24, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(b))
            File(dir, "toolbar-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG,100,it) }
            b.recycle()
        }
        captureBars("pen")
        val hand = all(root).first { it.isShown && (it.contentDescription == "浏览" || it is TextView && it.text == "浏览") }
        hand.performClick()
        idle()
        assertEquals("HAND",cv.tool.name)
        captureBars("browse")
        capture(root, "tablet-browse")
        text(root,"摘录").performClick()
        idle()
        motion(cv,0,230f,165f)
        motion(cv,2,723f,350f)
        motion(cv,1,723f,350f)
        text(root,"完成摘录").performClick()
        for (i in 0..150) {
            idle()
            if (cv.selection != null) break
            Thread.sleep(10)
        }
        assertTrue(cv.selection?.items?.single() is ImageItem)
        text(root,"资料").performClick()
        commandFrom(c.get(),"加入错题本")
        val dialog = waitForDialog { it.getButton(-1)?.isEnabled==true }
        capture(dialog.window!!.decorView,"preview-selection")
        text(dialog.window!!.decorView,"裁剪题目").performClick()
        idle()
        val crop=org.robolectric.shadows.ShadowDialog.getLatestDialog()
        text(crop.window!!.decorView,"右转 90°").performClick()
        text(crop.window!!.decorView,"完成").performClick()
        for(i in 0..200) {
            idle()
            if(!crop.isShowing) break
            Thread.sleep(10)
        }
        assertFalse(crop.isShowing)
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        idle()
        awaitWorkbook(id)
        assertFalse(all(root).filterIsInstance<TextView>().any { it.isShown && it.text == "编辑错题" })
        text(root,"资料").performClick()
        idle()
        assertTrue(text(panel(c.get()).contentView, "编辑错题").isShown)
        panel(c.get()).dismiss()
        c.pause().stop().destroy()
        val saved = Repo.loadNotebook(id)!!.pages.first().items.single()
        assertEquals(1,JSONObject(saved.meta).getJSONObject("wrongQuestion").getJSONObject("questionCrop").getInt("turns"))
    }

    @Test fun dividerTracksWholeGestureAndRestoresNarrowPane() {
        val c=open()
        val a=c.get()
        val root=a.window.decorView
        val (left,right)=enterSplit(a)
        val l=left.originIn(root)
        val x=l.x+left.width+7f
        val y=l.y+left.height/2f
        motion(root,0,x,y)
        motion(root,2,x+50,y)
        val mid=left.width
        motion(root,2,x+465,y)
        motion(root,1,x+465,y)
        assertTrue("first=$mid next=${left.width}",left.width>mid+325)
        assertTrue(right.width in 94..200)
        capture(root,"split-narrow")
        assertTrue(Prefs.getSplitMemory(left.notebook!!.id)!!.ratio>.80f)
        text(root,"分屏").performClick()
        commandFrom(a,"恢复等分")
        assertTrue(kotlin.math.abs(left.width-right.width)<=1)
        c.pause().stop().destroy()
    }
    @Test fun scratchResizesAcrossPanesAndRemembersSizeWithoutZoomingInk() {
        val c = open()
        val a = c.get()
        val root = a.window.decorView
        val (left, right) = enterSplit(a)
        val id = left.notebook!!.id
        motion(left, 0, 80f, 100f)
        motion(left, 3, 80f, 100f)
        text(root, "草稿纸").performClick()
        idle()
        val pad = all(root).filterIsInstance<ScratchPad>().single()
        val host = pad.parent as ViewGroup
        val cv = all(pad).filterIsInstance<InkCanvasView>().single()
        cv.stylusOnlyOverride = false
        motion(cv, 0, 70f, 100f)
        motion(cv, 2, 140f, 145f)
        motion(cv, 1, 205f, 112f)
        val stroke = cv.notebook!!.pages.first().items.single()
        val point = InkCanvasView.Selection(0, listOf(stroke))
        fun location() = cv.selectionScreenRect(point).apply {
            val offset = cv.originIn(root)
            offset(offset.x, offset.y)
        }
        val originalPoint = location()
        val scale = cv.scale
        fun drag(first: Boolean, dx: Int, dy: Int, cancel: Boolean = false) {
            val pos = pad.originIn(root)
            val x = pos.x + if (first) 18f else pad.width - 18f
            val y = pos.y + if (first) 20f else pad.height - 18f
            motion(root, 0, x, y)
            motion(root, 2, x + dx / 2f, y + dy / 2f)
            motion(root, 2, x + dx, y + dy)
            motion(root, if (cancel) 3 else 1, x + dx, y + dy)
        }
        val w = pad.width
        val h = pad.height
        val paneWidth = left.width
        drag(false, 180, -96)
        assertEquals(w + 180, pad.width)
        assertEquals(h - 96, pad.height)
        assertTrue(pad.width > left.width)
        assertEquals(paneWidth, left.width)
        drag(true, 42, -112)
        assertEquals(w + 138, pad.width)
        assertEquals(h + 16, pad.height)
        assertEquals(scale, cv.scale, .001f)
        assertEquals(originalPoint.left, location().left, .01f)
        assertEquals(originalPoint.top, location().top, .01f)
        val preferred = pad.width to pad.height
        capture(root, "scratch-resized")
        drag(false, -490, -320, cancel = true)
        assertEquals(preferred, pad.width to pad.height)
        drag(false, -490, -320)
        assertEquals(300 to 168, pad.width to pad.height)
        assertTrue(all(pad).single { it.contentDescription == "收起草稿纸" }.isShown)
        capture(pad, "scratch-small")
        drag(false, preferred.first - pad.width, preferred.second - pad.height)
        assertEquals(preferred, pad.width to pad.height)
        assertEquals(listOf(stroke), cv.notebook!!.pages.first().items)
        assertNull(Prefs.scratchSize(right.notebook!!.id))
        text(root, "分屏").performClick()
        commandFrom(a, "切换为上下分屏")
        pad.collapse()
        all(root).filterIsInstance<ScratchHandle>().single().performClick()
        idle()
        assertTrue(pad.isShown)
        assertEquals(preferred, pad.width to pad.height)
        assertTrue(pad.x >= 0 && pad.y >= 0 && pad.x + pad.width <= host.width && pad.y + pad.height <= host.height)
        pad.collapse()
        val restored = ScratchPad(a, id)
        host.addView(restored)
        restored.fit(left)
        idle()
        assertEquals(preferred, restored.width to restored.height)
        assertEquals(stroke.uid, all(restored).filterIsInstance<InkCanvasView>().single()
            .notebook!!.pages.first().items.single().uid)
        host.removeView(restored)
        c.pause().stop().destroy()
    }

    @Test fun selectionSizeMenuPreviewsTextAndCommitsOnlyOnApply() {
        val id = Repo.createNotebook("高等数学 · 连续性", null, 0xff246e66.toInt(),
            Template.DOTTED, -1, 600f, 840f).id
        val c = open(id)
        val a = c.get()
        val root = a.window.decorView
        idle()
        val cv = all(root).filterIsInstance<InkCanvasView>().single()
        val page = cv.notebook!!.pages.first()
        cv.pasteText("函数在一点处连续", 16f, Color.BLACK)
        idle()
        val original = page.items.last() as TextItem
        cv.clearSelection()
        cv.stylusOnlyOverride = false
        val rect = cv.selectionScreenRect(InkCanvasView.Selection(0, listOf(original)))
        motion(cv, 0, rect.centerX(), rect.centerY())
        motion(cv, 1, rect.centerX(), rect.centerY())
        assertSame(original, cv.selection!!.items.single())
        val before = page.version
        fun choose(value: String): View {
            text(root, "字号").performClick()
            idle()
            val body = panel(a).contentView
            text(body, value).performClick()
            idle()
            return body
        }
        val body = choose("32")
        assertEquals(0f, (text(root, "字号").parent as View).alpha, 0f)
        capture(body, "lasso-font")
        capture(root, "lasso-preview")
        assertSame(original, cv.snapshotPages().first().items.last())
        assertEquals(before, page.version)
        text(body, "取消").performClick()
        idle()
        assertEquals(1f, (text(root, "字号").parent as View).alpha, 0f)
        assertSame(original, page.items.last())
        assertEquals(before, page.version)
        val again = choose("24")
        text(again, "+").performClick()
        text(again, "应用").performClick()
        idle()
        val changed = page.items.last() as TextItem
        assertEquals(25f, changed.fontSize, 0f)
        assertEquals(original.uid, changed.uid)
        assertSame(changed, cv.selection!!.items.single())
        assertEquals(before + 1, page.version)
        capture(root, "lasso-text")
        cv.undoAction()
        assertSame(original, page.items.last())
        cv.redoAction()
        assertSame(changed, page.items.last())
        c.pause().stop().destroy()
        val saved = Repo.loadNotebook(id)!!.pages.first().items.single() as TextItem
        assertEquals(original.uid, saved.uid)
        assertEquals(25f, saved.fontSize, 0f)
    }

    @Test fun selectionSizeOnRightPaneUsesAbsolutePointsAndLeavesTheLeftAlone() {
        val c = open()
        val a = c.get()
        val root = a.window.decorView
        val (left, right) = enterSplit(a)
        val before = left.notebook!!.pages.first().items.toList()
        right.stylusOnlyOverride = false
        right.tool = com.inknote.app.ink.Tool.PEN
        right.strokeWidth[0] = .7f
        motion(right, 0, 170f, 182f)
        motion(right, 2, 230f, 243f)
        motion(right, 1, 264f, 171f)
        motion(right, 0, 286f, 180f)
        motion(right, 2, 336f, 249f)
        motion(right, 1, 392f, 177f)
        right.tool = com.inknote.app.ink.Tool.LASSO
        motion(right, 0, 142f, 145f)
        motion(right, 2, 420f, 145f)
        motion(right, 2, 420f, 270f)
        motion(right, 2, 142f, 270f)
        motion(right, 1, 142f, 145f)
        val selected = right.selection!!
        assertEquals(2, selected.items.size)
        assertTrue(selected.items.all { it is Stroke && it.width == .7f })
        text(root, "粗细").performClick()
        idle()
        val body = panel(a).contentView
        assertFalse(all(body).filterIsInstance<TextView>().any { it.text.contains("%") })
        val input = all(body).filterIsInstance<android.widget.EditText>().single()
        assertEquals("0.7", input.text.toString())
        text(body, "1.5").performClick()
        idle()
        assertEquals("1.5", input.text.toString())
        assertEquals(selected.items, right.notebook!!.pages.first().items)
        capture(body, "lasso-ink")
        capture(root, "lasso-ink-preview")
        text(body, "应用").performClick()
        idle()
        val adjusted = right.selection!!.items.map { it as Stroke }
        assertEquals(listOf(1.5f,1.5f),adjusted.map { it.width })
        selected.items.zip(adjusted).forEach { (old,updated) ->
            assertEquals(old.uid,updated.uid)
            assertArrayEquals((old as Stroke).points,updated.points,0f)
        }
        assertEquals(before, left.notebook!!.pages.first().items)
        assertEquals(.7f,right.strokeWidth[0],0f)
        right.undoAction()
        assertEquals(selected.items, right.notebook!!.pages.first().items)
        right.redoAction()
        val id=right.notebook!!.id
        c.pause().stop().destroy()
        val saved=Repo.loadNotebook(id)!!.pages.first().items.filterIsInstance<Stroke>()
        assertEquals(listOf(1.5f,1.5f),saved.map { it.width })
        assertEquals(adjusted.map { it.uid },saved.map { it.uid })
    }

    @Test fun selectionSizeMixedInkAcceptsDecimalInputAndCancelsAnInvalidPreview() {
        val c=open()
        val root=c.get().window.decorView
        idle()
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        val page=cv.notebook!!.pages.first()
        InkCanvasView.clipboard=listOf(
            Stroke(StrokeKind.BALLPOINT,Color.BLACK,.55f,floatArrayOf(10f,10f,1f,150f,55f,1f)),
            Stroke(StrokeKind.PEN,Color.RED,2f,floatArrayOf(30f,55f,.2f,170f,10f,.7f))
        )
        try { assertTrue(cv.paste(0,200f,225f)) } finally { InkCanvasView.clearClipboard() }
        val original=page.items.toList()
        fun showPanel():View {
            text(root,"粗细").performClick()
            idle()
            return panel(c.get()).contentView
        }
        fun number(view:View)=all(view).filterIsInstance<android.widget.EditText>().single()
        val first=showPanel()
        text(first,"多种粗细")
        val input=number(first)
        assertEquals("",input.text.toString())
        assertFalse(text(first,"应用").isEnabled)
        input.setText("1.5")
        assertTrue(text(first,"应用").isEnabled)
        for (invalid in listOf("","0","99","0.555")) {
            input.setText(invalid)
            assertFalse(text(first,"应用").isEnabled)
            assertSame(cv.selection!!.items.first(),original[original.size-2])
        }
        input.setText("0.55")
        text(first,"+").performClick()
        assertEquals("0.65",input.text.toString())
        text(first,"−").performClick()
        assertEquals("0.55",input.text.toString())
        text(first,"取消").performClick()
        idle()
        assertEquals(original,page.items)
        val second=showPanel()
        number(second).setText("0.55")
        text(second,"应用").performClick()
        idle()
        assertEquals(listOf(.55f,.55f),cv.selection!!.items.map { (it as Stroke).width })
        val third=showPanel()
        assertEquals("0.55",number(third).text.toString())
        number(third).setText("1.5")
        number(third).onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
        idle()
        assertEquals(listOf(1.5f,1.5f),cv.selection!!.items.map { (it as Stroke).width })
        c.pause().stop().destroy()
    }

    private fun chooseSheetPen(button: View, kind: StrokeKind) {
        assertTrue(button.isSelected)
        assertTrue(button.performClick())
        idle()
        val picker = ShadowAlertDialog.getLatestAlertDialog()
        val list = picker.listView
        assertEquals(StrokeKind.entries.map { it.label }, (0 until list.count).map { list.getItemAtPosition(it).toString() })
        val i = kind.ordinal
        list.performItemClick(list.adapter.getView(i, null, list), i, i.toLong())
        idle()
        assertFalse(picker.isShowing)
    }

    private fun selectedScratch(a: EditorActivity): ScratchPad {
        val root = a.window.decorView
        idle()
        text(root, "草稿纸").performClick()
        idle()
        val pad = all(root).filterIsInstance<ScratchPad>().single { it.isShown }
        val cv = pad.cv
        cv.stylusOnlyOverride = false
        motion(cv, 0, 110f, 130f)
        motion(cv, 2, 175f, 95f)
        motion(cv, 1, 230f, 183f)
        motion(cv, 0, 322f, 227f)
        motion(cv, 1, 415f, 261f)
        text(pad, "草稿套索").performClick()
        motion(cv, 0, 66f, 60f)
        motion(cv, 2, 266f, 60f)
        motion(cv, 2, 266f, 213f)
        motion(cv, 2, 66f, 213f)
        motion(cv, 1, 66f, 60f)
        assertEquals(1, cv.selection?.items?.size)
        assertEquals(2, cv.notebook!!.pages[0].items.size)
        return pad
    }

    @Test fun scratchCopyKeepsOriginalPressureAndLetsOneUndoRemoveOnlyTheCopy() {
        val id = sample()
        DocumentRotation.save(id, 1)
        val c = open(id)
        val root = c.get().window.decorView
        val pad = selectedScratch(c.get())
        val target = all(root).filterIsInstance<InkCanvasView>().first { it !== pad.cv && it.isShown }
        val original = pad.cv.selection!!.items.single() as Stroke
        val before = target.notebook!!.pages.first().items.size
        assertFalse(all(pad).any { it.contentDescription == "复制到正文" })
        val dest = target.pointIn(pad.cv,target.width*.12f,target.height*.5f)
        val selected = pad.cv.selectionScreenRect(pad.cv.selection!!)
        motion(pad.cv,0,selected.centerX(),selected.centerY())
        motion(pad.cv,2,dest.x,dest.y)
        motion(pad.cv,1,dest.x,dest.y)
        idle()
        assertFalse("Drop $dest pad ${pad.boundsIn(pad.cv)} selection $selected target ${target.boundsIn(pad.cv)}",pad.isShown)
        val copy = target.selection!!.items.single() as Stroke
        assertNotEquals(original.uid, copy.uid)
        assertEquals(original.kind, copy.kind)
        assertEquals(original.color, copy.color)
        assertEquals(original.width, copy.width, .001f)
        for (i in 0 until original.count) {
            assertEquals(original.points[i*3+2], copy.points[i*3+2], .001f)
            assertEquals(original.points[i*3] - original.points[0], copy.points[1] - copy.points[i*3+1], .01f)
        }
        assertEquals(2, ScratchPad(c.get(), id).cv.notebook!!.pages[0].items.size)
        target.undoAction()
        assertEquals(before, target.notebook!!.pages.first().items.size)
        target.redoAction()
        c.pause().stop().destroy()
        assertEquals(copy.uid, Repo.loadNotebook(id)!!.pages.first().items.last().uid)
    }

    @Test fun scratchMoveSavesFirstAndCanUndoAfterClosingAndReopeningTheSheet() {
        val c = open()
        val (left, right) = enterSplit(c.get())
        val pad = selectedScratch(c.get())
        val target = if (pad.owner == left.notebook!!.id) right else left
        val uid = pad.cv.selection!!.items.first().uid
        val root = c.get().window.decorView
        assertFalse(all(pad).any { it.contentDescription == "复制到对屏" })
        for (width in listOf(300,464,560)) {
            pad.layoutParams = pad.layoutParams.apply { this.width = width }
            idle()
            assertSame(text(pad,"移至正文").parent,text(pad,"移至对屏").parent)
            for (destination in listOf("正文","对屏")) {
                val key = text(pad,"移至$destination") as TextView
                assertEquals("移动到$destination",key.contentDescription)
                assertEquals(0,key.layout.getEllipsisCount(0))
                assertTrue(key.paint.measureText(key.text.toString()) <= key.width-key.compoundPaddingLeft-key.compoundPaddingRight)
            }
        }
        text(pad, "移至对屏").performClick()
        idle()
        assertFalse(pad.isShown)
        assertEquals(uid, target.selection!!.items.single().uid)
        assertEquals(uid, Repo.loadNotebook(target.notebook!!.id)!!.pages[0].items.last().uid)
        assertEquals(1, ScratchPad(c.get(), pad.owner).cv.notebook!!.pages[0].items.size)
        val original = if (target === left) right else left
        motion(original, 0, 160f, 160f)
        motion(original, 1, 160f, 160f)
        text(root, "草稿纸").performClick()
        idle()
        assertFalse(all(root).any { it is ScratchPad && it.isShown })
        target.undoAction()
        text(root, "草稿纸").performClick()
        idle()
        val reopened = all(root).filterIsInstance<ScratchPad>().single { it.isShown }
        assertEquals(pad.owner, reopened.owner)
        assertEquals(2, reopened.cv.notebook!!.pages[0].items.size)
        assertTrue(target.notebook!!.pages[0].items.none { it.uid == uid })
        reopened.cv.redoAction()
        assertEquals(1, reopened.cv.notebook!!.pages[0].items.size)
        assertEquals(uid, target.notebook!!.pages[0].items.last().uid)
        c.pause().stop().destroy()
    }

    @Test fun scratchDragOutsideToOtherPaneCopiesAndCancellationLeavesSelectionIntact() {
        val c = open()
        val (left, right) = enterSplit(c.get())
        val pad = selectedScratch(c.get())
        val target = if (pad.owner == left.notebook!!.id) right else left
        val original = pad.cv.selection!!
        val count = target.notebook!!.pages.first().items.size
        moveTo(pad.cv, target, cancel = true)
        assertSame(original, pad.cv.selection)
        assertEquals(count, target.notebook!!.pages.first().items.size)
        target.readOnly = true
        moveTo(pad.cv, target)
        assertSame(original, pad.cv.selection)
        assertEquals(count, target.notebook!!.pages.first().items.size)
        target.readOnly = false
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
        dragExcerpt(c.get().window.decorView, pad.cv, target)
        assertFalse(pad.isShown)
        assertEquals(2, pad.cv.notebook!!.pages[0].items.size)
        assertEquals(count+1, target.notebook!!.pages.first().items.size)
        assertNotEquals(original.items.single().uid, target.selection!!.items.single().uid)
        c.pause().stop().destroy()
    }

    @Test fun scratchMoveRejectedByLockedLayerOrSaveFailureKeepsBothPagesUnchanged() {
        val c = open()
        val pad = selectedScratch(c.get())
        val target = all(c.get().window.decorView).filterIsInstance<InkCanvasView>().first { it !== pad.cv && it.isShown }
        val selected = pad.cv.selection!!
        val page = target.notebook!!.pages[0]
        val original = page.items.toList()
        page.layerState = """{"current":"base","layers":{"base":{"locked":true}}}"""
        text(pad,"移至正文").performClick()
        idle()
        assertTrue(pad.isShown)
        assertSame(selected, pad.cv.selection)
        assertEquals(original, page.items)
        page.layerState = ""
        var staged = false
        assertFalse(pad.cv.moveSelectionTo(target, selected, null, saveTarget = {
            staged = page.items.size == original.size + 1
            false
        }) {})
        assertTrue(staged)
        assertEquals(original, page.items)
        assertSame(selected, pad.cv.selection)
        assertEquals(2, pad.cv.notebook!!.pages[0].items.size)
        assertFalse(target.undo.canUndo)
        c.pause().stop().destroy()
    }

    @Test fun scratchAtMinimumWidthSupportsMoveAndUndoAfterAnotherSave() {
        val c = open()
        val root = c.get().window.decorView
        val pad = selectedScratch(c.get())
        val target = all(root).filterIsInstance<InkCanvasView>().first { it !== pad.cv && it.isShown }
        pad.layoutParams = pad.layoutParams.apply { width = 300 }
        idle()
        val send = all(pad).single { it.contentDescription == "移动到正文" }
        val dock = text(pad, "收起草稿纸")
        assertTrue(send.width >= 44 && dock.right <= pad.width)
        send.performClick()
        idle()
        assertFalse(pad.isShown)
        assertEquals(1, ScratchPad(c.get(), pad.owner).cv.notebook!!.pages[0].items.size)
        target.undoAction()
        assertTrue(pad.save())
        assertEquals(2, ScratchPad(c.get(), pad.owner).cv.notebook!!.pages[0].items.size)
        c.pause().stop().destroy()
    }

    @Test fun scratchSaveAsKeepsWholeSheetAndPublishesIndependentEditableInfiniteNotebook() {
        val c = open()
        val a = c.get()
        val pad = selectedScratch(a)
        all(pad).single { it.contentDescription == "另存为新笔记" }.performClick()
        idle()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        all(dialog.window!!.decorView).filterIsInstance<android.widget.EditText>().single().setText("演算汇总")
        dialog.getButton(-1).performClick()
        waitForDismiss(ShadowAlertDialog.getLatestAlertDialog())
        val saved = Repo.loadNotebook(Repo.all().single { it.name == "演算汇总" }.id)!!
        assertTrue(saved.isInfiniteCanvas)
        assertNotEquals(pad.owner, saved.id)
        val originalIds = pad.cv.notebook!!.pages.single().items.map { it.uid }
        assertTrue(saved.pages.single().items.none { it.uid in originalIds })
        assertTrue(pad.isShown)
        all(pad).single { it.contentDescription == "全选草稿" }.performClick()
        idle()
        assertEquals(2, pad.cv.selection!!.items.size)
        pad.cv.clearPage(0)
        assertTrue(pad.save())
        assertEquals(2, Repo.loadNotebook(saved.id)!!.pages.single().items.filterIsInstance<Stroke>().size)
        c.pause().stop().destroy()
    }

    @Test fun topBarClosesExpandedAndDockedScratchWithoutDiscardingWork() {
        val controller = open()
        val a = controller.get()
        val root = a.window.decorView
        idle()
        val icon = text(root, "草稿纸")
        val handle = all(root).filterIsInstance<ScratchHandle>().single()
        fun toggle() {
            assertTrue(icon.performClick())
            idle()
        }
        fun sheet() = all(root).filterIsInstance<ScratchPad>().single()
        fun closed() {
            assertFalse(icon.isSelected)
            assertFalse(handle.isShown)
            assertTrue(all(root).none { it is ScratchPad })
        }
        closed()
        toggle()
        assertTrue(icon.isSelected && sheet().isShown && !handle.isShown)
        val cv = all(sheet()).filterIsInstance<InkCanvasView>().single()
        cv.putText(0, null, TextItem("演算过程", 30f, 40f, 180f, 15f, Color.BLACK))
        toggle()
        closed()
        toggle()
        val restored = all(sheet()).filterIsInstance<InkCanvasView>().single()
        assertEquals("演算过程", (restored.notebook!!.pages.single().items.single() as TextItem).text)
        all(sheet()).single { it.contentDescription == "收起草稿纸" }.performClick()
        idle()
        assertTrue(icon.isSelected && handle.isShown && !sheet().isShown)
        toggle()
        closed()
        text(root, "学习").performClick()
        commandFrom(a, "草稿纸")
        assertTrue(icon.isSelected && sheet().isShown)
        sheet().collapse()
        text(root, "学习").performClick()
        commandFrom(a, "关闭草稿纸")
        closed()
        controller.pause().stop().destroy()
    }

    @Test fun mainScratchStaysWithPrimaryDocumentAcrossSplitPanes() {
        val c = open()
        val a = c.get()
        val root = a.window.decorView
        idle()
        val header = all(root).filterIsInstance<NotebookHeader>().single()
        val icon = all(header).single { it.contentDescription == "草稿纸" }
        assertTrue(icon.isShown && !icon.isSelected)
        icon.performClick()
        idle()
        assertTrue(icon.isSelected)
        val pad = all(root).filterIsInstance<ScratchPad>().single()
        assertTrue(pad.isShown)
        assertFalse(all(pad).any { it is CanvasMiniMap })
        assertFalse(all(root).any { it.isShown && it.contentDescription?.contains("小地图") == true })
        val canvas = all(pad).filterIsInstance<InkCanvasView>().single()
        canvas.putText(0,null,TextItem("临时计算",30f,70f,180f,15f,Color.BLACK))
        pad.collapse()
        assertTrue(icon.isSelected)
        assertFalse(pad.isShown)
        val (left, right) = enterSplit(a)
        assertEquals(left.notebook!!.id, pad.owner)
        assertTrue(icon.isShown)
        text(root,"学习").performClick()
        idle()
        assertFalse(all(panel(a).contentView).filterIsInstance<TextView>().any { it.text=="草稿纸" })
        panel(a).dismiss()
        assertTrue(icon.isSelected)
        all(root).filterIsInstance<ScratchHandle>().single().performClick()
        idle()
        fun current() = all(root).filterIsInstance<ScratchPad>().single { it.isShown }
        fun contents(sheet: ScratchPad) = all(sheet).filterIsInstance<InkCanvasView>().single()
            .notebook!!.pages.single().items.map { (it as TextItem).text }
        val rightPad = current()
        assertSame(pad, rightPad)
        assertEquals(listOf("临时计算"),contents(rightPad))
        all(rightPad).filterIsInstance<InkCanvasView>().single()
            .putText(0, null, TextItem("课本演算", 30f, 70f, 180f, 15f, Color.BLACK))
        fun activate(view: InkCanvasView) {
            motion(view, 0, 90f, 90f)
            motion(view, 3, 90f, 90f)
        }
        activate(left)
        assertSame(pad, current())
        assertEquals(listOf("临时计算","课本演算"), contents(current()))
        pad.collapse()
        activate(right)
        all(root).filterIsInstance<ScratchHandle>().single().performClick()
        idle()
        assertSame(rightPad, current())
        assertEquals(listOf("临时计算","课本演算"), contents(current()))
        rightPad.collapse()
        assertEquals(listOf("临时计算","课本演算"), contents(ScratchPad(a, pad.owner)))
        assertTrue(contents(ScratchPad(a, right.notebook!!.id)).isEmpty())
        c.pause().stop().destroy()
    }

    @Test fun scratchHandleRestoresInkAndGeometryAndCanMoveOrHide() {
        val c = open()
        val a = c.get()
        val root = a.window.decorView
        idle()
        val handle = all(root).filterIsInstance<ScratchHandle>().single()
        assertFalse(handle.isShown)
        fun openPad() {
            text(root, "学习").performClick()
            commandFrom(a, "草稿纸")
            idle()
        }
        openPad()
        val pad = all(root).filterIsInstance<ScratchPad>().single()
        val host = pad.parent as ViewGroup
        val canvas = all(pad).filterIsInstance<InkCanvasView>().single()
        canvas.putText(0, null, TextItem("今日计算", 20f, 75f, 140f, 14f, Color.BLUE))
        pad.x = 56f
        pad.y = 72f
        fun fold() {
            all(pad).single { it.contentDescription == "收起草稿纸" }.performClick()
            idle()
            assertFalse(pad.isShown)
            assertTrue(handle.isShown)
        }
        fold()
        assertEquals(host.width.toFloat(), handle.x + handle.width, 1f)
        assertTrue(handle.width in 1..30)
        val p = handle.originIn(root)
        motion(root, MotionEvent.ACTION_DOWN, p.x + 12, p.y + 20)
        motion(root, MotionEvent.ACTION_MOVE, 20f, 175f)
        motion(root, MotionEvent.ACTION_UP, 20f, 175f)
        assertEquals(0f, handle.x, 1f)
        assertFalse(pad.isShown)
        val q = handle.originIn(root)
        motion(root, MotionEvent.ACTION_DOWN, q.x + 12, q.y + 20)
        motion(root, MotionEvent.ACTION_UP, q.x + 12, q.y + 20)
        idle()
        assertTrue(pad.isShown)
        assertFalse(handle.isShown)
        assertEquals(-1f, all(pad).single { it.contentDescription == "收起草稿纸" }.scaleX, 0f)
        assertEquals(56f, pad.x, .1f)
        assertEquals(72f, pad.y, .1f)
        assertTrue(canvas.undo.canUndo)
        assertEquals("今日计算", (canvas.notebook!!.pages.first().items.single() as TextItem).text)
        fold()
        assertEquals(0f, handle.x, 1f)
        assertTrue(handle.performLongClick())
        assertFalse(handle.isShown)
        assertFalse(text(root, "草稿纸").isSelected)
        openPad()
        assertTrue(all(root).filterIsInstance<ScratchPad>().single().isShown)
        assertFalse(handle.isShown)
        c.pause().stop().destroy()
    }

    @Test fun scratchClearsImmediatelyAndCanUndo() {
        val c = open()
        val pad = selectedScratch(c.get())
        pad.cv.clearSelection()
        text(pad,"清空").performClick()
        assertTrue(pad.cv.notebook!!.pages.first().items.isEmpty())
        text(pad,"撤销草稿").performClick()
        assertEquals(2,pad.cv.notebook!!.pages.first().items.size)
        val header = all(c.get().window.decorView).filterIsInstance<NotebookHeader>().single()
        val crop = text(header,"摘录")
        val group = crop.parent as ViewGroup
        assertSame(header.inputMode,group.getChildAt(group.indexOfChild(crop)+1))
        assertTrue(all(header).filterIsInstance<ImageButton>().all { it.foreground == null })
        c.pause().stop().destroy()
    }

    @Test fun scratchIsLocalPersistsAndLeavesBothPanesOpen() {
        val c=open()
        val root=c.get().window.decorView
        val (left,right)=enterSplit(c.get())
        val id=left.notebook!!.id
        val count=Repo.all().size
        text(root,"草稿纸").performClick()
        idle()
        val pad=all(root).filterIsInstance<ScratchPad>().single()
        val cv=all(pad).filterIsInstance<InkCanvasView>().single()
        Prefs.stylusOnly=false
        val pen = all(pad).single { it.contentDescription == "草稿笔" }
        chooseSheetPen(pen, StrokeKind.DASHED)
        selectSettings(pad, "草稿橡皮")
        pen.performClick()
        assertEquals(StrokeKind.DASHED, cv.tool.kind)
        motion(cv,0,100f,200f)
        for(i in 1..12) motion(cv,2,100f+i*15f,200f-i*5f)
        motion(cv,1,296f,135f)
        assertTrue(cv.notebook!!.pages[0].items.isNotEmpty())
        capture(root,"scratch")
        all(pad).first { it.contentDescription=="收起草稿纸" }.performClick()
        assertFalse(pad.isShown)
        assertTrue(right.isShown && left.isShown)
        assertEquals(count,Repo.all().size)
        val copy=ScratchPad(c.get(),id)
        val saved = all(copy).filterIsInstance<InkCanvasView>().single().notebook!!.pages[0].items.last() as Stroke
        assertEquals(StrokeKind.DASHED, saved.kind)
        Prefs.stylusOnly=true
        c.pause().stop().destroy()
    }
    @Test fun customTintsSurvivePresetChangesAndKeepTextLegible() {
        val original = Palette.current
        val saved = ThemeTints.saved()
        try {
            for (accent in listOf(Color.BLACK, Color.WHITE, Color.YELLOW, Color.RED)) {
                val tints = ThemeTints(accent, Color.BLACK, 35)
                tints.save()
                val theme = Palette.custom(tints)
                Palette.choose(theme)
                Palette.load()
                assertEquals(theme, Palette.current)
                assertEquals(9, theme.colors.values.distinct().size)
                assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(theme[R.color.brand], theme[R.color.desk]) >= 4.5)
                Palette.choose(Palette.TEAL)
                Palette.load()
                assertEquals(tints, ThemeTints.saved())
            }
        } finally {
            saved.save()
            Palette.choose(original)
        }
    }

    @Test fun templatesCanBeReusedIndependentlyOfPageEdits() {
        val paper = PaperChoice(Template.TIAN, Page.PAPER_CREAM, PaperStyle(115, Color.BLUE, 60))
        val infinite = defaultPaper(true)
        val original = defaultPaper(false)
        try {
            paper.remember(false)
            assertEquals(paper, defaultPaper(false))
            assertEquals(infinite, defaultPaper(true))
            PaperCollection(false).save("书法练习", paper)
            assertEquals("书法练习" to paper, PaperCollection(false).entries.first())
            assertFalse(PaperCollection(true).entries.any { it.first == "书法练习" })
            PaperCollection(false).remove(0)
            assertEquals(paper, defaultPaper(false))
        } finally {
            original.remember(false)
        }
    }

    @Test fun paperChangesUndoPerPageAndCarryOverToNewPages() {
        val controller = open()
        val canvas = all(controller.get().window.decorView).filterIsInstance<InkCanvasView>().first { it.isShown }
        val pages = canvas.notebook!!.pages
        val initial = PaperChoice(pages.first())
        canvas.addPageAfter(0, Template.LINED)
        val second = PaperChoice(pages[1])
        val next = PaperChoice(Template.MI, Page.PAPER_CREAM, PaperStyle(120, Color.RED, 70))
        canvas.setPageStyle(listOf(0, 1), next)
        assertEquals(next, PaperChoice(pages[0]))
        assertEquals(next, PaperChoice(pages[1]))
        canvas.undo.undo()
        assertEquals(initial, PaperChoice(pages[0]))
        assertEquals(second, PaperChoice(pages[1]))
        canvas.undo.redo()
        canvas.addPageAfter(1)
        assertEquals(next, PaperChoice(pages[2]))
        canvas.setPageMargins(listOf(2), 0f, .45f, 0f, 0f, second)
        assertEquals(second, PaperChoice(pages[2]))
        canvas.undo.undo()
        assertEquals(next, PaperChoice(pages[2]))
        assertEquals(0f, pages[2].marginRight, .01f)
        controller.pause().stop().destroy()
    }

    @Test fun palettesChangeInPlaceWithoutChangingPaperOrUndo() {
        val c=open()
        val a=c.get()
        val root=a.window.decorView
        val (left,right)=enterSplit(a)
        right.pasteText("测试",20f,Color.RED)
        val sheet=left.notebook!!.pages[0]
        val old=sheet.bgColor
        for(p in listOf(Palette.BLUE,Palette.IVORY,Palette.GRAY,Palette.TEAL)) {
            all(root).first { it.contentDescription=="设置" }.performClick()
            idle()
            val dlg=org.robolectric.shadows.ShadowDialog.getLatestDialog()
            val panel=dlg.window!!.decorView
            if(p==Palette.BLUE)capture(panel,"palette")
            all(panel).first { it.contentDescription==p.label }.performClick()
            idle()
            text(panel,"完成").performClick()
            idle()
            assertEquals(p,Palette.current)
            assertEquals(old,sheet.bgColor)
            assertEquals(p.paper,left.displayWhite)
            assertEquals(p.paper,right.displayWhite)
            assertTrue(left.isShown && right.isShown && right.undo.canUndo)
            assertEquals(p[R.color.icon],(text(root,"文件") as ImageButton).imageTintList!!.defaultColor)
            if(p==Palette.IVORY)capture(root,"ivory")
        }
        c.pause().stop().destroy()
    }
    @Test fun reviewAndMistakeCanCoexistWithoutChangingOldSources() {
        val old=JSONObject().put("mistake",true).put("question","错因").put("answer","旧解析").put("source","保留")
        val w=Study.Kind.WRONG
        val r=Study.Kind.REVIEW
        assertNull(Study.record(old,r))
        val both=JSONObject(Study.update(old,r,JSONObject().put("question","复习").put("due",123L)))
        assertEquals("旧解析",Study.record(both,w)!!.getString("answer"))
        assertEquals("复习",Study.record(both,r)!!.getString("question"))
        val one=JSONObject(Study.update(both,w,null))
        assertNull(Study.record(one,w))
        assertEquals(123L,Study.record(one,r)!!.getLong("due"))
        assertEquals("保留",one.getString("source"))
        val card=JSONObject().put("mistake",false).put("question","记忆").put("interval",9)
        assertEquals(9,Study.record(card,r)!!.getInt("interval"))
        assertNull(Study.record(card,w))
    }

    @Test fun shelfShowsSeparateReviewAndWrongQuestionLists() {
        val nb=Repo.loadNotebook(sample())!!
        val items=nb.pages.first().items
        items[0].meta=JSONObject().put("mistake",true).put("question","错题甲").toString()
        items[1].meta=JSONObject().put("mistake",false).put("question","卡片乙").toString()
        items[2].meta=Study.update(JSONObject(),Study.Kind.REVIEW,JSONObject().put("question","卡片丙"))
        Repo.saveNotebook(nb)
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        idle()
        val root=c.get().window.decorView
        fun rows(label:String):String {
            (text(root,label).parent as View).performClick()
            val screen=home()
            if(label=="复习卡片") text(screen.window!!.decorView,"卡片目录").performClick()
            val value=if(label=="复习卡片") {
                val dialog=waitForDialog { it.listView!=null }
                val list=dialog.listView
                val rows=(0 until list.count).joinToString("|"){ list.getItemAtPosition(it).toString() }
                dialog.dismiss()
                rows
            } else all(screen.window!!.decorView).filterIsInstance<TextView>().joinToString { it.text }
            screen.dismiss()
            idle()
            return value
        }
        val review=rows("复习卡片")
        assertTrue(review.contains("卡片乙") && review.contains("卡片丙") && !review.contains("错题甲"))
        val wrong=rows("错题本")
        assertTrue(wrong.contains("错题甲") && !wrong.contains("卡片乙") && !wrong.contains("卡片丙"))
        c.pause().stop().destroy()
    }
    @Test fun deckRowBenchmark() {
        org.junit.Assume.assumeTrue(System.getenv("INKNOTE_BENCH") == "1")
        val book = Repo.loadNotebook(sample())!!
        val items = book.pages.single().items
        repeat(20) { i ->
            val item = TextItem("Q$i",0f,0f,100f,14f,Color.BLACK)
            item.meta = Study.update(JSONObject(), Study.Kind.REVIEW,
                JSONObject().put("origin","d$i").put("question","Q$i"))
            items.add(item)
        }
        Repo.saveNotebook(book)
        val c = Robolectric.buildActivity(LibraryActivity::class.java).setup()
        idle()
        Study.show(c.get(),Study.Kind.REVIEW)
        val screen = home()
        val grid = all(screen.window!!.decorView).filterIsInstance<android.widget.GridView>().single()
        var cell: View? = null
        fun bind() {
            repeat(40) { i -> cell = grid.adapter.getView(i%20,cell,grid) }
        }
        repeat(2) { bind() }
        val times = List(7) { kotlin.system.measureNanoTime { bind() } / 40 }.sorted()
        println("BENCH deck-cell median ${times[3]} ns/op range ${times.first()}..${times.last()}")
        screen.dismiss()
        c.pause().stop().destroy()
    }

    private fun home():StudyHome {
        repeat(400) {
            idle()
            val screen=org.robolectric.shadows.ShadowDialog.getLatestDialog() as? StudyHome
            if(screen!=null && screen.isShowing && all(screen.window!!.decorView).any { it.contentDescription=="返回" }) return screen
            Thread.sleep(10)
        }
        error("学习页没有打开")
    }

    private fun studyDialog(name:String)=waitForDialog { dialog ->
        all(dialog.window!!.decorView).any { it is TextView && it.isShown && it.text==name }
    }

    private fun preview(kind:Study.Kind)=waitForDialog {
        it.getButton(-1)?.text=="确认添加" && it.getButton(-1).isEnabled
    }.also {
        idle()
        text(it.window!!.decorView,if(kind==Study.Kind.WRONG) "预览错题" else "预览卡片")
        assertTrue(Study.scan(kind).cards.isEmpty())
    }
    private fun waitForDismiss(dialog:android.app.AlertDialog) {
        repeat(400) {
            idle()
            if (!dialog.isShowing) return
            Thread.sleep(10)
        }
        error("学习记录保存超时")
    }

    private fun awaitWorkbook(origin:String) {
        repeat(400) {
            idle()
            if (ShadowAlertDialog.getLatestAlertDialog()?.isShowing!=true &&
                Study.scan(Study.Kind.WRONG).workbooks.containsKey(origin)) return
            Thread.sleep(10)
        }
        error("错题未写入笔记")
    }

    private fun waitForDialog(test:(android.app.AlertDialog)->Boolean):android.app.AlertDialog {
        repeat(400) {
            idle()
            val current=ShadowAlertDialog.getLatestAlertDialog()
            if(current!=null && current.isShowing && test(current)) return current
            Thread.sleep(10)
        }
        error("未打开预期的学习窗口")
    }

    private fun excerptBook(source:String, page:String):String {
        val original=Repo.loadNotebook(source)!!
        val dest=Repo.createNotebook("摘录整理",null,Color.GRAY,Template.BLANK,-1,600f,840f).id
        val book=Repo.loadNotebook(dest)!!
        val clip=ImageItem("crop_test.png",RectF(32f,70f,542f,300f))
        val ref=Knowledge.ref(source,page,RectF(35f,78f,562f,320f))
        clip.meta=JSONObject().put("source",ref).toString()
        com.inknote.app.data.Exporter.renderCroppedRegionToFile(original.pages.first(),
            RectF(35f,78f,562f,320f),Repo.notebookDir(source),null,File(Repo.notebookDir(dest),clip.fileName))
        book.pages.first().items.add(clip)
        Repo.saveNotebook(book)
        return dest
    }

    @Test fun pagesFollowSourceAcrossPanesAndReopeningKeepsTheAnswers() {
        val a=Repo.loadNotebook(sample())!!
        val b=Repo.loadNotebook(sample())!!
        val dest=excerptBook(a.id,a.pages.first().id)
        val moved=Repo.loadNotebook(dest)!!
        fun mark(nb:Notebook,index:Int,title:String) {
            val item=nb.pages.first().items[index]
            item.meta=Study.update(Knowledge.meta(item.meta),Study.Kind.WRONG,JSONObject().put("question",title))
            Repo.saveNotebook(nb)
        }
        mark(a,0,"函数与极限")
        mark(b,2,"同名的另一本书")
        val deck=Study.scan(Study.Kind.WRONG)
        assertEquals(2,deck.cards.size)
        val first=WrongBooks.prepare(deck,a.id).book
        val previous=first.pages.single()
        assertFalse(previous.canEdit(previous.items.first()))
        assertTrue(previous.canInsert())
        previous.items.add(TextItem("第一次的答案",40f,470f,210f,15f,Color.BLUE).apply { layer="answer" })
        Repo.saveNotebook(first)
        mark(moved,0,"连续的定义")
        val updated=Study.scan(Study.Kind.WRONG)
        assertEquals(2,updated.cards.count { it.origin==a.id })
        val (book,at,changed)=WrongBooks.prepare(updated,a.id)
        assertTrue(changed)
        assertEquals(1,at)
        assertEquals(2,book.pages.size)
        assertEquals(first.id,book.id)
        assertEquals(previous.id,book.pages.first().id)
        assertTrue(book.pages.first().items.any { it is TextItem && it.text=="第一次的答案" })
        val last=book.pages.last()
        val picture=last.items.filterIsInstance<ImageItem>().single()
        assertTrue(last.height-picture.bounds.bottom>=520f)
        assertTrue(File(Repo.notebookDir(book.id),picture.fileName).isFile)
        assertFalse(WrongBooks.prepare(updated,a.id).changed)
        assertNotEquals(book.id,WrongBooks.prepare(updated,b.id).book.id)
        assertEquals(2,Study.scan(Study.Kind.WRONG).workbooks.size)
        val c=open(book.id)
        idle()
        val v=all(c.get().window.decorView).filterIsInstance<InkCanvasView>().single()
        v.scrollToPage(1)
        idle()
        Thread.sleep(120)
        idle()
        capture(c.get().window.decorView,"wrong-book")
        assertTrue(v.putText(1,null,TextItem("练习答案",50f,400f,300f,16f,Color.BLACK)))
        v.clearPage(1)
        assertEquals(3,v.notebook!!.pages.last().items.size)
        v.undoAction()
        c.pause().stop().destroy()
        val again=WrongBooks.prepare(Study.scan(Study.Kind.WRONG),a.id).book
        assertEquals(2,again.pages.size)
        assertEquals("练习答案",(again.pages.last().items.last() as TextItem).text)
    }

    @Test fun missingExcerptDoesNotBlockOtherQuestionsOrCreateBlankPages() {
        val source=Repo.loadNotebook(sample())!!
        val destination=excerptBook(source.id,source.pages.first().id)
        val moved=Repo.loadNotebook(destination)!!
        val clip=moved.pages.first().items.single() as ImageItem
        clip.meta=Study.update(JSONObject(clip.meta),Study.Kind.WRONG,JSONObject().put("question","待恢复的图片"))
        Repo.saveNotebook(moved)
        val first=source.pages.first().items.first()
        first.meta=Study.update(JSONObject(),Study.Kind.WRONG,JSONObject().put("question","仍能练习的题目"))
        Repo.saveNotebook(source)
        val pic=File(Repo.notebookDir(destination),clip.fileName)
        val tmp=File(pic.parentFile,"restore-later.png")
        check(pic.renameTo(tmp))
        val shelf=Study.scan(Study.Kind.WRONG)
        val result=WrongBooks.prepare(shelf,source.id)
        assertEquals(1,result.book.pages.size)
        assertEquals(listOf(clip.uid),result.missing)
        check(tmp.renameTo(pic))
        val recovered=WrongBooks.prepare(shelf,source.id)
        assertEquals(result.book.id,recovered.book.id)
        assertEquals(2,recovered.book.pages.size)
        assertTrue(recovered.missing.isEmpty())
    }

    @Test fun shelfHidesRenamedLegacyWorkbookButKeepsNormalNamesAndCopies() {
        val folder=Repo.createFolder("函数专题",null)
        val original=Repo.loadNotebook(sample())!!
        Repo.move(original.id,folder.id)
        original.pages.first().items.first().meta=Study.update(JSONObject(),Study.Kind.WRONG,
            JSONObject().put("question","函数与极限"))
        Repo.saveNotebook(original)
        val book=WrongBooks.prepare(Study.scan(Study.Kind.WRONG),original.id).book
        val normal=Repo.createNotebook(book.title,folder.id,Color.GRAY,Template.BLANK,-1,600f,840f)
        val copy=Repo.duplicate(book.id)!!
        Repo.rename(book.id,"专属练习")
        Repo.toggleStar(book.id)
        assertEquals(folder.id,Repo.getActive(book.id)!!.parentId)
        val expected=setOf(original.id,normal.id,copy.id)
        assertEquals(expected,Repo.children(folder.id).map { it.id }.toSet())
        Repo.reload()
        assertEquals(expected,Repo.children(folder.id).map { it.id }.toSet())

        val index=File(App.instance.filesDir,"library.json")
        val old=org.json.JSONArray(index.readText())
        for(i in 0 until old.length()) old.getJSONObject(i).remove("wrongBook")
        index.writeText(old.toString())
        Repo.reload()
        val host=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val root=host.get().window.decorView
        for(i in 0..300) {
            idle()
            if(all(root).filterIsInstance<TextView>().any { it.isShown && it.text=="3" }) break
            Thread.sleep(10)
        }
        assertEquals(expected,Repo.children(folder.id).map { it.id }.toSet())
        assertFalse(Repo.recent().any { it.id==book.id })
        assertFalse(Repo.starred().any { it.id==book.id })
        assertFalse(Repo.search("专属").any { it.id==book.id })
        assertFalse(Repo.shelfEntries().any { it.id==book.id })
        assertEquals(book.id,Study.scan(Study.Kind.WRONG).workbooks[original.id])
        val row=text(root,folder.name).parent as View
        text(row,"3")
        row.performClick()
        idle()
        val grid=all(root).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().first()
        assertEquals(3,grid.adapter!!.itemCount)
        text(grid,original.title)
        text(grid,normal.name)
        text(grid,copy.name)
        val search=all(root).filterIsInstance<android.widget.EditText>().single { it.hint=="搜索书架" }
        search.setText("专")
        idle()
        assertEquals(1,grid.adapter!!.itemCount)
        text(grid,folder.name)
        search.setText("专属练习")
        idle()
        assertEquals(0,grid.adapter!!.itemCount)
        host.pause().stop().destroy()
    }

    @Test fun workbookOpensOnlyFromStudyAndReturnsToTheSameHome() {
        val original=Repo.loadNotebook(sample())!!
        original.pages.first().items.first().meta=Study.update(JSONObject(),Study.Kind.WRONG,
            JSONObject().put("question","函数与极限"))
        Repo.saveNotebook(original)
        val book=WrongBooks.prepare(Study.scan(Study.Kind.WRONG),original.id).book
        val host=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val a=host.get()
        idle()
        val shelf=all(a.window.decorView).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().first()
        text(shelf,original.title)
        assertFalse(all(shelf).filterIsInstance<TextView>().any { it.text==book.title })
        (text(a.window.decorView,"错题本").parent as View).performClick()
        val hub=home()
        val grid=all(hub.window!!.decorView).filterIsInstance<android.widget.GridView>().single()
        assertEquals(1,grid.count)
        grid.performItemClick(grid.adapter.getView(0,null,grid),0,0L)
        for(i in 0..300) {
            idle()
            if(Shadows.shadowOf(a).peekNextStartedActivity()!=null) break
            Thread.sleep(10)
        }
        val request=Shadows.shadowOf(a).nextStartedActivity
        assertEquals(book.id,request.getStringExtra(EditorActivity.EXTRA_NOTEBOOK_ID))
        val editor=Robolectric.buildActivity(EditorActivity::class.java,request).setup()
        idle()
        editor.get().onBackPressedDispatcher.onBackPressed()
        idle()
        editor.pause().stop().destroy()
        assertSame(hub,a.studyHome)
        assertTrue(hub.isShowing)
        text(hub.window!!.decorView,"1 道错题")
        hub.cancel()
        idle()
        assertNull(a.studyHome)
        host.pause().stop().destroy()
    }

    @Test fun questionDirectoryJumpsToTheChosenPageAndAddingInsideABookKeepsExistingWork() {
        val source=Repo.loadNotebook(sample())!!
        val items=source.pages.first().items
        for(i in 0..1) items[i].meta=Study.update(JSONObject(),Study.Kind.WRONG,
            JSONObject().put("question",if(i==0) "函数与极限" else "连续的定义"))
        Repo.saveNotebook(source)
        val book=WrongBooks.prepare(Study.scan(Study.Kind.WRONG),source.id).book
        book.pages.first().bookmarked=true
        book.lastPage=1
        Repo.saveNotebook(book)
        val other=Repo.loadNotebook(sample())!!
        excerptBook(source.id,source.pages.first().id)
        excerptBook(other.id,other.pages.first().id)
        val host=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        Study.show(host.get(),Study.Kind.WRONG)
        val hub=home()
        val screen=hub.window!!.decorView
        text(screen,"上次练到第 2 题")
        capture(screen,"study-directory-home")
        text(screen,"目录").performClick()
        val dialog=waitForDialog { it.listView!=null }
        val list=dialog.listView
        assertEquals(2,list.count)
        assertTrue(list.getItemAtPosition(0).toString().contains("已加书签"))
        repeat(6) { Thread.sleep(10); idle() }
        capture(dialog.window!!.decorView,"question-directory")
        list.performItemClick(list.adapter.getView(0,null,list),0,0L)
        for(i in 0..300) {
            idle()
            if(Shadows.shadowOf(host.get()).peekNextStartedActivity()!=null) break
            Thread.sleep(10)
        }
        val intent=Shadows.shadowOf(host.get()).nextStartedActivity
        assertEquals(book.pages.first().id,JSONObject(intent.getStringExtra("focus")!!).getString("page"))
        val editor=Robolectric.buildActivity(EditorActivity::class.java,intent).setup()
        idle()
        val root=editor.get().window.decorView
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        assertEquals(0,cv.currentPageIndex())
        assertTrue(cv.putText(0,null,TextItem("解题步骤",90f,260f,160f,16f,Color.BLUE)))
        text(root,"添加错题").performClick()
        val clips=waitForDialog { it.listView!=null }.listView
        assertEquals(1,clips.count)
        clips.performItemClick(clips.adapter.getView(0,null,clips),0,0L)
        val add=waitForDialog { it.getButton(-1)?.text=="确认添加" && it.getButton(-1).isEnabled }
        assertEquals(2,cv.notebook!!.pages.size)
        add.getButton(-1).performClick()
        for(i in 0..300) {
            idle()
            if(cv.notebook!!.pages.size==3) break
            Thread.sleep(10)
        }
        assertEquals(3,cv.notebook!!.pages.size)
        assertEquals(2,cv.currentPageIndex())
        assertTrue(cv.notebook!!.pages.first().items.any { it is TextItem && it.text=="解题步骤" })
        text(root,"添加错题").performClick()
        val original=studyReader()
        assertEquals(source.id,all(original).filterIsInstance<InkCanvasView>().single().notebook!!.id)
        text(original,"取消").performClick()
        idle()
        assertEquals(2,cv.currentPageIndex())
        text(root,"返回错题本主页").performClick()
        idle()
        assertTrue(editor.get().isFinishing)
        editor.pause().stop().destroy()
        assertTrue(hub.isShowing)
        host.pause().stop().destroy()
        val updated=Study.scan(Study.Kind.WRONG)
        assertEquals(3,updated.questions[source.id]!!.size)
        assertTrue(updated.questions[source.id]!!.last().current)
        assertEquals(other.id,updated.excerpts.single().origin)
    }

    @Test fun missingImageBlocksConfirmationAndLeavesNoStudyRecord() {
        val book=Repo.loadNotebook(sample())!!
        val id=excerptBook(book.id,book.pages.first().id)
        val shelf=Study.scan(Study.Kind.WRONG)
        assertTrue(shelf.excerpts.single().preview!!.delete())
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        Study.addFromShelf(c.get(),Study.Kind.WRONG,shelf)
        val list=waitForDialog { it.listView!=null }.listView
        list.performItemClick(list.adapter.getView(0,null,list),0,0L)
        val dialog=studyDialog("无法读取原图，请重新选择摘录")
        assertFalse(dialog.getButton(-1).isEnabled)
        dialog.cancel()
        idle()
        assertTrue(Study.scan(Study.Kind.WRONG).cards.isEmpty())
        assertFalse(JSONObject(Repo.loadNotebook(id)!!.pages.first().items.single().meta).has("wrongQuestion"))
        c.pause().stop().destroy()
    }

    private fun studyReader():View {
        for(i in 0..300) {
            idle()
            val d=org.robolectric.shadows.ShadowDialog.getLatestDialog()
            if(d?.isShowing==true && all(d.window!!.decorView).any { it is InkCanvasView && it.cropCaptureMode })
                return d.window!!.decorView
            Thread.sleep(10)
        }
        error("未打开原书摘录界面")
    }

    @Test fun fileQuestionCanBeCapturedWithOtherExcerptsPresentAndLeavesSourceUnchanged() {
        val book=Repo.loadNotebook(sample())!!
        book.pages.add(Page())
        Repo.saveNotebook(book)
        val data=File(Repo.notebookDir(book.id),"notebook.bin")
        val original=data.readBytes()
        excerptBook(book.id,book.pages.first().id)
        repeat(8) { Repo.createNotebook("课堂笔记 ${it+1}",null,Color.GRAY,Template.BLANK,-1,600f,840f) }
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val a=c.get()
        Study.show(a,Study.Kind.WRONG)
        val hub=home()
        text(hub.window!!.decorView,"＋ 添加错题").performClick()
        val choices=waitForDialog { it.listView!=null }
        assertEquals(1,choices.listView.count)
        repeat(6) { Thread.sleep(10);idle() }
        capture(choices.window!!.decorView,"add-source")
        text(choices.window!!.decorView,"从文件摘录").performClick()
        val files=waitForDialog { it!==choices && it.listView!=null }
        val list=files.listView
        val search=all(files.window!!.decorView).filterIsInstance<android.widget.EditText>().single()
        search.setText("没有匹配的书")
        idle()
        assertEquals(0,list.count)
        search.setText("高等数学")
        idle()
        assertEquals(1,list.count)
        capture(files.window!!.decorView,"select-file")
        val index=(0 until list.count).first { list.getItemAtPosition(it).toString().startsWith(book.title) }
        list.performItemClick(list.adapter.getView(index,null,list),index,index.toLong())
        val screen=studyReader()
        val cv=all(screen).filterIsInstance<InkCanvasView>().single()
        assertTrue(cv.readOnly)
        assertNotNull(cv.overlay)
        text(screen,"下一页").performClick()
        idle()
        assertEquals(1,cv.currentPageIndex())
        text(screen,"上一页").performClick()
        idle()
        fun select():android.app.AlertDialog {
            pull(cv,cv.width/2-260*cv.scale,12+78*cv.scale,520*cv.scale,134*cv.scale)
            capture(screen,"file-capture")
            text(screen,"预览错题").performClick()
            return preview(Study.Kind.WRONG)
        }
        val first=select()
        first.getButton(-2).performClick()
        idle()
        assertTrue(Study.scan(Study.Kind.WRONG).workbooks.isEmpty())
        assertTrue(screen.isShown)
        val second=select()
        capture(second.window!!.decorView,"file-question")
        second.getButton(-1).performClick()
        awaitWorkbook(book.id)
        val shelf=Study.scan(Study.Kind.WRONG)
        val id=shelf.workbooks.getValue(book.id)
        val card=shelf.cards.single()
        assertEquals(id,card.book)
        assertEquals(book.pages.first().id,card.captureSource!!.getString("page"))
        assertEquals(1,shelf.excerpts.size)
        assertEquals(1,Study.scan(Study.Kind.REVIEW).excerpts.size)
        val stored=Repo.loadNotebook(id)!!.pages.single()
        assertEquals(card.key,WrongBooks.key(stored,id))
        assertNotNull(Study.picture(card,false,true))
        assertNotNull(Study.questionRecord(JSONObject(stored.layerState),book.id,card.key))
        assertFalse(WrongBooks.prepare(shelf,book.id).changed)
        assertArrayEquals(original,data.readBytes())
        c.pause().stop().destroy()
    }

    @Test fun fileCaptureKeepsTheChosenPdfPageAndItsBackground() {
        val book=Repo.loadNotebook(sample())!!
        book.pages.add(Page(template=Template.BLANK,width=600f,height=840f,pdfIndex=1))
        Repo.saveNotebook(book)
        val a=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val pages=com.inknote.app.ink.PdfPages(object:com.inknote.app.ink.PdfSource {
            override val pageCount=2
            override fun render(index:Int,widthPx:Int,tile:com.inknote.app.ink.PdfTile?)=
                Bitmap.createBitmap(widthPx,tile?.heightPx ?: 300,Bitmap.Config.ARGB_8888).apply {
                    eraseColor(if(index==1) Color.BLUE else Color.RED)
                }
            override fun close() {}
        })
        StudyCapture.reader(a.get(),Study.scan(Study.Kind.WRONG),book,pages)
        val screen=studyReader()
        text(screen,"1 / 2").performClick()
        val jump=studyDialog("跳转到页码")
        all(jump.window!!.decorView).filterIsInstance<android.widget.EditText>().single().setText("2")
        jump.getButton(-1).performClick()
        idle()
        val cv=all(screen).filterIsInstance<InkCanvasView>().single()
        assertEquals(1,cv.currentPageIndex())
        pull(cv,cv.width/2f-120f,150f,240f,120f)
        text(screen,"预览错题").performClick()
        preview(Study.Kind.WRONG).getButton(-1).performClick()
        awaitWorkbook(book.id)
        val card=Study.scan(Study.Kind.WRONG).cards.single()
        assertEquals(book.pages[1].id,card.captureSource!!.getString("page"))
        val pixels=Study.picture(card,false,true)!!
        assertEquals(Color.BLUE,pixels.getPixel(pixels.width/2,pixels.height/2))
        a.pause().stop().destroy()
    }

    @Test fun croppingInPreviewNeverChangesTheSourceOrReviewCard() {
        val book=Repo.loadNotebook(sample())!!
        excerptBook(book.id,book.pages.first().id)
        val shelf=Study.scan(Study.Kind.WRONG)
        val file=shelf.excerpts.single().preview!!
        val bytes=file.readBytes()
        val src=Study.excerptImage(file)!!
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        Study.addFromShelf(c.get(),Study.Kind.WRONG,shelf)
        val list=waitForDialog { it.listView!=null }.listView
        list.performItemClick(list.adapter.getView(0,null,list),0,0L)
        val dialog=preview(Study.Kind.WRONG)
        val root=dialog.window!!.decorView
        text(root,"裁剪题目").performClick()
        idle()
        val crop=org.robolectric.shadows.ShadowDialog.getLatestDialog()
        val screen=crop.window!!.decorView
        val sheet=all(screen).filterIsInstance<ScanSheet>().single()
        val scale=minOf((sheet.width-52f)/src.width,(sheet.height-52f)/src.height)
        val h=src.height*scale
        pull(sheet,sheet.width/2f,sheet.height/2f+h/2,0f,-h*.44f)
        capture(screen,"trim-question")
        text(screen,"完成").performClick()
        for(i in 0..200) {
            idle()
            if(!crop.isShowing) break
            Thread.sleep(10)
        }
        assertFalse(crop.isShowing)
        assertTrue(dialog.isShowing)
        assertTrue(Study.scan(Study.Kind.WRONG).cards.isEmpty())
        capture(root,"trimmed-preview")
        dialog.getButton(-1).performClick()
        awaitWorkbook(book.id)
        val refreshed=Study.scan(Study.Kind.WRONG)
        val card=refreshed.cards.single()
        val picture=Study.picture(card,false,true)!!
        assertEquals(src.width,picture.width)
        assertEquals(src.height*.56f,picture.height.toFloat(),1f)
        val notebook=Repo.loadNotebook(refreshed.workbooks.getValue(book.id))!!
        val item=notebook.pages.single().items.filterIsInstance<ImageItem>().single()
        val snapshot=Study.excerptImage(File(Repo.notebookDir(notebook.id),item.fileName))!!
        assertEquals(picture.height,snapshot.height)
        assertArrayEquals(bytes,file.readBytes())
        val review=Study.scan(Study.Kind.REVIEW).excerpts.single()
        assertEquals(src.height,Study.picture(review,false,true)!!.height)
        c.pause().stop().destroy()
    }

    @Test fun libraryCanStartFromAnUnmarkedExcerptOrGoStraightToCropping() {
        val source=Repo.loadNotebook(sample())!!
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val a=c.get()
        idle()
        fun clickFirstRow() {
            val list=waitForDialog { it.listView!=null }.listView
            list.performItemClick(list.adapter.getView(0,null,list),0,0L)
            idle()
        }
        Study.show(a,Study.Kind.WRONG)
        text(home().window!!.decorView,"从文件摘录").performClick()
        clickFirstRow()
        val crop=studyReader()
        assertEquals(source.id,all(crop).filterIsInstance<InkCanvasView>().single().notebook!!.id)
        text(crop,"取消").performClick()
        idle()
        a.studyHome!!.dismiss()
        val dest=excerptBook(source.id,source.pages.first().id)
        Study.show(a,Study.Kind.WRONG)
        val hub=home()
        val empty=hub.window!!.decorView
        text(empty,"还没有错题本")
        assertFalse(all(empty).filterIsInstance<TextView>().any { it.text.contains("摘录整理") })
        capture(empty,"study-empty")
        text(empty,"＋ 添加错题").performClick()
        val rows=waitForDialog { it.listView!=null }
        repeat(8) { Thread.sleep(10); idle() }
        capture(rows.window!!.decorView,"study-excerpts")
        clickFirstRow()
        val choice=preview(Study.Kind.WRONG)
        capture(choice.window!!.decorView,"preview-question")
        choice.getButton(-2).performClick()
        idle()
        assertTrue(rows.isShowing)
        assertTrue(Study.scan(Study.Kind.WRONG).workbooks.isEmpty())
        val list=rows.listView
        list.performItemClick(list.adapter.getView(0,null,list),0,0L)
        val confirmed=preview(Study.Kind.WRONG)
        all(confirmed.window!!.decorView).filterIsInstance<android.widget.EditText>().single().setText("函数与极限")
        confirmed.getButton(-1).performClick()
        confirmed.getButton(-1).performClick()
        awaitWorkbook(source.id)
        val shelf=Study.scan(Study.Kind.WRONG)
        val id=shelf.workbooks.getValue(source.id)
        assertEquals(id,Shadows.shadowOf(a).nextStartedActivity.getStringExtra(EditorActivity.EXTRA_NOTEBOOK_ID))
        assertEquals(dest,shelf.cards.single().book)
        assertTrue(shelf.excerpts.isEmpty())
        assertEquals("函数与极限",shelf.cards.single().data.getString("question"))
        assertTrue(hub.isShowing)
        c.pause().stop().restart().start().resume()
        repeat(8) { Thread.sleep(10); idle() }
        capture(hub.window!!.decorView,"study-books")
        val grid=all(hub.window!!.decorView).filterIsInstance<android.widget.GridView>().single()
        assertEquals(1,grid.count)
        grid.performItemClick(grid.getChildAt(0),0,0L)
        for (i in 0..300) {
            idle()
            if(Shadows.shadowOf(a).peekNextStartedActivity()!=null) break
            Thread.sleep(10)
        }
        assertEquals(id,Shadows.shadowOf(a).nextStartedActivity.getStringExtra(EditorActivity.EXTRA_NOTEBOOK_ID))
        assertSame(hub,a.studyHome)
        assertTrue(hub.isShowing)
        val editor=open(id)
        idle()
        editor.get().onBackPressedDispatcher.onBackPressed()
        idle()
        assertTrue(Shadows.shadowOf(editor.get()).resultIntent.getBooleanExtra(EditorActivity.EXTRA_RETURN_TO_WRONG_BOOKS,false))
        editor.pause().stop().destroy()
        text(hub.window!!.decorView,"返回").performClick()
        idle()
        assertNull(a.studyHome)
        c.pause().stop().destroy()
    }

    private fun addSolution(root:View, withPhoto:Boolean=true) {
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        val drawing=cv.notebook!!.pages.single()
        val x=cv.width*.37f
        val y=cv.height*.19f
        motion(cv,0,x,y)
        motion(cv,2,x+35,y+10)
        motion(cv,1,x+75,y-10)
        assertTrue(drawing.items.any { it is Stroke })
        text(root,"文字").performClick()
        motion(cv,0,x,y+36)
        motion(cv,1,x,y+36)
        val field=waitForDialog { it.getButton(-1)?.text=="确定" }
        all(field.window!!.decorView).filterIsInstance<android.widget.EditText>().single().setText("由连续性可知极限为 4")
        field.getButton(-1).performClick()
        idle()
        assertTrue(drawing.items.any { it is TextItem })
        if(withPhoto) {
            text(root,"从摘录插入").performClick()
            val clips=waitForDialog { it.listView!=null }.listView
            clips.performItemClick(clips.adapter.getView(0,null,clips),0,0L)
            for (i in 0..300) {
                idle()
                if(drawing.items.any { it is ImageItem }) break
                Thread.sleep(10)
            }
            assertTrue(drawing.items.any { it is ImageItem })
        }
    }

    @Test fun tapedQuestionKeepsItsRevealedAnswerOffThePracticeLayer() {
        val source=Repo.loadNotebook(sample())!!
        val tape=TapeItem(185f,172f,345f,172f,17f,Color.YELLOW)
        tape.meta=Study.update(JSONObject(),Study.Kind.WRONG,JSONObject().put("question","胶带题"))
        source.pages.single().items.add(tape)
        Repo.saveNotebook(source)
        val sheet=WrongBooks.prepare(Study.scan(Study.Kind.WRONG),source.id).book.pages.single()
        assertEquals(1,sheet.visibleItems().filterIsInstance<ImageItem>().size)
        assertEquals(1,SolutionSheet.drawing(sheet).items.filterIsInstance<ImageItem>().size)
        assertTrue(sheet.items.filterIsInstance<ImageItem>().none { sheet.canEdit(it) })
    }

    private fun captureSolutionFromFile(parent:View,source:String) {
        text(parent,"从文件摘录").performClick()
        val files=waitForDialog { it.listView!=null }
        val list=files.listView
        val pos=(0 until list.count).first { list.getItemAtPosition(it).toString().startsWith(source) }
        list.performItemClick(list.adapter.getView(pos,null,list),pos,pos.toLong())
        val screen=studyReader()
        val reader=all(screen).filterIsInstance<InkCanvasView>().single()
        assertTrue(reader.readOnly)
        pull(reader,reader.width/2-260*reader.scale,12+78*reader.scale,520*reader.scale,134*reader.scale)
        capture(screen,"solution-file")
        text(screen,"预览解析").performClick()
        val preview=waitForDialog { it.getButton(-1)?.text=="插入解析" && it.getButton(-1).isEnabled }
        assertTrue(all(preview.window!!.decorView).none { it is android.widget.EditText })
        capture(preview.window!!.decorView,"solution-preview")
        preview.getButton(-1).performClick()
        idle()
    }

    @Test fun solutionFileCaptureWorksFromDirectoryAndExistingSheetWithoutEditingSource() {
        val nb=Repo.loadNotebook(sample())!!
        val anchor=nb.pages.first().items.first()
        anchor.meta=Study.update(JSONObject(),Study.Kind.WRONG,JSONObject().put("question","函数连续的定义"))
        Repo.saveNotebook(nb)
        val file=File(Repo.notebookDir(nb.id),"notebook.bin")
        val bytes=file.readBytes()
        val wb=WrongBooks.prepare(Study.scan(Study.Kind.WRONG),nb.id).book
        val library=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        StudyDirectory.questions(library.get(),Study.scan(Study.Kind.WRONG))
        val directory=waitForDialog { it.listView!=null }
        text(directory.window!!.decorView,"补解析").performClick()
        val edit=studyDialog("保存解析")
        val fields=edit.window!!.decorView
        captureSolutionFromFile(fields,nb.title)
        capture(fields,"solution-directory")
        edit.getButton(-1).performClick()
        waitForDismiss(edit)
        assertTrue(Study.scan(Study.Kind.WRONG).questions.getValue(nb.id).single().hasSolution)
        directory.dismiss()
        library.pause().stop().destroy()
        val c=open(wb.id)
        idle()
        val root=c.get().window.decorView
        text(root,"查看解析").performClick()
        val dialog=studyDialog("编辑解析")
        val sheet=dialog.window!!.decorView
        capture(sheet,"solution-entry")
        captureSolutionFromFile(sheet,nb.title)
        val cv=all(sheet).filterIsInstance<InkCanvasView>().single()
        for(t in 0..400) {
            idle()
            if(cv.notebook!!.pages.single().items.size==2) break
            Thread.sleep(10)
        }
        assertEquals(2,cv.notebook!!.pages.single().items.size)
        text(sheet,"保存解析").performClick()
        waitForDismiss(dialog)
        c.pause().stop().destroy()
        val page=Repo.loadNotebook(wb.id)!!.pages.single()
        val clips=page.items.filterIsInstance<ImageItem>().filter { it.layer==SolutionSheet.LAYER }
        assertEquals(2,clips.size)
        assertEquals(2,clips.map { it.fileName }.distinct().size)
        assertTrue(clips.all { File(Repo.notebookDir(wb.id),it.fileName).isFile })
        assertTrue(page.visibleItems().none { it.layer==SolutionSheet.LAYER })
        assertArrayEquals(bytes,file.readBytes())
        assertEquals(1,Study.scan(Study.Kind.WRONG).wrongDeck().size)
        assertTrue(Study.scan(Study.Kind.REVIEW).cards.isEmpty())
    }

    @Test fun solutionIsHiddenAndFollowsOnlyItsOwnQuestionAcrossReopen() {
        Prefs.stylusOnly=false
        val original=Repo.loadNotebook(sample())!!
        val dest=excerptBook(original.id,original.pages.single().id)
        for(i in 0..1) original.pages.single().items[i].meta=Study.update(JSONObject(),Study.Kind.WRONG,
            JSONObject().put("question","练习 ${i+1}").put("answer",if(i==0) "" else "第二题的解析"))
        Repo.saveNotebook(original)
        val id=WrongBooks.prepare(Study.scan(Study.Kind.WRONG),original.id).book.id
        val c=open(id)
        idle()
        val root=c.get().window.decorView
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        val p=cv.notebook!!.pages.first()
        assertTrue(cv.putText(0,null,TextItem("第一次作答",90f,240f,180f,16f,Color.BLUE)))
        text(root,"查看解析").performClick()
        val sheet=studyDialog("保存解析")
        chooseSheetPen(text(sheet.window!!.decorView, "手写"), StrokeKind.BRUSH)
        addSolution(sheet.window!!.decorView)
        text(sheet.window!!.decorView,"保存解析").performClick()
        waitForDismiss(sheet)
        assertEquals(3,p.items.count { it.layer==SolutionSheet.LAYER })
        assertTrue(p.visibleItems().none { it.layer==SolutionSheet.LAYER })
        assertTrue(p.visibleItems().any { it is TextItem && it.text=="第一次作答" })
        cv.scrollToPage(1)
        idle()
        text(root,"查看解析").performClick()
        val second=studyDialog("编辑解析")
        assertEquals(1,cv.currentPageIndex())
        val labels=all(second.window!!.decorView).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
        assertTrue(labels.toString(),"第二题的解析" in labels)
        assertTrue(all(second.window!!.decorView).filterIsInstance<InkCanvasView>().single().notebook!!.pages.single().items.isEmpty())
        text(second.window!!.decorView,"返回练习").performClick()
        c.pause().stop().destroy()
        val originalClip=Repo.loadNotebook(dest)!!.pages.single().items.single() as ImageItem
        assertTrue(File(Repo.notebookDir(dest),originalClip.fileName).renameTo(File(Repo.notebookDir(dest),"missing.png")))
        val again=open(id)
        idle()
        val screen=again.get().window.decorView
        val view=all(screen).filterIsInstance<InkCanvasView>().single()
        view.scrollToPage(0)
        idle()
        text(screen,"查看解析").performClick()
        val reopened=studyDialog("编辑解析")
        val panel=reopened.window!!.decorView
        val drawing=all(panel).filterIsInstance<InkCanvasView>().single().notebook!!.pages.single()
        assertEquals(3,drawing.items.size)
        val answerPen = drawing.items.filterIsInstance<Stroke>().single()
        assertEquals(StrokeKind.BRUSH, answerPen.kind)
        assertTrue(answerPen.tip.tapered)
        assertTrue(File(Repo.notebookDir(id),drawing.items.filterIsInstance<ImageItem>().single().fileName).exists())
        val bitmap=Study.solution(Study.scan(Study.Kind.WRONG).cards.first())!!
        assertTrue(bitmap.width>50)
        bitmap.recycle()
        capture(panel,"study-solution")
        text(panel,"返回练习").performClick()
        again.pause().stop().destroy()
    }

    @Test fun independentAnswerCanChangePensWithoutAffectingTheQuestion() {
        Prefs.stylusOnly = false
        val c = Robolectric.buildActivity(LibraryActivity::class.java).setup()
        idle()
        val image = Bitmap.createBitmap(180, 24, Bitmap.Config.ARGB_8888)
        Practice.wrong(c.get(), sample(), "original", "写出证明", "略", { null }) { image }
        val dlg = studyDialog("保存作答")
        val root = dlg.window!!.decorView
        val cv = all(root).filterIsInstance<InkCanvasView>().single()
        val page = cv.notebook!!.pages.single()
        val question = page.items.toList()
        chooseSheetPen(text(root, "✓ 笔"), StrokeKind.CHISEL)
        text(root, "橡皮").performClick()
        text(root, "斜头笔").performClick()
        assertEquals(StrokeKind.CHISEL, cv.tool.kind)
        val x = cv.width * .4f
        val y = cv.height * .62f
        motion(cv, 0, x, y)
        motion(cv, 2, x + 28f, y - 20f)
        motion(cv, 1, x + 58f, y)
        assertEquals(StrokeKind.CHISEL, (page.items.last() as Stroke).kind)
        assertEquals("answer", page.items.last().layer)
        text(root, "清空草稿").performClick()
        assertEquals(question, page.items)
        dlg.dismiss()
        c.pause().stop().destroy()
    }

    @Test fun deckBackRetainsHandwritingTextAndExcerptAfterGrading() {
        Prefs.stylusOnly=false
        val source=Repo.loadNotebook(sample())!!
        excerptBook(source.id,source.pages.single().id)
        source.pages.single().items.first().meta=Study.update(JSONObject(),Study.Kind.REVIEW,
            JSONObject().put("question","连续的定义"))
        Repo.saveNotebook(source)
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        idle()
        Study.show(c.get(),Study.Kind.REVIEW)
        val home=home().window!!.decorView
        capture(home,"study-decks")
        assertTrue(all(home).filterIsInstance<TextView>().none { it.text.contains("摘录整理") })
        text(home,"开始复习").performClick()
        val viewer=studyDialog("翻面看答案")
        val root=viewer.window!!.decorView
        text(root,"编辑背面").performClick()
        val back=studyDialog("保存背面")
        addSolution(back.window!!.decorView)
        text(back.window!!.decorView,"保存背面").performClick()
        waitForDismiss(back)
        for (i in 0..300) {
            idle()
            if(all(root).any { it.isShown && it.contentDescription=="卡片背面解析" }) break
            Thread.sleep(10)
        }
        assertTrue(all(root).any { it.isShown && it.contentDescription=="卡片背面解析" })
        capture(root,"study-back")
        text(root,"对照题面").performClick()
        idle()
        assertFalse(all(root).any { it.isShown && it.contentDescription=="卡片背面解析" })
        text(root,"简单").performClick()
        waitForDismiss(viewer)
        val card=Study.scan(Study.Kind.REVIEW).cards.single()
        assertTrue(card.data.getLong("due")>System.currentTimeMillis())
        assertTrue(SolutionSheet.hasBack(card))
        val bitmap=SolutionSheet.cardPreview(c.get(),card)!!
        assertTrue(bitmap.width>50)
        bitmap.recycle()
        assertEquals(source.pages.single().items.size,Repo.loadNotebook(source.id)!!.pages.single().items.size)
        c.pause().stop().destroy()
    }

    @Test fun studyDirectoryLinksFilteredQuestionToCardAndKeepsOriginalWhenRemoved() {
        val nb=Repo.loadNotebook(sample())!!
        for(i in 0..2) {
            val data=JSONObject().put("question",listOf("极限的定义","函数的连续性","中值定理")[i])
                .put("reason",if(i==1) "忽略条件 #定义域" else "计算")
                .put("answer",if(i==1) "私有答案" else "")
            nb.pages.first().items[i].meta=Study.update(JSONObject(),Study.Kind.WRONG,data)
        }
        Repo.saveNotebook(nb)
        val wb=WrongBooks.prepare(Study.scan(Study.Kind.WRONG),nb.id).book
        wb.pages[1].bookmarked=true
        Repo.saveNotebook(wb)
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val a=c.get()
        idle()
        val shelf=Study.scan(Study.Kind.WRONG)
        StudyDirectory.questions(a,shelf)
        val dialog=waitForDialog { it.listView!=null }
        val root=dialog.window!!.decorView
        val search=all(root).filterIsInstance<android.widget.EditText>().single()
        search.setText("不存在")
        idle()
        assertFalse(dialog.getButton(-1).isEnabled)
        search.setText("高等数学 定义域")
        idle()
        assertEquals(1,dialog.listView.count)
        text(root,"已加书签").performClick()
        idle()
        assertEquals(1,dialog.listView.count)
        assertTrue(dialog.listView.getItemAtPosition(0).toString().contains("连续性"))
        assertFalse(dialog.listView.getItemAtPosition(0).toString().contains("私有答案"))
        capture(root,"filtered-directory")
        text(root,"制卡").performClick()
        val confirm=studyDialog("确认制卡")
        confirm.getButton(-1).performClick()
        waitForDismiss(dialog)
        val card=Study.scan(Study.Kind.REVIEW).cards.single()
        assertEquals(wb.id,card.book)
        assertEquals(wb.pages[1].id,card.page)
        assertEquals("私有答案",card.data.getString("answer"))
        assertTrue(card.preview!!.isFile)
        Study.practiceDeck(a,listOf(card)) {}
        val linked=studyDialog("回到错题")
        val face=linked.window!!.decorView
        assertTrue(text(face,"手写").isSelected)
        assertFalse(all(face).any { it is TextView && it.isShown && it.text=="私有答案" })
        text(face,"翻面看答案").performClick()
        idle()
        assertTrue(text(face,"私有答案").isShown)
        text(face,"退出复习").performClick()
        waitForDismiss(linked)
        StudyDirectory.cards(a,listOf(card)) { fail("编辑不能启动复习") }
        val manage=waitForDialog { it.listView!=null }
        text(manage.window!!.decorView,"编辑").performClick()
        studyDialog("移除卡片").getButton(-3).performClick()
        studyDialog("移除").getButton(-1).performClick()
        waitForDismiss(manage)
        assertTrue(Study.scan(Study.Kind.REVIEW).cards.isEmpty())
        assertEquals(3,Study.scan(Study.Kind.WRONG).wrongDeck().size)
        assertEquals(3,Repo.loadNotebook(wb.id)!!.pages.size)
        assertTrue(card.preview.isFile)
        c.pause().stop().destroy()
    }

    @Test fun studyExplanationUpdatesTheFilteredListAndLinkedAnswerWithoutChangingTheSource() {
        val nb=Repo.loadNotebook(sample())!!
        val anchor=nb.pages.first().items.first()
        anchor.meta=Study.update(JSONObject(),Study.Kind.WRONG,JSONObject().put("question","多项式求导"))
        Repo.saveNotebook(nb)
        val wb=WrongBooks.prepare(Study.scan(Study.Kind.WRONG),nb.id).book
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val a=c.get()
        StudyDirectory.questions(a,Study.scan(Study.Kind.WRONG))
        val first=waitForDialog { it.listView!=null }
        text(first.window!!.decorView,"制卡").performClick()
        studyDialog("确认制卡").getButton(-1).performClick()
        waitForDismiss(first)
        StudyDirectory.questions(a,Study.scan(Study.Kind.WRONG),initial="待补解析")
        val directory=waitForDialog { it.listView!=null }
        val root=directory.window!!.decorView
        text(root,"补解析").performClick()
        val edit=studyDialog("保存解析")
        val fields=all(edit.window!!.decorView).filterIsInstance<android.widget.EditText>()
        fields[0].setText("先对各项分别求导")
        fields[1].setText("漏掉系数 #幂函数")
        idle()
        capture(edit.window!!.decorView,"edit-explanation")
        edit.getButton(-1).performClick()
        waitForDismiss(edit)
        assertTrue(directory.isShowing)
        assertEquals(0,directory.listView.count)
        assertFalse(directory.getButton(-1).isEnabled)
        text(root,"全部").performClick()
        all(root).filterIsInstance<android.widget.EditText>().single().setText("幂函数")
        idle()
        assertEquals(1,directory.listView.count)
        directory.dismiss()
        assertEquals(anchor.meta,Repo.loadNotebook(nb.id)!!.pages[0].items.first().meta)
        val question=Study.scan(Study.Kind.WRONG).wrongDeck().single()
        assertEquals("先对各项分别求导",question.data.getString("answer"))
        val card=Study.scan(Study.Kind.REVIEW).cards.single()
        assertEquals("先对各项分别求导",card.data.getString("answer"))
        var saved=false
        Study.manageCard(a,card) { saved=true }
        val manage=studyDialog("移除卡片")
        all(manage.window!!.decorView).filterIsInstance<android.widget.EditText>()[1].setText("独立解法")
        manage.getButton(-1).performClick()
        waitForDismiss(manage)
        repeat(400) { if(!saved) { idle();Thread.sleep(10) } }
        assertTrue(saved)
        val q=Study.scan(Study.Kind.WRONG).questions.getValue(nb.id).single()
        saved=false
        WrongBooks.saveExplanation(a,q,"各项分别求导再相加","漏掉系数 #幂函数") { saved=true }
        repeat(400) { if(!saved) { idle();Thread.sleep(10) } }
        assertTrue(saved)
        assertEquals("独立解法",Study.scan(Study.Kind.REVIEW).cards.single().data.getString("answer"))
        Repo.moveToTrash(listOf(nb.id))
        val archived=Study.scan(Study.Kind.WRONG).wrongDeck().single()
        assertEquals("漏掉系数 #幂函数",archived.data.getString("reason"))
        val state=JSONObject(Repo.loadNotebook(wb.id)!!.pages.first().layerState)
        assertEquals("各项分别求导再相加",Study.questionRecord(state,nb.id,archived.key)!!.getString("answer"))
        c.pause().stop().destroy()
    }

    @Test fun contentSearchRejectsStaleResultsAfterTypingOrClearing() {
        val id=sample()
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        ContentSearch.dialog(c.get(),"极限",id)
        val dialog=studyDialog("搜索")
        val root=dialog.window!!.decorView
        val input=all(root).filterIsInstance<android.widget.EditText>().single()
        val list=all(root).filterIsInstance<android.widget.ListView>().single()
        input.setText("")
        idle()
        assertEquals(0,list.count)
        input.setText("判断步骤")
        dialog.getButton(-1).performClick()
        waitForDialog { it===dialog && list.count>0 }
        assertEquals(1,list.count)
        assertTrue(list.getItemAtPosition(0).toString().contains("判断步骤"))
        input.setText("不存在")
        assertEquals(0,list.count)
        dialog.dismiss()
        c.pause().stop().destroy()
    }

    @Test fun reviewSkipAndRapidGradeOnlyUpdateOneCardAndRepeatWeakOnes() {
        val book=Repo.loadNotebook(sample())!!
        repeat(2) { i ->
            book.pages.first().items[i].meta=Study.update(JSONObject(),Study.Kind.REVIEW,
                JSONObject().put("question","复习题 ${i+1}").put("answer","答案 ${i+1}"))
        }
        Repo.saveNotebook(book)
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val cards=Study.scan(Study.Kind.REVIEW).cards
        var finishes=0
        Study.practiceDeck(c.get(),cards) { finishes++ }
        val one=studyDialog("复习题 1")
        text(one.window!!.decorView,"跳过").performClick()
        val two=studyDialog("复习题 2")
        val root=two.window!!.decorView
        text(root,"翻面看答案").performClick()
        idle()
        text(root,"10 分钟")
        val button=text(root,"困难")
        button.performClick()
        button.performClick()
        val summary=studyDialog("再练需巩固的 1 张")
        assertEquals(1,finishes)
        assertFalse(cards[0].data.has("lastGrade"))
        assertEquals(1,cards[1].data.getInt("lastGrade"))
        assertEquals(1,cards[1].data.getInt("interval"))
        capture(summary.window!!.decorView,"session-report")
        summary.getButton(-3).performClick()
        val retry=studyDialog("复习题 2")
        text(retry.window!!.decorView,"退出复习").performClick()
        waitForDismiss(retry)
        assertEquals(2,finishes)
        c.pause().stop().destroy()
    }

    @Test fun reviewDirectoryCanStartOnlyTheFilteredCardsWithoutRevealingAnswers() {
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val cards=listOf("二次函数","极限","函数的连续性").mapIndexed { i, title ->
            val data=JSONObject().put("question",title).put("answer","答案不能在目录显示")
            if(i==2) ReviewSheet.grade(data,1,System.currentTimeMillis())
            Study.Card("book","page","item$i","教材",data,"origin",null)
        }
        var chosen=listOf<Study.Card>()
        StudyDirectory.cards(c.get(),cards) { chosen=it }
        val dialog=waitForDialog { it.listView!=null }
        val root=dialog.window!!.decorView
        assertEquals(3,dialog.listView.count)
        assertFalse(dialog.listView.getItemAtPosition(2).toString().contains("答案不能在目录显示"))
        capture(root,"card-directory")
        text(root,"待复习").performClick()
        idle()
        assertEquals(2,dialog.listView.count)
        text(root,"需巩固").performClick()
        idle()
        assertEquals(1,dialog.listView.count)
        dialog.getButton(-1).performClick()
        assertEquals(listOf(cards.last()),chosen)
        c.pause().stop().destroy()
    }

    @Test @org.robolectric.annotation.Config(qualifiers="w360dp-h740dp-port-mdpi")
    fun reviewCanSkipMissingFrontAndFinishInNarrowWindow() {
        val nb=Repo.loadNotebook(sample())!!
        val item=nb.pages.first().items.first()
        item.meta=Study.update(JSONObject(),Study.Kind.REVIEW,JSONObject().put("question","极限的定义"))
        Repo.saveNotebook(nb)
        val valid=Study.scan(Study.Kind.REVIEW).cards.single()
        val missing=Study.Card(nb.id,"missing","missing","错题",JSONObject(),nb.id,null)
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        var finishes=0
        Study.practiceDeck(c.get(),listOf(missing,valid)) { finishes++ }
        studyDialog("重试").getButton(-3).performClick()
        val two=studyDialog("极限的定义")
        val root=two.window!!.decorView
        text(root,"翻面看答案").performClick()
        idle()
        capture(root,"card-narrow")
        assertTrue(text(root,"简单").isShown)
        text(root,"一般").performClick()
        val summary=studyDialog("本轮已评 1 / 2 张")
        assertEquals(1,finishes)
        assertFalse(missing.data.has("lastGrade"))
        assertEquals(2,Study.scan(Study.Kind.REVIEW).cards.single().data.getInt("lastGrade"))
        summary.getButton(-1).performClick()
        c.pause().stop().destroy()
    }

    @Test fun excerptSearchKeepsOriginalIdentityAndPreventsStaleSelection() {
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val choices=List(12) { i -> Study.Card("book","page$i","item$i","第 ${i+1} 页",JSONObject(),"book",null) }
        var selected:Study.Card?=null
        Study.pickExcerpt(c.get(),"选择题目摘录",choices) { selected=it }
        val dialog=waitForDialog { it.listView!=null }
        val search=all(dialog.window!!.decorView).filterIsInstance<android.widget.EditText>().single()
        search.setText("没有这本书")
        idle()
        assertEquals(0,dialog.listView.count)
        search.setText("第 11 页")
        idle()
        assertEquals(1,dialog.listView.count)
        dialog.listView.performItemClick(dialog.listView.getChildAt(0),0,0)
        assertSame(choices[10],selected)
        c.pause().stop().destroy()
    }

    @Test fun reviewReturnsToTheSameDeckAndOnlySchedulesGradedCards() {
        val original=Repo.loadNotebook(sample())!!
        val book=Repo.loadNotebook(excerptBook(original.id,original.pages.single().id))!!
        val page=book.pages.single()
        val first=page.items.single() as ImageItem
        val second=ImageItem(first.fileName,RectF(first.rect)).apply { meta=first.meta }
        page.items.add(second)
        listOf(first,second).forEachIndexed { i,item ->
            item.meta=Study.update(Knowledge.meta(item.meta),Study.Kind.REVIEW,JSONObject().put("question","正面${i+1}"))
        }
        Repo.saveNotebook(book)
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        idle()
        Study.show(c.get(),Study.Kind.REVIEW)
        val collection=home()
        val shelf=collection.window!!.decorView
        text(shelf,"今日待复习   2")
        val grid=all(shelf).filterIsInstance<android.widget.GridView>().single()
        grid.performItemClick(grid.getChildAt(0),0,0L)
        val one=studyDialog("正面1")
        val face=one.window!!.decorView
        text(face,"翻面看答案").performClick()
        idle()
        text(face,"一般").performClick()
        val two=studyDialog("正面2")
        assertFalse(one.isShowing)
        text(two.window!!.decorView,"退出复习").performClick()
        waitForDismiss(two)
        assertTrue(collection.isShowing)
        text(shelf,"今日待复习   1")
        val saved=Study.scan(Study.Kind.REVIEW).cards
        assertTrue(saved.first().data.optLong("due")>System.currentTimeMillis())
        assertEquals(0L,saved.last().data.optLong("due"))
        collection.dismiss()
        c.pause().stop().destroy()
    }

    @Test fun oldExcerptOpensInReviewAndMasksPersistWithoutAnswerLeakage() {
        Prefs.stylusOnly=false
        val nb=Repo.loadNotebook(sample())!!
        val dest=excerptBook(nb.id,nb.pages.first().id)
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        idle()
        val a=c.get()
        (text(a.window.decorView,"复习卡片").parent as View).performClick()
        val empty=home().window!!.decorView
        text(empty,"还没有复习卡片")
        text(empty,"＋ 添加卡片").performClick()
        val list=waitForDialog { it.listView!=null }.listView
        assertTrue(list.getItemAtPosition(0).toString().contains("摘录整理"))
        list.performItemClick(list.adapter.getView(0,null,list),0,0L)
        val choice=preview(Study.Kind.REVIEW)
        capture(choice.window!!.decorView,"preview-card")
        choice.getButton(-1).performClick()
        fun review()=studyDialog("翻面看答案")
        val d=review()
        val root=d.window!!.decorView
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        val p=cv.notebook!!.pages.single()
        val original=p.items.first()
        val frame=cv.selectionScreenRect(InkCanvasView.Selection(0,listOf(original)))
        assertTrue(frame.width()>400f)
        val y=frame.top+frame.height()*.39f
        val x=frame.left+frame.width()*.34f
        motion(cv,0,x,y)
        motion(cv,2,x+100,y)
        motion(cv,1,x+186,y)
        assertEquals(1,p.items.filterIsInstance<TapeItem>().size)
        val mask=p.items.last()
        assertEquals("mask",mask.layer)
        text(root,"手写").performClick()
        chooseSheetPen(text(root,"手写"), StrokeKind.CHISEL)
        assertFalse(p.canEdit(mask))
        motion(cv,0,x+10,y)
        motion(cv,2,x+32,y-12)
        motion(cv,1,x+42,y+5)
        assertEquals(StrokeKind.CHISEL, (p.items.last() as Stroke).kind)
        assertEquals("answer",p.items.last().layer)
        text(root,"重新作答").performClick()
        assertEquals(listOf(original,mask),p.items)
        text(root,"文字").performClick()
        motion(cv,0,x+30,y)
        motion(cv,1,x+30,y)
        val form=waitForDialog { it.getButton(-1)?.text=="确定" }
        all(form.window!!.decorView).filterIsInstance<android.widget.EditText>().single().setText("的极限等于 f(a)")
        form.getButton(-1).performClick()
        idle()
        val typed=p.items.last() as TextItem
        assertTrue(typed.bounds.intersects(mask.bounds.left,mask.bounds.top,mask.bounds.right,mask.bounds.bottom))
        val answerFrame=cv.selectionScreenRect(InkCanvasView.Selection(0,listOf(original)))
        capture(root,"card-answer")
        text(root,"翻面看答案").performClick()
        idle()
        assertEquals(listOf(original),p.visibleItems())
        boundsEq(answerFrame,cv.selectionScreenRect(InkCanvasView.Selection(0,listOf(original))))
        capture(root,"card-reveal")
        text(root,"继续作答").performClick()
        idle()
        assertTrue(typed in p.visibleItems())
        text(root,"胶带").performClick()
        val second=x+260
        motion(cv,0,second,y)
        motion(cv,2,second+40,y)
        motion(cv,1,second+126,y)
        text(root,"文字").performClick()
        motion(cv,0,second+10,y)
        motion(cv,1,second+10,y)
        val secondForm=waitForDialog { it.getButton(-1)?.text=="确定" }
        val field=all(secondForm.window!!.decorView).filterIsInstance<android.widget.EditText>().single()
        assertTrue("第二空不能打开第一空的答案",field.text.isBlank())
        field.setText("第二个答案")
        secondForm.getButton(-1).performClick()
        idle()
        val answers=p.items.filterIsInstance<TextItem>()
        assertEquals(2,answers.size)
        assertTrue(answers.first().bounds.right<answers.last().bounds.left)
        text(root,"退出复习").performClick()
        waitForDismiss(d)
        val card=Study.scan(Study.Kind.REVIEW).cards.single()
        assertEquals(dest,card.book)
        assertEquals(2,card.data.getJSONArray("masks").length())
        assertEquals(1,Study.scan(Study.Kind.WRONG).excerpts.size)
        assertEquals(1,Repo.loadNotebook(dest)!!.pages.single().items.size)
        ReviewSheet.open(a,card,0,1) {}
        val restored=review()
        val page=all(restored.window!!.decorView).filterIsInstance<InkCanvasView>().single().notebook!!.pages.single()
        assertEquals(2,page.items.filterIsInstance<TapeItem>().size)
        assertFalse(page.items.any { it is TextItem || it is Stroke })
        text(restored.window!!.decorView,"翻面看答案").performClick()
        idle()
        text(restored.window!!.decorView,"一般").performClick()
        waitForDismiss(restored)
        val data=Study.scan(Study.Kind.REVIEW).cards.single().data
        assertTrue(data.getLong("due")>System.currentTimeMillis())
        assertEquals(2,data.getJSONArray("masks").length())
        c.pause().stop().destroy()
    }

    @Test @Config(qualifiers="w1120dp-h787dp-land-mdpi")
    fun sideRackKeepsThreeFixedWidthsAndOffersAllFiveInThePalette() {
        Prefs.putInt("toolDock",3)
        Prefs.putString("toolOrder","PEN,HIGHLIGHTER,ERASER,LASER,BALLPOINT,TAPE,PENCIL")
        Prefs.putString("pinnedPens", StrokeKind.entries.joinToString(",") { it.name })
        val c=open()
        idle()
        val root=c.get().window.decorView
        val rack=all(root).filterIsInstance<PenRack>().single()
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        selectSettings(rack,"快捷颜色 3")
        val dots=all(rack).filterIsInstance<WidthDotView>()
        assertEquals(3,dots.size)
        for (i in dots.indices) {
            assertTrue(dots[i].isShown && dots[i].height >= 30)
            selectSettings(rack,"笔画粗细 ${i+1}")
            assertTrue(dots[i].isPicked)
            assertEquals(dots[i].tag,cv.strokeWidth[0])
        }
        capture(root,"side-widths")
        selectSettings(rack,"笔画粗细 3")
        assertTrue(all(panel(c.get()).contentView).any { it is android.widget.SeekBar && it.isShown })
        panel(c.get()).dismiss()
        val baseline=dots.map { it.originIn(root).y }
        fun pickExtra(slot: Int) {
            val card=moreTools(c.get(), rack)
            assertEquals(5,all(card).filterIsInstance<WidthDotView>().count { it.isShown })
            selectSettings(card,"笔画粗细 $slot")
            assertTrue(dots.none { it.isPicked })
            assertEquals(baseline,dots.map { it.originIn(root).y })
        }
        pickExtra(5)
        assertEquals(6.5f,cv.strokeWidth[0])
        pickExtra(5)
        assertTrue(all(panel(c.get()).contentView).any { it is android.widget.SeekBar && it.isShown })
        panel(c.get()).dismiss()
        for (mode in listOf("橡皮","套索","浏览")) {
            selectSettings(rack,mode)
            assertEquals(baseline,dots.map { it.originIn(root).y })
        }
        pickExtra(4)
        assertEquals("PEN",cv.tool.name)
        assertEquals(4f,cv.strokeWidth[0])
        selectSettings(rack,"笔画粗细 3")
        assertEquals(2.4f,cv.strokeWidth[0])
        for (dock in listOf(3,4)) {
            rack.configure(dock)
            for (height in listOf(320,480,600,624,650,666,684,760,900)) {
                rack.measure(View.MeasureSpec.UNSPECIFIED,View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.AT_MOST))
                rack.layout(0,0,rack.measuredWidth,rack.measuredHeight)
                assertTrue(dots[2].isPicked)
                if (height>=480) assertTrue(dots.all { it.isShown })
                if (height>=666) {
                    assertEquals(4,all(rack).filterIsInstance<ColorDotView>().count { it.isShown })
                    assertTrue(dots.all { it.height >= 32 && it.width >= 40 })
                    val shown = all(rack).filterIsInstance<ToolButtonView>().filter { it.isShown }
                    assertTrue(shown.size >= 7 && shown.all { it.height >= 40 })
                    if (height >= 786) assertEquals(10, shown.size)
                }
                val bottom=dots.last { it.isShown }.originIn(rack).y + dots.last { it.isShown }.height
                assertTrue("粗细按钮超出笔栏 $height",bottom <= rack.height)
            }
        }
        c.pause().stop().destroy()
    }

    @Test fun toolbarKeepsItsPlacesWhileSwitchingInkAndOtherModes() {
        val c=open()
        idle()
        val root=c.get().window.decorView
        val rack=all(root).filterIsInstance<PenRack>().single()
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        val input=all(root).single { it.contentDescription?.startsWith("仅手写笔书写")==true }
        val clip=text(root,"摘录")
        val hue=all(rack).single { it.contentDescription=="快捷颜色 2" }
        val width=all(rack).single { it.contentDescription=="笔画粗细 2" }
        fun positions()=listOf(input,hue,width,clip).map { it.originIn(root).x }
        val anchored=positions()
        assertTrue(hue.originIn(root).x<width.originIn(root).x)
        val header=all(root).filterIsInstance<NotebookHeader>().single()
        assertTrue(input in all(header) && clip in all(header))
        assertTrue(input !in all(rack) && clip !in all(rack))
        assertTrue(text(root,"摘录").originIn(root).x<input.originIn(root).x)
        for(tool in listOf("荧光","橡皮","胶带","激光","套索","浏览","摘录","添加文字")) {
            selectSettings(root,tool)
            assertEquals(tool,anchored,positions())
            assertTrue(hue.isShown && width.isShown)
        }
        assertEquals("TEXT",cv.tool.name)
        val textButton=text(root,"添加文字")
        assertTrue(textButton.isSelected)
        textButton.performClick()
        idle()
        assertFalse(textButton.isSelected)
        assertEquals("HAND",cv.tool.name)
        textButton.performClick()
        idle()
        assertEquals("TEXT",cv.tool.name)
        width.performClick()
        assertEquals("HIGHLIGHTER",cv.tool.name)
        repeat(2) { textButton.performClick();idle() }
        assertEquals("HIGHLIGHTER",cv.tool.name)
        assertEquals(13f,cv.strokeWidth[2])
        c.pause().stop().destroy()
    }

    @Test fun noDropOnLockedHiddenOrReadOnlyCanvas() {
        val c=open()
        val (left,right)=enterSplit(c.get())
        val p=left.notebook!!.pages[0]
        val size=p.items.size
        right.pasteText("抄题",16f,Color.BLUE)
        for(flag in listOf("hidden","locked")) {
            p.layerState=JSONObject().put("current","base").put("layers",JSONObject().put("base",JSONObject().put(flag,true))).toString()
            moveTo(right,left)
            assertEquals(size,p.items.size)
            assertNotNull(right.selection)
        }
        p.layerState=""
        left.readOnly=true
        moveTo(right,left)
        assertEquals(size,p.items.size)
        assertEquals(1,right.notebook!!.pages[0].items.size)
        left.readOnly=false
        c.pause().stop().destroy()
    }

    @Test fun newPensKeepIndependentWidthsAndColorsAcrossUndoAndReopen() {
        val id = Repo.createNotebook("笔迹练习", null, 0xff246e66.toInt(), Template.BLANK, -1, 800f, 550f).id
        val c = open(id)
        idle()
        val root = c.get().window.decorView
        val rack = all(root).filterIsInstance<PenRack>().single()
        val cv = all(root).filterIsInstance<InkCanvasView>().single()
        cv.stylusOnlyOverride = false
        val page = cv.notebook!!.pages.first()
        val choices = listOf(StrokeKind.BRUSH, StrokeKind.CHISEL, StrokeKind.DASHED)
        val fixed = visibleTools(rack)
        for ((index, kind) in choices.withIndex()) {
            val glyph = ToolGlyph.valueOf(kind.name)
            assertFalse(glyph in visibleTools(rack))
            selectSettings(moreTools(c.get(), rack), kind.label)
            assertEquals(kind, cv.tool.kind)
            assertTrue(glyph in visibleTools(rack))
            selectSettings(rack, "快捷颜色 ${index + 2}")
            selectSettings(rack, "笔画粗细 ${index % 2 + 1}")
            assertEquals(kind.defaultWidths[index % 2], cv.strokeWidth[kind.ordinal], 0f)
            selectSettings(rack, kind.label)
            val pop = panel(c.get())
            assertTrue(text(pop.contentView, kind.label + "设置").isShown)
            val slider = all(pop.contentView).filterIsInstance<android.widget.SeekBar>().single()
            assertEquals(((kind.maxWidth - kind.minWidth) * 10).toInt(), slider.max)
            pop.dismiss()
            idle()
            val y = cv.height * (.28f + index * .15f)
            motion(cv, 0, cv.width * .35f, y)
            for (i in 1..8) motion(cv, 2, cv.width * (.35f + .03f * i), y - i)
            motion(cv, 1, cv.width * .62f, y)
            val stroke = page.items.last() as Stroke
            assertEquals(kind, stroke.kind)
            assertEquals(cv.strokeColor[kind.ordinal], stroke.color)
            assertEquals(cv.strokeWidth[kind.ordinal], stroke.width, 0f)
            assertEquals(kind == StrokeKind.BRUSH, stroke.tip.tapered)
            cv.undoAction()
            assertEquals(index, page.items.size)
            cv.redoAction()
            assertSame(stroke, page.items.last())
        }
        selectSettings(rack, "钢笔")
        assertEquals(fixed, visibleTools(rack))
        val written = page.items.filterIsInstance<Stroke>()
        assertEquals(choices, written.map { it.kind })
        c.pause().stop().destroy()
        val reopened = open(id)
        idle()
        val editor = all(reopened.get().window.decorView).filterIsInstance<InkCanvasView>().single()
        assertEquals(fixed, visibleTools(all(reopened.get().window.decorView).filterIsInstance<PenRack>().single()))
        val loaded = editor.notebook!!.pages.first().items.filterIsInstance<Stroke>()
        assertEquals(choices, loaded.map { it.kind })
        for ((i, stroke) in loaded.withIndex()) {
            assertEquals(written[i].tip, stroke.tip)
            assertArrayEquals(written[i].points, stroke.points, 0f)
            assertEquals(written[i].width, editor.strokeWidth[stroke.kind.ordinal], 0f)
            assertEquals(written[i].color, editor.strokeColor[stroke.kind.ordinal])
        }
        reopened.pause().stop().destroy()
    }

    @Test fun penFeelIsADraftWithAnIsolatedTrialAndTwoEntryPoints() {
        val c = open()
        val a = c.get()
        val root = a.window.decorView
        idle()
        val editor = all(root).filterIsInstance<InkCanvasView>().single()
        val before = editor.notebook!!.pages.first().items.toList()
        val button = all(root).filterIsInstance<ToolButtonView>().first { it.contentDescription == "钢笔" }
        button.performClick()
        idle()
        val popup = panel(a)
        capture(popup.contentView, "pen-popup")
        text(popup.contentView, "压感与笔触").performClick()
        idle()
        fun current() = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
        val view = current()
        val trial = all(view).filterIsInstance<InkCanvasView>().single()
        assertNotSame(editor.notebook, trial.notebook)
        capture(view, "pen-feel")
        fun moveSlider(title: String, x: Float) {
            val s = all(view).filterIsInstance<android.widget.SeekBar>().single { it.contentDescription == title }
            for (action in 0..1) {
                val event = MotionEvent.obtain(120L, 120L + action * 16, action, s.width * x, s.height / 2f, 0)
                s.dispatchTouchEvent(event)
                event.recycle()
            }
            idle()
        }
        moveSlider("灵敏度", .78f)
        moveSlider("最细", .8f)
        moveSlider("最粗", .55f)
        val custom = trial.trialPen!!
        assertTrue(custom.sensitivity > 60)
        assertTrue(custom.light < custom.heavy)
        assertTrue(custom.heavy < 90)
        moveSlider("最细", .25f)
        moveSlider("最粗", .9f)
        moveSlider("收笔", .8f)
        moveSlider("手写笔防抖", .35f)
        val saved = trial.trialPen!!
        assertTrue(saved.tip.end > 60)
        assertEquals(PenFeel(StrokeKind.PEN), PenFeel.load(StrokeKind.PEN))
        val pen = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }
        trial.strokeWidth[0] = 7f
        for (i in 0..80) {
            val action = if (i == 0) 0 else if (i == 80) 1 else 2
            val xy = MotionEvent.PointerCoords().apply {
                x = trial.width * (.12f + i * .0095f)
                y = trial.height * (.51f - .21f * kotlin.math.sin(i * .17f))
                pressure = .5f - .45f * kotlin.math.cos(i * .17f)
            }
            val event = MotionEvent.obtain(600L, 600L + i * 6, action, 1, arrayOf(pen), arrayOf(xy),
                0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_STYLUS, 0)
            trial.dispatchTouchEvent(event)
            event.recycle()
            if (i == 58) capture(view, "pen-contact")
        }
        idle()
        val sample = trial.notebook!!.pages.first().items.single() as Stroke
        assertEquals(saved.tip, sample.tip)
        assertEquals(saved.penForce(.05f), sample.points[2], .001f)
        capture(view, "pen-trial")
        text(view, "清空").performClick()
        idle()
        assertTrue(trial.notebook!!.pages.first().items.isEmpty())
        text(view, "铅笔").performClick()
        idle()
        selectSettings(view, "手写笔压感")
        assertFalse(trial.trialPen!!.pressure)
        text(view, "圆珠笔").performClick()
        idle()
        capture(view, "pen-fixed")
        assertNull(all(view).firstOrNull { it.contentDescription == "手写笔压感" })
        for (kind in listOf(StrokeKind.BRUSH, StrokeKind.CHISEL, StrokeKind.DASHED)) {
            text(view, kind.label).performClick()
            idle()
            assertEquals(kind, trial.trialPen!!.kind)
            assertEquals(kind, trial.tool.kind)
            assertEquals(kind.pressureSensitive, all(view).any { it.contentDescription == "手写笔压感" })
            if (kind == StrokeKind.BRUSH) capture(view, "brush-feel")
        }
        text(view, "钢笔").performClick()
        assertEquals(saved, trial.trialPen)
        text(view, "保存").performClick()
        idle()
        assertEquals(saved, PenFeel.load(StrokeKind.PEN))
        assertFalse(PenFeel.load(StrokeKind.PENCIL).pressure)
        assertEquals(PenFeel(StrokeKind.BALLPOINT), PenFeel.load(StrokeKind.BALLPOINT))
        val panel = settings(root)
        selectSettings(panel, "手写笔")
        text(panel, "压感与笔触").performClick()
        idle()
        text(current(), "恢复默认").performClick()
        text(current(), "取消").performClick()
        assertEquals(saved, PenFeel.load(StrokeKind.PEN))
        text(panel, "压感与笔触").performClick()
        idle()
        text(current(), "恢复默认").performClick()
        text(current(), "保存").performClick()
        assertEquals(PenFeel(StrokeKind.PEN), PenFeel.load(StrokeKind.PEN))
        assertFalse(PenFeel.load(StrokeKind.PENCIL).pressure)
        text(panel, "完成").performClick()
        assertEquals(before, editor.notebook!!.pages.first().items)
        assertFalse(editor.undo.canUndo)
        c.pause().stop().destroy()
    }

    @Test @Config(qualifiers = "w390dp-h750dp-port-mdpi")
    fun penFeelCompact() {
        val c = open()
        idle()
        val dialog = PenFeelDialog(c.get(), StrokeKind.PENCIL)
        dialog.show()
        idle()
        val v = dialog.window!!.decorView
        capture(v, "pen-compact")
        assertTrue(all(v).filterIsInstance<InkCanvasView>().single().height > 88)
        assertTrue(all(v).filterIsInstance<android.widget.SeekBar>().all { it.width > 120 })
        text(v, "取消").performClick()
        c.pause().stop().destroy()
    }

    private fun selectSettings(root:View,name:String) {
        all(root).first { it.contentDescription==name && it.isShown }.performClick()
        idle()
    }
    private fun settings(root:View):View {
        selectSettings(root,"设置")
        return org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
    }

    private fun fixedPenChecks(panel: View) = all(panel).filterIsInstance<android.widget.CheckBox>()
        .filter { it.isShown && it.contentDescription?.startsWith("固定") == true }
        .associate { it.contentDescription.toString().removePrefix("固定") to it.isChecked }

    @Test fun rackManagerPinsHidesAndReordersPensAcrossReopenAndRestoresDefaults() {
        val id = sample()
        val c = open(id)
        idle()
        val root = c.get().window.decorView
        val rack = all(root).filterIsInstance<PenRack>().single()
        val defaults = visibleTools(rack)
        capture(root, "rack-default")
        val popup = moreTools(c.get(), rack)
        assertEquals(setOf(ToolGlyph.BALLPOINT, ToolGlyph.BRUSH, ToolGlyph.CHISEL, ToolGlyph.DASHED),
            visibleTools(popup).toSet())
        capture(popup, "rack-options")
        text(popup, "管理笔具").performClick()
        idle()
        val panel = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
        assertTrue(all(panel).single { it.contentDescription == "笔栏布局" }.isSelected)
        val initial = fixedPenChecks(panel)
        assertEquals(StrokeKind.entries.map { it.label }.toSet(), initial.keys)
        assertEquals(setOf("钢笔", "荧光笔", "铅笔"), initial.filterValues { it }.keys)
        capture(panel, "rack-manage")
        selectSettings(panel, "固定铅笔")
        selectSettings(panel, "固定毛笔")
        assertEquals(setOf("钢笔", "荧光笔", "毛笔"), fixedPenChecks(panel).filterValues { it }.keys)
        selectSettings(panel, "毛笔")
        selectSettings(panel, "钢笔")
        text(panel, "完成").performClick()
        idle()
        val custom = listOf(ToolGlyph.BRUSH, ToolGlyph.PEN, ToolGlyph.HIGHLIGHTER,
            ToolGlyph.ERASER, ToolGlyph.TAPE, ToolGlyph.LASER)
        assertEquals(custom, visibleTools(rack))
        selectSettings(rack, "毛笔")
        assertEquals(Tool.BRUSH, all(root).filterIsInstance<InkCanvasView>().single().tool)
        capture(root, "rack-custom")
        c.pause().stop().destroy()

        val again = open(id)
        idle()
        val reopened = again.get().window.decorView
        val reloaded = all(reopened).filterIsInstance<PenRack>().single()
        assertEquals(custom, visibleTools(reloaded))
        val settings = settings(reopened)
        selectSettings(settings, "笔栏布局")
        assertEquals(setOf("钢笔", "荧光笔", "毛笔"), fixedPenChecks(settings).filterValues { it }.keys)
        text(settings, "恢复默认").performClick()
        idle()
        assertEquals(initial, fixedPenChecks(settings))
        text(settings, "完成").performClick()
        idle()
        assertEquals(defaults, visibleTools(reloaded))
        again.pause().stop().destroy()
    }

    @Test fun rackKeepsTheOtherPanesTemporaryPenWhileEditingPinnedTools() {
        Prefs.splitIndependentTools = true
        val c = open()
        val root = c.get().window.decorView
        val (left, right) = enterSplit(c.get())
        val rack = all(root).filterIsInstance<PenRack>().single()
        selectSettings(moreTools(c.get(), rack), "毛笔")
        selectSettings(rack, "快捷颜色 2")
        assertEquals(Tool.BRUSH, right.tool)
        assertEquals(Tool.PEN, left.tool)
        val sheet = settings(root)
        selectSettings(sheet, "笔栏布局")
        selectSettings(sheet, "固定钢笔")
        assertEquals(Tool.HIGHLIGHTER, left.tool)
        assertEquals(Tool.BRUSH, right.tool)
        text(sheet, "完成").performClick()
        idle()
        assertTrue(ToolGlyph.BRUSH in visibleTools(rack))
        selectSettings(rack, "铅笔")
        assertTrue(ToolGlyph.BRUSH !in visibleTools(rack))
        c.pause().stop().destroy()
    }

    @Test fun rackFallsBackWhenHidingTheActivePenAndRetainsOneWritingTool() {
        val c = open()
        idle()
        val root = c.get().window.decorView
        val cv = all(root).filterIsInstance<InkCanvasView>().single()
        val rack = all(root).filterIsInstance<PenRack>().single()
        assertEquals(Tool.PEN, cv.tool)
        val sheet = settings(root)
        selectSettings(sheet, "笔栏布局")
        selectSettings(sheet, "固定钢笔")
        assertEquals(Tool.HIGHLIGHTER, cv.tool)
        selectSettings(sheet, "固定铅笔")
        val only = all(sheet).single { it.contentDescription == "固定荧光笔" }
        if (only.isEnabled) selectSettings(sheet, "固定荧光笔")
        assertEquals(setOf("荧光笔"), fixedPenChecks(sheet).filterValues { it }.keys)
        text(sheet, "完成").performClick()
        idle()
        assertEquals(listOf(ToolGlyph.HIGHLIGHTER, ToolGlyph.ERASER, ToolGlyph.TAPE, ToolGlyph.LASER),
            visibleTools(rack))
        assertTrue(all(rack).filterIsInstance<ToolButtonView>().single { it.isPicked }.isShown)
        selectSettings(moreTools(c.get(), rack), "钢笔")
        assertEquals(Tool.PEN, cv.tool)
        selectSettings(rack, "荧光")
        assertEquals(Tool.HIGHLIGHTER, cv.tool)
        assertFalse(ToolGlyph.PEN in visibleTools(rack))
        val id = cv.notebook!!.id
        c.pause().stop().destroy()

        val again = open(id)
        idle()
        val reopened = again.get().window.decorView
        val active = all(reopened).filterIsInstance<InkCanvasView>().single()
        assertEquals(Tool.HIGHLIGHTER, active.tool)
        selectSettings(reopened, "橡皮")
        selectSettings(reopened, "笔画粗细 2")
        assertEquals(Tool.HIGHLIGHTER, active.tool)
        assertFalse(ToolGlyph.PEN in visibleTools(reopened))
        again.pause().stop().destroy()
    }

    @Test fun legacyRackOrderKeepsItsFourPensAndTheOtherPensRemainReachable() {
        Prefs.putString("toolOrder", "LASER,BALLPOINT,TAPE,HIGHLIGHTER,ERASER,PEN,PENCIL")
        val c = open()
        idle()
        val rack = all(c.get().window.decorView).filterIsInstance<PenRack>().single()
        assertEquals(listOf(ToolGlyph.LASER, ToolGlyph.BALLPOINT, ToolGlyph.TAPE, ToolGlyph.HIGHLIGHTER,
            ToolGlyph.ERASER, ToolGlyph.PEN, ToolGlyph.PENCIL), visibleTools(rack))
        val more = moreTools(c.get(), rack)
        assertEquals(setOf(ToolGlyph.BRUSH, ToolGlyph.CHISEL, ToolGlyph.DASHED), visibleTools(more).toSet())
        panel(c.get()).dismiss()
        c.pause().stop().destroy()
    }

    @Test fun floatingRackChangesAxisAtEachEdgeAndKeepsItsHandleAndTool() {
        Prefs.putInt("toolDock", 2)
        val controller = open()
        val a = controller.get()
        val root = a.window.decorView
        idle()
        val rack = all(root).filterIsInstance<PenRack>().single()
        val grip = all(rack).single { it.contentDescription == "拖动工具栏" }
        val host = rack.parent as View
        val cv = all(root).filterIsInstance<InkCanvasView>().single()
        val tool = cv.tool
        val pages = text(root, "页面管理（长按跳转页码）")
        val handle = all(root).filterIsInstance<ScratchHandle>().single()
        text(root, "草稿纸").performClick()
        idle()
        all(root).filterIsInstance<ScratchPad>().single().collapse()
        idle()
        assertTrue(handle.isShown && !handle.onLeft)
        fun drag(x: Float, y: Float, cancel: Boolean = false) {
            val start = grip.originIn(host)
            motion(host, 0, start.x + grip.width / 2f, start.y + grip.height / 2f)
            motion(host, 2, x, y)
            motion(host, if (cancel) 3 else 1, x, y)
            assertTrue(grip.isShown && grip.width > 0 && grip.height > 0)
            assertEquals(android.graphics.Rect(0, 0, grip.width, grip.height), grip.systemGestureExclusionRects.single())
            assertTrue(rack.x >= 0f && rack.y >= 0f)
            assertTrue(rack.x + rack.width <= host.width && rack.y + rack.height <= host.height)
            assertEquals(tool, cv.tool)
            assertEquals(2, Themes.dock)
            assertFalse(RectF.intersects(rack.boundsIn(host), pages.boundsIn(host)))
            assertFalse(RectF.intersects(rack.boundsIn(host), handle.boundsIn(host)))
        }
        assertTrue(rack.width > rack.height)
        drag(12f, host.height * .4f)
        assertTrue(rack.height > rack.width)
        assertEquals(8f, rack.x, .1f)
        val leftY = rack.y
        drag(host.width * .4f, host.height - 6f, cancel = true)
        assertTrue(rack.height > rack.width)
        assertEquals(8f, rack.x, .1f)
        assertEquals(leftY, rack.y, .1f)
        drag(host.width - 240f, host.height - 6f)
        assertTrue(rack.width > rack.height)
        assertEquals(host.height - 8f, rack.y + rack.height, .1f)
        drag(host.width * .3f, 12f)
        assertTrue(rack.width > rack.height)
        assertEquals(8f, rack.y, .1f)
        drag(host.width - 12f, host.height * .4f)
        assertTrue(rack.height > rack.width)
        assertEquals(host.width - 8f, rack.x + rack.width, .1f)
        assertTrue(handle.onLeft)
        val picked = all(rack).filterIsInstance<WidthDotView>().single { it.isPicked && it.isShown }
        picked.performClick()
        idle()
        val popup = panel(a)
        val params = popup.contentView.rootView.layoutParams as android.view.WindowManager.LayoutParams
        assertTrue(params.x + popup.width <= rack.originIn(root).x)
        popup.dismiss()
        text(root, "收起笔栏").performClick()
        idle()
        text(root, "展开笔栏").performClick()
        idle()
        assertEquals(host.width - 8f, rack.x + rack.width, .1f)
        drag(host.width * .25f, host.height * .5f)
        assertTrue(rack.width > rack.height && rack.x > 8f && rack.y > 8f)
        assertFalse(handle.onLeft)
        drag(host.width - rack.width + 24f, host.height * .5f)
        assertTrue(rack.height > rack.width)
        assertEquals(host.width - 8f, rack.x + rack.width, .1f)
        drag(8f, host.height * .5f)
        controller.pause().stop().destroy()
        val next = open()
        idle()
        val restored = all(next.get().window.decorView).filterIsInstance<PenRack>().single()
        assertTrue(restored.height > restored.width)
        assertEquals(8f, restored.x, .1f)
        next.pause().stop().destroy()
    }

    @Test fun panelSwitchesOrderDockAndFoldWithoutLosingTheSelection() {
        val c=open()
        val a=c.get()
        val root=a.window.decorView
        idle()
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        val rack=all(root).filterIsInstance<PenRack>().single()
        val oldH=cv.height
        val active=cv.tool
        val panel=settings(root)
        selectSettings(panel,"笔栏布局")
        capture(panel,"settings-rack")
        selectSettings(panel,"钢笔")
        selectSettings(panel,"橡皮")
        assertEquals(com.inknote.app.ink.Tool.PEN,orderedTools()[2])
        selectSettings(panel,"手写笔")
        assertTrue(Prefs.stylusOnly)
        assertFalse(all(panel).any { it.contentDescription=="跨笔接续" })
        selectSettings(panel,"仅手写笔书写")
        assertFalse(Prefs.stylusOnly)
        assertFalse(Prefs.joinSeparateTouches)
        assertTrue(all(root).any { it.contentDescription?.startsWith("手指和手写笔书写")==true })
        capture(panel,"settings-pen")
        selectSettings(panel,"跨笔接续")
        assertTrue(Prefs.joinSeparateTouches)
        selectSettings(panel,"仅手写笔书写")
        selectSettings(panel,"仅手写笔书写")
        assertTrue(all(panel).filterIsInstance<android.widget.Switch>().single {
            it.contentDescription=="跨笔接续"
        }.isChecked)
        selectSettings(panel,"跨笔接续")
        selectSettings(panel,"仅手写笔书写")
        selectSettings(panel,"手势与辅助")
        capture(panel,"settings-gestures")
        text(panel,"适中").performClick()
        assertEquals(com.inknote.app.ink.WritingFollow.MODERATE,Prefs.writingFollow)
        selectSettings(panel,"分屏与同步")
        capture(panel,"settings-split")
        text(panel,"完成").performClick()
        idle()
        for((index,pos) in listOf("顶部","底部","悬浮","左侧","右侧").withIndex()) {
            val sheet=settings(root)
            selectSettings(sheet,"笔栏布局")
            selectSettings(sheet,pos)
            text(sheet,"完成").performClick()
            idle()
            assertEquals(index,Prefs.getInt("toolDock",-1))
            if(index>=2) {
                capture(root,"dock-$index")
                assertEquals(index>=3,rack.height>rack.width)
                if(index==2) {
                    val grip=all(rack).single { it.contentDescription=="拖动工具栏" }
                    val x=rack.x
                    val y=rack.y
                    motion(grip,0,12f,12f)
                    motion(grip,2,112f,192f)
                    motion(grip,1,112f,192f)
                    assertTrue(rack.x>x && rack.y>y)
                }
                val clip=all(root).single { it.contentDescription=="摘录" }
                assertTrue(clip.isShown && clip.width>0 && clip.height>0)
            }
            assertTrue(rack.isShown)
            assertEquals(3,all(rack).filterIsInstance<WidthDotView>().count { it.isShown })
            val selected = all(rack).filterIsInstance<WidthDotView>().single { it.isPicked && it.isShown }
            selected.performClick()
            idle()
            val popup = panel(a)
            val params = popup.contentView.rootView.layoutParams as android.view.WindowManager.LayoutParams
            val origin = rack.originIn(root)
            assertTrue("粗细面板应有完整尺寸 $pos", popup.width > 200 && popup.height > 40)
            assertTrue("粗细面板超出画面 $pos", params.x >= 0 && params.y >= 0 &&
                params.x + popup.width <= root.width && params.y + popup.height <= root.height)
            assertTrue("粗细面板遮住笔栏 $pos", when (index) {
                3 -> params.x >= origin.x + rack.width
                4 -> params.x + popup.width <= origin.x
                1 -> params.y + popup.height <= origin.y
                else -> params.y >= origin.y + rack.height
            })
            popup.dismiss()
            idle()
            selectSettings(root,"收起笔栏")
            assertTrue(Prefs.rackHidden)
            assertFalse(rack.isShown)
            assertTrue(cv.height>oldH)
            assertEquals(active,cv.tool)
            if(index==0)capture(root,"folded")
            text(root,"阅读").performClick()
            commandFrom(a,"全屏专注")
            text(root,"退出全屏").performClick()
            idle()
            assertFalse(rack.isShown)
            selectSettings(root,"展开笔栏")
            assertTrue(rack.isShown)
            assertEquals(active,cv.tool)
        }
        selectSettings(root,"收起笔栏")
        c.pause().stop().destroy()
        val another=open()
        idle()
        val v=another.get().window.decorView
        assertFalse(all(v).filterIsInstance<PenRack>().single().isShown)
        selectSettings(v,"展开笔栏")
        another.pause().stop().destroy()
    }

    @Test @Config(qualifiers="w360dp-h720dp-port-mdpi")
    fun narrowShelfHasTheSameSettings() {
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        idle()
        c.get().showPreferences()
        idle()
        val root=org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
        capture(root,"settings-small")
        for(entry in SettingsPage.entries) {
            selectSettings(root,entry.label)
            val tab=all(root).first { it.contentDescription==entry.label }
            assertTrue(tab.isSelected)
            assertTrue(tab.width>0 && tab.right<=root.width)
            if(entry==SettingsPage.RACK)capture(root,"settings-rack-small")
        }
        text(root,"完成").performClick()
        c.pause().stop().destroy()
    }

    private fun pull(v: View, x:Float, y:Float, dx:Float, dy:Float, cancel:Boolean=false) {
        motion(v,MotionEvent.ACTION_DOWN,x,y)
        motion(v,MotionEvent.ACTION_MOVE,x+dx,y+dy)
        motion(v,if(cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP,x+dx,y+dy)
    }
    private fun boundsEq(want:RectF, got:RectF) {
        for ((a,b) in listOf(want.left to got.left, want.right to got.right, want.top to got.top, want.bottom to got.bottom))
            assertEquals("$want vs $got",a,b,1.2f)
    }
    @Test fun invalidCropKeepsTheFrameAndCanBeAdjustedAndSubmittedOnce() {
        val editor = open()
        idle()
        val root = editor.get().window.decorView
        val cv = all(root).filterIsInstance<InkCanvasView>().single()
        val page = cv.notebook!!.pages.single()
        text(root, "摘录").performClick()
        idle()
        val done = text(root, "完成摘录")
        fun feedback() = org.robolectric.shadows.ShadowToast.getTextOfLatestToast().toString()
        done.performClick()
        assertTrue(feedback().contains("先框选"))
        pull(cv, 30f, 120f, 55f, 70f)
        done.performClick()
        assertTrue(feedback().contains("页面内"))
        pull(cv, 420f, 120f, 8f, 8f)
        done.performClick()
        assertTrue(feedback().contains("太小"))
        assertTrue(cv.cropCaptureMode)
        assertTrue(page.items.none { it is ImageItem })
        pull(cv, 428f, 128f, 232f, 112f)
        page.layerState = """{"layers":{"base":{"locked":true}}}"""
        done.performClick()
        assertTrue(cv.cropCaptureMode)
        assertTrue(feedback().contains("图层"))
        page.layerState = ""
        done.performClick()
        assertFalse(cv.cropCaptureMode)
        assertFalse(cv.confirmCropCapture())
        for (i in 0..200) {
            idle()
            if (cv.selection != null) break
            Thread.sleep(10)
        }
        val clip = page.items.filterIsInstance<ImageItem>().single()
        val rect = JSONObject(clip.meta).getJSONObject("source").getString("region").split(",").map(String::toFloat)
        assertEquals(240f, (rect[2]-rect[0])*cv.scale, 0.1f)
        assertSame(clip, cv.selection!!.items.single())
        editor.pause().stop().destroy()
    }

    @Test fun readOnlyExcerptGoesToEditablePaneWithSourceLinkAndSurvivesPause() {
        val editor = open()
        idle()
        val root = editor.get().window.decorView
        text(root,"分屏").performClick()
        idle()
        assertTrue(text(ShadowAlertDialog.getLatestAlertDialog().window!!.decorView,"同文对照").performClick())
        idle()
        val panes = all(root).filterIsInstance<InkCanvasView>().filter { it.isShown }
        val source = panes.single { it.readOnly }
        val target = panes.single { !it.readOnly }
        text(root,"摘录").performClick()
        idle()
        pull(source,95f,120f,295f,160f)
        text(root,"完成摘录").performClick()
        for (n in 0..200) {
            idle()
            if (target.selection != null) break
            Thread.sleep(10)
        }
        val item = target.selection!!.items.single() as ImageItem
        val ref = JSONObject(item.meta).getJSONObject("source")
        assertEquals(source.notebook!!.pages.single().id,ref.getString("page"))
        assertTrue(source.notebook!!.pages.single().items.none { it is ImageItem })
        val id = target.notebook!!.id
        editor.pause().stop().destroy()
        val reloaded = Repo.loadNotebook(id)!!.pages.single().items.filterIsInstance<ImageItem>().single()
        assertEquals(item.uid,reloaded.uid)
        assertTrue(Repo.notebookDir(id).resolve(reloaded.fileName).length() > 0)
    }

    @Test fun oldOffPaperClippingCanBeRecoveredExplicitlyAndUndone() {
        val id = sample()
        val book = Repo.loadNotebook(id)!!
        val lost = ImageItem("crop_lost.png",RectF(815f,365f,1045f,455f))
        val file = Repo.notebookDir(id).resolve(lost.fileName)
        val bmp = Bitmap.createBitmap(230,90,Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.RED)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG,100,it) }
        bmp.recycle()
        book.pages.first().items.add(lost)
        Repo.saveNotebook(book)
        val editor = open(id)
        val root = editor.get().window.decorView
        idle()
        val cv = all(root).filterIsInstance<InkCanvasView>().single()
        assertEquals(lost.uid,cv.offPageExcerpt(0)?.uid)
        text(root,"插入").performClick()
        commandFrom(editor.get(),"找回页外摘录")
        assertNull(cv.offPageExcerpt(0))
        val recovered = cv.selection!!.items.single() as ImageItem
        assertEquals(lost.uid,recovered.uid)
        assertTrue(RectF(0f,0f,600f,840f).contains(recovered.rect))
        cv.undoAction()
        assertEquals(lost.rect,cv.offPageExcerpt(0)?.rect)
        cv.redoAction()
        editor.pause().stop().destroy()
        assertEquals(recovered.rect,Repo.loadNotebook(id)!!.pages.first().items.filterIsInstance<ImageItem>().single().rect)
    }

    @Test fun singlePaneExcerptStaysOnPaperAndMovesToThePageUnderTheFinger() {
        val id = sample()
        val book = Repo.loadNotebook(id)!!
        book.pages.add(book.pages.single().blankCopy())
        book.layoutMode = LayoutMode.HORIZONTAL_DOUBLE
        Repo.saveNotebook(book)
        val editor = open(id)
        idle()
        val root = editor.get().window.decorView
        val cv = all(root).filterIsInstance<InkCanvasView>().single()
        fun paper(pi:Int) = cv.selectionScreenRect(InkCanvasView.Selection(pi,
            listOf(ImageItem("",RectF(0f,0f,600f,840f)))))
        val first = paper(0)
        val second = paper(1)
        text(root,"摘录").performClick()
        idle()
        pull(cv,first.centerX()-120f,first.top+70f,230f,120f)
        text(root,"完成摘录").performClick()
        for (i in 0..200) {
            idle()
            if (cv.selection != null) break
            Thread.sleep(10)
        }
        val image = cv.selection!!.items.single() as ImageItem
        fun move(x:Float,y:Float) {
            val rect = cv.selectionScreenRect(cv.selection!!)
            pull(cv,rect.centerX(),rect.centerY(),x-rect.centerX(),y-rect.centerY())
        }
        move(1f,first.centerY())
        assertTrue(cv.selectionScreenRect(cv.selection!!).left >= first.left-.1f)
        move(second.centerX(),second.centerY())
        assertEquals(1,cv.selection!!.page)
        val pages = cv.notebook!!.pages
        fun verify(at:Int) {
            val item = pages[at].items.filterIsInstance<ImageItem>().single()
            assertEquals(image.uid,item.uid)
            assertEquals(image.meta,item.meta)
            assertEquals(image.fileName,item.fileName)
            assertTrue(RectF(0f,0f,600f,840f).contains(item.rect))
            assertTrue(pages[1-at].items.none { it is ImageItem })
        }
        verify(1)
        cv.undoAction()
        verify(0)
        cv.redoAction()
        verify(1)
        editor.pause().stop().destroy()
        val saved = Repo.loadNotebook(id)!!
        assertEquals(image.uid,saved.pages[1].items.filterIsInstance<ImageItem>().single().uid)
        assertTrue(saved.pages[0].items.none { it is ImageItem })
    }

    @Test fun excerptOnOtherVisiblePageStaysOnThatPageAndIsSelected() {
        val id = sample()
        val book = Repo.loadNotebook(id)!!
        book.pages.add(book.pages.single().blankCopy())
        book.layoutMode = LayoutMode.HORIZONTAL_DOUBLE
        Repo.saveNotebook(book)
        val editor = open(id)
        val root = editor.get().window.decorView
        idle()
        val cv = all(root).filterIsInstance<InkCanvasView>().single()
        val other = 1 - cv.currentPageIndex()
        val center = cv.width / 2f + (if (other == 1) 152f else -152f) * cv.scale
        text(root,"摘录").performClick()
        idle()
        pull(cv,center,120f,80f,100f)
        text(root,"完成摘录").performClick()
        for (i in 0..200) {
            idle()
            if (cv.selection != null) break
            Thread.sleep(10)
        }
        val selected = checkNotNull(cv.selection)
        assertEquals(other, selected.page)
        val clip = cv.notebook!!.pages[other].items.filterIsInstance<ImageItem>().single()
        assertSame(clip, selected.items.single())
        assertTrue(RectF(0f,0f,cv.width.toFloat(),cv.height.toFloat()).contains(cv.selectionScreenRect(selected)))
        cv.undoAction()
        assertTrue(cv.notebook!!.pages.all { p -> p.items.none { it is ImageItem } })
        editor.pause().stop().destroy()
    }

    @Test fun cropSidesAdjustOneAxisEvenAfterReverseDrag() {
        val c=open()
        val root=c.get().window.decorView
        idle()
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        text(root,"插入").performClick()
        commandFrom(c.get(),"框选摘录")
        var result=RectF()
        cv.listener=object:InkCanvasView.Listener{
            override fun onCropCaptured(pageIndex:Int,pageRect:RectF){result=pageRect}
        }
        pull(cv,940f,350f,-710f,-196f)
        capture(root,"crop-edges")
        assertTrue(cv.confirmCropCapture())
        val start=RectF(result)
        pull(cv,940f,350f,-710f,-196f)
        pull(cv,230f,252f,-28f,44f)
        pull(cv,580f,154f,-5f,-30f)
        pull(cv,940f,260f,49f,19f)
        pull(cv,580f,350f,12f,58f)
        pull(cv,585f,124f,0f,70f,true)
        assertTrue(cv.confirmCropCapture())
        boundsEq(RectF(start.left-28/cv.scale,start.top-30/cv.scale,start.right+49/cv.scale,start.bottom+58/cv.scale),result)
        c.pause().stop().destroy()
    }
    @Test @Config(qualifiers="w800dp-h1200dp-port-mdpi")
    fun cameraCanResetAndZoomWithoutChangingTheSavedRegion() {
        val c=open()
        val a=c.get()
        idle()
        val bmp=Bitmap.createBitmap(400,240,Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        Canvas(bmp).drawRect(0f,0f,200f,240f,android.graphics.Paint().apply { color=Color.RED })
        val sheet=ScanSheet(a,bmp,true)
        var result:Bitmap?=null
        sheet.open(a.cacheDir) { name,_,_ ->
            val path=File(a.cacheDir,name)
            result=android.graphics.BitmapFactory.decodeFile(path.path)
            path.delete()
        }
        idle()
        val screen=org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
        text(screen,"重置").performClick()
        idle()
        val y=sheet.height/2f
        val time=android.os.SystemClock.uptimeMillis()
        fun touch(action:Int,vararg xs:Float) {
            val properties=Array(xs.size) { i -> MotionEvent.PointerProperties().apply {
                id=i; toolType=MotionEvent.TOOL_TYPE_FINGER
            } }
            val coords=Array(xs.size) { i -> MotionEvent.PointerCoords().apply {
                x=xs[i];this.y=y;pressure=1f
            } }
            val event=MotionEvent.obtain(time,time,action,xs.size,properties,coords,
                0,0,1f,1f,0,0,android.view.InputDevice.SOURCE_TOUCHSCREEN,0)
            try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
            idle()
        }
        val second=1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        touch(MotionEvent.ACTION_DOWN,26f)
        touch(MotionEvent.ACTION_MOVE,40f)
        touch(MotionEvent.ACTION_POINTER_DOWN or second,40f,220f)
        touch(MotionEvent.ACTION_MOVE,36f,500f)
        touch(MotionEvent.ACTION_POINTER_UP or second,36f,500f)
        touch(MotionEvent.ACTION_UP,120f)
        text(screen,"左转 90°").performClick()
        text(screen,"完成").performClick()
        for(i in 0..300) {
            idle()
            if(result!=null) break
            Thread.sleep(10)
        }
        val output=checkNotNull(result)
        assertEquals(240,output.width)
        assertEquals(400,output.height)
        assertEquals(Color.WHITE,output.getPixel(120,20))
        assertEquals(Color.RED,output.getPixel(120,380))
        c.pause().stop().destroy()
    }

    @Test fun lassoPhotoCropMovesAsOneAndRotationKeepsTheExcerptAndUndo() {
        val c=open()
        idle()
        val root=c.get().window.decorView
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        val book=cv.notebook!!
        val file=File(Repo.notebookDir(book.id),"math.png")
        val area=RectF(35f,78f,562f,320f)
        com.inknote.app.data.Exporter.renderCroppedRegionToFile(book.pages.first(),area,cv.dir!!,null,file)
        val image=android.graphics.BitmapFactory.decodeFile(file.path)
        val meta=JSONObject().put("source",Knowledge.ref(book.id,book.pages.first().id,area)).toString()
        assertTrue(cv.insertImage(file.name,image.width,image.height,meta))
        idle()
        val original=cv.selection!!.items.single() as ImageItem
        fun openPhoto():View {
            text(root,"裁剪与旋转").performClick()
            for(i in 0..300) {
                idle()
                val d=org.robolectric.shadows.ShadowDialog.getLatestDialog()
                if(d?.isShowing==true && all(d.window!!.decorView).any { it is ScanSheet }) return d.window!!.decorView
                Thread.sleep(10)
            }
            error("裁剪界面没有打开")
        }
        val cancelled=openPhoto()
        text(cancelled,"右转 90°").performClick()
        text(cancelled,"取消").performClick()
        idle()
        assertSame(original,cv.selection!!.items.single())
        val screen=openPhoto()
        val sheet=all(screen).filterIsInstance<ScanSheet>().single()
        val scale=minOf((sheet.width-52f)/image.width,(sheet.height-52f)/image.height)
        val cx=sheet.width/2f; val cy=sheet.height/2f
        val w=image.width*scale; val h=image.height*scale
        pull(sheet,cx-w/2,cy,w*.15f,h*.12f)
        pull(sheet,cx+w/2,cy+h/2,-w*.05f,-h*.2f)
        pull(sheet,cx,cy,-w*.05f,h*.1f)
        pull(sheet,cx,cy-h*.4f,0f,40f,true)
        capture(screen,"lasso-crop")
        text(screen,"右转 90°").performClick()
        idle()
        val turned=minOf((sheet.height-52f)/image.width,(sheet.width-52f)/image.height)
        pull(sheet,cx,cy+image.width*turned*.4f,10f,-image.width*turned*.1f)
        capture(screen,"lasso-rotate")
        text(screen,"完成").performClick()
        for(i in 0..300) {
            idle()
            if(cv.selection?.items?.singleOrNull()!==original) break
            Thread.sleep(10)
        }
        val changed=cv.selection!!.items.single() as ImageItem
        assertNotEquals(file.name,changed.fileName)
        assertEquals(original.uid,changed.uid)
        assertEquals(meta,changed.meta)
        val rotated=android.graphics.BitmapFactory.decodeFile(File(cv.dir,changed.fileName).path)
        assertEquals(image.height*.8f,rotated.width.toFloat(),1.1f)
        assertEquals(image.width*.7f,rotated.height.toFloat(),1.1f)
        cv.undoAction()
        assertSame(original,book.pages.first().items.last())
        cv.redoAction()
        assertEquals(changed.uid,book.pages.first().items.last().uid)
        c.pause().stop().destroy()
    }

    @Test fun imageSideHandlesKeepTheOtherEdgesFixedAndRemainUndoable() {
        val c=open()
        val root=c.get().window.decorView
        idle()
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        val f=File(Repo.notebookDir(cv.notebook!!.id),"figure.png")
        val bmp=Bitmap.createBitmap(240,120,Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xffe2ebe9.toInt())
        f.outputStream().use {bmp.compress(Bitmap.CompressFormat.PNG,100,it)}
        cv.insertImage(f.name,240,120)
        idle()
        fun box()=cv.selectionScreenRect(cv.selection!!)
        val r=box()
        val original=RectF(r)
        pull(cv,r.left-6,r.centerY(),-32f,23f)
        r.left-=32f;boundsEq(r,box())
        pull(cv,r.right+6,r.centerY(),20f,19f)
        r.right+=20f;boundsEq(r,box())
        pull(cv,r.centerX(),r.top-6,-22f,-27f)
        r.top-=27f;boundsEq(r,box())
        pull(cv,r.centerX(),r.bottom+6,19f,22f)
        r.bottom+=22f;boundsEq(r,box())
        pull(cv,r.centerX(),r.bottom+6,0f,-155f,true)
        boundsEq(r,box())
        val sel=cv.selection!!
        repeat(4){ cv.undoAction() }
        val restored=cv.notebook!!.pages[sel.page].items.last()
        boundsEq(original,cv.selectionScreenRect(InkCanvasView.Selection(sel.page,listOf(restored))))
        repeat(4){ cv.redoAction() }
        val redone=cv.notebook!!.pages[sel.page].items.last()
        boundsEq(r,cv.selectionScreenRect(InkCanvasView.Selection(sel.page,listOf(redone))))
        c.pause().stop().destroy()
    }

    @Test fun resizeInkWithoutStealingRotationOrMove() {
        val id=sample()
        val book=Repo.loadNotebook(id)!!
        book.pages.first().items.removeAll { it.bounds.top>215f }
        Repo.saveNotebook(book)
        val c=open(id)
        val root=c.get().window.decorView
        idle()
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        val stroke=Stroke(StrokeKind.PEN,Color.BLACK,2f,floatArrayOf(
            15f,100f,1f,66f,18f,1f,120f,99f,1f,170f,37f,1f,204f,70f,1f))
        assertTrue(cv.insertTransferredItems(listOf(stroke),null,PointF(564f,490f)) {})
        idle()
        val r=cv.selectionScreenRect(cv.selection!!)
        pull(cv,r.centerX(),r.top-6,20f,-33f)
        r.top-=33f
        boundsEq(r,cv.selectionScreenRect(cv.selection!!))
        pull(cv,r.right+6f,r.centerY(),62f,-24f)
        r.right+=62f
        boundsEq(r,cv.selectionScreenRect(cv.selection!!))
        capture(root,"lasso-edges")
        val res=cv.selection!!.items.single() as Stroke
        assertEquals(2f,res.width,.001f)
        pull(cv,r.centerX(),r.centerY(),10f,-25f)
        r.offset(10f,-25f)
        boundsEq(r,cv.selectionScreenRect(cv.selection!!))
        val before=cv.selection!!.bounds
        pull(cv,r.centerX(),r.top-40f,128f,(r.height()/2+40f))
        assertEquals(before.width(),cv.selection!!.bounds.height(),1.5f)
        c.pause().stop().destroy()
    }
    @Test fun textSideReflowsAndTopDragRetainsBottomAnchor() {
        val c=open()
        val root=c.get().window.decorView
        idle()
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        cv.pasteText("向量的数量积",18f,Color.BLACK)
        idle()
        val r=cv.selectionScreenRect(cv.selection!!)
        pull(cv,r.left-6,r.centerY(),82f,40f)
        val scaled=cv.selectionScreenRect(cv.selection!!)
        assertEquals(r.left+82f,scaled.left,1.1f)
        assertEquals(r.right,scaled.right,1.1f)
        assertEquals(18f,(cv.selection!!.items.single() as TextItem).fontSize,.1f)
        pull(cv,scaled.centerX(),scaled.top-6,-34f,-20f)
        assertEquals(scaled.bottom,cv.selectionScreenRect(cv.selection!!).bottom,1.1f)
        assertTrue((cv.selection!!.items.single() as TextItem).fontSize>18f)
        c.pause().stop().destroy()
    }
    @Test fun cropButtonsMoveOutOfTheWayAndFoldingKeepsTheRegion() {
        val c=open()
        val root=c.get().window.decorView
        idle()
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        text(root,"插入").performClick()
        commandFrom(c.get(),"框选摘录")
        pull(cv,179f,32f,784f,110f)
        val confirm=text(root,"完成摘录")
        assertTrue(confirm.originIn(cv).y > 160f)
        val bounds=mutableListOf<RectF>()
        cv.listener=object:InkCanvasView.Listener {
            override fun onCropCaptured(pageIndex:Int,pageRect:RectF) { bounds.add(pageRect) }
        }
        pull(cv,236f,200f,568f,116f)
        assertTrue(cv.confirmCropCapture())
        pull(cv,236f,200f,568f,116f)
        selectSettings(root,"收起笔栏")
        assertTrue(cv.confirmCropCapture())
        boundsEq(bounds[0],bounds[1])
        c.pause().stop().destroy()
    }

    @Test fun resizeHorizontalTapeKeepsLeftEndAndThickness() {
        val c=open()
        val cv=all(c.get().window.decorView).filterIsInstance<InkCanvasView>().single()
        idle()
        val tape=TapeItem(210f,20f,12f,20f,22f,Color.BLUE)
        assertTrue(cv.insertTransferredItems(listOf(tape),null,PointF(550f,380f)) {})
        val box=cv.selectionScreenRect(cv.selection!!)
        pull(cv,box.right+6f,box.centerY(),40f,30f)
        box.right+=40f
        boundsEq(box,cv.selectionScreenRect(cv.selection!!))
        assertEquals(22f,(cv.selection!!.items.single() as TapeItem).thickness,.1f)
        pull(cv,box.centerX(),box.top-6f,10f,-20f)
        box.top-=20f
        boundsEq(box,cv.selectionScreenRect(cv.selection!!))
        assertTrue((cv.selection!!.items.single() as TapeItem).thickness>22f)
        c.pause().stop().destroy()
    }
}
