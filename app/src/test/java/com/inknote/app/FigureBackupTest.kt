package com.inknote.app

import android.graphics.Color
import android.graphics.RectF
import com.inknote.app.data.*
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.model.*
import com.inknote.app.ui.StudyFigures
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=[34], application=App::class, qualifiers="w1280dp-h800dp-land-mdpi")
class FigureBackupTest {
    private fun folder() = File(App.instance.cacheDir,newId())
    private fun notebook() = Repo.createNotebook("高数",null,Color.BLUE,Template.DOTTED,-1,600f,840f).id

    @Test fun plotParsesImplicitProductsAndRejectsInvalidIntervals() {
        fun value(s: String) = FormulaParser(s).parse().eval(3.0,2.0)
        assertEquals(-3.0,value("y=-x²+ax"),1e-8)
        assertEquals(7.0,value("2(x-1)+sin(π/2)+√(4)"),1e-8)
        assertEquals(512.0,value("2^3^2"),1e-8)
        assertEquals(0.25,value("2^-2"),1e-8)
        assertTrue(runCatching { value("sin(x") }.isFailure)
        assertTrue(runCatching { value("(".repeat(44)+"x"+")".repeat(44)) }.isFailure)
        assertTrue(runCatching { FunctionPlot(PlotSpec(listOf("1/x"),from=-1.0,to=1.0)) }.isFailure)
        assertTrue(runCatching { FunctionPlot(PlotSpec(listOf("abs(x)"),tangent=0.0)) }.isFailure)
    }

    @Test fun graphReportsSignedIntegralSlopeAndCrossingsAndRenders() {
        val spec = PlotSpec(listOf("x^2","1"),tangent=1.5,from=-1.0,to=2.0,showIntersections=true)
        assertEquals(spec,PlotSpec.read(JSONObject(spec.json().toString())))
        val graph = FunctionPlot(spec)
        assertEquals(3.0,graph.slope!!,1e-5)
        assertEquals(3.0,graph.area!!,1e-5)
        assertEquals(-1.5,FunctionPlot(PlotSpec(listOf("x"),from=-2.0,to=-1.0)).area!!,1e-6)
        val points = graph.intersections()
        assertEquals(2,points.size)
        assertTrue(points.all { abs(abs(it.first)-1)<1e-5 })
        assertEquals(1.0,FunctionPlot(PlotSpec(listOf("(x-1)^2","0"))).intersections().single().first,1e-6)
        assertTrue(FunctionPlot(PlotSpec(listOf("1/(x-1)","0"))).intersections().isEmpty())
        val image = StudyFigures.render(spec.json())
        assertEquals(2048,image.width)
        image.recycle()
    }

    @Test fun pasteGrowsTableAndRejectsOversizeWithoutPartialEdits() {
        val t = NoteTable()
        t.paste(4,2,"科目\t时长\r\n高数\t2h\n")
        assertEquals(6,t.rows)
        assertEquals(4,t.cols)
        t.insert(true,0)
        t.insert(false,1)
        t.remove(true,1)
        t.remove(false,2)
        val prior = t.json().toString()
        assertTrue(runCatching { t.paste(0,0,"A\tB\n"+"字".repeat(121)) }.isFailure)
        assertTrue(runCatching { t.paste(29,11,"a\tb") }.isFailure)
        assertEquals(prior,t.json().toString())
        assertEquals("2h",NoteTable.read(JSONObject(prior)).cells[5][3])
        assertTrue(StudyFigures.contents(t.json()).contains("高数"))
    }

    @Test fun editedTableRoundTripsWithAssetsAndOptInScratch() {
        val id = notebook()
        val book = Repo.loadNotebook(id)!!
        val table = NoteTable().apply { cells[0][0] = "日期" }
        val image = ImageItem("fig_test.png",RectF(30f,30f,500f,300f)).apply {
            meta = JSONObject().put(StudyFigures.KEY,table.json()).toString()
        }
        val png = StudyFigures.render(table.json())
        val file = File(Repo.notebookDir(id),image.fileName)
        file.outputStream().use { Exporter.writePng(png,it) }
        png.recycle()
        book.pages.first().items.add(image)
        Repo.saveNotebook(book)
        val scratch = Notebook(id,"草稿纸",arrayListOf(Page(template=Template.DOTTED,width=600f,height=480f,isInfinite=true)))
        scratch.pages.first().items.add(TextItem("演算",12f,24f,90f,18f,Color.BLACK))
        Repo.atomicWrite(scratchFile(App.instance,id)) { NotebookSerializer.write(scratch,it) }
        val shelf = BackupShelf(LocalStorage(folder()))
        shelf.backup(7,false)
        val first = shelf.list().first { it.id == id }
        assertNull(first.scratch)
        assertNotNull(shelf.preview(first).image)
        assertEquals(0,shelf.backup(7,false))
        assertEquals(1,shelf.backup(7,true))
        val saved = shelf.list().first { it.id == id }
        assertNotNull(saved.scratch)
        val copy = shelf.restore(saved)
        assertNotEquals(id,copy.id)
        val draft = scratchFile(App.instance,copy.id).inputStream().use { NotebookSerializer.read(copy.id,it) }
        assertEquals("演算",(draft.pages.single().items.single() as TextItem).text)
        val restored = Repo.loadNotebook(copy.id)!!
        val old = restored.pages[0].items.first() as ImageItem
        assertEquals("日期",NoteTable.read(StudyFigures.spec(old)!!).cells[0][0])
        assertArrayEquals(file.readBytes(),File(Repo.notebookDir(copy.id),old.fileName).readBytes())
        val view = InkCanvasView(App.instance)
        view.setDocument(restored,Repo.notebookDir(copy.id),null)
        table.cells[0][0] = "章节"
        val replacement = ImageItem("fig_new.png",RectF(old.rect))
        val meta = JSONObject().put(StudyFigures.KEY,table.json()).toString()
        assertTrue(view.replaceItem(0,old,replacement,meta))
        assertEquals(meta,restored.pages.first().items.first().meta)
        view.undoAction()
        assertEquals(old.meta,restored.pages.first().items.first().meta)
        view.redoAction()
        assertEquals(meta,restored.pages.first().items.first().meta)
        assertFalse(scratchFile(App.instance,shelf.restore(first).id).exists())
    }

    @Test fun interruptedCatalogKeepsReadableVersionAndCorruptionCannotPublish() {
        val dir = folder()
        val storage = LocalStorage(dir)
        val shelf = BackupShelf(storage)
        val note = Repo.createMarkdown("记录",null,"原文")
        shelf.backup(2,false)
        val prior = shelf.list()
        val fail = BackupShelf(object : BackupStorage by storage {
            override fun write(name: String, size: Long, transfer: (OutputStream) -> Unit) {
                if (name.endsWith(".json")) {
                    File(dir,name).writeText("interrupted")
                    throw IOException("paused")
                }
                storage.write(name,size,transfer)
            }
        })
        Repo.mdFile(note.id).writeText("新版")
        assertTrue(runCatching { fail.backup(2,false) }.isFailure)
        assertEquals(prior,shelf.list())
        assertEquals(1,shelf.backup(2,false))
        assertEquals("新版",shelf.preview(shelf.list().first { it.id == note.id }).text)
        Repo.mdFile(note.id).writeText("第三版")
        assertEquals(1,shelf.backup(2,false))
        val versions = shelf.list().filter { it.id == note.id }
        assertEquals(2,versions.size)
        assertEquals("新版",Repo.mdFile(shelf.restore(versions.last()).id).readText())
        assertEquals("第三版",Repo.mdFile(note.id).readText())
        val count = Repo.all().size
        File(dir,"cn28-"+versions.first().content+".bin").writeText("damaged")
        assertTrue(runCatching { shelf.restore(versions.first()) }.isFailure)
        assertEquals(count,Repo.all().size)
    }
}
