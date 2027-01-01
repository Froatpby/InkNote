package com.inknote.app

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.PopupWindow
import android.widget.TextView
import com.inknote.app.data.Repo
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.ink.PenFeel
import com.inknote.app.ink.Tool
import com.inknote.app.model.*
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
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=[34], application=App::class, qualifiers="w1280dp-h800dp-land-mdpi")
class PenExperienceTest {
    private fun idle() = Shadows.shadowOf(Looper.getMainLooper()).idle()
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup)
        (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun click(v: View, label: String) {
        views(v).first { it.isShown && it.isClickable && (it.contentDescription == label ||
            it is TextView && it.text.toString() == label) }.performClick()
        idle()
    }
    private fun open(id: String = Repo.createNotebook("书写", null, Color.BLUE, Template.BLANK, -1, 600f, 840f).id) =
        Robolectric.buildActivity(EditorActivity::class.java, Intent(App.instance, EditorActivity::class.java)
            .putExtra(EditorActivity.EXTRA_NOTEBOOK_ID, id)).setup().also { idle() }
    private fun popup(a: EditorActivity) = EditorActivity::class.java.getDeclaredField("activePopup").run {
        isAccessible = true
        get(a) as PopupWindow
    }
    private fun canvas(root: View) = views(root).filterIsInstance<InkCanvasView>().single()
    private fun ink(kind: StrokeKind, color: Int = Color.BLUE) =
        Stroke(kind, color, 1f, floatArrayOf(10f, 10f, 1f, 60f, 60f, 1f))
    private fun extras(cv: InkCanvasView): List<PageItem> {
        val image = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        File(cv.dir!!, "picture.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
        return listOf(ImageItem("picture.png", RectF(1f, 2f, 110f, 90f)),
            TextItem("题目", 10f, 20f, 80f, 14f, Color.RED),
            TapeItem(30f, 60f, 48f, 60f, 12f, Color.GREEN))
    }

    @Test fun eraserClearsEditableStrokesOnlyAndSupportsOneUndo() {
        val editor = open()
        val root = editor.get().window.decorView
        val cv = canvas(root)
        val page = cv.notebook!!.pages.first()
        page.layerState = """{"layers":{"a":{"locked":true},"b":{"hidden":true}}}"""
        val keep = extras(cv) + ink(StrokeKind.PEN).apply { layer = "a" } +
            ink(StrokeKind.PENCIL).apply { layer = "b" }
        page.items.addAll(keep + StrokeKind.entries.map { ink(it) })
        val all = page.items.toList()
        repeat(2) { click(root, "橡皮") }
        click(popup(editor.get()).contentView, "清空当前页所有笔迹")
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        idle()
        assertEquals(keep, page.items)
        cv.clearPage(0, strokesOnly = true)
        cv.undoAction()
        assertEquals(all, page.items)
        cv.redoAction()
        assertEquals(keep, page.items)
        cv.clearPage(0)
        assertEquals(keep.takeLast(2), page.items)
        editor.pause().stop().destroy()
    }

    @Test fun filterOnlyChangesSelectionAndPaletteStartsFromItsActualColor() {
        val editor = open()
        val root = editor.get().window.decorView
        val cv = canvas(root)
        InkCanvasView.clipboardDir = cv.dir
        InkCanvasView.clipboard = extras(cv) + ink(StrokeKind.PEN)
        try { assertTrue(cv.paste(0, 210f, 200f)) } finally { InkCanvasView.clearClipboard() }
        idle()
        val original = cv.notebook!!.pages.first().items.toList()
        click(root, "改色")
        val mixed = ShadowAlertDialog.getLatestAlertDialog()
        assertFalse(mixed.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
        val hex = views(mixed.window!!.decorView).filterIsInstance<EditText>().single()
        hex.setText("#123456")
        assertTrue(mixed.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
        mixed.dismiss()
        idle()
        click(root, "筛选")
        val panel = popup(editor.get()).contentView
        for (type in listOf("手写", "图片", "文字", "胶带")) {
            assertTrue(views(panel).any { it.contentDescription == "只选$type" })
        }
        click(panel, "只选手写")
        assertSame(original.last(), cv.selection!!.items.single())
        assertNotNull(cv.beginSizing())
        assertEquals(original, cv.notebook!!.pages.first().items)
        click(root, "改色")
        val single = ShadowAlertDialog.getLatestAlertDialog()
        val rgb = views(single.window!!.decorView).filterIsInstance<EditText>().single()
        assertEquals("#0000FF", rgb.text.toString())
        single.dismiss()
        cv.undoAction()
        assertTrue(cv.notebook!!.pages.first().items.isEmpty())
        editor.pause().stop().destroy()
    }

    @Test fun exactPresetSurvivesTemporaryPenAndEraserButNotSinglePenReset() {
        val editor = open()
        val root = editor.get().window.decorView
        val cv = canvas(root)
        val id = cv.notebook!!.id
        val pencil = StrokeKind.PENCIL
        val pen = StrokeKind.PEN
        val k = pencil.ordinal
        click(root, "快捷颜色 3")
        val red = cv.strokeColor[pen.ordinal]
        click(root, "铅笔")
        click(root, "快捷颜色 2")
        click(root, "笔画粗细 3")
        val panel = popup(editor.get()).contentView
        val width = views(panel).filterIsInstance<EditText>().single()
        width.setText("0.55")
        assertEquals(.55f, cv.strokeWidth[k], 0f)
        click(panel, "增大笔画粗细")
        assertEquals(.65f, cv.strokeWidth[k], 0f)
        width.setText("0.555")
        assertEquals(.65f, cv.strokeWidth[k], 0f)
        click(panel, "减小笔画粗细")
        assertEquals(.55f, cv.strokeWidth[k], 0f)
        width.onEditorAction(EditorInfo.IME_ACTION_DONE)
        idle()
        assertFalse(popup(editor.get()).isShowing)
        val more = views(root).single { it.isShown && it.contentDescription?.endsWith("颜色与粗细") == true }
        more.performClick()
        idle()
        click(popup(editor.get()).contentView, "毛笔")
        click(root, "笔画粗细 2")
        click(root, "橡皮")
        editor.pause().stop().destroy()

        PenFeel.save(listOf(PenFeel(pencil, pressure = false), PenFeel(pen, pressure = false)))
        val reopened = open(id)
        val after = reopened.get().window.decorView
        val next = canvas(after)
        assertEquals(Tool.PENCIL, next.tool)
        assertEquals(.55f, next.strokeWidth[k], 0f)
        click(after, "铅笔")
        click(popup(reopened.get()).contentView, "恢复这支笔的默认设置")
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        idle()
        assertEquals(pencil.defaultWidths[2], next.strokeWidth[k], 0f)
        assertEquals(PenFeel(pencil), PenFeel.load(pencil))
        assertFalse(PenFeel.load(pen).pressure)
        assertEquals(red, next.strokeColor[pen.ordinal])
        assertEquals(StrokeKind.BRUSH.defaultWidths[1], next.strokeWidth[StrokeKind.BRUSH.ordinal], 0f)
        reopened.pause().stop().destroy()
    }
}
