package com.inknote.app.data

import com.inknote.app.App
import com.inknote.app.model.Notebook
import com.inknote.app.model.Page
import com.inknote.app.model.Stroke
import com.inknote.app.model.StrokeKind
import com.inknote.app.model.StrokeTip
import com.inknote.app.model.Template
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class)
class StrokeStyleCodecTest {
    private val tip = StrokeTip(58, 95)
    private val legacyIds = listOf(0, 1, 2, 3, 0, 3, 3)
    private fun sample(kind: StrokeKind, data: String = "") =
        Stroke(kind, 0xff253461.toInt(), 4.5f, floatArrayOf(3f, 2f, .32f, 8f, 6f, .91f)).apply {
            meta = data
            layer = "writing"
        }

    private fun assertSameInk(expected: Stroke, actual: Stroke) {
        assertEquals(expected.kind, actual.kind)
        assertEquals(expected.tip, actual.tip)
        assertEquals(expected.uid, actual.uid)
        assertEquals(expected.layer, actual.layer)
        assertEquals(expected.meta, actual.meta)
        assertEquals(expected.width, actual.width, 0f)
        assertEquals(expected.color, actual.color)
        assertArrayEquals(expected.points, actual.points, 0f)
    }

    @Test fun allStylesUseLegacyIdsAndKeepTheirAppearanceWhenReopened() {
        val inks = StrokeKind.entries.map { sample(it, if (it.pressureSensitive) tip.metadata else "") }
        val page = Page().apply { items.addAll(inks) }
        val bytes = NotebookSerializer.write(Notebook("test", "test", arrayListOf(page)))
        val saved = NotebookSerializer.read("test", bytes.inputStream()).pages.single().items
        assertEquals(inks.size, saved.size)
        for ((i, stroke) in inks.withIndex()) {
            assertSameInk(stroke, saved[i] as Stroke)
            assertEquals(legacyIds[i], StrokeStyleCodec.legacyId(stroke.kind))
            if (i < 4) assertEquals(stroke.meta, StrokeStyleCodec.metadata(stroke))
            assertEquals(stroke.kind, StrokeStyleCodec.decode(i, stroke.meta).kind)
        }
        val last = inks.last()
        assertEquals(3, bytes[bytes.size - 13 - last.points.size * 4].toInt())
        assertEquals(StrokeKind.PEN, StrokeStyleCodec.decode(255, "").kind)
    }

    @Test fun studyIndexSkipsPlainInkButKeepsLayersAndAnnotatedBrush() {
        val question = JSONObject(tip.metadata).put("question", "练习").put("answer", "推导").toString()
        val card = sample(StrokeKind.BRUSH, question).apply { layer = "cards" }
        val page = Page().apply {
            items.add(sample(StrokeKind.BRUSH, tip.metadata))
            items.add(sample(StrokeKind.CHISEL).apply { layer = "heading" })
            items.add(card)
            items.add(sample(StrokeKind.DASHED).apply { layer = "guide" })
        }
        val data = NotebookSerializer.write(Notebook("book", "book", arrayListOf(page)))
        val index = NotebookSerializer.readIndex("book", data.inputStream())
        val indexedPage = index.pages.single()
        assertSameInk(card, indexedPage.items.single() as Stroke)
        for (layer in listOf("writing", "heading", "guide", "cards")) {
            assertTrue(index.hasItems(indexedPage, layer))
        }
        assertFalse(index.hasItems(indexedPage, "empty"))
    }

    @Test fun opaqueMetadataAndReorderedFieldsSurvive() {
        for (value in listOf("{}", "{ }", "{bad}", "旧数据", """{"inkStyle":"vendor"}""")) {
            val wire = StrokeStyleCodec.metadata(sample(StrokeKind.DASHED, value))
            assertEquals("DASHED", JSONObject(wire).getString("inkStyle"))
            assertEquals(value, StrokeStyleCodec.decode(3, wire).meta)
        }
        val reordered = StrokeStyleCodec.decode(3, """{"inkStyle":"DASHED","inkRawMeta":"note"}""")
        assertEquals("note", reordered.meta)
        assertEquals(StrokeKind.DASHED, reordered.kind)
        val unknown = """{"inkStyle":"other","question":"保留"}"""
        assertEquals(unknown, StrokeStyleCodec.decode(0, unknown).meta)
    }

    @Test fun lanRecordsUseOldPenIdsAndRestoreStylesAfterChangesOnOlderPeers() {
        val id = Repo.createNotebook("书写", null, 0, Template.BLANK, -1, 590f, 820f).id
        val book = Repo.loadNotebook(id)!!
        val page = book.pages.first()
        val inks = StrokeKind.entries.map { sample(it, if (it == StrokeKind.BRUSH) tip.metadata else "") }
        page.items.addAll(inks)
        Repo.saveNotebook(book)
        val exchange = Exchange()
        exchange.read()
        for ((i, stroke) in inks.withIndex()) {
            val row = exchange.records.getValue("$id/i/${page.id}/${stroke.uid}")
            assertEquals(legacyIds[i], row.getInt("kind"))
            val meta = row.getString("meta")
            if (i < 4) assertEquals(stroke.meta, meta)
            else assertEquals(stroke.kind.name, JSONObject(meta).getString("inkStyle"))
            if (stroke.kind == StrokeKind.BRUSH) {
                assertEquals(tip, StrokeTip.read(meta))
                val edited = JSONObject(tip.metadata).put("question", "更改")
                stroke.meta = edited.toString()
                row.put("meta", edited.put("inkStyle", "BRUSH").toString())
            }
        }
        exchange.changed.add(id)
        exchange.stage(App.instance.cacheDir.resolve("pen-sync/incoming"))
        val received = exchange.books.getValue(id).pages.first().items
        assertEquals(inks.size, received.size)
        for ((i, original) in inks.withIndex()) assertSameInk(original, received[i] as Stroke)
    }
}
