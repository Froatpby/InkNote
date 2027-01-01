package com.inknote.app.data

import com.inknote.app.App
import com.inknote.app.model.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class)
class NotebookSaveTest {
    @Test fun customPaperKeepsLayersAndLegacyPagesAcrossSaves() {
        val original = book()
        val style = PaperStyle(135, 0xffb19990.toInt(), 65)
        val layers = """{"current":"ink","layers":{"ink":{"locked":true}}}"""
        original.pages.add(Page(template = Template.MI, layerState = layers, paperStyle = style))
        original.pages.add(Page(template = Template.ENGLISH, paperStyle = style, isInfinite = true))
        val bytes = NotebookSerializer.write(original)
        val restored = NotebookSerializer.read(original.id, bytes.inputStream())
        assertEquals(PaperStyle.DEFAULT, restored.pages.first().paperStyle)
        assertEquals(layers, restored.pages[1].layerState)
        assertEquals(style, restored.pages[1].paperStyle)
        assertEquals(style, restored.pages[1].snapshotCopy().paperStyle)
        assertEquals(style, restored.pages[2].blankCopy().paperStyle)
        assertEquals("", restored.pages[2].layerState)
        assertArrayEquals(bytes, NotebookSerializer.write(restored))
        assertEquals(listOf("BLANK","LINED","GRID","DOTTED","CORNELL","MUSIC"), Template.entries.take(6).map { it.name })
    }

    private fun book(): Notebook {
        val id = Repo.createNotebook("练习", null, -1, Template.LINED, -1, 595f, 842f).id
        return checkNotNull(Repo.loadNotebook(id))
    }

    private fun beforeWritingItems(action: () -> Unit) = object : ArrayList<PageItem>() {
        override fun iterator(): MutableIterator<PageItem> {
            action()
            return super.iterator()
        }
    }

    @Test fun longStrokeIsStreamedInBlocksAndStillReadsAsVersionFive() {
        val nb = book()
        val points = FloatArray(300_003) { it.toFloat() / 17 }
        nb.pages.single().items.add(Stroke(StrokeKind.BRUSH, -1, 3f, points))
        val stream = object : ByteArrayOutputStream() {
            var largest = 0
            var closed = false
            override fun write(b: ByteArray, off: Int, len: Int) {
                largest = maxOf(largest, len)
                super.write(b, off, len)
            }
            override fun close() { closed = true }
        }
        NotebookSerializer.write(nb, stream)
        assertFalse(stream.closed)
        assertTrue(stream.largest in 1..65536)
        val bytes = stream.toByteArray()
        assertArrayEquals(NotebookSerializer.write(nb), bytes)
        DataInputStream(bytes.inputStream()).use {
            assertEquals(0x494E4B4E, it.readInt())
            assertEquals(5, it.readInt())
        }
        val saved = NotebookSerializer.read(nb.id, bytes.inputStream()).pages.single().items.single() as Stroke
        assertEquals(StrokeKind.BRUSH, saved.kind)
        assertArrayEquals(points, saved.points, 0f)
    }

    @Test fun committedSnapshotInvalidatesIndexAndPreservesPreviousBytes() {
        val nb = book()
        val file = Repo.notebookDir(nb.id).resolve("notebook.bin")
        val original = file.readBytes()
        assertEquals("", Repo.loadIndex(nb.id)!!.pages.single().notes)
        nb.pages.single().notes = "新笔记"
        assertTrue(Repo.saveNotebookOrdered(nb, Repo.nextSaveSeq(nb.id)))
        assertArrayEquals(original, Versions.list(nb.id).single().file.readBytes())
        assertArrayEquals(NotebookSerializer.write(nb), file.readBytes())
        assertEquals("新笔记", Repo.loadIndex(nb.id)!!.pages.single().notes)
    }

    @Test fun aNewerSaveCanFinishDuringEncodingAndCannotBeOverwritten() {
        val slow = book()
        val id = slow.id
        val earlier = Repo.nextSaveSeq(id)
        val newer = Repo.loadNotebook(id)!!
        newer.pages.single().notes = "较新的内容"
        val pool = Executors.newSingleThreadExecutor()
        try {
            slow.pages.single().items = beforeWritingItems {
                val job = pool.submit<Boolean> {
                    Repo.saveNotebookBytesOrdered(id, NotebookSerializer.write(newer), Repo.nextSaveSeq(id), true, newer.pages)
                }
                assertTrue(job.get(5, TimeUnit.SECONDS))
            }
            assertFalse(Repo.saveNotebookOrdered(slow, earlier))
            assertEquals("较新的内容", Repo.loadNotebook(id)!!.pages.single().notes)
            assertTrue(Repo.notebookDir(id).listFiles()!!.none { it.extension == "tmp" })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun trashedAndReplacedBooksRejectStaleEditorSnapshots() {
        val nb = book()
        val id = nb.id
        val generation = Repo.bookGeneration(id)
        nb.pages.single().items = beforeWritingItems { Repo.moveToTrash(listOf(id)) }
        assertFalse(Repo.saveNotebookOrdered(nb, Repo.nextSaveSeq(id)))
        Repo.restoreFromTrash(listOf(id))
        Repo.markReplaced(id)
        nb.pages.single().items = arrayListOf()
        nb.pages.single().notes = "旧编辑器"
        assertFalse(Repo.saveNotebookOrdered(nb, Repo.nextSaveSeq(id), expectedGeneration = generation))
        assertThrows(IllegalStateException::class.java) {
            Repo.updateStoredBook(id) { current ->
                current.pages.single().notes = "被替换的编辑"
                Repo.markReplaced(id)
                true
            }
        }
        assertEquals("", Repo.loadNotebook(id)!!.pages.single().notes)
    }

    @Test fun partialWriteIsDiscardedAfterAllocationFailureAndRetrySucceeds() {
        val nb = book()
        val dir = Repo.notebookDir(nb.id)
        val original = dir.resolve("notebook.bin").readBytes()
        val page = nb.pages.single()
        page.notes = "x".repeat(80_000)
        page.items = beforeWritingItems { throw OutOfMemoryError("injected") }
        assertThrows(OutOfMemoryError::class.java) {
            Repo.saveNotebookOrdered(nb, Repo.nextSaveSeq(nb.id))
        }
        assertArrayEquals(original, dir.resolve("notebook.bin").readBytes())
        assertTrue(dir.listFiles()!!.none { it.extension == "tmp" })
        assertTrue(Versions.list(nb.id).isEmpty())
        page.items = arrayListOf()
        assertTrue(Repo.saveNotebookOrdered(nb, Repo.nextSaveSeq(nb.id)))
        assertEquals(page.notes, Repo.loadNotebook(nb.id)!!.pages.single().notes)
    }
}
