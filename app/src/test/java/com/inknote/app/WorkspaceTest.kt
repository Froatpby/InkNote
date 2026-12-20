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
        assertTrue(all(rack).filterIsInstance<ToolButtonView>().first { it.glyph == ToolGlyph.CASE }.performClick())
        idle()
        val pens = panel(a)
        assertEquals(10, all(pens.contentView).filterIsInstance<ToolButtonView>().size)
        pens.dismiss()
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
        val read = Robolectric.buildActivity(MarkdownActivity::class.java,
            Intent(App.instance, MarkdownActivity::class.java).putExtra(MarkdownActivity.EXTRA_ENTRY_ID, md.id)).setup()
        idle()
        assertTrue(text(read.get().window.decorView, "文件").performClick())
        idle()
        read.pause().stop().destroy()
        val id = Repo.createXMind("课程大纲", null).id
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
        capture(root, "map")
        assertTrue(text(root, "文件").performClick())
        idle()
        c.pause().stop().destroy()
    }

    @Test fun pdfActionsFollowDocumentAndPageType() {
        val c = open()
        idle()
        val root = c.get().window.decorView
        val cv = all(root).filterIsInstance<InkCanvasView>().first()
        // Exercise the menu predicates only. No external PDF is opened in this test.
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
                if (rack.getChildAt(0).width > w) overflows += "笔盒 $w → ${rack.getChildAt(0).width}"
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
        assertTrue(pageNumber.performClick())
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

    @Test fun splitAndTabPickerOpenTheChosenBookAndReturnToWriting() {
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
        all(root).first { it.contentDescription == "新建或打开标签页" }.performClick()
        choose("课堂练习")
        assertEquals(listOf(other.id), notebooks())
        text(root, "×").performClick()
        idle()
        assertEquals(1, notebooks().size)
        assertFalse(all(root).filterIsInstance<TextView>().any { it.text == "×" && it.isShown })
        c.pause().stop().destroy()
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

    // Dispatch through the entire view hierarchy so the divider, action bar
    // and other pane have a chance to intercept an ongoing gesture.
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
        text(root,"加入错题本").performClick()
        idle()
        ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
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
        // Release over the header. No partial move, no extra undo record.
        motion(left,0,x,y)
        motion(left,2,x,gap)
        motion(left,1,x,gap)
        assertSame(original,left.selection)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
        assertFalse(preview.isShown)
        // Drop close enough to the paper edge to require an adjustment.
        motion(left,0,x,y)
        motion(left,2,x,origin.y+24f)
        motion(left,1,x,origin.y+24f)
        val placed = checkNotNull(right.selection)
        assertEquals(0f,placed.bounds.top,.5f)
        assertEquals(original.items.single().uid,placed.items.single().uid)
        // Another drag may start immediately, even during settling.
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
        text(root,"加入错题本").performClick()
        idle()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        idle()
        awaitWorkbook(id)
        assertTrue(text(root, "编辑错题").isShown)
        c.pause().stop().destroy()
        val saved = Repo.loadNotebook(id)!!.pages.first().items.single()
        assertTrue(JSONObject(saved.meta).has("wrongQuestion"))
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
        assertTrue(all(copy).filterIsInstance<InkCanvasView>().single().notebook!!.pages[0].items.isNotEmpty())
        Prefs.stylusOnly=true
        c.pause().stop().destroy()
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
        text(home().window!!.decorView,"去摘录").performClick()
        clickFirstRow()
        val crop=Shadows.shadowOf(a).nextStartedActivity
        assertTrue(crop.getBooleanExtra("studyCrop",false))
        assertEquals(source.id,crop.getStringExtra(EditorActivity.EXTRA_NOTEBOOK_ID))
        val dest=excerptBook(source.id,source.pages.first().id)
        Study.show(a,Study.Kind.WRONG)
        val empty=home().window!!.decorView
        text(empty,"还没有错题本")
        assertFalse(all(empty).filterIsInstance<TextView>().any { it.text.contains("摘录整理") })
        capture(empty,"study-empty")
        text(empty,"＋ 添加错题").performClick()
        val rows=waitForDialog { it.listView!=null }
        repeat(8) { Thread.sleep(10); idle() }
        capture(rows.window!!.decorView,"study-excerpts")
        clickFirstRow()
        awaitWorkbook(source.id)
        val shelf=Study.scan(Study.Kind.WRONG)
        val id=shelf.workbooks.getValue(source.id)
        assertEquals(id,Shadows.shadowOf(a).nextStartedActivity.getStringExtra(EditorActivity.EXTRA_NOTEBOOK_ID))
        assertEquals(dest,shelf.cards.single().book)
        assertTrue(shelf.excerpts.isEmpty())
        Study.show(a,Study.Kind.WRONG)
        val hub=home()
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
        assertTrue(File(Repo.notebookDir(id),drawing.items.filterIsInstance<ImageItem>().single().fileName).exists())
        val bitmap=Study.solution(Study.scan(Study.Kind.WRONG).cards.first())!!
        assertTrue(bitmap.width>50)
        bitmap.recycle()
        capture(panel,"study-solution")
        text(panel,"返回练习").performClick()
        again.pause().stop().destroy()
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
        text(root,"核对原文").performClick()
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
        assertFalse(p.canEdit(mask))
        motion(cv,0,x+10,y)
        motion(cv,2,x+32,y-12)
        motion(cv,1,x+42,y+5)
        assertTrue(p.items.last() is Stroke)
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
        width.performClick()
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
        // Only drag the bottom-right corner. If the old frame was lost the
        // source would start at x=428 instead of 420.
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
        val list = ShadowAlertDialog.getLatestAlertDialog().listView
        val i = (0 until list.count).first { pos ->
            all(list.adapter.getView(pos,null,list)).filterIsInstance<TextView>().any { it.text=="同文档对照阅读" }
        }
        assertTrue(list.performItemClick(list.adapter.getView(i,null,list),i,i.toLong()))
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
